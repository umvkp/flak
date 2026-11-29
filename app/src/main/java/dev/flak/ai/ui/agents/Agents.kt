@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.agents

import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.adaptivePadding
import androidx.compose.ui.res.stringResource
import dev.flak.ai.R

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.domain.agent.AgentInstructions
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.readBounded
import dev.flak.ai.ui.characters.DeleteOwnerDialog
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.data.*
import dev.flak.ai.domain.ToolCatalog
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.models.ModelPickerSheet
import dev.flak.ai.ui.models.ModelsViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@HiltViewModel
class AgentsViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val dao: LumaDao,
    private val owners: OwnerRepository,
    private val notices: Notices,
) : ViewModel() {
    val agents = dao.agents().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun duplicate(a: Agent) =
        viewModelScope.launch {
            owners.duplicateAgent(a.id)
            notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_duplicated))
        }

    fun import(uri: Uri, done: (String) -> Unit) =
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(2_000_000) }
                        ?: error(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_file_unreadable))
                    bytes.decodeToString()
                }
                val a = owners.importAgent(text)
                notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_imported, a.name))
                done(a.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_import_failed, dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_file_too_big)))
            } catch (e: Exception) {
                notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_import_failed, e.message.orEmpty()))
            }
        }
}

@HiltViewModel
class AgentEditorViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    private val dao: LumaDao,
    private val credentials: Credentials,
    private val prefs: Preferences,
    private val owners: OwnerRepository,
    private val memoryDao: MemoryDao,
    private val notices: Notices,
    val deviceTools: dev.flak.ai.domain.android.AndroidToolRegistry,
    private val agentReferenceDao: AgentReferenceDao,
    private val referenceStore: dev.flak.ai.domain.agent.AgentReferenceStore,
) : ViewModel() {
    private val requested: String = savedState["id"] ?: "new"
    private val projectHint: String? = savedState.get<String>("project")?.takeIf { it.isNotBlank() }
    val agent = MutableStateFlow<Agent?>(null)
    val memories = memoryDao.memories("AGENT", requested).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Attached context files (core instructions / canon-memory / knowledge) — several per Agent, additive on top of the single Instructions field above. */
    val references = agentReferenceDao.referencesFlow(requested).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun addReference(uri: Uri, replacing: AgentReference? = null) =
        viewModelScope.launch {
            try {
                val (name, bytes, declared) =
                    withContext(Dispatchers.IO) {
                        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
                        runCatching {
                            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0)?.let { n -> name = n } }
                        }
                        val bytes =
                            try {
                                context.contentResolver.openInputStream(uri)!!.use { it.readBounded(dev.flak.ai.domain.agent.AgentReferenceStore.MAX_BYTES) }
                            } catch (e: IllegalArgumentException) {
                                throw dev.flak.ai.domain.agent.AgentReferenceStore.Rejected(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_file_too_big_named, name, dev.flak.ai.domain.agent.AgentReferenceStore.MAX_BYTES / 1024 / 1024))
                            }
                        Triple(name, bytes, context.contentResolver.getType(uri))
                    }
                val saved = referenceStore.add(requested, name, bytes, declared, docRole = ContextFileRole.KNOWLEDGE_REFERENCE.name, replacing = replacing)
                notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, if (replacing != null) R.string.agents_file_replaced else R.string.agents_file_added, saved.name))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.post(if (e is dev.flak.ai.domain.agent.AgentReferenceStore.Rejected) e.message.orEmpty() else dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_file_add_failed, e.message ?: e.javaClass.simpleName))
            }
        }

    suspend fun previewReference(r: AgentReference) = referenceStore.preview(r)

    fun setReferenceEnabled(r: AgentReference, enabled: Boolean) = viewModelScope.launch { referenceStore.update(r.copy(enabled = enabled)) }

    fun setReferenceRole(r: AgentReference, role: ContextFileRole) = viewModelScope.launch { referenceStore.update(r.copy(docRole = role.name)) }

    fun moveReference(r: AgentReference, delta: Int) = viewModelScope.launch { referenceStore.move(r, delta) }

    fun deleteReference(r: AgentReference) = viewModelScope.launch { referenceStore.remove(r) }

    fun deleteMemory(m: MemoryRecord) = viewModelScope.launch { memoryDao.delete(m) }

    fun toggleMemory(m: MemoryRecord) = viewModelScope.launch { memoryDao.save(m.copy(status = if (m.status == "ACTIVE") "DISABLED" else "ACTIVE", updated = System.currentTimeMillis())) }

    fun addMemory(text: String) = viewModelScope.launch { memoryDao.save(MemoryRecord(ownerType = "AGENT", ownerId = requested, type = "USER_DEFINED", certainty = "USER_DEFINED", content = text.trim(), importance = 4)) }

    fun export(result: (String) -> Unit) = viewModelScope.launch { result(owners.exportAgent(requested)) }

    fun applyTemplate(t: Templates.AgentTemplate) {
        val current = agent.value ?: return
        agent.value = Templates.agent(t, current.projectId).copy(id = current.id)
    }
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val connectorHeaders = MutableStateFlow("")
    /** web_search can run: DuckDuckGo (default, no key) or an explicitly chosen API backend with its key. */
    val searchConfigured = MutableStateFlow(true)
    val searchBackend = MutableStateFlow(dev.flak.ai.domain.research.SEARCH_BACKEND_DUCKDUCKGO)
    val isNew = requested == "new"

    init {
        viewModelScope.launch {
            val backend: String? = prefs.values.first()["searchBackend"]
            searchBackend.value = dev.flak.ai.domain.research.effectiveSearchBackend(backend)
            searchConfigured.value = withContext(Dispatchers.IO) { dev.flak.ai.domain.research.keylessApiBackend(prefs.values.first(), credentials) == null }
            agent.value = if (isNew) Agent(name = "", instruction = "", projectId = projectHint, tools = "calculator,current_datetime") else dao.agent(requested)
        }
    }

    fun save(a: Agent, headers: String?, done: () -> Unit) =
        viewModelScope.launch {
            try {
                require(a.name.isNotBlank()) { dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_name_required) }
                JSONObject(a.parameters.ifBlank { "{}" })
                val config = JSONObject(a.config.ifBlank { "{}" })
                config.optJSONObject("http")?.optString("baseUrl")?.let { require(it.isBlank() || it.startsWith("https://")) { dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_base_url_https) } }
                if (headers != null) {
                    JSONObject(headers.ifBlank { "{}" })
                    withContext(Dispatchers.IO) { credentials.put("connector.${a.id}", headers.ifBlank { "{}" }) }
                }
                val old = dao.agent(a.id)
                val nextVersion = if (old != null && (old.instruction != a.instruction || old.sections != a.sections)) {
                    old.instructionVersion + 1
                } else {
                    a.instructionVersion
                }
                dao.save(a.copy(instructionVersion = nextVersion, updated = System.currentTimeMillis()))
                notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_saved))
                done()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.post(e.message ?: dev.flak.ai.data.AppLanguageSettings.text(context, R.string.agents_invalid_data))
            }
        }

    fun delete(a: Agent, deleteChats: Boolean, done: () -> Unit) =
        viewModelScope.launch {
            owners.deleteAgent(a.id, deleteChats)
            // Its scheduled tasks go with it; nothing runs for a deleted agent.
            dev.flak.ai.domain.agent.AgentSchedules.all(prefs).filter { it.agentId == a.id }.forEach {
                dev.flak.ai.domain.agent.AgentSchedules.remove(prefs, it.id)
                runCatching { dev.flak.ai.domain.agent.AgentTaskScheduler.cancel(context, it.id) }
            }
            done()
        }
}

