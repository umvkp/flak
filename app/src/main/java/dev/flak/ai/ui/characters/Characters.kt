@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.characters

import dev.flak.ai.ui.models.displayName
import dev.flak.ai.domain.readBounded
import androidx.compose.foundation.background
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.flak.ai.R
import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.adaptivePadding

import android.content.Context
import android.net.Uri
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.character.*
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.models.ModelPickerSheet
import dev.flak.ai.ui.models.ModelsViewModel
import java.io.File
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

// ------------------------------------------------------------------ list

@HiltViewModel
class CharactersViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val characters: CharacterDao,
    dao: LumaDao,
    private val owners: OwnerRepository,
    private val notices: Notices,
) : ViewModel() {
    val list = characters.characters().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val importing = MutableStateFlow(false)

    fun create(template: Templates.CharacterTemplate, name: String, projectId: String?, done: (String) -> Unit) =
        viewModelScope.launch {
            val c = Templates.character(template, name.trim().ifBlank { AppLanguageSettings.text(context, R.string.char_default_name) }, projectId)
            characters.save(c)
            done(c.id)
        }

    fun duplicate(id: String, full: Boolean) =
        viewModelScope.launch {
            owners.duplicateCharacter(id, full)
            notices.post(AppLanguageSettings.text(context, if (full) R.string.char_full_copy_done else R.string.char_settings_copy_done))
        }

    fun delete(id: String, deleteChats: Boolean) =
        viewModelScope.launch {
            owners.deleteCharacter(id, deleteChats)
            notices.post(AppLanguageSettings.text(context, if (deleteChats) R.string.char_deleted_with_chats else R.string.char_deleted_keep_chats))
        }

    fun import(uri: Uri, done: (String) -> Unit) {
        if (importing.value) return
        importing.value = true
        viewModelScope.launch {
            try {
                val c = withTimeout(45_000) {
                    val text = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBounded(4_000_000).decodeToString() }
                    } ?: error(AppLanguageSettings.text(context, R.string.char_import_read_failed))
                    owners.importCharacter(text)
                }
                notices.post(AppLanguageSettings.text(context, R.string.char_import_done, c.name))
                done(c.id)
            } catch (_: TimeoutCancellationException) {
                notices.post(AppLanguageSettings.text(context, R.string.char_import_timeout))
            } catch (e: IllegalArgumentException) {
                notices.post(if (e.message?.startsWith("File exceeds") == true) AppLanguageSettings.text(context, R.string.char_import_too_large)
                    else AppLanguageSettings.text(context, R.string.char_import_failed_detail, e.message.orEmpty()))
            } catch (e: Exception) {
                notices.post(AppLanguageSettings.text(context, R.string.char_import_failed_detail, e.message.orEmpty()))
            } finally {
                importing.value = false
            }
        }
    }
}

@Composable
fun CharactersRoute(onBack: () -> Unit, open: (String) -> Unit, start: (String) -> Unit, vm: CharactersViewModel = hiltViewModel()) {
    val list by vm.list.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Character?>(null) }
    val importDescription = stringResource(R.string.char_import_character)
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.import(it, open) } }
    Scaffold(
        topBar = {
            ScreenTopBar(stringResource(R.string.shell_characters), onBack, actions = {
                IconButton({ importer.launch(arrayOf("application/json", "text/plain", "*/*")) }, enabled = !importing) { Icon(Icons.Outlined.FileOpen, stringResource(R.string.char_import_character)) }
            })
        },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(stringResource(R.string.char_new_character)) }) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Form, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (importing) item { LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = importDescription }) }
            if (list.isEmpty())
                item {
                    EmptyState(
                        stringResource(R.string.char_empty),
                        stringResource(R.string.char_empty_description),
                    )
                }
            items(list, key = { it.id }) { c ->
                var menu by remember { mutableStateOf(false) }
                Surface(onClick = { open(c.id) }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().animateItem()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CharacterAvatar(c, 48.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val subtitle = c.description.ifBlank { CharacterProfile.parse(c.profile).identity }
                            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                projects.find { it.id == c.projectId }?.let { Badge("📁 ${it.name}") }
                                Badge(stringResource(if (c.fictionMode == "story") R.string.char_story_badge else R.string.char_realistic_badge))
                                if (PhotoAutonomy.of(c.photoAutonomy) != PhotoAutonomy.OFF) Badge("📷")
                            }
                        }
                        // A direct, visible action per character — starting a chat must not require
                        // opening the overflow menu or going through the character's own editor first.
                        IconButton({ start(c.id) }) { Icon(Icons.Outlined.ChatBubbleOutline, stringResource(R.string.char_start_chat_with, c.name)) }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.char_character_actions)) }
                            dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text(stringResource(R.string.char_start_chat)) }, { menu = false; start(c.id) }, leadingIcon = { Icon(Icons.Outlined.ChatBubbleOutline, null) })
                                DropdownMenuItem({ Text(stringResource(R.string.char_copy_settings)) }, { menu = false; vm.duplicate(c.id, false) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) })
                                DropdownMenuItem({ Text(stringResource(R.string.char_full_copy)) }, { menu = false; vm.duplicate(c.id, true) }, leadingIcon = { Icon(Icons.Outlined.FileCopy, null) })
                                dev.flak.ai.ui.components.FlakMenuDivider()
                                DropdownMenuItem({ Text(stringResource(R.string.char_delete), color = MaterialTheme.colorScheme.error) }, { menu = false; deleting = c }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                            }
                        }
                    }
                }
            }
        }
    }
    if (creating) CreateCharacterSheet(projects, dismiss = { creating = false }) { t, name, project -> vm.create(t, name, project) { creating = false; open(it) } }
    deleting?.let { c -> DeleteOwnerDialog(stringResource(R.string.char_delete_named, c.name), stringResource(R.string.char_delete_content), dismiss = { deleting = null }) { chats -> vm.delete(c.id, chats) } }
}

@Composable
private fun CreateCharacterSheet(projects: List<Project>, dismiss: () -> Unit, create: (Templates.CharacterTemplate, String, String?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var template by remember { mutableStateOf(Templates.characters[1]) }
    var project by remember { mutableStateOf<String?>(null) }
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss) {
        // DEVICE FAIL: with the keyboard open, "Створити" was pushed behind the IME (a fixed Column
        // with no scroll and no ime inset never made room for it). imePadding() grows the bottom
        // padding to the keyboard's height and verticalScroll lets the whole sheet ride up so the
        // button — and whatever the user was filling in above it — stays reachable and visible.
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.char_new_character), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.char_name)) }, singleLine = true)
            Text(stringResource(R.string.char_template_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Templates.characters.forEach { t ->
                ListItem(
                    headlineContent = { Text(t.title) },
                    supportingContent = { Text(t.description) },
                    leadingContent = { RadioButton(template == t, null) },
                    modifier = Modifier.clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)).selectable(template == t, role = Role.RadioButton) { template = t },
                )
            }
            if (projects.isNotEmpty())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(project == null, { project = null }, { Text(stringResource(R.string.char_no_project)) })
                    projects.forEach { p -> FilterChip(project == p.id, { project = p.id }, { Text(p.name) }) }
                }
            Button({ create(template, name, project) }, Modifier.fillMaxWidth(), enabled = name.isNotBlank()) { Text(stringResource(R.string.char_create)) }
        }
    }
}

/** Owner deletion: the user always chooses what happens to the owner's chats. */
@Composable
fun DeleteOwnerDialog(title: String, text: String, dismiss: () -> Unit, confirm: (deleteChats: Boolean) -> Unit) {
    var deleteChats by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(text)
                Spacer(Modifier.height(12.dp))
                listOf(false to "Залишити чати як звичайні", true to "Видалити й усі чати").forEach { (value, label) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)).selectable(deleteChats == value, role = Role.RadioButton) { deleteChats = value }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(deleteChats == value, null)
                        Spacer(Modifier.width(8.dp))
                        Text(label)
                    }
                }
            }
        },
        confirmButton = { TextButton({ dismiss(); confirm(deleteChats) }) { Text(stringResource(R.string.char_delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.char_cancel)) } },
    )
}

