@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.projects

import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.adaptivePadding
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.flak.ai.R

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.shell.ProjectGlyph
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

val projectColors = listOf(0xFF2DD4BF, 0xFF60A5FA, 0xFFA78BFA, 0xFFF472B6, 0xFFFB923C, 0xFFFACC15, 0xFF4ADE80, 0xFF94A3B8)
val projectIcons = listOf("", "📁", "💡", "🧪", "📚", "🛠️", "✍️", "📈", "🎨", "🌍", "⚖️", "🧠")

@HiltViewModel
class ProjectsViewModel @Inject constructor(private val dao: LumaDao, private val notices: Notices) : ViewModel() {
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val conversations = dao.conversations().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun create(name: String, icon: String, color: Long, description: String, open: (String) -> Unit) =
        viewModelScope.launch {
            val p = Project(name = name, icon = icon, color = color, description = description)
            dao.save(p)
            open(p.id)
        }
}

/** How many parts of a file its preview shows. */
private const val PREVIEW_PARTS = 30

/** A project file as the screen shows it, counted in SQL: its parts' text is never loaded to list it (FILE-01). */
data class ProjectFile(val source: String, val chunks: Int, val characters: Int, val embedded: Int)

@HiltViewModel
class ProjectDetailViewModel
@Inject
constructor(
    savedState: SavedStateHandle,
    private val dao: LumaDao,
    private val repository: ProjectRepository,
    private val ingestor: Ingestor,
    private val notices: Notices,
    private val engine: ChatEngine,
    private val session: Session,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val id: String = savedState["id"] ?: ""
    val project = dao.projects().map { list -> list.find { it.id == id } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val chats = dao.projectChats(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val agents = dao.projectAgentsFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val research = dao.projectResearch(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val files =
        dao.projectFiles(id)
            .map { files -> files.map { ProjectFile(it.source, it.parts, it.chars.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), it.embedded) } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val ingesting = MutableStateFlow(0)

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

    fun update(transform: (Project) -> Project) = launch { project.value?.let { dao.save(transform(it)) } }

    fun addFiles(uris: List<Uri>) = launch {
        // Each batch counts only its own files down: resetting to 0 at the end of one batch cut another,
        // overlapping batch short and then drove the counter below zero.
        ingesting.update { it + uris.size }
        var left = uris.size
        try {
            uris.forEach { uri ->
                try {
                    val name =
                        withContext(Dispatchers.IO) {
                            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
                            context.contentResolver.query(uri, null, null, null, null)?.use {
                                if (it.moveToFirst()) it.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { i -> i >= 0 }?.let { i -> name = it.getString(i) }
                            }
                            name
                        }
                    // A plain-text file is read as a stream, of any size (FILE-01); a document is parsed whole, within the limit.
                    val result = withContext(Dispatchers.IO) {
                        if (dev.flak.ai.domain.Ingestor.streamed(name))
                            context.contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { ingestor.ingestText(id, name, it) }
                        else ingestor.ingest(id, name, context.contentResolver.openInputStream(uri)!!.use { it.readBounded(MAX_ATTACHMENT_FILE_BYTES) })
                    }
                    notices.post(
                        dev.flak.ai.data.AppLanguageSettings.text(context, R.string.projects_ingested, name, result.chunks) +
                            (if (result.embedded > 0) " · " + dev.flak.ai.data.AppLanguageSettings.text(context, R.string.projects_embedded, result.embedded) else "") +
                            (result.embeddingError?.let { " · " + dev.flak.ai.data.AppLanguageSettings.text(context, R.string.projects_embeddings_failed, it) } ?: "")
                    )
                } finally {
                    ingesting.update { it - 1 }
                    left--
                }
            }
        } finally {
            ingesting.update { it - left }
        }
    }

    fun deleteFile(file: ProjectFile) = launch { dao.deleteFile(id, file.source) }

    /** The first parts of a file for its preview, read when it opens (FILE-01). */
    suspend fun preview(file: ProjectFile) = dao.fileParts(id, file.source, 0, PREVIEW_PARTS)

    fun duplicate(open: (String) -> Unit) = launch {
        val copy = repository.duplicate(id)
        notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.projects_created_copy, copy.name))
        open(copy.id)
    }

    fun delete(done: () -> Unit) = launch {
        dao.projectConversations(id).forEach {
            engine.cancelAndJoin(it.id)
            if (session.current.value == it.id) session.open(null)
        }
        repository.delete(id)
        notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.projects_deleted))
        done()
    }

    fun export(uri: Uri) = launch {
        repository.export(id, uri)
        notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.projects_exported))
    }
}