@Composable
fun AgentsRoute(onBack: () -> Unit, edit: (String) -> Unit, start: (Agent) -> Unit, openChat: () -> Unit = {}, vm: AgentsViewModel = hiltViewModel(),
    workspaceVm: AgentWorkspaceViewModel = hiltViewModel()) {
    val agents by vm.agents.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            // One import: an agent file (JSON) or an agent workspace (ZIP, opened as a new chat).
            val context = androidx.compose.ui.platform.LocalContext.current
            val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                uri ?: return@rememberLauncherForActivityResult
                val zip = runCatching { context.contentResolver.openInputStream(uri)?.use { s -> ByteArray(2).also { s.read(it) } } }.getOrNull()
                    ?.let { it[0] == 'P'.code.toByte() && it[1] == 'K'.code.toByte() } == true
                if (zip) workspaceVm.import(uri) { openChat() } else vm.import(uri, edit)
            }
            ScreenTopBar(stringResource(R.string.shell_agents), onBack, actions = {
                IconButton({ importer.launch(arrayOf("application/json", "application/zip", "text/plain", "*/*")) }) { Icon(Icons.Outlined.FileOpen, stringResource(R.string.agent_ws_import)) }
            })
        },
        floatingActionButton = { FlakExtendedFab(stringResource(R.string.agent_new_agent), Icons.Outlined.Add, onClick = { edit("new") }) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Form, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (agents.isEmpty())
                item {
                    EmptyState(
                        stringResource(R.string.agents_empty_title),
                        stringResource(R.string.agents_empty_body),
                    )
                }
            items(agents, key = { it.id }) { a ->
                Surface(onClick = { edit(a.id) }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().animateItem()) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(44.dp)) {
                                Box(contentAlignment = Alignment.Center) { Text(a.avatar.ifBlank { a.name.take(1).uppercase() }, style = MaterialTheme.typography.titleLarge) }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(a.description.ifBlank { a.instruction }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        BadgeRow {
                            projects.find { it.id == a.projectId }?.let { Badge("📁 ${it.name}") }
                            a.tools.split(',').filter { it.isNotBlank() }.forEach { Badge(toolBadge(it)) }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton({ vm.duplicate(a) }) { Text(stringResource(R.string.agent_duplicate)) }
                            FilledTonalButton({ start(a) }) { Text(stringResource(R.string.agent_start_chat)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AgentEditorRoute(id: String, onBack: () -> Unit, openRuns: () -> Unit = {}, vm: AgentEditorViewModel = hiltViewModel()) {
    val loaded by vm.agent.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val search by vm.searchConfigured.collectAsStateWithLifecycle()
    val backendName by vm.searchBackend.collectAsStateWithLifecycle()
    val a = loaded ?: return
    val config = remember(a) { JSONObject(a.config.ifBlank { "{}" }) }
    val params = remember(a) { JSONObject(a.parameters.ifBlank { "{}" }) }
    var name by remember(a) { mutableStateOf(a.name) }
    var avatar by remember(a) { mutableStateOf(a.avatar) }
    var description by remember(a) { mutableStateOf(a.description) }
    var instruction by remember(a) { mutableStateOf(a.instruction) }
    var model by remember(a) { mutableStateOf(a.model) }
    var fallback by remember(a) { mutableStateOf(a.fallbackModel) }
    var steps by remember(a) { mutableStateOf(a.maxSteps.toString()) }
    var tools by remember(a) { mutableStateOf(a.tools.split(',').filter { it.isNotBlank() }.toSet()) }
    var project by remember(a) { mutableStateOf(a.projectId) }
    var memory by remember(a) { mutableStateOf(a.memory) }
    var temperature by remember(a) { mutableStateOf(if (params.has("temperature")) params.optDouble("temperature").toFloat() else null) }
    var reasoning by remember(a) { mutableStateOf(config.optString("reasoning")) }
    var schema by remember(a) { mutableStateOf(config.optJSONObject("outputSchema")?.toString(2).orEmpty()) }
    var baseUrl by remember(a) { mutableStateOf(config.optJSONObject("http")?.optString("baseUrl").orEmpty()) }
    var methods by remember(a) { mutableStateOf(config.optJSONObject("http")?.optJSONArray("methods")?.let { arr -> (0 until arr.length()).map { arr.getString(it) }.toSet() } ?: setOf("GET")) }
    var headers by remember(a) { mutableStateOf<String?>(null) }
    var raw by remember(a) { mutableStateOf(JSONObject(params.toString()).apply { remove("temperature") }.toString()) }
    var sections by remember(a) { mutableStateOf(AgentInstructions.sections(a) - "INSTRUCTIONS") }
    var advanced by remember(a) { mutableStateOf(sections.values.any { it.isNotBlank() }) }
    var memoryMode by remember(a) { mutableStateOf(a.memoryMode) }
    var verify by remember(a) { mutableStateOf(dev.flak.ai.domain.agent.AgentVerification.enabled(config)) }
    var budget by remember(a) { mutableStateOf(dev.flak.ai.domain.agent.AgentBudget.of(config)?.let { b -> java.math.BigDecimal.valueOf(b).stripTrailingZeros().toPlainString() }.orEmpty()) }
    val budgetValid = budget.isBlank() || budget.replace(',', '.').toDoubleOrNull()?.let { it > 0 } == true
    var deviceGroups by remember(a) { mutableStateOf(config.optJSONArray("androidTools")?.let { arr -> dev.flak.ai.domain.android.ActionGroup.parse((0 until arr.length()).map { arr.getString(it) }) } ?: emptySet()) }
    var picking by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var addingMemory by remember { mutableStateOf(false) }
    val memories by vm.memories.collectAsStateWithLifecycle()
    val references by vm.references.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val schemaValid = remember(schema) { schema.isBlank() || runCatching { JSONObject(schema) }.isSuccess }
    val rawValid = remember(raw) { runCatching { JSONObject(raw.ifBlank { "{}" }) }.isSuccess }
    fun build(): Agent {
        val p = JSONObject(raw.ifBlank { "{}" }).apply { temperature?.let { put("temperature", Math.round(it * 100) / 100.0) } }
        val c = JSONObject(a.config.ifBlank { "{}" })
        if (reasoning.isBlank()) c.remove("reasoning") else c.put("reasoning", reasoning)
        if (schema.isBlank()) c.remove("outputSchema") else c.put("outputSchema", JSONObject(schema))
        if (deviceGroups.isEmpty()) c.remove("androidTools") else c.put("androidTools", JSONArray(deviceGroups.map { it.name }))
        if (verify) c.put(dev.flak.ai.domain.agent.AgentVerification.CONFIG_KEY, true) else c.remove(dev.flak.ai.domain.agent.AgentVerification.CONFIG_KEY)
        budget.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }?.let { c.put(dev.flak.ai.domain.agent.AgentBudget.CONFIG_KEY, it) } ?: c.remove(dev.flak.ai.domain.agent.AgentBudget.CONFIG_KEY)
        if (baseUrl.isBlank()) c.remove("http") else c.put("http", JSONObject().put("baseUrl", baseUrl.trim()).put("methods", JSONArray(methods.toList())))
        return a.copy(
            name = name.trim(),
            avatar = avatar.trim(),
            description = description.trim(),
            instruction = instruction,
            model = model,
            fallbackModel = fallback,
            maxSteps = steps.toIntOrNull()?.coerceAtLeast(1) ?: a.maxSteps,
            tools = (if (baseUrl.isBlank()) tools - "http_request" else tools).joinToString(","),
            projectId = project,
            memory = memory,
            memoryMode = memoryMode,
            sections = AgentInstructions.encode(if (advanced) sections else emptyMap()),
            parameters = p.toString(),
            config = c.toString(),
        )
    }
    val dismissKeyboard = dev.flak.ai.ui.components.rememberDismissKeyboard()
    Scaffold(
        topBar = {
            ScreenTopBar(stringResource(if (vm.isNew) R.string.agent_ed_new_title else R.string.agent_ed_title), onBack, actions = {
                if (!vm.isNew) IconButton(openRuns, Modifier.testTag("agent-open-runs")) { Icon(Icons.Outlined.Insights, stringResource(R.string.agent_runs_title)) }
                if (!vm.isNew) IconButton({ vm.export { shareText(context, it, "${a.name}.flak-agent.json") } }) { Icon(Icons.Outlined.IosShare, stringResource(R.string.agent_ed_export)) }
                if (!vm.isNew) IconButton({ deleting = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.agent_ed_delete)) }
                TextButton({
                    dismissKeyboard()
                    vm.save(build(), headers, onBack)
                }, enabled = name.isNotBlank() && schemaValid && rawValid && budgetValid && (steps.toIntOrNull() ?: 0) > 0) { Text(stringResource(R.string.agent_save)) }
            })
        }
    ) { padding ->
        // One settings design system (SettingsKit): every part of the agent is a labelled group of rows, with
        // explanations as footers. Before: chips, list items, a segmented button and loose hints at three edges.
        LazyColumn(Modifier.padding(padding).imePadding().testTag("agent-editor"), contentPadding = adaptivePadding(ContentWidth.Editor), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (vm.isNew)
                item {
                    SettingsGroup(stringResource(R.string.agent_start_template)) {
                        Templates.agents.forEach { t -> SettingsRow("${t.avatar}  ${t.name}", t.description, chevron = false) { vm.applyTemplate(t) } }
                    }
                }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_agent)) {
                    SettingsField {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(avatar, { avatar = it.take(2) }, Modifier.width(88.dp), label = { Text(stringResource(R.string.agent_emoji), maxLines = 1) }, singleLine = true)
                            Spacer(Modifier.width(12.dp))
                            OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.agent_name)) }, singleLine = true)
                        }
                    }
                    SettingsField { OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.agent_description)) }) }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_instructions), footer = stringResource(R.string.agent_ed_instructions_footer)) {
                    Column(Modifier.selectableGroup()) {
                        SettingsRadio(stringResource(R.string.agent_single_instruction), stringResource(R.string.agent_ed_single_hint), selected = !advanced) { advanced = false }
                        SettingsRadio(stringResource(R.string.agent_ed_sections), stringResource(R.string.agent_ed_sections_hint), selected = advanced) { advanced = true }
                    }
                    if (advanced) AgentInstructions.order.filter { it.first != "INSTRUCTIONS" }.forEach { (key, title) ->
                        SettingsField { OutlinedTextField(sections[key].orEmpty(), { v -> sections = sections + (key to v) }, Modifier.fillMaxWidth(), label = { Text(sectionTitle(key, title)) }, minLines = 2) }
                    }
                    SettingsField {
                        OutlinedTextField(instruction, { instruction = it }, Modifier.fillMaxWidth(),
                            label = { Text(stringResource(if (advanced) R.string.agent_ed_instructions_label else R.string.agent_ed_instructions_single)) }, minLines = 5)
                    }
                    val importFile = dev.flak.ai.ui.components.rememberInstructionFileImporter { instruction = it }
                    SettingsAction(stringResource(R.string.agent_ed_import), FlakIcons.upload, onClick = importFile)
                }
            }
            if (!vm.isNew) {
                item {
                    var replacing by remember { mutableStateOf<AgentReference?>(null) }
                    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.addReference(it, replacing) }; replacing = null }
                    SettingsGroup(stringResource(R.string.agent_ed_group_files), footer = stringResource(R.string.agent_ed_files_footer)) {
                        references.forEach { r -> key(r.id) { AgentReferenceRow(r, references, vm) } }
                        SettingsAction(stringResource(R.string.agent_ed_add_file), FlakIcons.add) {
                            replacing = null
                            runCatching { filePicker.launch(arrayOf("text/plain", "text/markdown", "text/x-markdown", "application/pdf", "application/octet-stream")) }
                        }
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_model)) {
                    SettingsRow(stringResource(R.string.agent_ed_main_model), dev.flak.ai.ui.models.modelRefLabel(model, stringResource(R.string.agent_ed_global_model))) { picking = "model" }
                    SettingsRow(stringResource(R.string.agent_ed_fallback_model),
                        dev.flak.ai.ui.models.modelRefLabel(fallback, stringResource(R.string.agent_ed_none)) + "\n" + stringResource(R.string.agent_ed_fallback_hint)) { picking = "fallback" }
                    SettingsSwitch(stringResource(R.string.agent_ed_temperature), temperature?.let { "%.2f".format(it) } ?: stringResource(R.string.agent_ed_temperature_default), temperature != null) {
                        temperature = if (it) 0.7f else null
                    }
                    temperature?.let { t -> SettingsField { Slider(t, { temperature = it }, valueRange = 0f..2f) } }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_reasoning)) {
                    Column(Modifier.selectableGroup()) {
                        listOf("" to R.string.agent_ed_reasoning_global, "none" to R.string.agent_ed_reasoning_off, "low" to R.string.agent_ed_reasoning_low,
                            "medium" to R.string.agent_ed_reasoning_medium, "high" to R.string.agent_ed_reasoning_high).forEach { (v, l) ->
                            SettingsRadio(stringResource(l), selected = reasoning == v) { reasoning = v }
                        }
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_run), footer = stringResource(R.string.agent_ed_steps_footer)) {
                    SettingsField {
                        OutlinedTextField(steps, { steps = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.agent_ed_steps)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                    }
                    // AGT-14: what a run may spend; empty, no money limit (the step limit above still holds).
                    SettingsField {
                        OutlinedTextField(budget, { budget = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }.take(8) }, Modifier.fillMaxWidth().testTag("agent-budget"),
                            label = { Text(stringResource(R.string.agent_ed_budget)) }, supportingText = { Text(stringResource(R.string.agent_ed_budget_hint)) },
                            isError = !budgetValid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                    }
                    // AGT-13: the answer checked against the task and the tools' results before the run ends.
                    SettingsSwitch(stringResource(R.string.agent_ed_verify), stringResource(R.string.agent_ed_verify_hint), verify, modifier = Modifier.testTag("agent-verify")) { verify = it }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_tools), footer = stringResource(R.string.agent_ed_tools_footer)) {
                    ToolCatalog.all.forEach { t ->
                        val warning =
                            when {
                                t.name == "web_search" && !search -> dev.flak.ai.domain.research.keylessBackendMessage(backendName)
                                t.name in setOf("project_search", "file_reader") && project == null -> stringResource(R.string.agent_ed_tool_needs_project)
                                t.name == "http_request" && baseUrl.isBlank() -> stringResource(R.string.agent_ed_tool_needs_base_url)
                                else -> null
                            }
                        SettingsCheck(toolLabel(t.name, t.label), warning ?: toolHint(t.name, t.description), t.name in tools, warning = warning != null) { on ->
                            tools = if (on) tools + t.name else tools - t.name
                        }
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_device), footer = stringResource(R.string.agent_ed_device_footer)) {
                    dev.flak.ai.ui.settings.ActionGroupsEditor(deviceGroups, vm.deviceTools) { deviceGroups = it }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_project)) {
                    Column(Modifier.selectableGroup()) {
                        SettingsRadio(stringResource(R.string.agent_ed_no_project), selected = project == null) { project = null }
                        projects.forEach { p -> SettingsRadio(p.name, selected = project == p.id) { project = p.id } }
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_chat_context)) {
                    Column(Modifier.selectableGroup()) {
                        listOf("conversation" to R.string.agent_ed_ctx_conversation, "none" to R.string.agent_ed_ctx_none).forEach { (v, l) ->
                            SettingsRadio(stringResource(l), selected = memory == v) { memory = v }
                        }
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_memory),
                    footer = stringResource(if (memoryMode == "OFF") R.string.agent_ed_memory_off_footer else R.string.agent_ed_memory_on_footer)) {
                    Column(Modifier.selectableGroup()) {
                        listOf("MANUAL" to R.string.agent_ed_memory_manual, "AUTOMATIC" to R.string.agent_ed_memory_auto, "OFF" to R.string.agent_ed_memory_off).forEach { (v, l) ->
                            SettingsRadio(stringResource(l), selected = memoryMode == v) { memoryMode = v }
                        }
                    }
                    if (!vm.isNew) {
                        memories.forEach { m ->
                            key("m:" + m.id) {
                                SettingsRow(m.content, listOfNotNull(memoryTypeRes(m.type)?.let { stringResource(it) } ?: m.type, memoryCertaintyRes(m.certainty)?.let { stringResource(it) } ?: m.certainty,
                                    stringResource(R.string.agent_ed_memory_disabled).takeIf { m.status != "ACTIVE" }).joinToString(" · "),
                                    enabled = m.status == "ACTIVE", trailing = {
                                        Row {
                                            IconButton({ vm.toggleMemory(m) }) {
                                                Icon(if (m.status == "ACTIVE") Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                                    stringResource(if (m.status == "ACTIVE") R.string.agent_ed_memory_disable else R.string.agent_ed_memory_enable))
                                            }
                                            IconButton({ vm.deleteMemory(m) }) { Icon(FlakIcons.trash, stringResource(R.string.agent_ed_memory_delete)) }
                                        }
                                    })
                            }
                        }
                        SettingsAction(stringResource(R.string.agent_ed_memory_add), FlakIcons.add) { addingMemory = true }
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_structured), footer = stringResource(if (schemaValid) R.string.agent_ed_schema_hint else R.string.agent_ed_invalid_json)) {
                    SettingsField {
                        OutlinedTextField(schema, { schema = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.agent_ed_schema)) }, isError = !schemaValid, minLines = 3)
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_http)) {
                    SettingsField {
                        OutlinedTextField(baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.agent_ed_base_url)) }, singleLine = true,
                            isError = baseUrl.isNotBlank() && !baseUrl.startsWith("https://"))
                    }
                    SettingsField {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("GET", "POST", "PUT", "PATCH", "DELETE").forEach { m -> FilterChip(m in methods, { methods = if (m in methods) methods - m else methods + m }, { Text(m) }) }
                        }
                    }
                    SettingsField {
                        OutlinedTextField(headers ?: "", { headers = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.agent_ed_secret_headers)) },
                            placeholder = { Text(stringResource(R.string.agent_ed_secret_headers_hint)) }, visualTransformation = PasswordVisualTransformation())
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.agent_ed_group_raw)) {
                    SettingsField { OutlinedTextField(raw, { raw = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.agent_ed_raw)) }, isError = !rawValid, minLines = 2) }
                }
            }
        }
    }
    picking?.let { which ->
        val models: ModelsViewModel = hiltViewModel()
        ModelPickerSheet(models, ModelSlot.TEXT, onPicked = { e -> if (which == "model") model = e.ref else fallback = e.ref },
            selectedRef = if (which == "model") model else fallback, onManageProviders = {}) { picking = null }
    }
    if (deleting) DeleteOwnerDialog(stringResource(R.string.agent_ed_delete_title, a.name), stringResource(R.string.agent_ed_delete_body), dismiss = { deleting = false }) { chats -> vm.delete(a, chats, onBack) }
    if (addingMemory) EditTextDialog(stringResource(R.string.agent_ed_memory_record), "", singleLine = false, dismiss = { addingMemory = false }) { if (it.isNotBlank()) vm.addMemory(it); addingMemory = false }
}