@Composable
fun CharacterAvatar(c: Character, size: androidx.compose.ui.unit.Dp, primaryReference: String? = null) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.size(size)) {
        val avatarPhoto = CharacterAvatarStore.path(c.avatar)
        if (avatarPhoto != null) AsyncImage(File(avatarPhoto), c.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else if (primaryReference != null) AsyncImage(File(primaryReference), c.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Box(contentAlignment = Alignment.Center) {
            Text(if (c.avatar.startsWith("avatar:")) c.name.take(1).uppercase() else c.avatar.ifBlank { c.name.take(1).uppercase() },
                style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }
    }
}

// ------------------------------------------------------------------ detail

@HiltViewModel
class CharacterDetailViewModel
@Inject
constructor(
    savedState: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val dao: LumaDao,
    private val characters: CharacterDao,
    private val memory: MemoryDao,
    private val owners: OwnerRepository,
    private val continuity: ContinuityEngine,
    private val assembler: dev.flak.ai.domain.context.ContextAssembler,
    private val resolver: dev.flak.ai.domain.context.ConversationResolver,
    private val notices: Notices,
    val deviceTools: dev.flak.ai.domain.android.AndroidToolRegistry,
    private val referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore,
    private val models: ModelRepository,
    private val preferences: Preferences,
    private val voiceMedia: CharacterVoiceMedia,
) : ViewModel() {
    val id: String = savedState["id"] ?: ""
    val character = characters.characterFlow(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val state = characters.stateFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val memories = memory.memories("CHARACTER", id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val loops = characters.loopsFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val references = characters.referencesFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val chats = dao.ownerChats(ConversationType.CHARACTER.name, id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val photos = MutableStateFlow<List<CharacterPhoto>>(emptyList())
    val voiceModels = models.catalog.map { catalog ->
        val providers = dao.providers().first().associateBy { it.id }
        catalog.mapNotNull { entry ->
            val provider = providers[entry.entity.providerId] ?: return@mapNotNull null
            val voices = CharacterVoiceSupport.voices(provider, entry.info)
            if (voices.isEmpty()) null else Triple(provider, entry.entity, voices)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val voiceGlobal = preferences.values.map { it["characterVoiceEnabled"] == "true" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val voiceModuleEnabled = preferences.values.map { MediaModule.AUDIO.enabled(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    /** Video models the app can actually run (catalog-declared videos API and lengths). */
    val videoModels = models.catalog.map { catalog -> catalog.filter { ModelSlot.VIDEO.accepts(it.info) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val videoModuleEnabled = preferences.values.map { MediaModule.VIDEO.enabled(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    /** Web learning: what this character learned, newest first. */
    val knowledge = characters.knowledgeFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun deleteKnowledge(knowledgeId: String) { viewModelScope.launch { characters.deleteKnowledge(knowledgeId) } }

    fun clearKnowledge() { viewModelScope.launch { characters.clearKnowledge(id) } }

    val voicePreviewBusy = MutableStateFlow(false)
    val voicePreviewPlaying = MutableStateFlow(false)
    val voicePreviewReady = MutableStateFlow(false)
    val voicePreviewVoice = MutableStateFlow("")
    val voiceCatalogRefreshing = MutableStateFlow(false)
    private var voicePreviewPlayer: MediaPlayer? = null
    private var voicePreviewAsset: VoiceAsset? = null
    private var voicePreviewJob: kotlinx.coroutines.Job? = null

    fun setVoiceGlobal(enabled: Boolean) = viewModelScope.launch { preferences.set("characterVoiceEnabled", enabled.toString()) }
    fun voiceInfo(model: ModelEntity) = models.info(model)

    fun refreshVoiceCatalog() {
        if (voiceCatalogRefreshing.value) return
        voiceCatalogRefreshing.value = true
        viewModelScope.launch {
            try {
                dao.providers().first().forEach { provider ->
                    runCatching { models.refresh(provider) }.onFailure {
                        notices.post("Не вдалося оновити ${provider.name}: ${it.message ?: it.javaClass.simpleName}")
                    }
                }
            } finally { voiceCatalogRefreshing.value = false }
        }
    }

    fun previewVoice(provider: ProviderEntity, model: ModelEntity, voice: VoiceOption, config: JSONObject) {
        if (voicePreviewBusy.value || !voiceModuleEnabled.value) return
        clearPreview()
        voicePreviewBusy.value = true
        voicePreviewVoice.value = voice.id
        voicePreviewJob = viewModelScope.launch {
            try {
                val info = models.info(model)
                val asset = voiceMedia.synthesize(provider, model.id, voice.id,
                    "Привіт! Це короткий зразок мого голосу українською.",
                    CharacterVoiceSupport.instructions(config, info), CharacterVoiceSupport.speed(config, info), preview = true)
                voicePreviewAsset = asset
                val player = MediaPlayer()
                voicePreviewPlayer = player
                player.setDataSource(asset.path)
                player.setOnCompletionListener {
                    if (voicePreviewPlayer === it) stopPreview()
                }
                player.setOnErrorListener { failed, _, _ ->
                    if (voicePreviewPlayer === failed) stopPreview()
                    notices.post("Не вдалося програти зразок голосу")
                    true
                }
                player.setOnPreparedListener { voicePreviewReady.value = true; it.start(); voicePreviewPlaying.value = true }
                player.prepareAsync()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (voicePreviewJob === kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]) clearPreview()
                throw cancelled
            }
            catch (failure: Exception) {
                if (voicePreviewJob === kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]) {
                    clearPreview()
                    notices.post("Прослухати голос не вдалося: ${failure.message ?: failure.javaClass.simpleName}")
                }
            }
        }
    }

    fun pauseOrResumePreview() {
        voicePreviewPlayer?.let { player ->
            if (player.isPlaying) { player.pause(); voicePreviewPlaying.value = false }
            else { player.start(); voicePreviewPlaying.value = true }
        }
    }

    fun stopPreview() {
        voicePreviewJob?.cancel()
        voicePreviewJob = null
        clearPreview()
    }

    private fun clearPreview() {
        voicePreviewPlayer?.runCatching { release() }
        voicePreviewPlayer = null
        voicePreviewAsset?.path?.let { File(it).delete() }
        voicePreviewAsset = null
        voicePreviewBusy.value = false
        voicePreviewPlaying.value = false
        voicePreviewReady.value = false
        voicePreviewVoice.value = ""
    }

    override fun onCleared() {
        stopPreview()
        super.onCleared()
    }

    init {
        viewModelScope.launch { photos.value = characters.recentPhotos(id, 30) }
    }

    fun save(edited: Character, done: (Character) -> Unit = {}) =
        viewModelScope.launch {
            val old = characters.character(id) ?: return@launch
            val avatar = try { CharacterAvatarStore.persist(context, edited.avatar) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { notices.post("Не вдалося зберегти аватар: ${e.message ?: e.javaClass.simpleName}"); return@launch }
            val instructionsChanged = old.instructions != edited.instructions || old.instructionSections != edited.instructionSections || old.instructionMode != edited.instructionMode
            val now = System.currentTimeMillis()
            val persisted =
                edited.copy(
                    name = edited.name.trim().ifBlank { old.name },
                    avatar = avatar,
                    instructionVersion = if (instructionsChanged) old.instructionVersion + 1 else old.instructionVersion,
                    instructionsUpdated = if (instructionsChanged) now else old.instructionsUpdated,
                    updated = now,
                )
            characters.save(persisted)
            if (old.avatar != persisted.avatar) CharacterAvatarStore.path(old.avatar)?.let { previous ->
                if (File(previous).parentFile == File(context.filesDir, "character-avatars")) File(previous).delete()
            }
            notices.post(if (instructionsChanged) "Збережено · інструкції v${old.instructionVersion + 1} діють з наступної відповіді" else "Збережено")
            done(persisted)
        }

    fun prepareAvatar(uri: Uri, result: (String) -> Unit) = viewModelScope.launch {
        runCatching { CharacterAvatarStore.prepare(context, uri) }
            .onSuccess(result)
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else notices.post(it.message ?: "Не вдалося вибрати аватар") }
    }

    fun prepareAvatarFromReference(ref: CharacterReference, result: (String) -> Unit) = viewModelScope.launch {
        runCatching { CharacterAvatarStore.prepareReference(context, File(ref.path)) }
            .onSuccess(result)
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else notices.post(it.message ?: "Референс недоступний") }
    }

    fun addMemory(content: String, type: String, certainty: String) =
        viewModelScope.launch { memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = id, type = type, certainty = certainty, content = content.trim(), importance = 4)) }

    fun updateMemory(m: MemoryRecord) = viewModelScope.launch { memory.save(m.copy(updated = System.currentTimeMillis())) }

    fun deleteMemory(m: MemoryRecord) = viewModelScope.launch { memory.delete(m) }

    /**
     * "Preview effective character context": exactly what the assembler would send as system
     * context for the latest chat with this character (or a new one). No provider data involved.
     */
    fun preview(result: (String) -> Unit) =
        viewModelScope.launch {
            characters.character(id) ?: return@launch
            // A never-opened character (or a chat with only the character's own greeting so far)
            // has no user turn to assemble a request around: ContextAssembler.assemble requires one
            // and throws otherwise, which used to crash this screen instead of just having nothing
            // to preview yet.
            val conversation = dao.ownerConversations(ConversationType.CHARACTER.name, id).maxByOrNull { it.updated }
            if (conversation == null || dao.recentHistory(conversation.id, 5000).none { it.role == "user" }) {
                result("Ефективний контекст можна переглянути після першого вашого повідомлення в чаті з цим персонажем.")
                return@launch
            }
            val assembled =
                runCatching { assembler.assemble(resolver.resolve(conversation), ContextAssembler.Options(model = "preview")) }.getOrElse { e ->
                    result("Не вдалося зібрати контекст: ${e.message ?: e.javaClass.simpleName}")
                    return@launch
                }
            result(
                buildString {
                    append(assembled.system.ifBlank { "(системного контексту немає)" })
                    append("\n\n— ").append(assembled.report.toJson().toString(2))
                }
            )
        }

    fun consolidate() =
        viewModelScope.launch {
            val merged = continuity.consolidate("CHARACTER", id, threshold = 0)
            notices.post(if (merged == 0) "Схожих записів не знайдено (закріплені й ваші записи не об’єднуються)" else "Об’єднано груп: $merged · оригінали збережено")
        }

    fun clearMemory() = viewModelScope.launch { memory.deleteOwner("CHARACTER", id); notices.post("Пам’ять персонажа очищено") }

    fun resetState() = viewModelScope.launch { characters.resetState(id); notices.post("Стан скинуто до базового") }

    fun clearStances() = viewModelScope.launch {
        val n = continuity.clearStances(id)
        notices.post(if (n == 0) "Позицій немає" else "Позиції очищено ($n)")
    }

    fun setLoop(loop: OpenLoop, status: String) = viewModelScope.launch { characters.save(loop.copy(status = status, lastMentioned = System.currentTimeMillis())) }

    /**
     * Adds a reference file (JPG/PNG/WEBP photo, or TXT/MD/PDF text) — or replaces [replacing] with
     * it. The real format is detected from the bytes; unsupported or too large files are refused
     * with a clear message.
     */
    fun addReference(uri: Uri, tags: List<ReferenceTag>, replacing: CharacterReference? = null) =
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
                                context.contentResolver.openInputStream(uri)!!.use { it.readBounded(dev.flak.ai.domain.character.CharacterReferenceStore.MAX_BYTES) }
                            } catch (e: IllegalArgumentException) {
                                throw dev.flak.ai.domain.character.CharacterReferenceStore.Rejected("Файл «$name» завеликий (максимум ${dev.flak.ai.domain.character.CharacterReferenceStore.MAX_BYTES / 1024 / 1024} МБ)")
                            }
                        Triple(name, bytes, context.contentResolver.getType(uri))
                    }
                val saved = referenceStore.add(id, name, bytes, declared, replacing = replacing, tags = tags)
                notices.post(if (replacing != null) "Файл замінено: ${saved.name}" else if (saved.isDocument) "Файл додано: ${saved.name}" else "Референс додано")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.post(if (e is dev.flak.ai.domain.character.CharacterReferenceStore.Rejected) e.message.orEmpty() else "Не вдалося додати файл: ${e.message ?: e.javaClass.simpleName}")
            }
        }

    suspend fun preview(r: CharacterReference) = referenceStore.preview(r)

    /** Tags (several allowed), notes and default-set membership of a reference photo. */
    fun editReference(r: CharacterReference, tags: List<ReferenceTag>, notes: String, inDefaultSet: Boolean) =
        viewModelScope.launch { referenceStore.update(r.copy(tags = ReferenceTag.json(tags), notes = notes.trim(), inDefaultSet = inDefaultSet)) }

    /** Disabled references stay in the profile but are never sent. */
    fun setReferenceEnabled(r: CharacterReference, enabled: Boolean) = viewModelScope.launch { referenceStore.update(r.copy(enabled = enabled)) }

    /** A document reference's structured role (Instructions / Canon-memory / Knowledge-reference), which controls its priority under the token budget. */
    fun setReferenceRole(r: CharacterReference, role: ContextFileRole) = viewModelScope.launch { referenceStore.update(r.copy(docRole = role.name)) }

    fun moveReference(r: CharacterReference, delta: Int) = viewModelScope.launch { referenceStore.move(r, delta) }

    fun deleteReference(r: CharacterReference) = viewModelScope.launch { referenceStore.remove(r) }

    /** Mark as canon: a generated photo becomes the character's primary identity reference. */
    fun markAsCanon(photo: CharacterPhoto) =
        viewModelScope.launch {
            val image = dao.image(photo.imageId) ?: return@launch notices.post("Файл фото не знайдено")
            val copy =
                withContext(Dispatchers.IO) {
                    File(context.filesDir, "media/${uid()}-canon.${image.mime.substringAfter('/')}").also { File(image.path).copyTo(it) }
                }
            // Only by this explicit action does a generated photo become an identity reference.
            characters.references(id).filter { it.role == "PRIMARY" }.forEach { characters.save(it.copy(role = "OTHER")) }
            characters.references(id).forEach { characters.save(it.copy(sortOrder = it.sortOrder + 1)) }
            characters.save(CharacterReference(characterId = id, path = copy.absolutePath, mime = image.mime, role = "PRIMARY", tags = ReferenceTag.json(listOf(ReferenceTag.FACE, ReferenceTag.HAIR)), sortOrder = 0, name = "canon.${image.mime.substringAfter('/')}"))
            notices.post("Фото стало основним референсом зовнішності")
        }

    fun imagePath(photo: CharacterPhoto, result: (String?) -> Unit) = viewModelScope.launch { result(dao.image(photo.imageId)?.path) }

    fun export(includeMemory: Boolean, result: (String) -> Unit) = viewModelScope.launch { result(owners.exportCharacter(id, includeMemory)) }

    fun delete(deleteChats: Boolean, done: () -> Unit) = viewModelScope.launch { owners.deleteCharacter(id, deleteChats); done() }
}

private val tabs = listOf("Профіль", "Інструкції", "Канон", "Пам’ять", "Зовнішність", "Фото", "Відео", "Стан", "Чати", "Голос")

@Composable
private fun VoiceTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val available by vm.voiceModels.collectAsStateWithLifecycle()
    val global by vm.voiceGlobal.collectAsStateWithLifecycle()
    val moduleEnabled by vm.voiceModuleEnabled.collectAsStateWithLifecycle()
    val busy by vm.voicePreviewBusy.collectAsStateWithLifecycle()
    val playing by vm.voicePreviewPlaying.collectAsStateWithLifecycle()
    val ready by vm.voicePreviewReady.collectAsStateWithLifecycle()
    val previewVoice by vm.voicePreviewVoice.collectAsStateWithLifecycle()
    val refreshing by vm.voiceCatalogRefreshing.collectAsStateWithLifecycle()
    val config = remember(c.voiceConfig) { runCatching { JSONObject(c.voiceConfig) }.getOrDefault(JSONObject()) }
    val selected = available.firstOrNull { (provider, model) ->
        provider.id == config.optString("providerId") && model.id == config.optString("modelId")
    }
    val providers = available.map { it.first }.distinctBy { it.id }
    val selectedProvider = providers.firstOrNull { it.id == config.optString("providerId") }
    val voices = selected?.third.orEmpty()
    val voiceId = config.optString("voice")
    val valid = voices.any { it.id == voiceId }
    var providerMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    fun setConfig(key: String, value: String) = update(c.copy(voiceConfig = JSONObject(c.voiceConfig).put(key, value).toString()))
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SectionLabel(stringResource(R.string.char_voice_label), Modifier.padding(0.dp)) }
        item { Text(stringResource(R.string.char_voice_description), Modifier.listTextInset(),
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (!moduleEnabled) item { Text(stringResource(R.string.char_audio_module_disabled), Modifier.listTextInset(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { ListItem(headlineContent = { Text(stringResource(R.string.char_enable_voice_messages)) },
            trailingContent = { Switch(global, vm::setVoiceGlobal) }) }
        item { ListItem(headlineContent = { Text(stringResource(R.string.char_voice_for_character)) },
            trailingContent = { Switch(c.voiceEnabled, { update(c.copy(voiceEnabled = it)) }) }) }
        item { ListItem(headlineContent = { Text(stringResource(R.string.char_decide_voice_autonomously)) },
            supportingContent = { Text(stringResource(R.string.char_direct_voice_request_hint)) },
            trailingContent = { Switch(c.autonomousVoice, { update(c.copy(autonomousVoice = it)) }) }) }
        item {
            Box(Modifier.listTextInset()) {
                OutlinedButton({ providerMenu = true }) {
                    Text(selectedProvider?.name ?: "Вибрати провайдера голосу")
                }
                dev.flak.ai.ui.components.FlakDropdownMenu(providerMenu, { providerMenu = false }) {
                    providers.forEach { provider -> DropdownMenuItem(text = { Text(provider.name) }, onClick = {
                        providerMenu = false
                        update(c.copy(voiceConfig = JSONObject().put("providerId", provider.id)
                            .put("profile", config.optString("profile")).toString()))
                    }) }
                }
            }
        }
        item {
            Box(Modifier.listTextInset()) {
                OutlinedButton({ modelMenu = true }, enabled = selectedProvider != null) {
                    Text(selected?.second?.name ?: "Вибрати голосову модель")
                }
                dev.flak.ai.ui.components.FlakDropdownMenu(modelMenu, { modelMenu = false }) {
                    available.filter { it.first.id == selectedProvider?.id }.forEach { (provider, model, _) ->
                        DropdownMenuItem(text = { Text(model.name) }, onClick = {
                            modelMenu = false
                            update(c.copy(voiceConfig = JSONObject().put("providerId", provider.id)
                                .put("modelId", model.id).put("profile", config.optString("profile"))
                                .put("voice", "").toString()))
                        })
                    }
                }
            }
        }
        item { OutlinedButton(vm::refreshVoiceCatalog, Modifier.listTextInset(), enabled = !refreshing) {
            Text(if (refreshing) "Оновлюю каталог…" else "Оновити голосові моделі")
        } }
        if (available.isEmpty()) item { Text(stringResource(R.string.char_no_voice_models), Modifier.listTextInset(),
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (selected != null && !valid) item { Text(stringResource(R.string.char_select_available_voice), Modifier.listTextInset(),
            color = MaterialTheme.colorScheme.error) }
        if (selected != null) {
            item { SectionLabel(stringResource(R.string.char_available_voices)) }
            items(voices, key = { it.id }) { option ->
                Row(Modifier.fillMaxWidth().listTextInset(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(valid && voiceId == option.id, { setConfig("voice", option.id) })
                    Text(option.label, Modifier.weight(1f).clickable { setConfig("voice", option.id) })
                    TextButton(onClick = { vm.previewVoice(selected.first, selected.second, option, config) },
                        enabled = moduleEnabled && !busy) { Text(if (busy && previewVoice == option.id && !ready) "Готую…" else "Прослухати") }
                }
            }
            if (busy) item {
                Row(Modifier.listTextInset(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.char_sample_format, CharacterVoiceSupport.label(previewVoice)), Modifier.weight(1f))
                    TextButton(vm::pauseOrResumePreview, enabled = ready) { Text(if (playing) "Пауза" else "Грати") }
                    TextButton(vm::stopPreview) { Text(stringResource(R.string.char_stop)) }
                }
            }
            val supportsInstructions = "instructions" in vm.voiceInfo(selected.second).capabilities.parameters
            item { OutlinedTextField(config.optString("profile"), { setConfig("profile", it) },
                Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.char_voice_profile)) },
                supportingText = { Text(if (supportsInstructions) "Манера, темп, вимова й емоційна подача; базовий голос лишається тим самим."
                    else "Збережено для персонажа; ця модель не приймає голосові інструкції.") }) }
            item { OutlinedTextField(config.optString("instructions"), { setConfig("instructions", it) },
                Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.char_voice_instructions)) }, enabled = supportsInstructions,
                supportingText = { Text(stringResource(R.string.char_voice_instructions_hint)) }) }
            if ("speed" in vm.voiceInfo(selected.second).capabilities.parameters) item {
                val speed = config.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2f)
                Text(stringResource(R.string.char_speed_format, speed), Modifier.listTextInset())
                Slider(speed, { setConfig("speed", "%.2f".format(java.util.Locale.US, it)) }, Modifier.listTextInset(), valueRange = 0.5f..2f)
            }
        }
    }
}

@Composable
fun CharacterDetailRoute(onBack: () -> Unit, openChat: (Conversation) -> Unit, newChat: (String) -> Unit, openProviders: () -> Unit, focusActions: Boolean = false, vm: CharacterDetailViewModel = hiltViewModel()) {
    val loaded by vm.character.collectAsStateWithLifecycle()
    val c0 = loaded
    val context = LocalContext.current
    val newChatLabel = stringResource(R.string.chat_new_chat)
    if (c0 == null) return
    // KNOWN LIMITATION (not fixed by this pass — same plain `remember` pattern as
    // ProjectDetailRoute's own draft, so this is an existing, consistent choice, not a one-off gap):
    // this draft survives tab switches and ordinary recomposition (it is hoisted above the pager,
    // read by every tab), but NOT a configuration change (rotation) or process death — those tear
    // down and recompose from scratch, so `edit` resets to the ViewModel's last-saved `c0`, silently
    // discarding unsaved edits. Fixing that would mean moving this draft into the ViewModel (a
    // `Character` has no SavedStateHandle-compatible Saver today) — out of scope here per "no
    // elaborate new persistence subsystem for this task alone"; flagged so it is not claimed fixed.
    var edit by remember(c0.id) { mutableStateOf(c0) }
    var savedBaseline by remember(c0.id) { mutableStateOf(c0) }
    LaunchedEffect(c0) { if (c0.updated >= savedBaseline.updated) savedBaseline = c0 }
    // Swipeable tabs, same pattern as the project detail screen (ProjectDetailRoute): the pager is
    // the single source of truth for which tab is active, so tapping a tab and swiping the content
    // both move it and stay in sync; edited fields live in `edit` above the pager, so a swipe never
    // loses a draft.
    val pager = rememberPagerState { tabs.size }
    val tabScope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val dirty = edit.copy(updated = savedBaseline.updated) != savedBaseline
    val dismissKeyboard = dev.flak.ai.ui.components.rememberDismissKeyboard()
    // Unsaved edits must never disappear silently: system/gesture back and the top-bar back arrow
    // both ask first when there is something Save would still apply.
    androidx.activity.compose.BackHandler(dirty) { confirmDiscard = true }
    val requestBack = { if (dirty) confirmDiscard = true else onBack() }
    if (confirmDiscard)
        ConfirmDialog("Вийти без збереження?", "Зміни в цьому персонажі ще не збережені й будуть втрачені.", "Вийти без збереження", dismiss = { confirmDiscard = false }) { onBack() }
    Scaffold(
        topBar = {
            Column {
                ScreenTopBar(edit.name.ifBlank { "Персонаж" }, requestBack, subtitle = "Персонаж · інструкції v${c0.instructionVersion}", actions = {
                    TextButton({
                        dismissKeyboard()
                        val submitted = edit
                        vm.save(submitted) { saved ->
                            savedBaseline = saved
                            // A save that finishes after another edit must not erase that newer
                            // draft. Otherwise adopt the exact normalized row just persisted.
                            if (edit == submitted) edit = saved
                        }
                    }, enabled = dirty) { Text(stringResource(R.string.char_save)) }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Ще") }
                        dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(newChatLabel) }, { menu = false; newChat(c0.id) }, leadingIcon = { Icon(Icons.Outlined.ChatBubbleOutline, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.char_export_no_memory)) }, { menu = false; vm.export(false) { shareText(context, it, "${c0.name}.flak-character.json") } }, leadingIcon = { Icon(Icons.Outlined.IosShare, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.char_export_with_memory)) }, { menu = false; vm.export(true) { shareText(context, it, "${c0.name}.flak-character.json") } }, leadingIcon = { Icon(Icons.Outlined.IosShare, null) })
                            dev.flak.ai.ui.components.FlakMenuDivider()
                            DropdownMenuItem({ Text(stringResource(R.string.char_delete), color = MaterialTheme.colorScheme.error) }, { menu = false; deleting = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                        }
                    }
                })
                PrimaryScrollableTabRow(selectedTabIndex = pager.currentPage, edgePadding = 12.dp) {
                    tabs.forEachIndexed { i, t -> Tab(pager.currentPage == i, { tabScope.launch { pager.animateScrollToPage(i) } }, text = { Text(t) }) }
                }
            }
        }
    ) { padding ->
        HorizontalPager(pager, Modifier.padding(padding).imePadding().fillMaxSize(), verticalAlignment = Alignment.Top) { page ->
            when (page) {
                0 -> ProfileTab(edit, vm, openProviders, focusActions) { edit = it }
                1 -> InstructionsTab(edit, vm) { edit = it }
                2 -> CanonTab(edit) { edit = it }
                3 -> MemoryTab(vm, edit) { edit = it }
                4 -> VisualTab(edit, vm) { edit = it }
                5 -> PhotoTab(edit, vm) { edit = it }
                6 -> VideoTab(edit, vm) { edit = it }
                7 -> StateTab(vm)
                8 -> ChatsTab(vm, openChat) { newChat(c0.id) }
                else -> VoiceTab(edit, vm) { edit = it }
            }
        }
    }
    if (deleting) DeleteOwnerDialog("Видалити «${c0.name}»?", "Пам’ять, стан, референси й історія фото персонажа буде видалено.", dismiss = { deleting = false }) { chats -> vm.delete(chats, onBack) }
}