@Composable
fun ProjectsRoute(onBack: () -> Unit, open: (String) -> Unit, vm: ProjectsViewModel = hiltViewModel()) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var archived by remember { mutableStateOf(false) }
    Scaffold(
        topBar = { ScreenTopBar(stringResource(R.string.shell_projects), onBack) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.project_new_project)) }) },
    ) { padding ->
        val visible = projects.filter { it.archived == archived && (query.isBlank() || it.name.contains(query, true) || it.description.contains(query, true)) }
        LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Form, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.project_search)) }, leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, shape = CircleShape)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!archived, { archived = false }, { Text(stringResource(R.string.project_active)) })
                    FilterChip(archived, { archived = true }, { Text(stringResource(R.string.project_archive)) })
                }
            }
            if (visible.isEmpty())
                item { EmptyState(if (archived) stringResource(R.string.projects_archive_empty) else stringResource(R.string.project_empty), stringResource(R.string.projects_empty_body)) }
            items(visible, key = { it.id }) { p ->
                Surface(onClick = { open(p.id) }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().animateItem()) {
                    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProjectGlyph(p, 44.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (p.description.isNotBlank()) Text(p.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(conversations.count { it.projectId == p.id }.let { n -> pluralStringResource(R.plurals.project_chats_count, n, n) }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Outlined.ChevronRight, null)
                    }
                }
            }
        }
    }
    if (creating) ProjectEditorSheet(null, dismiss = { creating = false }) { name, icon, color, description -> vm.create(name, icon, color, description, open) }
}

@Composable
fun ProjectEditorSheet(project: Project?, dismiss: () -> Unit, save: (String, String, Long, String) -> Unit) {
    var name by remember { mutableStateOf(project?.name.orEmpty()) }
    var description by remember { mutableStateOf(project?.description.orEmpty()) }
    var icon by remember { mutableStateOf(project?.icon.orEmpty()) }
    var color by remember { mutableLongStateOf(project?.color?.takeIf { it != 0L } ?: projectColors.first()) }
    val dismissKeyboard = dev.flak.ai.ui.components.rememberDismissKeyboard()
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss) {
        // Scrollable above the keyboard so Save is always reachable.
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (project == null) stringResource(R.string.project_new_project) else stringResource(R.string.projects_title_one), Modifier.padding(start = SettingsKit.TextEdge), style = MaterialTheme.typography.titleLarge)
            SettingsGroup {
                SettingsField { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.project_name)) }, singleLine = true) }
                SettingsField { OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.project_description)) }, minLines = 2) }
            }
            SettingsGroup(stringResource(R.string.project_icon)) {
                SettingsField {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        projectIcons.forEach { e -> FilterChip(icon == e, { icon = e }, label = { Text(e.ifBlank { "Aa" }) }) }
                    }
                }
            }
            SettingsGroup(stringResource(R.string.project_color)) {
                SettingsField {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        projectColors.forEach { c ->
                            Box(
                                Modifier.size(32.dp).clip(CircleShape).background(Color(c.toInt())).clickable(onClickLabel = stringResource(R.string.project_color)) { color = c }.border(if (color == c) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                            )
                        }
                    }
                }
            }
            Button({
                dismissKeyboard()
                save(name.trim(), icon, color, description.trim())
                dismiss()
            }, enabled = name.isNotBlank(), modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.project_save)) }
        }
    }
}