/** A section's field label in the app's language; the request keeps the section's English title. */
@Composable
private fun sectionTitle(key: String, fallback: String): String = when (key) {
    "IDENTITY" -> stringResource(R.string.agent_sec_identity)
    "ROLE" -> stringResource(R.string.agent_sec_role)
    "GOAL" -> stringResource(R.string.agent_sec_goal)
    "INSTRUCTIONS" -> stringResource(R.string.agent_sec_instructions)
    "CONSTRAINTS" -> stringResource(R.string.agent_sec_constraints)
    "WORKFLOW" -> stringResource(R.string.agent_sec_workflow)
    "OUTPUT_STYLE" -> stringResource(R.string.agent_sec_output_style)
    "TOOLS" -> stringResource(R.string.agent_sec_tools)
    "KNOWLEDGE" -> stringResource(R.string.agent_sec_knowledge)
    "MEMORY_BEHAVIOR" -> stringResource(R.string.agent_sec_memory_behavior)
    else -> fallback
}

/** A tool's name and description in the app's language (the catalog's own text when a tool has none yet). */
@Composable
private fun toolLabel(name: String, fallback: String): String = toolText(name, false)?.let { stringResource(it) } ?: fallback

/** A catalog tool's name in the app's language, for badges. */
@Composable
internal fun toolBadge(name: String): String = toolLabel(name, dev.flak.ai.domain.ToolCatalog.label(name))

