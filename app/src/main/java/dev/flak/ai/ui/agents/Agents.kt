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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
            notices.post("Агента продубльовано")
        }

    fun import(uri: Uri, done: (String) -> Unit) =
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } } ?: error("Не вдалося прочитати файл")
                require(text.length < 2_000_000) { "Файл завеликий" }
                val a = owners.importAgent(text)
                notices.post("Агента «${a.name}» імпортовано")
                done(a.id)
            } catch (e: Exception) {
                notices.post("Імпорт не вдався: ${e.message}")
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
                                throw dev.flak.ai.domain.agent.AgentReferenceStore.Rejected("Файл «$name» завеликий (максимум ${dev.flak.ai.domain.agent.AgentReferenceStore.MAX_BYTES / 1024 / 1024} МБ)")
                            }
                        Triple(name, bytes, context.contentResolver.getType(uri))
                    }
                val saved = referenceStore.add(requested, name, bytes, declared, docRole = ContextFileRole.KNOWLEDGE_REFERENCE.name, replacing = replacing)
                notices.post(if (replacing != null) "Файл замінено: ${saved.name}" else "Файл додано: ${saved.name}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.post(if (e is dev.flak.ai.domain.agent.AgentReferenceStore.Rejected) e.message.orEmpty() else "Не вдалося додати файл: ${e.message ?: e.javaClass.simpleName}")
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
            searchConfigured.value = withContext(Dispatchers.IO) { dev.flak.ai.domain.research.keylessApiBackend(backend, credentials.get("search").isNotBlank()) == null }
            agent.value = if (isNew) Agent(name = "", instruction = "", projectId = projectHint, tools = "calculator,current_datetime") else dao.agent(requested)
        }
    }

    fun save(a: Agent, headers: String?, done: () -> Unit) =
        viewModelScope.launch {
            try {
                require(a.name.isNotBlank()) { "Вкажіть назву" }
                JSONObject(a.parameters.ifBlank { "{}" })
                val config = JSONObject(a.config.ifBlank { "{}" })
                config.optJSONObject("http")?.optString("baseUrl")?.let { require(it.isBlank() || it.startsWith("https://")) { "Base URL конектора має бути HTTPS" } }
                if (headers != null) {
                    JSONObject(headers.ifBlank { "{}" })
                    withContext(Dispatchers.IO) { credentials.put("connector.${a.id}", headers.ifBlank { "{}" }) }
                }
                val old = dao.agent(a.id)
                val changed = old != null && (old.instruction != a.instruction || old.sections != a.sections)
                dao.save(a.copy(instructionVersion = if (changed) old!!.instructionVersion + 1 else a.instructionVersion, updated = System.currentTimeMillis()))
                notices.post("Агента збережено")
                done()
            } catch (e: Exception) {
                notices.post(e.message ?: "Некоректні дані")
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
            ScreenTopBar("Агенти", onBack, actions = {
                IconButton({ importer.launch(arrayOf("application/json", "application/zip", "text/plain", "*/*")) }) { Icon(Icons.Outlined.FileOpen, stringResource(R.string.agent_ws_import)) }
            })
        },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { edit("new") }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.agent_new_agent)) }) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Form, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (agents.isEmpty())
                item {
                    EmptyState(
                        "Агентів ще немає",
                        "Агент — це інструкція, модель і набір інструментів (пошук, читання сторінок, файли проєкту, зображення, API). Кожен виклик інструмента видно в чаті.",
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
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            projects.find { it.id == a.projectId }?.let { Badge("📁 ${it.name}") }
                            a.tools.split(',').filter { it.isNotBlank() }.forEach { Badge(ToolCatalog.label(it)) }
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
            ScreenTopBar(if (vm.isNew) "Новий агент" else "Агент", onBack, actions = {
                if (!vm.isNew) IconButton(openRuns, Modifier.testTag("agent-open-runs")) { Icon(Icons.Outlined.Insights, stringResource(R.string.agent_runs_title)) }
                if (!vm.isNew) IconButton({ vm.export { shareText(context, it, "${a.name}.flak-agent.json") } }) { Icon(Icons.Outlined.IosShare, "Експортувати агента") }
                if (!vm.isNew) IconButton({ deleting = true }) { Icon(Icons.Outlined.Delete, "Видалити агента") }
                TextButton({
                    dismissKeyboard()
                    vm.save(build(), headers, onBack)
                }, enabled = name.isNotBlank() && schemaValid && rawValid && (steps.toIntOrNull() ?: 0) > 0) { Text(stringResource(R.string.agent_save)) }
            })
        }
    ) { padding ->
        LazyColumn(Modifier.padding(padding).imePadding(), contentPadding = adaptivePadding(ContentWidth.Editor), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (vm.isNew)
                item {
                    SectionLabel(stringResource(R.string.agent_start_template), Modifier.padding(0.dp))
                    // DEVICE FAIL: no horizontal padding at all on this scrollable Row meant the very
                    // first chip started flush against the screen's own edge (only `contentPadding` on
                    // the outer LazyColumn applied, and this Row's horizontalScroll measures/starts
                    // independently of that) — it read as partially off-screen/cut off at rest. Same
                    // padding-before-horizontalScroll idiom already used for the Tools sheet's
                    // reasoning-effort chips (Composer.kt), so the leading chip always has a real gutter.
                    Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Templates.agents.forEach { t -> AssistChip({ vm.applyTemplate(t) }, { Text("${t.avatar} ${t.name}") }) }
                    }
                }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(avatar, { avatar = it.take(2) }, Modifier.width(96.dp), label = { Text(stringResource(R.string.agent_emoji), maxLines = 1) }, singleLine = true)
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.agent_name)) }, singleLine = true)
                }
            }
            item { OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.agent_description)) }) }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!advanced, { advanced = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text(stringResource(R.string.agent_single_instruction)) }
                    SegmentedButton(advanced, { advanced = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Секції") }
                }
            }
            if (advanced)
                items(AgentInstructions.order.filter { it.first != "INSTRUCTIONS" }, key = { "s:" + it.first }) { (key, title) ->
                    OutlinedTextField(sections[key].orEmpty(), { v -> sections = sections + (key to v) }, Modifier.fillMaxWidth(), label = { Text(title) }, minLines = 2)
                }
            item { OutlinedTextField(instruction, { instruction = it }, Modifier.fillMaxWidth(), label = { Text(if (advanced) "Інструкції" else "Системна інструкція") }, minLines = 5, supportingText = { Text("Надсилається як є, секції — у фіксованому порядку. Застосунок не додає прихованих інструкцій.") }) }
            item {
                val importFile = dev.flak.ai.ui.components.rememberInstructionFileImporter { instruction = it }
                TextButton(importFile, Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)) { Text("Імпортувати з файлу (TXT, MD, PDF…)") }
            }
            if (!vm.isNew) {
                item { SectionLabel("Прикріплені файли контексту") }
                item {
                    Text(
                        "Кілька окремих джерел контексту (базові інструкції, біографія/канон, пам'ять, довідкові знання) — на додачу до інструкції вище, не замість неї. Роль файлу задає його пріоритет, коли розмова не вміщується в бюджет; вимкнений файл не надсилається.",
                        Modifier.listTextInset(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(references, key = { it.id }) { r -> AgentReferenceRow(r, references, vm) }
                item {
                    var replacing by remember { mutableStateOf<AgentReference?>(null) }
                    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.addReference(it, replacing) }; replacing = null }
                    OutlinedButton({ replacing = null; runCatching { filePicker.launch(arrayOf("text/plain", "text/markdown", "text/x-markdown", "application/pdf", "application/octet-stream")) } }, Modifier.listTextInset()) {
                        Icon(Icons.Outlined.NoteAdd, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Додати файл")
                    }
                }
            }
            item { SectionLabel("Модель") }
            item { PickRow("Основна модель", dev.flak.ai.ui.models.modelRefLabel(model, "Поточна глобальна")) { picking = "model" } }
            item { PickRow("Резервна модель", dev.flak.ai.ui.models.modelRefLabel(fallback, "Немає"), "Використовується при мережевій, серверній помилці або rate limit на першому кроці") { picking = "fallback" } }
            item {
                Row(Modifier.listTextInset(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Температура", Modifier.weight(1f))
                    Text(temperature?.let { "%.2f".format(it) } ?: "типово провайдера", color = MaterialTheme.colorScheme.primary)
                    Switch(temperature != null, { temperature = if (it) 0.7f else null }, Modifier.padding(start = 8.dp))
                }
                temperature?.let { t -> Slider(t, { temperature = it }, Modifier.listTextInset(), valueRange = 0f..2f) }
            }
            item {
                SectionLabel("Міркування", Modifier.padding(0.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("" to "Глобально", "none" to "Вимк.", "low" to "Низьке", "medium" to "Середнє", "high" to "Високе").forEach { (v, l) ->
                        FilterChip(reasoning == v, { reasoning = v }, { Text(l) })
                    }
                }
            }
            item {
                OutlinedTextField(steps, { steps = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(), label = { Text("Максимум кроків (tool loop)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), supportingText = { Text("Захист від нескінченних циклів; змінюйте вільно") })
            }
            item { SectionLabel("Інструменти") }
            item {
                Text("Надсилаються лише моделям із підтримкою tool calling. Кожен виклик показується в чаті.", Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(ToolCatalog.all, key = { it.name }) { t ->
                val warning =
                    when {
                        t.name == "web_search" && !search -> dev.flak.ai.domain.research.keylessBackendMessage(backendName)
                        t.name in setOf("project_search", "file_reader") && project == null -> "Працює лише в агенті, прив’язаному до проєкту"
                        t.name == "http_request" && baseUrl.isBlank() -> "Задайте base URL конектора нижче"
                        else -> null
                    }
                ListItem(
                    headlineContent = { Text(t.label) },
                    supportingContent = { Text(warning ?: t.description, color = if (warning != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingContent = { Checkbox(t.name in tools, { on -> tools = if (on) tools + t.name else tools - t.name }) },
                    modifier = Modifier.clickable { tools = if (t.name in tools) tools - t.name else tools + t.name },
                )
            }
            item { SectionLabel("Дії на пристрої") }
            item {
                Text("Кожен агент має власний список; типово — жодних дій. Дії виконуються лише після підтвердження згідно з налаштуваннями.", Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                dev.flak.ai.ui.settings.ActionGroupsEditor(deviceGroups, vm.deviceTools) { deviceGroups = it }
            }
            item { SectionLabel("Проєкт і пам’ять") }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(project == null, { project = null }, { Text("Без проєкту") })
                    projects.forEach { p -> FilterChip(project == p.id, { project = p.id }, { Text(p.name) }) }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("conversation" to "Історія чату", "project" to "+ пам’ять проєкту", "none" to "Без пам’яті").forEach { (v, l) -> FilterChip(memory == v, { memory = v }, { Text(l) }) }
                }
            }
            item { SectionLabel("Довготривала пам’ять агента") }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("MANUAL" to "Лише вручну", "AUTOMATIC" to "Автоматично", "OFF" to "Вимкнено").forEach { (v, l) -> FilterChip(memoryMode == v, { memoryMode = v }, { Text(l) }) }
                }
                Text(
                    if (memoryMode == "OFF") "Пам’ять між чатами вимкнена — кожен чат з цим агентом лишається незалежним. Налаштування й інструкції агента при цьому нікуди не зникають."
                    else "Спільна для УСІХ чатів саме з цим агентом, і лише з ним — не видна іншим агентам, персонажам чи звичайним чатам.",
                    Modifier.listTextInset(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!vm.isNew) {
                items(memories, key = { "m:" + it.id }) { m ->
                    ListItem(
                        headlineContent = { Text(m.content, color = if (m.status == "ACTIVE") MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline) },
                        supportingContent = { Text("${m.type} · ${m.certainty}" + if (m.status != "ACTIVE") " · вимкнено" else "") },
                        trailingContent = {
                            Row {
                                IconButton({ vm.toggleMemory(m) }) { Icon(if (m.status == "ACTIVE") Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, if (m.status == "ACTIVE") "Вимкнути" else "Увімкнути") }
                                IconButton({ vm.deleteMemory(m) }) { Icon(Icons.Outlined.Delete, "Видалити запис") }
                            }
                        },
                    )
                }
                item { TextButton({ addingMemory = true }) { Text("Додати запис пам’яті") } }
            }
            item { SectionLabel("Structured output") }
            item {
                OutlinedTextField(
                    schema,
                    { schema = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("JSON Schema відповіді (необов’язково)") },
                    isError = !schemaValid,
                    minLines = 3,
                    supportingText = { Text(if (schemaValid) "Надсилається як response_format лише моделям із structured outputs" else "Невалідний JSON") },
                )
            }
            item { SectionLabel("HTTP/API конектор") }
            item {
                OutlinedTextField(baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(), label = { Text("Base URL (https://…)") }, singleLine = true, isError = baseUrl.isNotBlank() && !baseUrl.startsWith("https://"))
                Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("GET", "POST", "PUT", "PATCH", "DELETE").forEach { m -> FilterChip(m in methods, { methods = if (m in methods) methods - m else methods + m }, { Text(m) }) }
                }
                OutlinedTextField(
                    headers ?: "",
                    { headers = it },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Секретні заголовки JSON · шифруються") },
                    placeholder = { Text("{\"Authorization\":\"Bearer …\"} — порожньо = без змін") },
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
            item { SectionLabel("Raw parameters") }
            item {
                OutlinedTextField(raw, { raw = it }, Modifier.fillMaxWidth(), label = { Text("JSON, що мерджиться в запит") }, isError = !rawValid, minLines = 2)
            }
        }
    }
    picking?.let { which ->
        val models: ModelsViewModel = hiltViewModel()
        ModelPickerSheet(models, ModelSlot.TEXT, onPicked = { e -> if (which == "model") model = e.ref else fallback = e.ref }, onManageProviders = {}) { picking = null }
    }
    if (deleting) DeleteOwnerDialog("Видалити агента «${a.name}»?", "Пам’ять агента буде видалено.", dismiss = { deleting = false }) { chats -> vm.delete(a, chats, onBack) }
    if (addingMemory) EditTextDialog("Запис пам’яті", "", singleLine = false, dismiss = { addingMemory = false }) { if (it.isNotBlank()) vm.addMemory(it); addingMemory = false }
}

@Composable
private fun AgentReferenceRow(r: AgentReference, all: List<AgentReference>, vm: AgentEditorViewModel) {
    var menu by remember { mutableStateOf(false) }
    var preview by remember(r.path) { mutableStateOf("") }
    LaunchedEffect(r.path) { preview = vm.previewReference(r) }
    val index = all.indexOfFirst { it.id == r.id }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.addReference(it, r) } }
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp).alpha(if (r.enabled) 1f else 0.55f), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                Icon(if (r.mime == "application/pdf") Icons.Outlined.PictureAsPdf else Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.name.ifBlank { "файл" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(dev.flak.ai.domain.agent.AgentReferenceStore.typeLabel(r), ContextFileRole.of(r.docRole).label, if (!r.enabled) "вимкнено" else null).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (preview.isNotBlank()) Text(preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Switch(r.enabled, { vm.setReferenceEnabled(r, it) }, Modifier.semantics { contentDescription = "Використовувати ${r.name}" })
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "Дії з файлом ${r.name}") }
                dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                    if (index > 0) DropdownMenuItem({ Text("Вище") }, { menu = false; vm.moveReference(r, -1) }, leadingIcon = { Icon(Icons.Outlined.ArrowUpward, null) })
                    if (index in 0 until all.lastIndex) DropdownMenuItem({ Text("Нижче") }, { menu = false; vm.moveReference(r, 1) }, leadingIcon = { Icon(Icons.Outlined.ArrowDownward, null) })
                    HorizontalDivider()
                    Text("Роль файлу", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                    ContextFileRole.entries.forEach { role ->
                        DropdownMenuItem({ Text(role.label) }, { menu = false; vm.setReferenceRole(r, role) }, leadingIcon = { if (ContextFileRole.of(r.docRole) == role) Icon(Icons.Outlined.Check, null) })
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text("Замінити") }, { menu = false; runCatching { filePicker.launch(arrayOf("text/plain", "text/markdown", "text/x-markdown", "application/pdf", "application/octet-stream")) } }, leadingIcon = { Icon(Icons.Outlined.SwapHoriz, null) })
                    dev.flak.ai.ui.components.FlakMenuDivider()
                    DropdownMenuItem({ Text("Видалити", color = MaterialTheme.colorScheme.error) }, { menu = false; vm.deleteReference(r) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                }
            }
        }
    }
}

@Composable
private fun PickRow(label: String, value: String, hint: String? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(if (hint != null) "$value\n$hint" else value) },
        trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