@Composable
fun ProjectDetailRoute(
    id: String,
    onBack: () -> Unit,
    openChat: (Conversation) -> Unit,
    newChat: (String, String?) -> Unit,
    navigate: (String) -> Unit,
    vm: ProjectDetailViewModel = hiltViewModel(),
) {
    val project by vm.project.collectAsStateWithLifecycle()
    val chats by vm.chats.collectAsStateWithLifecycle()
    val agents by vm.agents.collectAsStateWithLifecycle()
    val files by vm.files.collectAsStateWithLifecycle()
    val research by vm.research.collectAsStateWithLifecycle()
    val ingesting by vm.ingesting.collectAsStateWithLifecycle()
    val p = project ?: return
    val tabs = listOf(stringResource(R.string.projects_tab_overview), stringResource(R.string.project_chats), stringResource(R.string.project_files), stringResource(R.string.project_agents), stringResource(R.string.project_research), stringResource(R.string.project_settings))
    val pager = rememberPagerState { tabs.size }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addFiles(it) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(vm::export) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProjectGlyph(p, 30.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) } },
                actions = {
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.projects_actions)) }
                        dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(stringResource(R.string.project_edit)) }, { menu = false; editing = true }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                            DropdownMenuItem({ Text(if (p.archived) stringResource(R.string.projects_unarchive) else stringResource(R.string.project_archive_action)) }, { menu = false; vm.update { it.copy(archived = !it.archived) } }, leadingIcon = { Icon(Icons.Outlined.Archive, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.project_duplicate)) }, { menu = false; vm.duplicate { navigate("project/$it") } }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.projects_export_zip)) }, { menu = false; exporter.launch("FlaK-${p.name}.zip") }, leadingIcon = { Icon(Icons.Outlined.Archive, null) })
                            dev.flak.ai.ui.components.FlakMenuDivider()
                            DropdownMenuItem({ Text(stringResource(R.string.project_delete), color = MaterialTheme.colorScheme.error) }, { menu = false; deleting = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            AnimatedVisibility(pager.currentPage <= 1, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                ExtendedFloatingActionButton(onClick = { newChat(p.id, null) }, icon = { Icon(Icons.Outlined.EditNote, null) }, text = { Text(stringResource(R.string.projects_new_chat)) })
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            SecondaryScrollableTabRow(pager.currentPage, edgePadding = 12.dp) {
                tabs.forEachIndexed { i, t -> Tab(pager.currentPage == i, { scope.launch { pager.animateScrollToPage(i) } }, text = { Text(t) }) }
            }
            HorizontalPager(pager, Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) { page ->
                when (page) {
                    0 -> Overview(p, chats.size, files, agents.size, research.size) { scope.launch { pager.animateScrollToPage(it) } }
                    1 -> ProjectPage {
                        item {
                            SettingsGroup {
                                if (chats.isEmpty()) SettingsNote(stringResource(R.string.projects_no_chats) + "\n" + stringResource(R.string.projects_no_chats_body))
                                chats.forEach { c ->
                                    SettingsRow(shownChatTitle(c.title), java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.updated)),
                                        icon = if (c.pinned) FlakIcons.pin else FlakIcons.chat, chevron = false) { openChat(c) }
                                }
                            }
                        }
                    }
                    2 -> ProjectPage {
                        item {
                            SettingsGroup(footer = stringResource(R.string.projects_files_hint)) {
                                SettingsAction(stringResource(R.string.projects_add_files), FlakIcons.upload) { picker.launch(arrayOf("*/*")) }
                                if (ingesting > 0) SettingsField { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            }
                        }
                        if (files.isNotEmpty()) item { SettingsGroup(stringResource(R.string.project_files)) { files.forEach { f -> androidx.compose.runtime.key(f.source) { FileRow(f, vm::preview) { vm.deleteFile(f) } } } } }
                    }
                    3 -> ProjectPage {
                        item {
                            SettingsGroup(footer = if (agents.isEmpty()) stringResource(R.string.projects_no_agents_body) else null) {
                                if (agents.isEmpty()) SettingsNote(stringResource(R.string.projects_no_agents))
                                agents.forEach { a ->
                                    SettingsRow(
                                        listOf(a.avatar.ifBlank { "🤖" }, a.name).joinToString(" "),
                                        a.description.ifBlank { a.instruction }.take(160),
                                        trailing = { TextButton({ newChat(p.id, a.id) }) { Text(stringResource(R.string.project_start)) } },
                                    ) { navigate("agent/${a.id}") }
                                }
                                SettingsAction(stringResource(R.string.projects_create_agent), FlakIcons.add) { navigate("agent/new?project=${p.id}") }
                            }
                        }
                    }
                    4 -> ProjectPage {
                        item {
                            SettingsGroup(footer = if (research.isEmpty()) stringResource(R.string.projects_no_research_body) else null) {
                                if (research.isEmpty()) SettingsNote(stringResource(R.string.projects_no_research))
                                research.forEach { r ->
                                    SettingsRow(r.question, dev.flak.ai.ui.research.statusLabel(r.state), icon = FlakIcons.research) { navigate("research/${r.id}") }
                                }
                            }
                        }
                    }
                    else -> ProjectSettings(p, vm, navigate)
                }
            }
        }
    }
    if (editing) ProjectEditorSheet(p, dismiss = { editing = false }) { name, icon, color, description -> vm.update { it.copy(name = name, icon = icon, color = color, description = description) } }
    if (deleting)
        ConfirmDialog(stringResource(R.string.projects_delete_title, p.name), stringResource(R.string.projects_delete_body), dismiss = { deleting = false }) {
            vm.delete(onBack)
        }
}

/** One tab of the project screen: settings groups in a list, room left for the floating button. */
@Composable
private fun ProjectPage(content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) =
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun Overview(p: Project, chats: Int, files: List<ProjectFile>, agents: Int, research: Int, go: (Int) -> Unit) {
    ProjectPage {
        if (p.description.isNotBlank()) item { SettingsGroup { SettingsNote(p.description, color = MaterialTheme.colorScheme.onSurface) } }
        item {
            SettingsGroup {
                SettingsRow(stringResource(R.string.project_chats), icon = FlakIcons.chat, value = chats.toString()) { go(1) }
                SettingsRow(stringResource(R.string.project_files), icon = FlakIcons.files, value = files.size.toString()) { go(2) }
                SettingsRow(stringResource(R.string.project_agents), icon = FlakIcons.agents, value = agents.toString()) { go(3) }
                SettingsRow(stringResource(R.string.projects_reports), icon = FlakIcons.research, value = research.toString()) { go(4) }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.projects_instructions)) {
                SettingsRow(p.instructions.ifBlank { stringResource(R.string.projects_instructions_empty) }.take(400)) { go(5) }
            }
        }
        if (p.memoryEnabled)
            item {
                SettingsGroup(stringResource(R.string.projects_memory)) {
                    SettingsNote(p.memory.ifBlank { stringResource(R.string.projects_memory_empty) }.take(600))
                }
            }
    }
}