@Composable
private fun toolHint(name: String, fallback: String): String = toolText(name, true)?.let { stringResource(it) } ?: fallback

private fun toolText(name: String, hint: Boolean): Int? = when (name) {
    "web_search" -> if (hint) R.string.agent_tool_web_search_hint else R.string.agent_tool_web_search
    "url_reader" -> if (hint) R.string.agent_tool_url_reader_hint else R.string.agent_tool_url_reader
    "calculator" -> if (hint) R.string.agent_tool_calculator_hint else R.string.agent_tool_calculator
    "project_search" -> if (hint) R.string.agent_tool_project_search_hint else R.string.agent_tool_project_search
    "file_reader" -> if (hint) R.string.agent_tool_file_reader_hint else R.string.agent_tool_file_reader
    "generate_image" -> if (hint) R.string.agent_tool_generate_image_hint else R.string.agent_tool_generate_image
    "http_request" -> if (hint) R.string.agent_tool_http_request_hint else R.string.agent_tool_http_request
    "current_datetime" -> if (hint) R.string.agent_tool_current_datetime_hint else R.string.agent_tool_current_datetime
    "dataset_import" -> if (hint) R.string.agent_tool_dataset_import_hint else R.string.agent_tool_dataset_import
    "dataset_query" -> if (hint) R.string.agent_tool_dataset_query_hint else R.string.agent_tool_dataset_query
    "dataset_describe" -> if (hint) R.string.agent_tool_dataset_describe_hint else R.string.agent_tool_dataset_describe
    "telegram_channel" -> if (hint) R.string.agent_tool_telegram_hint else R.string.agent_tool_telegram
    "osint_note" -> if (hint) R.string.agent_tool_osint_note_hint else R.string.agent_tool_osint_note
    "osint_graph" -> if (hint) R.string.agent_tool_osint_graph_hint else R.string.agent_tool_osint_graph
    "google_drive_search" -> if (hint) R.string.agent_tool_google_drive_search_hint else R.string.agent_tool_google_drive_search
    "google_docs_read" -> if (hint) R.string.agent_tool_google_docs_read_hint else R.string.agent_tool_google_docs_read
    "google_docs_create" -> if (hint) R.string.agent_tool_google_docs_create_hint else R.string.agent_tool_google_docs_create
    "google_docs_append" -> if (hint) R.string.agent_tool_google_docs_append_hint else R.string.agent_tool_google_docs_append
    "google_docs_replace" -> if (hint) R.string.agent_tool_google_docs_replace_hint else R.string.agent_tool_google_docs_replace
    "google_drive_import" -> if (hint) R.string.agent_tool_google_drive_import_hint else R.string.agent_tool_google_drive_import
    "google_sheets_read" -> if (hint) R.string.agent_tool_google_sheets_read_hint else R.string.agent_tool_google_sheets_read
    "google_sheets_create" -> if (hint) R.string.agent_tool_google_sheets_create_hint else R.string.agent_tool_google_sheets_create
    "google_sheets_write" -> if (hint) R.string.agent_tool_google_sheets_write_hint else R.string.agent_tool_google_sheets_write
    "start_research" -> if (hint) R.string.agent_tool_start_research_hint else R.string.agent_tool_start_research
    "check_research_status" -> if (hint) R.string.agent_tool_check_research_status_hint else R.string.agent_tool_check_research_status
    "read_research_report" -> if (hint) R.string.agent_tool_read_research_report_hint else R.string.agent_tool_read_research_report
    "delegate_to_agent" -> if (hint) R.string.agent_tool_delegate_to_agent_hint else R.string.agent_tool_delegate_to_agent
    else -> null
}