@Composable
private fun Field(label: String, value: String, minLines: Int = 1, hint: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, minLines = minLines, singleLine = minLines == 1 && hint == null, supportingText = hint?.let { { Text(it) } })
}

/** Web learning: count of learned facts; opens the list with sources, per-item delete and clear-all. */
@Composable
internal fun LearnedKnowledgeRow(knowledge: List<CharacterKnowledge>, onDelete: (String) -> Unit, onClear: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(stringResource(R.string.char_learning_view)) },
        supportingContent = { Text(pluralStringResource(R.plurals.char_learning_count, knowledge.size, knowledge.size)) },
        modifier = Modifier.testTag("learned-knowledge").clickable { open = true },
    )
    if (open) dev.flak.ai.ui.components.FlakBottomSheet(onDismissRequest = { open = false }) {
        Text(stringResource(R.string.char_learning_view), Modifier.listTextInset(), style = MaterialTheme.typography.titleMedium)
        if (knowledge.isEmpty())
            Text(stringResource(R.string.char_learning_empty), Modifier.listTextInset().padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(knowledge, key = { it.id }) { k ->
                    val date = remember(k.retrievedAt) { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(k.retrievedAt)) }
                    ListItem(
                        headlineContent = { Text(k.topic) },
                        supportingContent = {
                            Column {
                                Text(k.content)
                                Text(stringResource(R.string.char_learning_meta, dev.flak.ai.domain.character.WebLearningRules.host(k.sourceUrl), date, (k.confidence * 100).toInt()),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        trailingContent = {
                            IconButton({ onDelete(k.id) }) { Icon(Icons.Outlined.Delete, stringResource(R.string.char_learning_delete)) }
                        },
                        modifier = Modifier.testTag("knowledge-${k.id}"),
                    )
                }
            }
            TextButton({ confirmClear = true }, Modifier.listTextInset()) { Text(stringResource(R.string.char_learning_clear)) }
        }
        Spacer(Modifier.height(16.dp))
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.char_learning_clear)) },
        text = { Text(stringResource(R.string.char_learning_clear_body)) },
        confirmButton = { TextButton({ onClear(); confirmClear = false; open = false }) { Text(stringResource(R.string.char_learning_clear_confirm)) } },
        dismissButton = { TextButton({ confirmClear = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun Chips(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (v, l) -> FilterChip(selected == v, { onSelect(v) }, { Text(l) }) }
    }
}

@Composable
private fun ProfileTab(c: Character, vm: CharacterDetailViewModel, openProviders: () -> Unit, focusActions: Boolean = false, update: (Character) -> Unit) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    val references by vm.references.collectAsStateWithLifecycle()
    var choosingReference by remember { mutableStateOf(false) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.prepareAvatar(it) { avatar -> update(c.copy(avatar = avatar)) } }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.prepareAvatar(it) { avatar -> update(c.copy(avatar = avatar)) } }
    }
    if (choosingReference) AlertDialog(
        onDismissRequest = { choosingReference = false },
        title = { Text(stringResource(R.string.char_avatar_from_reference)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                references.filterNot { it.isDocument }.forEach { ref ->
                    ListItem(
                        headlineContent = { Text(ref.name.ifBlank { "Фото" }) },
                        leadingContent = { AsyncImage(File(ref.path), null, Modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop) },
                        modifier = Modifier.clickable {
                            choosingReference = false
                            vm.prepareAvatarFromReference(ref) { avatar -> update(c.copy(avatar = avatar)) }
                        },
                    )
                }
            }
        },
        confirmButton = { TextButton({ choosingReference = false }) { Text(stringResource(R.string.char_close)) } },
    )
    val p = CharacterProfile.parse(c.profile)
    fun profile(next: CharacterProfile) = update(c.copy(profile = next.toJson().toString()))
    var picking by remember { mutableStateOf<ModelSlot?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(focusActions) { if (focusActions) list.scrollToItem(21) }
    LazyColumn(state = list, contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CharacterAvatar(c, 48.dp)
                Spacer(Modifier.width(12.dp))
                OutlinedTextField(c.name, { update(c.copy(name = it)) }, Modifier.weight(1f), label = { Text(stringResource(R.string.char_name)) }, singleLine = true)
            }
        }
        item {
            FlowRow(Modifier.listTextInset(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(stringResource(R.string.char_photo)) }
                OutlinedButton({ filePicker.launch(arrayOf("image/*")) }) { Text(stringResource(R.string.char_file)) }
                OutlinedButton({ choosingReference = true }, enabled = references.any { !it.isDocument }) { Text(stringResource(R.string.char_from_reference)) }
                if (c.avatar.isNotBlank()) TextButton({ update(c.copy(avatar = "")) }) { Text(stringResource(R.string.char_remove)) }
            }
        }
        if (CharacterAvatarStore.path(c.avatar) == null) item {
            OutlinedTextField(c.avatar, { update(c.copy(avatar = it.take(2))) }, Modifier.width(120.dp), label = { Text(stringResource(R.string.char_emoji), maxLines = 1) }, singleLine = true)
        }
        item { Field("Короткий опис (для списку)", c.description) { update(c.copy(description = it)) } }
        item { SectionLabel("Особистість") }
        item { Field("Хто це", p.identity, 2) { profile(p.copy(identity = it)) } }
        item { Field("Характер", p.personality, 2) { profile(p.copy(personality = it)) } }
        item { Field("Стиль спілкування", p.communicationStyle, 2) { profile(p.copy(communicationStyle = it)) } }
        item { Field("Цінності", p.values, 2) { profile(p.copy(values = it)) } }
        item { Field("Подобається", p.likes, 2) { profile(p.copy(likes = it)) } }
        item { Field("Не подобається", p.dislikes, 2, "Через кому; перевірка якості позначить суперечності") { profile(p.copy(dislikes = it)) } }
        item { Field("Цілі", p.goals, 2) { profile(p.copy(goals = it)) } }
        item { Field("Правила поведінки", p.behaviorRules, 2) { profile(p.copy(behaviorRules = it)) } }
        item { Field("Межі персонажа", p.boundaries, 2) { profile(p.copy(boundaries = it)) } }
        item { Field("Ініціатива", p.initiative, 2) { profile(p.copy(initiative = it)) } }
        item { Field("Поведінка залежно від стану", p.stateBehavior, 2) { profile(p.copy(stateBehavior = it)) } }
        item { SectionLabel("Стосунки") }
        item {
            FlakSwitchRow("Відстежувати стосунки", null, c.relationshipEnabled) { update(c.copy(relationshipEnabled = it)) }
        }
        item { Chips(listOf("acquaintance" to "Знайомий", "friend" to "Друг", "colleague" to "Колега", "mentor" to "Наставник", "rival" to "Суперник"), p.relationshipLabel) { profile(p.copy(relationshipLabel = it)) } }
        item { Field("Правила стосунків", p.relationshipRules, 2) { profile(p.copy(relationshipRules = it)) } }
        item { SectionLabel("Режим і автономність") }
        item { Chips(listOf("realistic" to "Реалістичний", "story" to "Сюжетний (вигадані події сцени)"), c.fictionMode) { update(c.copy(fictionMode = it)) } }
        item { Chips(Autonomy.entries.map { it.name to mapOf("LOW" to "Мало ініціативи", "NORMAL" to "Звичайна", "HIGH" to "Висока", "CUSTOM" to "Власна")[it.name]!! }, c.autonomy) { update(c.copy(autonomy = it)) } }
        item { SectionLabel("Реальні дії на пристрої") }
        item {
            val autonomy = runCatching { JSONObject(c.autonomyConfig.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            val groups = autonomy.optJSONArray("androidTools")?.let { arr -> dev.flak.ai.domain.android.ActionGroup.parse((0 until arr.length()).map { arr.getString(it) }) } ?: emptySet()
            Text(
                "Вигадані дії в розмові лишаються вигадкою. Реальну дію (будильник, карта…) персонаж може запустити лише через інструмент із цього списку й після підтвердження. Типово — нічого.",
                Modifier.listTextInset(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            dev.flak.ai.ui.settings.ActionGroupsEditor(groups, vm.deviceTools) { next ->
                update(c.copy(autonomyConfig = autonomy.apply { if (next.isEmpty()) remove("androidTools") else put("androidTools", org.json.JSONArray(next.map { it.name })) }.toString()))
            }
        }
        item { SectionLabel("Моделі") }
        item { PickRow("Текстова модель", dev.flak.ai.ui.models.modelRefLabel(c.textModel, "Як у проєкті / глобально")) { picking = ModelSlot.TEXT } }
        item { PickRow("Модель зображень", dev.flak.ai.ui.models.modelRefLabel(c.imageModel, "Як у проєкті / глобально")) { picking = ModelSlot.IMAGE } }
        if (c.textModel.isNotBlank() || c.imageModel.isNotBlank()) item { TextButton({ update(c.copy(textModel = "", imageModel = "")) }) { Text("Скинути моделі персонажа") } }
        item { SectionLabel("Доступ до інтернету") }
        item {
            FlakSwitchRow(stringResource(R.string.char_web_search_label), stringResource(R.string.char_web_search_hint), c.webSearch) { update(c.copy(webSearch = it)) }
        }
        item { SectionLabel(stringResource(R.string.char_assistant_section)) }
        item {
            FlakSwitchRow(stringResource(R.string.char_assistant_label), stringResource(R.string.char_assistant_hint), c.assistantMode) { update(c.copy(assistantMode = it)) }
        }
        item { SectionLabel(stringResource(R.string.char_adult_section)) }
        item {
            FlakSwitchRow(stringResource(R.string.char_adult_label), stringResource(R.string.char_adult_hint), c.adultWords) { update(c.copy(adultWords = it)) }
        }
        item { SectionLabel(stringResource(R.string.char_learning_section)) }
        item {
            FlakSwitchRow(stringResource(R.string.char_learning_label), stringResource(R.string.char_learning_hint), c.webLearning) { update(c.copy(webLearning = it)) }
        }
        item {
            val knowledge by vm.knowledge.collectAsStateWithLifecycle()
            LearnedKnowledgeRow(knowledge, vm::deleteKnowledge, vm::clearKnowledge)
        }
        item { SectionLabel("Проєкт") }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(c.projectId == null, { update(c.copy(projectId = null)) }, { Text("Без проєкту") })
                projects.forEach { pr -> FilterChip(c.projectId == pr.id, { update(c.copy(projectId = pr.id)) }, { Text(pr.name) }) }
            }
        }
        if (c.projectId != null)
            item {
                FlakSwitchRow("Використовувати контекст проєкту", "Інструкції й файли проєкту в чатах персонажа", p.useProjectContext) { profile(p.copy(useProjectContext = it)) }
            }
        item { SectionLabel("Перевірки якості") }
        item {
            val q = runCatching { JSONObject(c.quality.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            FlakSwitchRow("Позначати відхилення від персонажа", "Лише позначка в інспекторі; відповідь не переписується", q.optBoolean("enabled", true)) { update(c.copy(quality = q.put("enabled", it).toString())) }
        }
    }
    picking?.let { slot ->
        val models: ModelsViewModel = hiltViewModel()
        ModelPickerSheet(models, slot, onPicked = { e -> update(if (slot == ModelSlot.TEXT) c.copy(textModel = e.ref) else c.copy(imageModel = e.ref)) }, onManageProviders = { picking = null; openProviders() }) { picking = null }
    }
}

@Composable
private fun InstructionsTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val sections = remember(c.instructionSections) { CharacterInstructions.sections(c) }
    val conflicts = remember(c) { CharacterInstructions.conflicts(c) }
    val references by vm.references.collectAsStateWithLifecycle()
    val documentCount = remember(references) { references.count { it.isDocument } }
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(
                "Власні інструкції мають найвищий пріоритет у контексті персонажа й надсилаються дослівно, без переписування. Застосунок не додає прихованих правил.",
                Modifier.listTextInset(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(c.instructionMode != "advanced", { update(c.copy(instructionMode = "simple")) }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Просто") }
                SegmentedButton(c.instructionMode == "advanced", { update(c.copy(instructionMode = "advanced")) }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Розширено") }
            }
        }
        if (conflicts.isNotEmpty())
            item {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Можливі суперечності", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer)
                        conflicts.take(5).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer) }
                    }
                }
            }
        if (c.instructionMode == "advanced")
            items(CharacterInstructions.sectionOrder, key = { it.first }) { (key, title) ->
                Field(title, sections[key].orEmpty(), 2) { text ->
                    val next = JSONObject(c.instructionSections.ifBlank { "{}" })
                    if (text.isBlank()) next.remove(key) else next.put(key, text)
                    update(c.copy(instructionSections = next.toString()))
                }
            }
        item {
            // "Імпортувати текст" pastes a file's TEXT into this field (edited like anything typed
            // here — one more thing to keep in sync by hand). "Додати файл" is a DIFFERENT action: the
            // file itself becomes a persistent, per-character attachment (CharacterReferenceStore,
            // the same mechanism appearance/photo references already use) that survives on its own,
            // reaches the model through the normal file/context pipeline (role-budgeted, never pasted
            // whole into CHARACTER_INSTRUCTIONS) and is managed on the "Зовнішність" tab.
            val importFile = dev.flak.ai.ui.components.rememberInstructionFileImporter { update(c.copy(instructions = it)) }
            val attachLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                uris.forEach { vm.addReference(it, emptyList()) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Field(if (c.instructionMode == "advanced") "Додаткові інструкції" else "Власні інструкції", c.instructions, 8) { update(c.copy(instructions = it)) }
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ attachLauncher.launch(arrayOf("*/*")) }) { Text("Додати файли") }
                    TextButton(importFile) { Text("Імпортувати текст (TXT, MD, PDF…)") }
                }
                if (documentCount > 0)
                    Text(
                        "Долучених файлів: $documentCount · перегляд і видалення — на вкладці «Зовнішність»",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.End),
                    )
            }
        }
        item { Text("Остання зміна: ${DateFormat.getDateTimeInstance().format(Date(c.instructionsUpdated))} · версія ${c.instructionVersion}", Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun CanonTab(c: Character, update: (Character) -> Unit) {
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(
                "Канон — стабільні факти про персонажа (біографія, світ, незмінні деталі). Лише ви змінюєте канон; модель його не переписує. Він відокремлений від пам’яті та поточного стану.",
                Modifier.listTextInset(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { Field("Канон", c.canon, 12) { update(c.copy(canon = it)) } }
    }
}

private val memoryTypes = listOf("LONG_TERM" to "Факт", "PREFERENCE" to "Вподобання", "RELATIONSHIP" to "Стосунки", "EVENT" to "Подія", "USER_DEFINED" to "Від вас", "OTHER" to "Інше")
private val certainties = listOf("CONFIRMED" to "Підтверджено", "USER_DEFINED" to "Вказано вами", "INFERENCE" to "Припущення", "FICTIONAL" to "Вигадка сцени", "TEMPORARY" to "Тимчасово")

@Composable
private fun MemoryTab(vm: CharacterDetailViewModel, c: Character, update: (Character) -> Unit) {
    val memories by vm.memories.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryRecord?>(null) }
    var adding by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val shown = remember(memories, query) { if (query.isBlank()) memories else memories.filter { it.content.contains(query, true) } }
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Chips(listOf("AUTOMATIC" to "Автоматично", "MANUAL" to "Лише вручну", "OFF" to "Вимкнено"), c.memoryMode) { update(c.copy(memoryMode = it)) }
            // "Across this Character's chats" (section 26): this memory is scoped to the Character
            // itself (characterId), so ON already means shared across ALL of this persona's own
            // chats — never any other persona's — and OFF only stops that sharing; the persona's own
            // canon/profile/instructions stay available regardless (a separate, non-memory context part).
            Text(
                when (MemoryMode.of(c.memoryMode)) {
                    MemoryMode.AUTOMATIC -> "Після розмов персонаж зберігає важливі факти — спільно для УСІХ чатів саме з цим персонажем, і лише з ним. Кожен запис видно й можна змінити."
                    MemoryMode.MANUAL -> "Зберігається лише те, що ви додаєте або позначаєте «Запам’ятати» — спільно для усіх чатів саме з цим персонажем, і лише з ним."
                    MemoryMode.OFF -> "Пам’ять між чатами не використовується й не поповнюється. Кожен чат з цим персонажем лишається незалежним. Профіль, канон та інструкції персонажа при цьому нікуди не зникають."
                },
                Modifier.listTextInset().padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Пошук у пам’яті") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = CircleShape)
        }
        item {
            Row(Modifier.listTextInset(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ adding = true }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Додати") }
                if (memories.count { it.status == "ACTIVE" } > 1) TextButton({ vm.consolidate() }) { Text("Об’єднати схожі") }
                if (memories.isNotEmpty()) TextButton({ clearing = true }) { Text("Очистити все") }
            }
        }
        if (shown.isEmpty()) item { Text(if (memories.isEmpty()) "Пам’ять порожня" else "Нічого не знайдено", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(shown, key = { it.id }) { m ->
            val disabled = m.status != "ACTIVE"
            Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().animateItem()) {
                Column(Modifier.padding(start = 14.dp, top = 10.dp, end = 4.dp, bottom = 4.dp)) {
                    Text(m.content, style = MaterialTheme.typography.bodyMedium, color = if (disabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Badge(memoryTypes.toMap()[m.type] ?: m.type)
                            Badge(certainties.toMap()[m.certainty] ?: m.certainty, if (m.certainty == "INFERENCE" || m.certainty == "FICTIONAL") MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer)
                            Badge("★".repeat(m.importance.coerceIn(1, 5)))
                            if (m.sourceConversationId != null) Badge("з чату")
                            if (m.status == "CONSOLIDATED") Badge("об’єднано") else if (disabled) Badge("вимкнено")
                        }
                        IconButton({ vm.updateMemory(m.copy(pinned = !m.pinned)) }) { Icon(if (m.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (m.pinned) "Відкріпити" else "Закріпити") }
                        IconButton({ vm.updateMemory(m.copy(status = if (disabled) "ACTIVE" else "DISABLED")) }) { Icon(if (disabled) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (disabled) "Увімкнути" else "Вимкнути") }
                        IconButton({ editing = m }) { Icon(Icons.Outlined.Edit, "Редагувати") }
                        IconButton({ vm.deleteMemory(m) }) { Icon(Icons.Outlined.Delete, "Видалити") }
                    }
                }
            }
        }
    }
    if (adding || editing != null) MemoryEditor(editing, dismiss = { adding = false; editing = null }) { content, type, certainty, importance ->
        val e = editing
        if (e == null) vm.addMemory(content, type, certainty) else vm.updateMemory(e.copy(content = content, type = type, certainty = certainty, importance = importance))
        adding = false
        editing = null
    }
    if (clearing) ConfirmDialog("Очистити пам’ять?", "Усі записи пам’яті цього персонажа буде видалено. Канон і стан не зміняться.", "Очистити", dismiss = { clearing = false }) { vm.clearMemory() }
}

@Composable
private fun MemoryEditor(existing: MemoryRecord?, dismiss: () -> Unit, save: (String, String, String, Int) -> Unit) {
    var content by remember { mutableStateOf(existing?.content.orEmpty()) }
    var type by remember { mutableStateOf(existing?.type ?: "USER_DEFINED") }
    var certainty by remember { mutableStateOf(existing?.certainty ?: "USER_DEFINED") }
    var importance by remember { mutableIntStateOf(existing?.importance ?: 4) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (existing == null) "Новий запис" else "Запис пам’яті") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(content, { content = it }, Modifier.fillMaxWidth(), minLines = 3)
                Chips(memoryTypes, type) { type = it }
                Chips(certainties, certainty) { certainty = it }
                Text("Важливість: $importance")
                Slider(importance.toFloat(), { importance = it.toInt() }, valueRange = 1f..5f, steps = 3)
            }
        },
        confirmButton = { TextButton({ save(content.trim(), type, certainty, importance) }, enabled = content.isNotBlank()) { Text("Зберегти") } },
        dismissButton = { TextButton(dismiss) { Text("Скасувати") } },
    )
}

