package dev.flak.ai.ui.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import dev.flak.ai.domain.CatalogRefreshWorker
import dev.flak.ai.domain.theme.ThemeFormatException
import dev.flak.ai.domain.normalized
import dev.flak.ai.network.ConnectionResult
import dev.flak.ai.network.ConnectionStatus
import dev.flak.ai.network.ProviderClient
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

enum class CleanupAction { CHATS, PROJECTS, AGENTS, CHARACTERS, MEMORY, WEB_LEARNING }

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
) : ViewModel() {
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
                    CleanupAction.CHATS -> "Усі чати видалено (${cleanup.deleteAllChats()})"
                    CleanupAction.PROJECTS -> "Усі проєкти видалено (${cleanup.deleteAllProjects()})"
                    CleanupAction.AGENTS -> "Усіх агентів видалено (${cleanup.deleteAllAgents(deleteChats)})"
                    CleanupAction.CHARACTERS -> "Усіх персонажів видалено (${cleanup.deleteAllCharacters(deleteChats)})"
                    CleanupAction.MEMORY -> {
                        cleanup.clearMemoryAndContext()
                        "Пам’ять і накопичений контекст очищено"
                    }
                    CleanupAction.WEB_LEARNING -> "Web Learning очищено (${cleanup.clearWebLearning()})"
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
    val searchKeyHint = MutableStateFlow("")

    init {
        viewModelScope.launch { searchKeyHint.value = withContext(Dispatchers.IO) { mask(credentials.get("search")) } }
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
        if (!themes.select(id)) notices.post("Цю тему не знайдено; залишено поточну")
    }

    fun deleteTheme(id: String) = launch {
        if (themes.delete(id)) notices.post("Імпортовану тему видалено")
        else notices.post("Вбудовану або відсутню тему видалити не можна")
    }

    fun importTheme(uri: Uri, replace: Boolean = false, done: (ThemeImportResult) -> Unit) = launch {
        try {
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: throw ThemeFormatException("Не вдалося прочитати назву файлу теми")
            val stream = context.contentResolver.openInputStream(uri) ?: throw ThemeFormatException("Не вдалося відкрити файл теми")
            val result = themes.import(stream, name, replace)
            done(result)
            when (result) {
                is ThemeImportResult.Installed -> notices.post(if (result.updated) "Тему оновлено" else "Тему імпортовано — торкніться її, щоб застосувати")
                is ThemeImportResult.Unchanged -> notices.post("Ця версія теми вже встановлена")
                is ThemeImportResult.Duplicate -> Unit
            }
        } catch (e: ThemeFormatException) {
            notices.post(e.message ?: "Не вдалося імпортувати тему")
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
        require(p.name.isNotBlank()) { "Вкажіть назву" }
        require(p.baseUrl.startsWith("https://") && p.baseUrl.length > 10) { "Base URL має бути HTTPS" }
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
                    ConnectionStatus.Connected -> "${p.name}: Connected · ${result.models} моделей"
                    else -> "${p.name}: ${result.status.label}"
                },
                result.detail,
            )
        } finally {
            testing.update { it - p.id }
        }
    }

    fun deleteProvider(p: ProviderEntity) = launch {
        dao.clearCatalog(p.id)
        dao.deleteProvider(p.id)
        withContext(Dispatchers.IO) {
            credentials.remove(p.id)
            credentials.remove(p.id + ".headers")
        }
        ModelSlot.entries.forEach { slot -> if (prefs.values.first()[slot.key]?.startsWith(p.id + "|") == true) prefs.set(slot.key, "") }
        notices.post("Провайдера ${p.name} видалено разом із ключем і каталогом")
    }

    fun saveSearchKey(key: String) = launch {
        withContext(Dispatchers.IO) { if (key.isBlank()) credentials.remove("search") else credentials.put("search", key.trim()) }
        searchKeyHint.value = mask(key.trim())
        notices.post(if (key.isBlank()) "Ключ пошуку видалено" else "Ключ пошуку збережено")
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
        notices.post("Модель $id додано")
    }

    fun backup(uri: Uri) = launch {
        backup.export(uri)
        notices.post("Резервну копію збережено (без API-ключів)")
    }

    fun restore(uri: Uri) = launch {
        val count = restore.restore(uri)
        notices.post("Імпортовано $count чатів. Для імпортованих провайдерів введіть ключі повторно.")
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
        notices.post("Кеш очищено")
    }

    fun clearCatalogs() = launch {
        providers.value.forEach { dao.clearCatalog(it.id) }
        notices.post("Кеш каталогів моделей очищено. Оновіть каталог у виборі моделі.")
    }
}