@Composable
private fun FileRow(f: ProjectFile, load: suspend (ProjectFile) -> List<Document>, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    val parts by produceState(emptyList<Document>(), preview, f) { if (preview) value = load(f) }
    SettingsRow(
        f.source,
        stringResource(R.string.projects_file_stats, f.chunks, formatTokens(f.characters)) + if (f.embedded > 0) " · " + stringResource(R.string.projects_file_embedded, f.embedded, f.chunks) else "",
        icon = FlakIcons.document,
        trailing = { IconButton({ confirm = true }) { Icon(FlakIcons.trash, stringResource(R.string.projects_delete_file)) } },
    ) { preview = true }
    if (confirm) ConfirmDialog(stringResource(R.string.projects_delete_file_title, f.source), stringResource(R.string.projects_delete_file_body), dismiss = { confirm = false }, onConfirm = onDelete)
    if (preview)
        dev.flak.ai.ui.components.FlakBottomSheet({ preview = false }) {
            LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
                item { Text(f.source, style = MaterialTheme.typography.titleLarge) }
                items(parts, key = { it.id }) { d ->
                    Text(stringResource(R.string.projects_chunk, d.chunk + 1), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
                    Text(d.text.take(3000), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
}

@Composable
private fun ProjectSettings(p: Project, vm: ProjectDetailViewModel, navigate: (String) -> Unit) {
    var instructions by remember(p.id) { mutableStateOf(p.instructions) }
    var memory by remember(p.id) { mutableStateOf(p.memory) }
    var pickerFor by remember { mutableStateOf<ModelSlot?>(null) }
    ProjectPage {
        item {
            val importFile = dev.flak.ai.ui.components.rememberInstructionFileImporter { instructions = it }
            SettingsGroup(stringResource(R.string.projects_instructions)) {
                SettingsField { OutlinedTextField(instructions, { instructions = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.projects_instructions)) }, minLines = 4) }
                SettingsAction(stringResource(R.string.agent_ed_import), FlakIcons.upload, onClick = importFile)
                SettingsAction(stringResource(R.string.projects_save_instructions), FlakIcons.check, enabled = instructions != p.instructions) { vm.update { it.copy(instructions = instructions) } }
            }
        }
        item {
            val global = stringResource(R.string.projects_global_choice)
            SettingsGroup(stringResource(R.string.projects_models)) {
                SettingsRow(stringResource(R.string.projects_text_model), dev.flak.ai.ui.models.modelRefLabel(p.textModel, global)) { pickerFor = ModelSlot.TEXT }
                SettingsRow(stringResource(R.string.projects_image_model), dev.flak.ai.ui.models.modelRefLabel(p.imageModel, global)) { pickerFor = ModelSlot.IMAGE }
                SettingsRow(stringResource(R.string.projects_research_model), dev.flak.ai.ui.models.modelRefLabel(p.researchModel, global)) { pickerFor = ModelSlot.RESEARCH }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.projects_memory_section)) {
                SettingsSwitch(stringResource(R.string.projects_memory_in_context), null, p.memoryEnabled) { on -> vm.update { it.copy(memoryEnabled = on) } }
                if (p.memoryEnabled) {
                    SettingsField { OutlinedTextField(memory, { memory = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.projects_memory_field)) }, minLines = 3) }
                    SettingsAction(stringResource(R.string.projects_save_memory), FlakIcons.check, enabled = memory != p.memory) { vm.update { it.copy(memory = memory) } }
                }
            }
        }
    }
    pickerFor?.let { slot ->
        val models: dev.flak.ai.ui.models.ModelsViewModel = hiltViewModel()
        dev.flak.ai.ui.models.ModelPickerSheet(models, slot, onPicked = { e ->
            vm.update {
                when (slot) {
                    ModelSlot.TEXT -> it.copy(textModel = e.ref)
                    ModelSlot.IMAGE -> it.copy(imageModel = e.ref)
                    else -> it.copy(researchModel = e.ref)
                }
            }
        }, selectedRef = when (slot) { ModelSlot.TEXT -> p.textModel; ModelSlot.IMAGE -> p.imageModel; else -> p.researchModel }.orEmpty(),
            onManageProviders = { navigate("settings/providers") }) { pickerFor = null }
    }
}
