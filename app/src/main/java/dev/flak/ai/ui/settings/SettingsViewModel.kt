package dev.flak.ai.ui.settings

import dev.flak.ai.ui.components.labelRes
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.*
import dev.flak.ai.domain.CatalogRefreshWorker
import dev.flak.ai.domain.theme.ThemeFormatException
import dev.flak.ai.domain.normalized
import dev.flak.ai.domain.readBounded
import dev.flak.ai.network.ConnectionResult
import dev.flak.ai.network.ConnectionStatus
import dev.flak.ai.network.ProviderClient
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

enum class CleanupAction { CHATS, PROJECTS, AGENTS, CHARACTERS, MEMORY, WEB_LEARNING, MEDIA }

data class StorageStats(val database: Long, val media: Long, val cache: Long, val messages: Int)

@HiltViewModel
class SettingsViewModel
@Inject
constructor(
    val dao: LumaDao,
    private val prefs: Preferences,
    private val themes: ThemeRepository,
    private val credentials: Credentials,
    private val models: ModelRepository,
    val client: ProviderClient,
    private val backup: Backup,
    private val restore: BackupRestore,
    private val notices: Notices,
    @ApplicationContext private val context: Context,
    val deviceTools: dev.flak.ai.domain.android.AndroidToolRegistry,
    private val cleanup: dev.flak.ai.domain.CleanupRepository,
    val appInfo: dev.flak.ai.domain.AppInfo,
    val diagnostics: dev.flak.ai.domain.Diagnostics,
    val updates: dev.flak.ai.domain.UpdateChecker,
    private val characters: dev.flak.ai.data.CharacterDao,
    private val proactiveMessenger: dev.flak.ai.domain.proactive.ProactiveMessenger,
) : ViewModel() {
    /** «Ініціативні повідомлення» and the characters it may use (deleted ones are not listed). */
    val proactive = combine(dev.flak.ai.domain.proactive.ProactiveSettings.flow(prefs), characters.characters()) { s, list ->
        val ids = list.map { it.id }.toSet()
        s.copy(characters = s.characters intersect ids) to list
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), dev.flak.ai.domain.proactive.ProactiveSettings(false, emptySet()) to emptyList())

    /** Turning it on needs at least one character; turning it off keeps the list for next time. */
    fun setProactive(enabled: Boolean, chosen: Set<String>? = null) = launch {
        chosen?.let { dev.flak.ai.domain.proactive.ProactiveSettings.setCharacters(prefs, it) }
        val list = chosen ?: proactive.value.first.characters
        dev.flak.ai.domain.proactive.ProactiveSettings.setEnabled(prefs, enabled && list.isNotEmpty())
        replanProactive()
    }

    fun setProactivePause(hours: Int) = launch {
        dev.flak.ai.domain.proactive.ProactiveSettings.setPause(prefs, hours)
        replanProactive()
    }

    fun setProactiveQuietNights(quiet: Boolean) = launch {
        dev.flak.ai.domain.proactive.ProactiveSettings.setQuietNights(prefs, quiet)
        replanProactive()
    }

    /** The quiet window, minutes of the day (one for every character); the next look is planned under it at once. */
    fun setProactiveQuietWindow(from: Int, to: Int) = launch {
        dev.flak.ai.domain.proactive.ProactiveSettings.setQuietWindow(prefs, from, to)
        replanProactive()
    }

    private suspend fun replanProactive() {
        dev.flak.ai.domain.proactive.ProactiveScheduler.sync(context, dev.flak.ai.domain.proactive.ProactiveSettings.of(prefs.values.first()), replan = true)
        refreshProactiveStatus()
    }

    /** What the latest look did (also a look that found nobody due). */
    val proactiveLast = prefs.values.map { dev.flak.ai.domain.proactive.ProactiveLook.of(it) }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Each chosen character's state: when it may write and what keeps it from writing now. */
    val proactiveStatus = MutableStateFlow<List<dev.flak.ai.domain.proactive.ProactiveMessenger.Status>>(emptyList())

    fun refreshProactiveStatus() = launch { proactiveStatus.value = runCatching { proactiveMessenger.statuses() }.getOrDefault(emptyList()) }

    private val manualProactiveLooking = MutableStateFlow(false)

    /** «Дати шанс написати зараз»: one look without the pause or the nights (the day's limits stay). */
    fun proactiveNow() = launch {
        if (manualProactiveLooking.value) return@launch
        manualProactiveLooking.value = true
        try {
            val outcome = proactiveMessenger.runOnce(force = true)
            val freshStatuses = runCatching { proactiveMessenger.statuses() }.getOrDefault(emptyList())
            proactiveStatus.value = freshStatuses
            val names = proactive.value.second.associate { it.id to it.name }
            fun nameFor(id: String) = names[id].orEmpty().ifBlank { id }
            val notice = when (outcome) {
                is dev.flak.ai.domain.proactive.ProactiveMessenger.Outcome.Sent ->
                    AppLanguageSettings.text(context, R.string.exp_proactive_notice_sent, nameFor(outcome.characterId))
                is dev.flak.ai.domain.proactive.ProactiveMessenger.Outcome.Skipped -> when (outcome.reason) {
                    dev.flak.ai.domain.proactive.ProactiveLook.Result.CHARACTER_SKIPPED ->
                        AppLanguageSettings.text(context, R.string.exp_proactive_notice_skipped, nameFor(outcome.characterId))
                    dev.flak.ai.domain.proactive.ProactiveLook.Result.REPEAT ->
                        AppLanguageSettings.text(context, R.string.exp_proactive_notice_repeat, nameFor(outcome.characterId))
                    dev.flak.ai.domain.proactive.ProactiveLook.Result.CHAT_CHANGED ->
                        AppLanguageSettings.text(context, R.string.exp_proactive_notice_changed)
                    dev.flak.ai.domain.proactive.ProactiveLook.Result.NO_MODEL ->
                        AppLanguageSettings.text(context, R.string.exp_proactive_notice_no_model, nameFor(outcome.characterId))
                    else -> AppLanguageSettings.text(context, R.string.exp_proactive_notice_nobody)
                }
                is dev.flak.ai.domain.proactive.ProactiveMessenger.Outcome.Failed ->
                    AppLanguageSettings.text(context, R.string.exp_proactive_notice_failed, outcome.detail.substringBefore(':').ifBlank { "?" })
                dev.flak.ai.domain.proactive.ProactiveMessenger.Outcome.Busy ->
                    AppLanguageSettings.text(context, R.string.exp_proactive_now_running)
                dev.flak.ai.domain.proactive.ProactiveMessenger.Outcome.Off ->
                    AppLanguageSettings.text(context, R.string.exp_proactive_need_one)
                dev.flak.ai.domain.proactive.ProactiveMessenger.Outcome.NobodyDue -> when {
                    freshStatuses.isNotEmpty() && freshStatuses.all { it.verdict == dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.NO_CONVERSATION } ->
                        AppLanguageSettings.text(context, R.string.exp_proactive_notice_no_chat)
                    freshStatuses.any {
                        it.verdict == dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.DAILY_LIMIT ||
                            it.verdict == dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.ALL_DAILY_LIMIT ||
                            it.verdict == dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.NO_ANSWER
                    } -> AppLanguageSettings.text(context, R.string.exp_proactive_notice_limits)
                    else -> AppLanguageSettings.text(context, R.string.exp_proactive_notice_nobody)
                }
            }
            notices.post(notice)
        } finally {
            manualProactiveLooking.value = false
        }
    }

    /** A «now» look is queued or running. */
    val proactiveLooking: StateFlow<Boolean> = combine(
        runCatching {
            androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(dev.flak.ai.domain.proactive.ProactiveScheduler.NOW)
                .map { infos -> infos.any { !it.state.isFinished } }
        }.getOrDefault(flowOf(false)),
        manualProactiveLooking,
    ) { wm, manual -> wm || manual }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val cleaning = MutableStateFlow(false)
    val cleanupCounts = MutableStateFlow<dev.flak.ai.domain.CleanupCounts?>(null)

    fun loadCleanupCounts() = launch { cleanupCounts.value = cleanup.counts() }

    /** Runs one Settings → Очистка action and reports how many items it removed. */
    fun cleanup(action: CleanupAction, deleteChats: Boolean = false) = launch {
        // Double taps never start a second transaction.
        if (cleaning.value) return@launch
        cleaning.value = true
        try {
            val message =
                when (action) {
                    CleanupAction.CHATS -> AppLanguageSettings.text(context, R.string.e9_settings_cleanup_chats_done, cleanup.deleteAllChats())
                    CleanupAction.PROJECTS -> AppLanguageSettings.text(context, R.string.e9_settings_cleanup_projects_done, cleanup.deleteAllProjects())
                    CleanupAction.AGENTS -> AppLanguageSettings.text(context, R.string.e9_settings_cleanup_agents_done, cleanup.deleteAllAgents(deleteChats))
                    CleanupAction.CHARACTERS -> AppLanguageSettings.text(context, R.string.e9_settings_cleanup_characters_done, cleanup.deleteAllCharacters(deleteChats))
                    CleanupAction.MEMORY -> {
                        cleanup.clearMemoryAndContext()
                        AppLanguageSettings.text(context, R.string.e9_settings_cleanup_memory_done)
                    }
                    CleanupAction.WEB_LEARNING -> AppLanguageSettings.text(context, R.string.e9_settings_cleanup_web_learning_done, cleanup.clearWebLearning())
                    CleanupAction.MEDIA -> {
                        val (count, bytes) = cleanup.clearUnusedMedia()
                        AppLanguageSettings.text(context, R.string.e9_settings_cleanup_media_done, count, "%.1f MB".format(java.util.Locale.US, bytes / 1024.0 / 1024.0))
                    }
                }
            notices.post(message)
            cleanupCounts.value = cleanup.counts()
            loadStorage()
        } finally {
            cleaning.value = false
        }
    }

    val settings = prefs.values.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val installedThemes = themes.themes
    val providers = dao.providers().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val catalog = models.catalog.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val testing = MutableStateFlow<Set<String>>(emptySet())
    val results = MutableStateFlow<Map<String, ConnectionResult>>(emptyMap())
    val storage = MutableStateFlow<StorageStats?>(null)
    /** Settings → «Веб-пошук»: each web service's saved secret, masked (`web.<id>`, or the shared «search» key it used before). */
    val webSecretHints = MutableStateFlow<Map<dev.flak.ai.domain.web.WebService, String>>(emptyMap())
    /** The last connection check per service: null running, else a result line. */
    val webTests = MutableStateFlow<Map<dev.flak.ai.domain.web.WebService, WebTest>>(emptyMap())

    sealed interface WebTest {
        data object Running : WebTest
        data class Ok(val results: Int) : WebTest
        data class Failed(val reason: String) : WebTest
    }

    fun refreshWebSecrets() = launch {
        webSecretHints.value = withContext(Dispatchers.IO) {
            val settings = prefs.values.first()
            dev.flak.ai.domain.web.WebService.entries.filter { it.auth != dev.flak.ai.domain.web.WebService.Auth.NONE }
                .associateWith { mask(dev.flak.ai.domain.web.WebServices.secret(it, credentials, settings).key) }
        }
    }

    /** Saves (or, blank, removes) a service's secret; a pref stamp lets every screen that shows «search works» read again. */
    fun saveWebSecret(service: dev.flak.ai.domain.web.WebService, secret: String) = launch {
        withContext(Dispatchers.IO) {
            if (secret.isBlank()) credentials.remove(service.secretId) else credentials.put(service.secretId, secret.trim())
            // The shared key of before goes with its service's own key: a removed key must not come back from it.
            if (secret.isBlank() && dev.flak.ai.domain.web.WebService.legacyKey(service) && prefs.values.first()["searchBackend"] == service.id) credentials.remove("search")
        }
        prefs.set("web.secretsChanged", System.currentTimeMillis().toString())
        refreshWebSecrets()
        notices.post(AppLanguageSettings.text(context, if (secret.isBlank()) R.string.e9_settings_search_key_deleted else R.string.e9_settings_search_key_saved))
    }

    /** One small search (or a page read for a reading-only service) with the saved secret; never a model request. */
    fun testWeb(service: dev.flak.ai.domain.web.WebService) = launch {
        webTests.value = webTests.value + (service to WebTest.Running)
        val result = runCatching {
            val settings = prefs.values.first()
            val secret = withContext(Dispatchers.IO) { dev.flak.ai.domain.web.WebServices.secret(service, credentials, settings) }
            val web = dev.flak.ai.domain.web.WebServices(dev.flak.ai.network.Ssrf.sharedHttp)
            if (service.searches) web.search(service, "FlaK Android", 3, secret, settings["searchEndpoint"].orEmpty()).size
            else web.read(service, "https://example.com/", secret).text.length.coerceAtMost(1)
        }
        webTests.value = webTests.value + (service to result.fold({ WebTest.Ok(it) }, { WebTest.Failed((it.message ?: it.javaClass.simpleName).take(160)) }))
    }


    private fun launch(block: suspend CoroutineScope.() -> Unit) =
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val n = e.normalized()
                notices.post(n.message, n.raw)
            }
        }

    fun set(key: String, value: String) = launch { prefs.set(key, value) }

    fun selectTheme(id: String) = launch {
        if (!themes.select(id)) notices.post(AppLanguageSettings.text(context, R.string.e9_settings_theme_not_found))
    }

    fun deleteTheme(id: String) = launch {
        if (themes.delete(id)) notices.post(AppLanguageSettings.text(context, R.string.e9_settings_theme_deleted))
        else notices.post(AppLanguageSettings.text(context, R.string.e9_settings_theme_cannot_delete))
    }

    fun importTheme(uri: Uri, replace: Boolean = false, done: (ThemeImportResult) -> Unit) = launch {
        try {
            val (name, bytes) = withContext(Dispatchers.IO) {
                val resolvedName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: throw ThemeFormatException(AppLanguageSettings.text(context, R.string.e9_settings_theme_name_read_failed))
                val content = (context.contentResolver.openInputStream(uri)
                    ?: throw ThemeFormatException(AppLanguageSettings.text(context, R.string.e9_settings_theme_open_failed)))
                    .use { it.readBounded(dev.flak.ai.domain.theme.ThemePackage.MAX_PACKAGE_BYTES) }
                resolvedName to content
            }
            val result = bytes.inputStream().use { stream -> themes.import(stream, name, replace) }
            done(result)
            when (result) {
                is ThemeImportResult.Installed -> notices.post(AppLanguageSettings.text(context, if (result.updated) R.string.e9_settings_theme_updated else R.string.e9_settings_theme_imported))
                is ThemeImportResult.Unchanged -> notices.post(AppLanguageSettings.text(context, R.string.e9_settings_theme_already_installed))
                is ThemeImportResult.Duplicate -> Unit
            }
        } catch (e: ThemeFormatException) {
            notices.post(e.text(context).ifBlank { AppLanguageSettings.text(context, R.string.e9_settings_theme_import_failed) })
        }
    }

    fun notify(text: String) = notices.post(text)

    fun setAutoRefresh(enabled: Boolean) = launch {
        prefs.set("catalogAutoRefresh", enabled.toString())
        CatalogRefreshWorker.schedule(context, enabled)
    }

    /** Masks a secret for display: only the last four characters are ever shown. */
    fun mask(secret: String) = if (secret.isBlank()) "" else "••••" + secret.takeLast(4)

    suspend fun keyHint(providerId: String) = withContext(Dispatchers.IO) { mask(credentials.get(providerId)) }

    suspend fun hasHeaders(providerId: String) = withContext(Dispatchers.IO) { credentials.get("$providerId.headers").let { it.isNotBlank() && it != "{}" } }

    fun saveProvider(p: ProviderEntity, key: String, headers: String?, test: Boolean, done: () -> Unit) = launch {
        require(p.name.isNotBlank()) { AppLanguageSettings.text(context, R.string.e9_settings_provider_name_required) }
        require(p.baseUrl.startsWith("https://") && p.baseUrl.length > 10) { AppLanguageSettings.text(context, R.string.e9_settings_provider_https_required) }
        if (headers != null) JSONObject(headers.ifBlank { "{}" })
        withContext(Dispatchers.IO) {
            if (key.isNotBlank()) credentials.put(p.id, key.trim())
            if (headers != null) credentials.put(p.id + ".headers", headers.ifBlank { "{}" })
        }
        dao.save(p)
        done()
        if (test) test(p)
    }

    fun test(p: ProviderEntity) = launch {
        testing.update { it + p.id }
        try {
            val result = models.test(p)
            results.update { it + (p.id to result) }
            notices.post(
                when (result.status) {
                    ConnectionStatus.Connected -> "${p.name}: " + AppLanguageSettings.text(context, R.string.e9_settings_connected_models, result.models)
                    else -> "${p.name}: " + AppLanguageSettings.text(context, result.status.labelRes())
                },
                if (result.steps.isEmpty()) result.detail else connectionSteps(result),
            )
        } finally {
            testing.update { it - p.id }
        }
    }

    /** «Ключ: так · Моделі: 87 · Генерація: так (@cf/…)», each check on its own (Cloudflare Workers AI). */
    private fun connectionSteps(result: dev.flak.ai.network.ConnectionResult): String {
        fun t(id: Int, vararg args: Any) = AppLanguageSettings.text(context, id, *args)
        val parts = result.steps.map { step ->
            val name = t(when (step.kind) {
                dev.flak.ai.network.ConnectionStep.Kind.AUTH -> R.string.settings_check_key
                dev.flak.ai.network.ConnectionStep.Kind.MODELS -> R.string.settings_check_models
                dev.flak.ai.network.ConnectionStep.Kind.GENERATION -> R.string.settings_check_generation
            })
            val state = when (step.ok) {
                true -> if (step.kind == dev.flak.ai.network.ConnectionStep.Kind.MODELS) step.detail else t(R.string.settings_check_ok)
                false -> t(R.string.settings_check_failed)
                null -> t(R.string.settings_check_skipped)
            }
            val detail = step.detail.takeIf { it.isNotBlank() && !(step.ok == true && step.kind == dev.flak.ai.network.ConnectionStep.Kind.MODELS) }
            "$name: $state" + (detail?.let { " ($it)" } ?: "")
        }
        val manual = result.steps.any { it.kind == dev.flak.ai.network.ConnectionStep.Kind.MODELS && it.ok == false }
        return parts.joinToString(" · ") + if (manual) "\n" + t(R.string.settings_check_add_manually) else ""
    }

    fun deleteProvider(p: ProviderEntity) = launch {
        dao.clearCatalog(p.id)
        dao.deleteProvider(p.id)
        withContext(Dispatchers.IO) {
            credentials.remove(p.id)
            credentials.remove(p.id + ".headers")
        }
        ModelSlot.entries.forEach { slot -> if (prefs.values.first()[slot.key]?.startsWith(p.id + "|") == true) prefs.set(slot.key, "") }
        notices.post(AppLanguageSettings.text(context, R.string.e9_settings_provider_deleted, p.name))
    }



    fun saveManualModel(providerId: String, id: String, vision: Boolean, image: Boolean, tools: Boolean, reasoning: Boolean, embeddings: Boolean, context: Int, parameters: String) = launch {
        val supported = parameters.split(',').map { it.trim() }.filter { it.isNotBlank() }.toMutableSet()
        if (tools) supported += "tools"
        if (reasoning) supported += "reasoning_effort"
        val raw =
            JSONObject()
                .put("_userConfigured", true)
                .put("_api", if (embeddings) "embeddings" else if (image && !vision) "images" else "chat")
                .put("id", id)
                .put("name", id)
                .put("context_length", context)
                .put(
                    "architecture",
                    JSONObject()
                        .put("input_modalities", JSONArray(if (vision) listOf("text", "image") else listOf("text")))
                        .put("output_modalities", JSONArray(listOf(if (embeddings) "embeddings" else if (image) "image" else "text"))),
                )
                .put("supported_parameters", JSONArray(supported.toList()))
        dao.saveModels(listOf(ModelEntity(providerId, id, id, raw.toString(), image)))
        notices.post(AppLanguageSettings.text(this@SettingsViewModel.context, R.string.e9_settings_model_added, id))
    }

    val transferring: StateFlow<Boolean> = backup.busy

    /** An export or an import, one at a time, finished and reported even when the user leaves the screen. */
    private fun transfer(block: suspend () -> Unit) = viewModelScope.launch {
        if (!backup.busy.compareAndSet(false, true)) return@launch
        withContext(NonCancellable) {
            try {
                block()
            } catch (e: Exception) {
                val n = e.normalized()
                notices.post(n.message, n.raw)
            } finally {
                backup.busy.value = false
            }
        }
    }

    fun backup(uri: Uri) = transfer {
        backup.export(uri)
        notices.post(AppLanguageSettings.text(context, R.string.e9_settings_backup_saved))
    }

    fun restore(uri: Uri) = transfer {
        val restored = restore.restoreAll(uri)
        val missing = if (restored.missingFiles > 0) " " + AppLanguageSettings.text(context, R.string.e9_settings_restore_missing, restored.missingFiles) else ""
        notices.post(AppLanguageSettings.text(context, R.string.e9_settings_restore_done, restored.chats) + missing)
        // The Storage screen stays open over the picker: its figures said «messages: 0» after 302 were restored.
        loadStorage()
        // What came back with the settings is planned now; should that fail, the next start plans it.
        runCatching {
            dev.flak.ai.domain.agent.AgentTaskScheduler.sync(context, dev.flak.ai.domain.agent.AgentSchedules.all(prefs))
            dev.flak.ai.domain.proactive.ProactiveScheduler.sync(context, dev.flak.ai.domain.proactive.ProactiveSettings.of(prefs.values.first()))
        }
    }

    fun loadStorage() = launch {
        storage.value =
            withContext(Dispatchers.IO) {
                fun size(f: File): Long = if (f.isDirectory) f.listFiles()?.sumOf(::size) ?: 0 else f.length()
                StorageStats(
                    context.getDatabasePath("luma.db").let { size(it) + size(File(it.path + "-wal")) },
                    size(File(context.filesDir, "media")),
                    size(context.cacheDir),
                    dao.messageCount(),
                )
            }
    }

    fun clearCache() = launch {
        withContext(Dispatchers.IO) { context.cacheDir.listFiles()?.forEach { it.deleteRecursively() } }
        client.clearInspections()
        loadStorage()
        notices.post(AppLanguageSettings.text(context, R.string.e9_settings_cache_cleared))
    }

    fun clearCatalogs() = launch {
        // SCR-12 (audit 9.5.0): the providers as stored — the screen's flow had no subscriber there and was empty, so nothing was
        // cleared while the notice said it was; a model the user added by hand stays.
        dao.providers().first().forEach { dao.clearReadCatalog(it.id) }
        notices.post(AppLanguageSettings.text(context, R.string.e9_settings_catalogs_cleared))
    }
}