/** A context file as a settings row: icon, name, type and role, a preview line, the on/off switch and its menu. */
@Composable
private fun AgentReferenceRow(r: AgentReference, all: List<AgentReference>, vm: AgentEditorViewModel) {
    var menu by remember { mutableStateOf(false) }
    var preview by remember(r.path) { mutableStateOf("") }
    LaunchedEffect(r.path) { preview = vm.previewReference(r) }
    val index = all.indexOfFirst { it.id == r.id }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.addReference(it, r) } }
    val fileName = r.name.ifBlank { stringResource(R.string.agent_ed_file) }
    SettingsRow(
        fileName,
        listOfNotNull(dev.flak.ai.domain.agent.AgentReferenceStore.typeLabel(r), stringResource(ContextFileRole.of(r.docRole).labelRes()),
            if (!r.enabled) stringResource(R.string.agent_ed_file_disabled) else null).joinToString(" · "),
        icon = if (r.mime == "application/pdf") Icons.Outlined.PictureAsPdf else FlakIcons.document,
        enabled = r.enabled,
        extra = if (preview.isNotBlank()) ({ Text(preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }) else null,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val use = stringResource(R.string.agent_ed_file_use, fileName)
                Switch(r.enabled, { vm.setReferenceEnabled(r, it) }, Modifier.semantics { contentDescription = use }.testTag("agent-file-switch"))
                Box {
                    val actions = stringResource(R.string.agent_ed_file_actions, fileName)
                    IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, actions) }
                    dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                        if (index > 0) dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ed_up), { menu = false; vm.moveReference(r, -1) }, Icons.Outlined.ArrowUpward)
                        if (index in 0 until all.lastIndex) dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ed_down), { menu = false; vm.moveReference(r, 1) }, Icons.Outlined.ArrowDownward)
                        HorizontalDivider()
                        Text(stringResource(R.string.agent_ed_file_role), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                        ContextFileRole.entries.forEach { role ->
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(role.labelRes()), { menu = false; vm.setReferenceRole(r, role) }, selected = ContextFileRole.of(r.docRole) == role)
                        }
                        HorizontalDivider()
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ed_replace), { menu = false; runCatching { filePicker.launch(arrayOf("text/plain", "text/markdown", "text/x-markdown", "application/pdf", "application/octet-stream")) } }, Icons.Outlined.SwapHoriz)
                        dev.flak.ai.ui.components.FlakMenuDivider()
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ed_delete_file), { menu = false; vm.deleteReference(r) }, FlakIcons.trash, destructive = true)
                    }
                }
            }
        },
    )
}