@Composable
private fun VisualTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val refs by vm.references.collectAsStateWithLifecycle()
    val v = VisualIdentity.parse(c.visualIdentity)
    fun visual(next: VisualIdentity) = update(c.copy(visualIdentity = next.toJson().toString()))
    var newTags by remember { mutableStateOf(listOf(ReferenceTag.FACE)) }
    var replacing by remember { mutableStateOf<CharacterReference?>(null) }
    var editing by remember { mutableStateOf<CharacterReference?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        uris.forEach { vm.addReference(it, newTags) }
    }
    // Photos and text files (TXT, Markdown, PDF); the real type is checked from the bytes.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { vm.addReference(it, newTags, replacing) }
        replacing = null
    }
    val types = arrayOf("image/png", "image/jpeg", "image/webp", "text/plain", "text/markdown", "text/x-markdown", "application/pdf", "application/octet-stream")
    val photos = refs.filter { !it.isDocument }
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SectionLabel("Референси й файли", Modifier.padding(0.dp)) }
        item {
            Text(modifier = Modifier.listTextInset(), text = "Фото (JPG, PNG, WEBP) задають зовнішність — вони надсилаються моделям зображень і vision-моделям як зображення. Теги кажуть, що саме показує фото; обличчя, волосся й фігура мають пріоритет над одягом, позою, стилем і сценою. Порядок — вищі першими. Вимкнене фото не надсилається. Текстові файли (TXT, MD, PDF) — кілька окремих джерел контексту для чату (інструкції, канон/пам'ять, довідкові знання); роль файлу задає його пріоритет, коли розмова не вміщується в бюджет; вимкнений файл не надсилається.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(refs, key = { it.id }) { r ->
            var menu by remember { mutableStateOf(false) }
            var preview by remember(r.path) { mutableStateOf("") }
            if (r.isDocument) LaunchedEffect(r.path) { preview = vm.preview(r) }
            val index = photos.indexOfFirst { it.id == r.id }
            Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("character-reference")) {
                Row(Modifier.padding(10.dp).alpha(if (r.enabled) 1f else 0.55f), verticalAlignment = Alignment.CenterVertically) {
                    if (r.isDocument)
                        Box(Modifier.size(64.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                            Icon(if (r.mime == "application/pdf") Icons.Outlined.PictureAsPdf else Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    else AsyncImage(File(r.path), "Референс: " + r.tagList.joinToString { it.label }, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.name.ifBlank { File(r.path).name }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(dev.flak.ai.domain.character.CharacterReferenceStore.typeLabel(r), r.size.takeIf { it > 0 }?.let { dev.flak.ai.ui.chat.formatSize(it) }, if (r.isDocument) ContextFileRole.of(r.docRole).label else null).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!r.isDocument) {
                            Text(
                                r.tagList.joinToString(" · ") { it.label }.ifBlank { "Без тегів" } +
                                    (if (!r.enabled) " · вимкнено" else if (!r.inDefaultSet) " · не в наборі за замовчуванням" else ""),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (r.tagList.any { it.identity }) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("reference-tags"),
                            )
                            if (r.notes.isNotBlank()) Text(r.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else if (!r.enabled) {
                            Text("вимкнено", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (preview.isNotBlank()) Text(preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Switch(r.enabled, { vm.setReferenceEnabled(r, it) }, Modifier.semantics { contentDescription = "Використовувати ${r.name}" })
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Дії з файлом ${r.name}") }
                        dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                            if (!r.isDocument) {
                                DropdownMenuItem({ Text("Теги й нотатки") }, { menu = false; editing = r }, leadingIcon = { Icon(Icons.Outlined.Sell, null) })
                                if (index > 0) DropdownMenuItem({ Text("Вище") }, { menu = false; vm.moveReference(r, -1) }, leadingIcon = { Icon(Icons.Outlined.ArrowUpward, null) })
                                if (index in 0 until photos.lastIndex) DropdownMenuItem({ Text("Нижче") }, { menu = false; vm.moveReference(r, 1) }, leadingIcon = { Icon(Icons.Outlined.ArrowDownward, null) })
                                HorizontalDivider()
                            } else {
                                Text("Роль файлу", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                                ContextFileRole.entries.forEach { role ->
                                    DropdownMenuItem({ Text(role.label) }, { menu = false; vm.setReferenceRole(r, role) }, leadingIcon = { if (ContextFileRole.of(r.docRole) == role) Icon(Icons.Default.Check, null) })
                                }
                                HorizontalDivider()
                            }
                            DropdownMenuItem({ Text("Замінити") }, { menu = false; replacing = r; runCatching { filePicker.launch(types) } }, leadingIcon = { Icon(Icons.Outlined.SwapHoriz, null) })
                            dev.flak.ai.ui.components.FlakMenuDivider()
                            DropdownMenuItem({ Text("Видалити", color = MaterialTheme.colorScheme.error) }, { menu = false; vm.deleteReference(r) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                        }
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Додати фото")
                }
                OutlinedButton({ replacing = null; runCatching { filePicker.launch(types) } }) {
                    Icon(Icons.Outlined.NoteAdd, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Додати файли")
                }
            }
        }
        item { Text("Теги нового фото", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { TagChips(newTags) { newTags = it } }
        item { SectionLabel("Опис зовнішності", Modifier.padding(0.dp)) }
        item { Field("Обличчя", v.face, 2) { visual(v.copy(face = it)) } }
        item { Field("Фігура", v.body) { visual(v.copy(body = it)) } }
        item { Field("Волосся", v.hair) { visual(v.copy(hair = it)) } }
        item { Field("Очі", v.eyes) { visual(v.copy(eyes = it)) } }
        item { Field("Шкіра", v.skin) { visual(v.copy(skin = it)) } }
        item { Field("Особливі прикмети", v.features, 2) { visual(v.copy(features = it)) } }
        item { Field("Звичний одяг", v.defaultAppearance, 2) { visual(v.copy(defaultAppearance = it)) } }
        item { Field("Візуальний канон (незмінне)", v.visualCanon, 2) { visual(v.copy(visualCanon = it)) } }
        item { SectionLabel("Стиль фото", Modifier.padding(0.dp)) }
        item { Chips(listOf("RAW_PHONE" to "Фото з телефона", "NATURAL" to "Природне", "EDITORIAL" to "Редакційне", "CINEMATIC" to "Кіно", "ILLUSTRATION" to "Ілюстрація"), v.preferredStyle) { visual(v.copy(preferredStyle = it)) } }
    }
    editing?.let { r -> ReferenceEditor(r, dismiss = { editing = null }) { tags, notes, inDefault -> vm.editReference(r, tags, notes, inDefault); editing = null } }
}

/** Several tags per photo (e.g. Обличчя + Волосся). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagChips(selected: List<ReferenceTag>, onChange: (List<ReferenceTag>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReferenceTag.entries.forEach { t ->
            FilterChip(t in selected, { onChange(if (t in selected) selected - t else selected + t) }, { Text(t.label) }, modifier = Modifier.testTag("tag-${t.name}"))
        }
    }
}

@Composable
private fun ReferenceEditor(r: CharacterReference, dismiss: () -> Unit, save: (List<ReferenceTag>, String, Boolean) -> Unit) {
    var tags by remember(r.id) { mutableStateOf(r.tagList) }
    var notes by remember(r.id) { mutableStateOf(r.notes) }
    var inDefault by remember(r.id) { mutableStateOf(r.inDefaultSet) }
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("reference-editor")) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Референс", style = MaterialTheme.typography.titleLarge)
            Text("Що показує фото", style = MaterialTheme.typography.labelLarge)
            TagChips(tags) { tags = it }
            OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Нотатки (необов’язково)") }, minLines = 2)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)).clickable { inDefault = !inDefault }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(inDefault, { inDefault = it })
                Text("У наборі за замовчуванням (для чатів без власного вибору)", style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(dismiss) { Text("Скасувати") }
                TextButton({ save(tags, notes, inDefault) }) { Text("Зберегти") }
            }
        }
    }
}

@Composable
private fun PhotoTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    val cfg = remember(c.photoConfig) { runCatching { JSONObject(c.photoConfig.ifBlank { "{}" }) }.getOrDefault(JSONObject()) }
    fun config(key: String, value: Any) = update(c.copy(photoConfig = JSONObject(cfg.toString()).put(key, value).toString()))
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(modifier = Modifier.listTextInset(), text = "Персонаж може надсилати фото, коли ви просите, або з власної ініціативи — у межах цих лімітів (вони захищають від спаму й витрат, а не обмежують зміст).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Chips(listOf("OFF" to "Лише на прохання", "RARE" to "Рідко", "NATURAL" to "Природно", "FREQUENT" to "Часто", "CUSTOM" to "Власні"), c.photoAutonomy) { update(c.copy(photoAutonomy = it)) }
        }
        val policy = PhotoPolicy.of(c)
        item { Text(modifier = Modifier.listTextInset(), text = "Інтервал ≥ ${policy.minIntervalMinutes} хв · до ${policy.maxPerConversation} фото за чат · ${if (policy.allowSpontaneous) "може ініціювати" else "лише за запитом"}", style = MaterialTheme.typography.bodySmall) }
        if (PhotoAutonomy.of(c.photoAutonomy) == PhotoAutonomy.CUSTOM) {
            item {
                Column(Modifier.listTextInset()) {
                    Text("Мінімальний інтервал: ${cfg.optInt("minimumPhotoInterval", 30)} хв")
                    Slider(cfg.optInt("minimumPhotoInterval", 30).toFloat(), { config("minimumPhotoInterval", it.toInt()) }, valueRange = 0f..240f)
                    Text("Максимум за чат: ${cfg.optInt("maximumPhotosPerConversation", 5)}")
                    Slider(cfg.optInt("maximumPhotosPerConversation", 5).toFloat(), { config("maximumPhotosPerConversation", it.toInt()) }, valueRange = 1f..50f)
                }
            }
            listOf("allowSpontaneousPhotos" to "Власна ініціатива", "requireExplicitUserRequest" to "Лише за явним проханням", "allowSelfies" to "Селфі", "allowFullBodyPhotos" to "На повний зріст", "allowEnvironmentPhotos" to "Фото оточення", "allowOutfitPhotos" to "Фото образу").forEach { (k, l) ->
                item {
                    FlakSwitchRow(l, null, cfg.optBoolean(k, k != "requireExplicitUserRequest")) { config(k, it) }
                }
            }
        }
        item { SectionLabel("Якість", Modifier.padding(0.dp)) }
        item {
            FlakSwitchRow("Природні фото", "Фото виглядають як звичайні реальні знімки, а не постановочна AI-фотосесія.", c.naturalPhoto) { update(c.copy(naturalPhoto = it)) }
        }
        item { Chips(listOf("FAST" to "Швидко", "BALANCED" to "Збалансовано", "HIGH" to "Висока", "MAX" to "Максимум"), c.photoQuality) { update(c.copy(photoQuality = it)) } }
        item { SectionLabel("Історія фото", Modifier.padding(0.dp)) }
        if (photos.isEmpty()) item { Text("Фото ще не було", Modifier.listTextInset(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(photos, key = { it.imageId }) { ph ->
            var path by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(ph.imageId) { vm.imagePath(ph) { path = it } }
            Row(Modifier.listTextInset(), verticalAlignment = Alignment.CenterVertically) {
                path?.let { AsyncImage(File(it), ph.scene, contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail))) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${ph.photoType} · ${if (ph.initiatedBy == "character") "з ініціативи персонажа" else "на прохання"}", style = MaterialTheme.typography.labelLarge)
                    Text(listOf(ph.scene, ph.outfit, ph.location).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ph.created)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ vm.markAsCanon(ph) }) { Text("Як канон") }
            }
        }
    }
}

/** Per-character video: on/off, model, and only the parameters the selected model declares. */
@Composable
private fun VideoTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val available by vm.videoModels.collectAsStateWithLifecycle()
    val moduleEnabled by vm.videoModuleEnabled.collectAsStateWithLifecycle()
    val settings = remember(c.videoConfig) { CharacterVideoSettings.parse(c.videoConfig) }
    fun set(next: CharacterVideoSettings) = update(c.copy(videoConfig = next.toJson()))
    val selected = available.firstOrNull { it.ref == c.videoModel }
    fun options(key: String) = selected?.info?.raw?.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.opt(it).toString() } }.orEmpty()
    val durations = options("supported_durations").mapNotNull { it.toIntOrNull() }.filter { it > 0 }.distinct().sorted()
    val resolutions = options("supported_resolutions")
    val ratios = options("supported_aspect_ratios")
    var modelMenu by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.char_video_auto)
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text(stringResource(R.string.char_video_description), Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (!moduleEnabled) item { Text(stringResource(R.string.char_video_module_disabled), Modifier.listTextInset(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { ListItem(headlineContent = { Text(stringResource(R.string.char_video_enabled)) },
            trailingContent = { Switch(settings.enabled, { set(settings.copy(enabled = it)) }) }) }
        item { SectionLabel(stringResource(R.string.char_video_model), Modifier.padding(0.dp)) }
        item {
            Box(Modifier.listTextInset()) {
                OutlinedButton({ modelMenu = true }, Modifier.fillMaxWidth()) {
                    Text(selected?.displayName ?: stringResource(R.string.char_video_model_default), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                dev.flak.ai.ui.components.FlakDropdownMenu(modelMenu, { modelMenu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.char_video_model_default)) }, { modelMenu = false; update(c.copy(videoModel = "")) })
                    available.forEach { e ->
                        DropdownMenuItem({ Text("${e.displayName} · ${e.providerName}") }, { modelMenu = false; update(c.copy(videoModel = e.ref)) })
                    }
                }
            }
        }
        if (available.isEmpty()) item { Text(stringResource(R.string.char_video_no_models), Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else if (selected == null) item { Text(stringResource(R.string.char_video_model_pick_hint), Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (durations.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.char_video_duration), Modifier.padding(0.dp)) }
            item {
                Chips(listOf("" to stringResource(R.string.char_video_duration_shortest)) + durations.map { it.toString() to stringResource(R.string.char_video_seconds, it) },
                    settings.defaultDuration?.takeIf { it in durations }?.toString().orEmpty()) { v -> set(settings.copy(defaultDuration = v.toIntOrNull())) }
            }
        }
        if (resolutions.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.char_video_resolution), Modifier.padding(0.dp)) }
            item { Chips(listOf("" to auto) + resolutions.map { it to it }, settings.resolution?.takeIf { it in resolutions }.orEmpty()) { v -> set(settings.copy(resolution = v.ifBlank { null })) } }
        }
        if (ratios.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.char_video_aspect), Modifier.padding(0.dp)) }
            item { Chips(listOf("" to auto) + ratios.map { it to it }, settings.aspectRatio?.takeIf { it in ratios }.orEmpty()) { v -> set(settings.copy(aspectRatio = v.ifBlank { null })) } }
        }
        item { ListItem(headlineContent = { Text(stringResource(R.string.char_video_use_references)) },
            supportingContent = { Text(stringResource(R.string.char_video_use_references_hint)) },
            trailingContent = { Switch(settings.useReferences, { set(settings.copy(useReferences = it)) }) }) }
        item { ListItem(headlineContent = { Text(stringResource(R.string.char_video_autonomous)) },
            supportingContent = { Text(stringResource(if (CharacterMediaGuard.onRequestOnly(c)) R.string.char_video_autonomous_on_request else R.string.char_video_autonomous_hint)) },
            trailingContent = { Switch(settings.autonomous && !CharacterMediaGuard.onRequestOnly(c), { set(settings.copy(autonomous = it)) }, enabled = settings.enabled && !CharacterMediaGuard.onRequestOnly(c)) }) }
    }
}

@Composable
private fun StateTab(vm: CharacterDetailViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val loops by vm.loops.collectAsStateWithLifecycle()
    var resetting by remember { mutableStateOf(false) }
    var clearingStances by remember { mutableStateOf(false) }
    var raw by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<String?>(null) }
    val snapshot = state.snapshot()
    val relationship = Relationship.parse(state?.relationship ?: "{}")
    val scene = VisualScene.parse(state?.visualScene ?: "{}")
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Стан змінюється поступово через події розмови й повертається до базового з часом. Він окремий від канону і пам’яті.", Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            InfoCard(
                "Поточний стан",
                listOfNotNull(
                    "настрій: ${moodUa(snapshot.mood)}",
                    "енергія: ${levelUa(snapshot.energy)}",
                    "стрес: ${levelUa(snapshot.stress)}",
                    "роздратування: ${levelUa(snapshot.irritation)}".takeIf { snapshot.irritation > 0.35 },
                    "ентузіазм: ${levelUa(snapshot.enthusiasm)}",
                    "відкритість: ${levelUa(snapshot.openness)}",
                    snapshot.focus.takeIf { it.isNotBlank() }?.let { "фокус: $it" },
                ).joinToString(" · "),
            )
        }
        item {
            InfoCard(
                "Стосунки",
                listOfNotNull(
                    relationship.label.takeIf { it.isNotBlank() },
                    "знайомство: ${levelUa(relationship.familiarity)}",
                    "довіра: ${levelUa(relationship.trust)}",
                    "напруга: ${levelUa(relationship.tension)}".takeIf { relationship.tension > 0.3 },
                    "близькість: ${levelUa(relationship.closeness)}",
                ).joinToString(" · "),
            )
        }
        item { InfoCard("Сцена", listOf(scene.location, scene.clothing, scene.action).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Не визначено" }) }
        item {
            val s = state
            InfoCard(
                "Час",
                if (s == null || s.lastInteractionAt == 0L) "Ще не спілкувалися"
                else "Остання взаємодія: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastInteractionAt))}" + "\n" + android.text.format.DateUtils.getRelativeTimeSpanString(s.lastInteractionAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS),
            )
        }
        // The positions that travel in the character's requests ("Where … stands now"); faded ones are not shown.
        val stances = StanceBook.current(snapshot.stances, System.currentTimeMillis())
        item { SectionLabel("Позиції", Modifier.padding(0.dp)) }
        if (stances.isEmpty()) item { Text("Немає поточних позицій", Modifier.listTextInset(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(stances, key = { "stance-" + it.kind + it.topic }) { s ->
            ListItem(
                headlineContent = { Text("${s.topic}: ${s.position}") },
                supportingContent = { Text(stanceKindUa(s.kind) + (if (s.updated > 0) " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.updated)) else "")) },
            )
        }
        if (stances.isNotEmpty() || snapshot.stances.isNotEmpty())
            item { OutlinedButton({ clearingStances = true }, Modifier.listTextInset()) { Text("Очистити позиції") } }
        item { SectionLabel("Відкриті теми", Modifier.padding(0.dp)) }
        if (loops.isEmpty()) item { Text("Немає незавершених тем", Modifier.listTextInset(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(loops, key = { it.id }) { l ->
            ListItem(
                headlineContent = { Text(l.summary) },
                supportingContent = { Text("${l.type} · ${if (l.status == "OPEN") "відкрито" else if (l.status == "RESOLVED") "завершено" else "покинуто"}") },
                trailingContent = {
                    if (l.status == "OPEN") TextButton({ vm.setLoop(l, "RESOLVED") }) { Text("Завершити") } else TextButton({ vm.setLoop(l, "OPEN") }) { Text("Відкрити") }
                },
            )
        }
        item {
            Row(Modifier.listTextInset(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ resetting = true }) { Text("Скинути стан") }
                TextButton({ raw = !raw }) { Text(if (raw) "Сховати інспектор" else "Інспектор (JSON)") }
            }
            TextButton({ vm.preview { preview = it } }) { Text("Переглянути ефективний контекст") }
        }
        preview?.let { text -> item { SelectionContainerText(text) } }
        if (raw)
            item {
                SelectionContainerText(
                    JSONObject()
                        .put("state", JSONObject(state?.state ?: "{}"))
                        .put("relationship", JSONObject(state?.relationship ?: "{}"))
                        .put("visualScene", JSONObject(state?.visualScene ?: "{}"))
                        .put("lastUserMessageAt", state?.lastUserMessageAt ?: 0)
                        .put("lastCharacterMessageAt", state?.lastCharacterMessageAt ?: 0)
                        .toString(2)
                )
            }
    }
    if (clearingStances)
        ConfirmDialog(
            "Очистити позиції?",
            "Буде видалено поточні позиції персонажа: що він хоче, думає, відчуває, планує, і його межі. Пам’ять, підсумки розмов, профіль, канон, стосунки, настрій і чати не зміняться.",
            "Очистити",
            dismiss = { clearingStances = false },
        ) {
            clearingStances = false
            vm.clearStances()
        }
    if (resetting) ConfirmDialog("Скинути стан?", "Настрій, стосунки й сцена повернуться до базових значень. Пам’ять і канон не зміняться.", "Скинути", dismiss = { resetting = false }) { vm.resetState() }
}

private fun stanceKindUa(kind: StanceKind) =
    when (kind) {
        StanceKind.PREFERENCE -> "вподобання"
        StanceKind.STRONG_PREFERENCE -> "сильне вподобання"
        StanceKind.OPINION -> "думка"
        StanceKind.DESIRE -> "бажання"
        StanceKind.INTENTION -> "намір"
        StanceKind.DISCOMFORT -> "дискомфорт"
        StanceKind.UNCERTAINTY -> "вагання"
        StanceKind.BOUNDARY -> "межа"
    }

private fun levelUa(v: Double) =
    when {
        v < 0.2 -> "дуже низька"
        v < 0.4 -> "низька"
        v < 0.6 -> "помірна"
        v < 0.8 -> "висока"
        else -> "дуже висока"
    }

private fun moodUa(mood: String) =
    mapOf(
        "calm" to "спокійний", "happy" to "радісний", "sad" to "сумний", "tired" to "втомлений", "irritated" to "роздратований",
        "excited" to "піднесений", "anxious" to "тривожний", "focused" to "зосереджений", "playful" to "грайливий", "neutral" to "нейтральний",
    )[mood.lowercase()] ?: mood

@Composable
private fun SelectionContainerText(text: String) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)) {
            Text(text, Modifier.padding(12.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ChatsTab(vm: CharacterDetailViewModel, openChat: (Conversation) -> Unit, newChat: () -> Unit) {
    val chats by vm.chats.collectAsStateWithLifecycle()
    val newChatWithCharacterLabel = stringResource(R.string.chat_new_chat_with_character)
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { FilledTonalButton(newChat) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text(newChatWithCharacterLabel) } }
        if (chats.isEmpty()) item { Text("Чатів ще немає", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(chats, key = { it.id }) { c ->
            ListItem(
                headlineContent = { Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.updated))) },
                leadingContent = { Icon(if (c.pinned) Icons.Filled.PushPin else Icons.Outlined.ChatBubbleOutline, null) },
                modifier = Modifier.clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)).clickable { openChat(c) },
            )
        }
    }
}

@Composable
private fun PickRow(label: String, value: String, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(label) }, supportingContent = { Text(value) }, trailingContent = { Icon(Icons.Default.ChevronRight, null) }, modifier = Modifier.clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)).clickable(onClick = onClick))
}
