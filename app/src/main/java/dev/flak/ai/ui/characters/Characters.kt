@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.characters

import dev.flak.ai.ui.models.displayName
import dev.flak.ai.domain.readBounded
import androidx.compose.foundation.background
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.text.font.FontWeight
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
import kotlin.math.roundToInt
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
                val (c, fromText) = withTimeout(45_000) {
                    val (fileName, bytes) = withContext(Dispatchers.IO) {
                        val name = context.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                            val i = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (i >= 0 && cur.moveToFirst()) cur.getString(i) else null
                        } ?: uri.lastPathSegment.orEmpty()
                        name to (context.contentResolver.openInputStream(uri)?.use { it.readBounded(4_000_000) }
                            ?: error(AppLanguageSettings.text(context, R.string.char_import_read_failed)))
                    }
                    val parser = dev.flak.ai.domain.OfficeDocumentParser(context)
                    var parsed = false
                    owners.importCharacterFile(fileName, bytes) { n, b -> parsed = true; parser.parse(n, b) } to parsed
                }
                notices.post(AppLanguageSettings.text(context, if (fromText) R.string.char_import_from_text else R.string.char_import_done, c.name))
                done(c.id)
            } catch (_: TimeoutCancellationException) {
                notices.post(AppLanguageSettings.text(context, R.string.char_import_timeout))
            } catch (e: IllegalArgumentException) {
                notices.post(if (e.message?.startsWith("File exceeds") == true) AppLanguageSettings.text(context, R.string.char_import_too_large)
                    else if (e.message == "empty") AppLanguageSettings.text(context, R.string.char_import_empty)
                    else AppLanguageSettings.text(context, R.string.char_import_failed_detail, e.message.orEmpty()))
            } catch (e: org.json.JSONException) {
                // A damaged character file: said in words, not as the parser's message.
                notices.post(AppLanguageSettings.text(context, R.string.char_import_damaged))
            } catch (e: Exception) {
                notices.post(AppLanguageSettings.text(context, R.string.char_import_failed_detail, e.message.orEmpty()))
            } finally {
                importing.value = false
            }
        }
    }
}

@Composable
fun CharactersRoute(onBack: () -> Unit, open: (String) -> Unit, start: (String) -> Unit, continueChat: (String) -> Unit = start, vm: CharactersViewModel = hiltViewModel()) {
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
                IconButton({ importer.launch(arrayOf("application/json", "text/plain", "text/markdown", "application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "*/*")) }, enabled = !importing) { Icon(Icons.Outlined.FileOpen, stringResource(R.string.char_import_character)) }
            })
        },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.char_new_character)) }) },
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
                            BadgeRow(Modifier.padding(top = 6.dp)) {
                                projects.find { it.id == c.projectId }?.let { Badge("📁 ${it.name}") }
                                Badge(stringResource(if (c.fictionMode == "story") R.string.char_story_badge else R.string.char_realistic_badge))
                                if (PhotoAutonomy.of(c.photoAutonomy) != PhotoAutonomy.OFF) Badge("📷")
                            }
                        }
                        // A direct, visible action per character — starting a chat must not require
                        // opening the overflow menu or going through the character's own editor first.
                        // Her latest chat goes on (CHAT-03); «Новий чат» is in the menu.
                        IconButton({ continueChat(c.id) }, Modifier.testTag("character-continue-chat")) { Icon(Icons.Outlined.ChatBubbleOutline, stringResource(R.string.char_continue_chat_with, c.name)) }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.char_character_actions)) }
                            dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_new_chat), { menu = false; start(c.id) }, Icons.Outlined.Add, modifier = Modifier.testTag("character-new-chat"))
                                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_copy_settings), { menu = false; vm.duplicate(c.id, false) }, Icons.Outlined.ContentCopy)
                                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_full_copy), { menu = false; vm.duplicate(c.id, true) }, Icons.Outlined.FileCopy)
                                dev.flak.ai.ui.components.FlakMenuDivider()
                                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_delete), { menu = false; deleting = c }, Icons.Outlined.Delete, destructive = true)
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
    var nameNeeded by remember { mutableStateOf(false) }
    val nameFocus = remember { androidx.compose.ui.focus.FocusRequester() }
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
            OutlinedTextField(name, { name = it; if (it.isNotBlank()) nameNeeded = false }, Modifier.fillMaxWidth().focusRequester(nameFocus).testTag("character-name"),
                label = { Text(stringResource(R.string.char_name)) }, singleLine = true, isError = nameNeeded,
                supportingText = if (nameNeeded) { { Text(stringResource(R.string.char_name_needed)) } } else null)
            Text(stringResource(R.string.char_template_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Templates.characters.forEach { t ->
                ListItem(
                    headlineContent = { Text(templateTitle(t)) },
                    supportingContent = { Text(templateDescription(t)) },
                    leadingContent = { RadioButton(template == t, null) },
                    modifier = Modifier.clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)).selectable(template == t, role = Role.RadioButton) { template = t },
                )
            }
            if (projects.isNotEmpty())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(project == null, { project = null }, { Text(stringResource(R.string.char_no_project)) })
                    projects.forEach { p -> FilterChip(project == p.id, { project = p.id }, { Text(p.name) }) }
                }
            // Always active (the user, 2026-10-19: «зломана кнопка створити персонажа. була неактивна»): greyed out until a name was typed,
            // it said nothing about why. Without a name it points at the field instead.
            Button({
                if (name.isBlank()) { nameNeeded = true; runCatching { nameFocus.requestFocus() } } else create(template, name, project)
            }, Modifier.fillMaxWidth().testTag("character-create")) { Text(stringResource(R.string.char_create)) }
        }
    }
}

/** A template's name in the app's language; what it adds to the character is said plainly in [templateDescription]. */
@Composable
private fun templateTitle(t: Templates.CharacterTemplate): String = when (t.key) {
    "blank" -> stringResource(R.string.char_tpl_blank)
    "realistic" -> stringResource(R.string.char_tpl_realistic)
    "story" -> stringResource(R.string.char_tpl_story)
    else -> t.title
}

@Composable
private fun templateDescription(t: Templates.CharacterTemplate): String = when (t.key) {
    "blank" -> stringResource(R.string.char_tpl_blank_desc)
    "realistic" -> stringResource(R.string.char_tpl_realistic_desc)
    "story" -> stringResource(R.string.char_tpl_story_desc)
    else -> t.description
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
                listOf(false to stringResource(R.string.e9_character_keep_chats), true to stringResource(R.string.e9_character_delete_with_chats)).forEach { (value, label) ->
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
    /** Voice candidates, recent voices and «Прослухати» shared with the chat's «Аудіо». */
    private val speech: dev.flak.ai.domain.ChatSpeech,
    /** The text model a chat answers with, for the request preview (as ProactiveMessenger resolves it). */
    private val textModels: dev.flak.ai.domain.context.ModelResolver,
) : ViewModel() {
    val id: String = savedState["id"] ?: ""
    val character = characters.characterFlow(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val state = characters.stateFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val memories = memory.memories("CHARACTER", id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Memories that are FlaK's reading of the user's words rather than what was said
     * ([dev.flak.ai.domain.character.MemoryGrounding]): labelled so here as they are in the request.
     */
    val readings = memory.memories("CHARACTER", id).combine(characters.characterFlow(id)) { list, c -> list to c }.map { (list, c) ->
        val names = listOfNotNull(c?.name) + c?.let { dev.flak.ai.domain.character.MemoryGrounding.knownNames(it.instructions + "\n" + it.canon) }.orEmpty()
        val sources = list.mapNotNull { it.sourceMessageId?.takeIf { s -> !s.startsWith("consolidated:") } }.distinct()
            .chunked(500).flatMap { dao.messagesById(it) }.associate { it.id to it.text }
        list.filter { it.certainty != "USER_DEFINED" && it.type != "USER_DEFINED" && dev.flak.ai.domain.character.MemoryGrounding.isReading(it.content, sources[it.sourceMessageId], names) }
            .map { it.id }.toSet()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())
    val loops = characters.loopsFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val references = characters.referencesFlow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Whether an enabled photo of her shows a face — the one the photos take her face from (IdentitySet, IdentityImage.hasFace).
     * Yulia, 2026-10-19: the only photo on had no face, and every photo came with another woman's face.
     */
    private val identity = references.map { refs ->
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            dev.flak.ai.domain.character.IdentitySet.of(refs) { dev.flak.ai.domain.character.IdentityImage.hasFace(it.path) != false }
        }
    }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)
    val hasFacePhoto = identity.map { it.primaryFace != null }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /**
     * Her identity photos that are FlaK's own generated images, not real photos (IMG-49): the profile warns, nothing is changed.
     * Yulia, 2026-10-19: her only reference was an earlier generated selfie, and every photo copied its look.
     */
    val generatedReferences = identity.map { set ->
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            dev.flak.ai.domain.character.GeneratedReferences.among(set, dao.generatedImagePaths())
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val chats = dao.ownerChats(ConversationType.CHARACTER.name, id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val photos = MutableStateFlow<List<CharacterPhoto>>(emptyList())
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

    val voiceCatalogRefreshing = MutableStateFlow(false)
    val voiceCandidates = speech.candidates.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val voiceRecent = speech.recent.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val voicePreview = speech.preview.state

    fun setVoiceGlobal(enabled: Boolean) = viewModelScope.launch { preferences.set("characterVoiceEnabled", enabled.toString()) }
    fun voiceInfo(model: ModelEntity) = models.info(model)

    fun refreshVoiceCatalog() {
        if (voiceCatalogRefreshing.value) return
        voiceCatalogRefreshing.value = true
        viewModelScope.launch {
            try {
                dao.providers().first().forEach { provider ->
                    runCatching { models.refresh(provider) }.onFailure {
                        notices.post(AppLanguageSettings.text(context, R.string.e9_character_refresh_failed, provider.name, it.message ?: it.javaClass.simpleName))
                    }
                }
            } finally { voiceCatalogRefreshing.value = false }
        }
    }

    /** «Прослухати» a voice, with this character's voice profile and speed when the model takes them. */
    fun previewVoice(entry: dev.flak.ai.data.CatalogEntry, voice: VoiceOption, config: JSONObject) {
        if (!voiceModuleEnabled.value) return
        viewModelScope.launch {
            val info = models.info(entry.entity)
            speech.preview.toggle(entry, voice, CharacterVoiceSupport.instructions(config, info), CharacterVoiceSupport.speed(config, info))
                .onFailure { notices.post(AppLanguageSettings.text(context, R.string.e9_character_voice_preview_failed, it.message ?: it.javaClass.simpleName)) }
        }
    }

    fun stopPreview() = speech.preview.stop()

    /** The voice is part of the profile draft; it becomes «recent» for every voice picker. */
    fun rememberVoice(entry: dev.flak.ai.data.CatalogEntry, voice: VoiceOption) { viewModelScope.launch { speech.remember(entry, voice) } }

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
                catch (e: Exception) { notices.post(AppLanguageSettings.text(context, R.string.e9_character_avatar_save_failed, e.message ?: e.javaClass.simpleName)); return@launch }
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
            notices.post(if (instructionsChanged) AppLanguageSettings.text(context, R.string.e9_character_saved_instructions, old.instructionVersion + 1) else AppLanguageSettings.text(context, R.string.e9_character_saved))
            done(persisted)
        }

    fun prepareAvatar(uri: Uri, result: (String) -> Unit) = viewModelScope.launch {
        runCatching { CharacterAvatarStore.prepare(context, uri) }
            .onSuccess(result)
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else notices.post(it.message ?: AppLanguageSettings.text(context, R.string.e9_character_avatar_pick_failed)) }
    }

    fun prepareAvatarFromReference(ref: CharacterReference, result: (String) -> Unit) = viewModelScope.launch {
        runCatching { CharacterAvatarStore.prepareReference(context, File(ref.path)) }
            .onSuccess(result)
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else notices.post(it.message ?: AppLanguageSettings.text(context, R.string.e9_character_reference_unavailable)) }
    }

    fun addMemory(content: String, type: String, certainty: String, subject: String) =
        viewModelScope.launch { memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = id, type = type, certainty = certainty, subject = MemorySubject.of(subject).name, content = content.trim(), importance = 4)) }

    /**
     * Pinning or turning a memory off keeps its date: the request orders memories by it and reads the later
     * one as current, so a pinned old fact became «the newest». Only a change of what it says is a new date.
     */
    fun updateMemory(m: MemoryRecord, rewritten: Boolean = false) = viewModelScope.launch { memory.save(if (rewritten) m.copy(updated = System.currentTimeMillis()) else m) }

    fun deleteMemory(m: MemoryRecord) = viewModelScope.launch { memory.delete(m) }

    /**
     * "Preview effective character context": exactly what the assembler would send as system
     * context for the latest chat with this character (or a new one). No provider data involved.
     */
    fun preview(result: (String) -> Unit) =
        viewModelScope.launch {
            val character = characters.character(id) ?: return@launch
            // A never-opened character (or a chat with only the character's own greeting so far)
            // has no user turn to assemble a request around: ContextAssembler.assemble requires one
            // and throws otherwise, which used to crash this screen instead of just having nothing
            // to preview yet.
            val conversation = dao.ownerConversations(ConversationType.CHARACTER.name, id).maxByOrNull { it.updated }
            if (conversation == null || dao.recentHistory(conversation.id, 5000).none { it.role == "user" }) {
                result(AppLanguageSettings.text(context, R.string.e9_character_preview_needs_message))
                return@launch
            }
            val assembled =
                runCatching {
                    // The chat's own context settings and the text model it answers with: with the defaults the preview showed
                    // the last 40 messages and no summary, never the request a long chat actually sends (CTX-01).
                    val settings = dev.flak.ai.domain.ChatSettings.resolve(preferences.values.first(), conversation.config, canWeb = false)
                    val scope = resolver.resolve(conversation)
                    val text = textModels.text(scope)
                    assembler.assemble(scope, previewOptions(character).copy(strategy = settings.strategy, limit = settings.limit,
                        model = text?.model?.id ?: "preview",
                        modelContext = text?.model?.let { dev.flak.ai.domain.ModelInfo.parse(it.raw, it.image).context } ?: 0))
                }.getOrElse { e ->
                    result(AppLanguageSettings.text(context, R.string.e9_character_context_failed, e.message ?: e.javaClass.simpleName))
                    return@launch
                }
            result(
                buildString {
                    append(assembled.system.ifBlank { AppLanguageSettings.text(context, R.string.e9_character_no_system_context) })
                    append("\n\n— ").append(assembled.report.toJson().toString(2))
                }
            )
        }

    /**
     * An ordinary turn of this character, as the request is assembled: a media tool is offered only when the
     * character's own autonomy allows it (an image request adds the photo tool on that turn). With the defaults
     * the preview showed the photo-tool rules that an ordinary «only on request» turn never carries (4.1.0, Pixel 10).
     */
    private fun previewOptions(c: Character) = ContextAssembler.Options(model = "preview", offeredTools = buildSet {
        if (dev.flak.ai.domain.character.CharacterMediaGuard.allows(c, dev.flak.ai.domain.ToolRegistry.CHARACTER_IMAGE_TOOL, false)) add(dev.flak.ai.domain.ToolRegistry.CHARACTER_IMAGE_TOOL)
        if (dev.flak.ai.domain.character.CharacterMediaGuard.allows(c, dev.flak.ai.domain.ToolRegistry.CHARACTER_VIDEO_TOOL, false)) add(dev.flak.ai.domain.ToolRegistry.CHARACTER_VIDEO_TOOL)
    })

    fun consolidate() =
        viewModelScope.launch {
            val merged = continuity.consolidate("CHARACTER", id, threshold = 0)
            notices.post(if (merged == 0) AppLanguageSettings.text(context, R.string.e9_character_consolidate_none) else AppLanguageSettings.text(context, R.string.e9_character_consolidate_done, merged))
        }

    fun clearMemory() = viewModelScope.launch { continuity.clearMemory("CHARACTER", id); notices.post(AppLanguageSettings.text(context, R.string.e9_character_memory_cleared)) }

    fun resetState() = viewModelScope.launch { continuity.resetState(id); notices.post(AppLanguageSettings.text(context, R.string.e9_character_state_reset)) }

    fun clearStances() = viewModelScope.launch {
        val n = continuity.clearStances(id)
        notices.post(if (n == 0) AppLanguageSettings.text(context, R.string.e9_character_no_stances) else AppLanguageSettings.text(context, R.string.e9_character_stances_cleared, n))
    }

    fun editState(mood: String, levels: Map<String, Double>, relationship: Map<String, Double>) = viewModelScope.launch {
        continuity.editState(id, mood, levels, relationship)
        notices.post(AppLanguageSettings.text(context, R.string.char_state_saved))
    }

    fun removeStance(topic: String, position: String) = viewModelScope.launch { continuity.removeStance(id, topic, position) }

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
                                throw dev.flak.ai.domain.character.CharacterReferenceStore.Rejected(AppLanguageSettings.text(context, R.string.e9_character_file_too_large, name, dev.flak.ai.domain.character.CharacterReferenceStore.MAX_BYTES / 1024 / 1024))
                            }
                        Triple(name, bytes, context.contentResolver.getType(uri))
                    }
                val saved = referenceStore.add(id, name, bytes, declared, replacing = replacing, tags = tags)
                notices.post(if (replacing != null) AppLanguageSettings.text(context, R.string.e9_character_file_replaced, saved.name) else if (saved.isDocument) AppLanguageSettings.text(context, R.string.e9_character_file_added, saved.name) else AppLanguageSettings.text(context, R.string.e9_character_reference_added))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.post(if (e is dev.flak.ai.domain.character.CharacterReferenceStore.Rejected) e.message.orEmpty() else AppLanguageSettings.text(context, R.string.e9_character_file_add_failed, e.message ?: e.javaClass.simpleName))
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
            val image = dao.image(photo.imageId) ?: return@launch notices.post(AppLanguageSettings.text(context, R.string.e9_character_photo_file_missing))
            val copy =
                withContext(Dispatchers.IO) {
                    File(context.filesDir, "media/${uid()}-canon.${image.mime.substringAfter('/')}").also { File(image.path).copyTo(it) }
                }
            // Only by this explicit action does a generated photo become an identity reference.
            characters.references(id).filter { it.role == "PRIMARY" }.forEach { characters.save(it.copy(role = "OTHER")) }
            characters.references(id).forEach { characters.save(it.copy(sortOrder = it.sortOrder + 1)) }
            characters.save(CharacterReference(characterId = id, path = copy.absolutePath, mime = image.mime, role = "PRIMARY", tags = ReferenceTag.json(listOf(ReferenceTag.FACE, ReferenceTag.HAIR)), sortOrder = 0, name = "canon.${image.mime.substringAfter('/')}"))
            notices.post(AppLanguageSettings.text(context, R.string.e9_character_photo_became_canon))
        }

    fun imagePath(photo: CharacterPhoto, result: (String?) -> Unit) = viewModelScope.launch { result(dao.image(photo.imageId)?.path) }

    fun export(includeMemory: Boolean, result: (String) -> Unit) = viewModelScope.launch { result(owners.exportCharacter(id, includeMemory)) }

    fun delete(deleteChats: Boolean, done: () -> Unit) = viewModelScope.launch { owners.deleteCharacter(id, deleteChats); done() }
}

private val tabs = listOf(R.string.e9_character_tab_profile, R.string.agent_instructions, R.string.e9_character_canon, R.string.chat_settings_memory, R.string.e9_character_tab_appearance, R.string.char_photo, R.string.chat_mode_video, R.string.e9_character_tab_state, R.string.project_chats, R.string.char_voice)

@Composable
private fun VoiceTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val candidates by vm.voiceCandidates.collectAsStateWithLifecycle()
    val recent by vm.voiceRecent.collectAsStateWithLifecycle()
    val preview by vm.voicePreview.collectAsStateWithLifecycle()
    val global by vm.voiceGlobal.collectAsStateWithLifecycle()
    val moduleEnabled by vm.voiceModuleEnabled.collectAsStateWithLifecycle()
    val refreshing by vm.voiceCatalogRefreshing.collectAsStateWithLifecycle()
    val config = remember(c.voiceConfig) { runCatching { JSONObject(c.voiceConfig) }.getOrDefault(JSONObject()) }
    val modelRef = config.optString("providerId").takeIf { it.isNotBlank() }?.let { "$it|${config.optString("modelId")}" }
    val selected = candidates.firstOrNull { it.first.ref == modelRef }
    val voiceId = config.optString("voice")
    val voice = selected?.second?.firstOrNull { it.id == voiceId }
    var picking by remember { mutableStateOf(false) }
    fun setConfig(key: String, value: String) = update(c.copy(voiceConfig = JSONObject(c.voiceConfig).put(key, value).toString()))
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            val description = stringResource(R.string.char_voice_description)
            val moduleOff = stringResource(R.string.char_audio_module_disabled)
            SettingsGroup(stringResource(R.string.char_voice_label), footer = if (moduleEnabled) description else "$description\n$moduleOff") {
                SettingsSwitch(stringResource(R.string.char_enable_voice_messages), null, global, onChange = vm::setVoiceGlobal)
                SettingsSwitch(stringResource(R.string.char_voice_for_character), null, c.voiceEnabled) { update(c.copy(voiceEnabled = it)) }
                SettingsSwitch(stringResource(R.string.char_decide_voice_autonomously), stringResource(R.string.char_direct_voice_request_hint), c.autonomousVoice) { update(c.copy(autonomousVoice = it)) }
            }
        }
        // One row names the voice in use (voice · model · provider) and opens the voice list.
        item {
            SettingsGroup(footer = if (candidates.isEmpty()) stringResource(R.string.char_no_voice_models) else null) {
                SettingsRow(
                    voice?.label ?: stringResource(R.string.voice_picker_choose),
                    selected?.let { (entry, _) -> listOfNotNull(entry.displayName, entry.providerName).joinToString(" · ") },
                    icon = FlakIcons.audio,
                    modifier = Modifier.testTag("character-voice-picker"),
                ) { picking = true }
                // A saved voice the catalog no longer has is said, never replaced by another one.
                if (modelRef != null && voice == null)
                    SettingsNote(stringResource(R.string.char_select_available_voice), Modifier.testTag("character-voice-unavailable"), MaterialTheme.colorScheme.error)
                SettingsAction(stringResource(if (refreshing) R.string.e9_character_refreshing_catalog else R.string.e9_character_refresh_voice_models), FlakIcons.refreshGlyph, enabled = !refreshing, onClick = vm::refreshVoiceCatalog)
            }
        }
        if (selected != null) item {
            val info = selected.first.info
            val supportsInstructions = "instructions" in info.capabilities.parameters
            SettingsGroup {
                SettingsField {
                    OutlinedTextField(config.optString("profile"), { setConfig("profile", it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.char_voice_profile)) },
                        supportingText = { Text(stringResource(if (supportsInstructions) R.string.e9_character_voice_profile_hint else R.string.e9_character_voice_profile_unsupported)) })
                }
                SettingsField {
                    OutlinedTextField(config.optString("instructions"), { setConfig("instructions", it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.char_voice_instructions)) },
                        enabled = supportsInstructions, supportingText = { Text(stringResource(R.string.char_voice_instructions_hint)) })
                }
                if ("speed" in info.capabilities.parameters) {
                    val speed = config.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2f)
                    SettingsSlider(stringResource(R.string.char_speed_format, speed), speed, "", 0.5f..2f) { setConfig("speed", "%.2f".format(java.util.Locale.US, it)) }
                }
            }
        }
    }
    if (picking)
        dev.flak.ai.ui.chat.VoicePickerContent(
            title = stringResource(R.string.char_voice_label),
            selectedModel = modelRef,
            selectedVoice = voiceId,
            candidates = candidates,
            recent = recent,
            preview = preview,
            onPreview = if (moduleEnabled) { entry, option -> vm.previewVoice(entry, option, config) } else null,
            onPick = { entry, option ->
                if (entry != null && option != null) {
                    vm.rememberVoice(entry, option)
                    // Provider, model and voice change together; the voice profile text stays.
                    update(c.copy(voiceConfig = JSONObject(c.voiceConfig.ifBlank { "{}" }).put("providerId", entry.entity.providerId)
                        .put("modelId", entry.entity.id).put("voice", option.id).toString()))
                }
                vm.stopPreview()
                picking = false
            },
            dismiss = { vm.stopPreview(); picking = false },
        )
}

@Composable
fun CharacterDetailRoute(onBack: () -> Unit, openChat: (Conversation) -> Unit, newChat: (String) -> Unit, openProviders: () -> Unit, focusActions: Boolean = false, vm: CharacterDetailViewModel = hiltViewModel()) {
    val loaded by vm.character.collectAsStateWithLifecycle()
    val c0 = loaded
    val context = LocalContext.current
    val newChatLabel = stringResource(R.string.chat_new_chat)
    val characterLabel = stringResource(R.string.char_default_name)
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
        ConfirmDialog(stringResource(R.string.e9_character_discard_title), stringResource(R.string.e9_character_discard_body), stringResource(R.string.e9_character_discard_confirm), dismiss = { confirmDiscard = false }) { onBack() }
    Scaffold(
        topBar = {
            Column {
                ScreenTopBar(edit.name.ifBlank { characterLabel }, requestBack, subtitle = stringResource(R.string.e9_character_subtitle, c0.instructionVersion), actions = {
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
                        IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.e9_character_more)) }
                        dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                            dev.flak.ai.ui.components.FlakMenuItem(newChatLabel, { menu = false; newChat(c0.id) }, Icons.Outlined.ChatBubbleOutline)
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_export_no_memory), { menu = false; vm.export(false) { shareText(context, it, "${c0.name}.flak-character.json") } }, Icons.Outlined.IosShare)
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_export_with_memory), { menu = false; vm.export(true) { shareText(context, it, "${c0.name}.flak-character.json") } }, Icons.Outlined.IosShare)
                            dev.flak.ai.ui.components.FlakMenuDivider()
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_delete), { menu = false; deleting = true }, Icons.Outlined.Delete, destructive = true)
                        }
                    }
                })
                PrimaryScrollableTabRow(selectedTabIndex = pager.currentPage, edgePadding = 12.dp) {
                    tabs.forEachIndexed { i, t -> Tab(pager.currentPage == i, { tabScope.launch { pager.animateScrollToPage(i) } }, text = { Text(stringResource(t)) }) }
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
    if (deleting) DeleteOwnerDialog(stringResource(R.string.e9_character_delete_title, c0.name), stringResource(R.string.char_delete_content), dismiss = { deleting = false }) { chats -> vm.delete(chats, onBack) }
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
    SettingsRow(stringResource(R.string.char_learning_view), pluralStringResource(R.plurals.char_learning_count, knowledge.size, knowledge.size), modifier = Modifier.testTag("learned-knowledge")) { open = true }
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
                                // Learned in a shared chat: the room and who she learned it from, no web host (ROOM-05).
                                val source = if (k.sourceUrl.startsWith(dev.flak.ai.domain.context.CharacterKnowledgeContextProvider.ROOM_SOURCE))
                                    stringResource(R.string.char_learning_room_source, k.sourceTitle)
                                else dev.flak.ai.domain.character.WebLearningRules.host(k.sourceUrl)
                                Text(stringResource(R.string.char_learning_meta, source, date, (k.confidence * 100).toInt()),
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
private fun ProfileTab(c: Character, vm: CharacterDetailViewModel, openProviders: () -> Unit, focusActions: Boolean = false, update: (Character) -> Unit) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    val references by vm.references.collectAsStateWithLifecycle()
    var choosingReference by remember { mutableStateOf(false) }
    val photoLabel = stringResource(R.string.char_photo)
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
                        headlineContent = { Text(ref.name.ifBlank { photoLabel }) },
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
    // As it is sent: FlaK's template defaults follow the current template (CharacterTemplateText).
    val p = CharacterProfile.parse(c.profile).effective()
    fun profile(next: CharacterProfile) = update(c.copy(profile = next.toJson().toString()))
    var picking by remember { mutableStateOf<ModelSlot?>(null) }
    val list = rememberLazyListState()
    // The «Реальні дії на пристрої» group (item 4 below).
    LaunchedEffect(focusActions) { if (focusActions) list.requestScrollToItem(4) }
    // SettingsKit, like every settings sub-screen: a group per topic, fields inside the card,
    // single choices as radio rows (the chips ran off the screen edge).
    LazyColumn(state = list, contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SettingsGroup {
                SettingsField {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CharacterAvatar(c, 48.dp)
                        Spacer(Modifier.width(12.dp))
                        OutlinedTextField(c.name, { update(c.copy(name = it)) }, Modifier.weight(1f), label = { Text(stringResource(R.string.char_name)) }, singleLine = true)
                    }
                }
                SettingsAction(stringResource(R.string.char_photo), FlakIcons.gallery) { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                SettingsAction(stringResource(R.string.char_file), FlakIcons.files) { filePicker.launch(arrayOf("image/*")) }
                if (references.any { !it.isDocument }) SettingsAction(stringResource(R.string.char_from_reference), FlakIcons.person) { choosingReference = true }
                if (c.avatar.isNotBlank()) SettingsAction(stringResource(R.string.char_remove), FlakIcons.trash, destructive = true) { update(c.copy(avatar = "")) }
                if (CharacterAvatarStore.path(c.avatar) == null) SettingsField {
                    OutlinedTextField(c.avatar, { update(c.copy(avatar = it.take(2))) }, Modifier.width(120.dp), label = { Text(stringResource(R.string.char_emoji), maxLines = 1) }, singleLine = true)
                }
                SettingsField { Field(stringResource(R.string.char_short_description), c.description) { update(c.copy(description = it)) } }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.char_personality)) {
                SettingsField { Field(stringResource(R.string.char_who_is_this), p.identity, 2) { profile(p.copy(identity = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_temperament), p.personality, 2) { profile(p.copy(personality = it)) } }
                // FlaK's default style goes to the model as written (English); the hint says what it is in the app's language.
                SettingsField { Field(stringResource(R.string.e9_character_communication_style), p.communicationStyle, 2,
                    stringResource(R.string.e9_character_default_style_hint).takeIf { dev.flak.ai.domain.character.CharacterTemplateText.isDefaultStyle(p.communicationStyle) }) { profile(p.copy(communicationStyle = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_dialogue_examples), p.dialogueExamples, 4,
                    stringResource(R.string.e9_character_dialogue_examples_hint)) { profile(p.copy(dialogueExamples = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_values), p.values, 2) { profile(p.copy(values = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_likes), p.likes, 2) { profile(p.copy(likes = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_dislikes), p.dislikes, 2, stringResource(R.string.e9_character_dislikes_hint)) { profile(p.copy(dislikes = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_goals), p.goals, 2) { profile(p.copy(goals = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_behavior_rules), p.behaviorRules, 2,
                    stringResource(R.string.e9_character_default_will_hint).takeIf { dev.flak.ai.domain.character.CharacterTemplateText.isDefaultBehavior(p.behaviorRules) }) { profile(p.copy(behaviorRules = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_boundaries), p.boundaries, 2) { profile(p.copy(boundaries = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_initiative), p.initiative, 2) { profile(p.copy(initiative = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_state_behavior), p.stateBehavior, 2) { profile(p.copy(stateBehavior = it)) } }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.e9_character_relationships)) {
                SettingsSwitch(stringResource(R.string.e9_character_track_relationships), null, c.relationshipEnabled) { update(c.copy(relationshipEnabled = it)) }
                RelationshipChoice(p.relationshipLabel) { profile(p.copy(relationshipLabel = it)) }
                SettingsField { Field(stringResource(R.string.e9_character_relationship_rules), p.relationshipRules, 2) { profile(p.copy(relationshipRules = it)) } }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsGroup(stringResource(R.string.e9_character_mode_autonomy)) {
                    Column(Modifier.selectableGroup()) {
                        // What each mode adds to the request, said where it is chosen: it is FlaK's one line, not a hidden rule.
                        listOf(Triple("realistic", stringResource(R.string.char_realistic_badge), stringResource(R.string.char_mode_realistic_hint)),
                            Triple("story", stringResource(R.string.e9_character_mode_story), stringResource(R.string.char_mode_story_hint))).forEach { (v, l, hint) ->
                            SettingsRadio(l, hint, selected = c.fictionMode == v) { update(c.copy(fictionMode = v)) }
                        }
                    }
                }
                val autonomyLabels = mapOf("LOW" to stringResource(R.string.e9_character_autonomy_low), "NORMAL" to stringResource(R.string.e9_character_autonomy_normal), "HIGH" to stringResource(R.string.e9_character_high), "CUSTOM" to stringResource(R.string.e9_character_autonomy_custom))
                SettingsGroup(stringResource(R.string.char_autonomy_group)) {
                    Column(Modifier.selectableGroup()) {
                        Autonomy.entries.forEach { a -> SettingsRadio(autonomyLabels[a.name]!!, selected = c.autonomy == a.name) { update(c.copy(autonomy = a.name)) } }
                    }
                }
            }
        }
        item {
            val autonomy = runCatching { JSONObject(c.autonomyConfig.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            val groups = autonomy.optJSONArray("androidTools")?.let { arr -> dev.flak.ai.domain.android.ActionGroup.parse((0 until arr.length()).map { arr.getString(it) }) } ?: emptySet()
            SettingsGroup(stringResource(R.string.e9_character_real_device_actions), footer = stringResource(R.string.e9_character_real_actions_hint)) {
                dev.flak.ai.ui.settings.ActionGroupsEditor(groups, vm.deviceTools) { next ->
                    update(c.copy(autonomyConfig = autonomy.apply { if (next.isEmpty()) remove("androidTools") else put("androidTools", org.json.JSONArray(next.map { it.name })) }.toString()))
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.settings_section_models)) {
                SettingsRow(stringResource(R.string.e9_character_text_model), dev.flak.ai.ui.models.modelRefLabel(c.textModel, stringResource(R.string.e9_character_model_inherit))) { picking = ModelSlot.TEXT }
                SettingsRow(stringResource(R.string.chat_image_model), dev.flak.ai.ui.models.modelRefLabel(c.imageModel, stringResource(R.string.e9_character_model_inherit))) { picking = ModelSlot.IMAGE }
                if (c.textModel.isNotBlank() || c.imageModel.isNotBlank()) SettingsAction(stringResource(R.string.e9_character_reset_models), FlakIcons.refreshGlyph) { update(c.copy(textModel = "", imageModel = "")) }
            }
        }
        // The character's own reasoning default (ChatSettings.reasoningFor): a chat's own choice still comes first.
        item {
            SettingsGroup(stringResource(R.string.char_reasoning), footer = stringResource(R.string.char_reasoning_hint)) {
                Column(Modifier.selectableGroup()) {
                    listOf(
                        "" to stringResource(R.string.char_reasoning_inherit),
                        dev.flak.ai.domain.REASONING_AS_MODEL to stringResource(R.string.chat_settings_as_model),
                        "none" to stringResource(R.string.chat_disabled),
                        "low" to dev.flak.ai.ui.chat.chatEffortLabel("low"),
                        "high" to dev.flak.ai.ui.chat.chatEffortLabel("high"),
                    ).forEach { (v, l) -> SettingsRadio(l, selected = c.textReasoning == v) { update(c.copy(textReasoning = v)) } }
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.e9_character_internet_access)) {
                SettingsSwitch(stringResource(R.string.char_web_search_label), stringResource(R.string.char_web_search_hint), c.webSearch) { update(c.copy(webSearch = it)) }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.char_assistant_section)) {
                SettingsSwitch(stringResource(R.string.char_assistant_label), stringResource(R.string.char_assistant_hint), c.assistantMode) { update(c.copy(assistantMode = it)) }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.char_adult_section)) {
                SettingsSwitch(stringResource(R.string.char_adult_label), stringResource(R.string.char_adult_hint), c.adultWords) { update(c.copy(adultWords = it)) }
            }
        }
        item {
            val knowledge by vm.knowledge.collectAsStateWithLifecycle()
            SettingsGroup(stringResource(R.string.char_learning_section)) {
                SettingsSwitch(stringResource(R.string.char_learning_label), stringResource(R.string.char_learning_hint), c.webLearning) { update(c.copy(webLearning = it)) }
                LearnedKnowledgeRow(knowledge, vm::deleteKnowledge, vm::clearKnowledge)
            }
        }
        item {
            SettingsGroup(stringResource(R.string.chat_project)) {
                Column(Modifier.selectableGroup()) {
                    SettingsRadio(stringResource(R.string.char_no_project), selected = c.projectId == null) { update(c.copy(projectId = null)) }
                    projects.forEach { pr -> SettingsRadio(pr.name, selected = c.projectId == pr.id) { update(c.copy(projectId = pr.id)) } }
                }
                if (c.projectId != null)
                    SettingsSwitch(stringResource(R.string.e9_character_use_project_context), stringResource(R.string.e9_character_use_project_context_hint), p.useProjectContext) { profile(p.copy(useProjectContext = it)) }
            }
        }
        item {
            val q = runCatching { JSONObject(c.quality.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            SettingsGroup(stringResource(R.string.e9_character_quality_checks)) {
                SettingsSwitch(stringResource(R.string.e9_character_flag_deviations), stringResource(R.string.e9_character_flag_deviations_hint), q.optBoolean("enabled", true)) { update(c.copy(quality = q.put("enabled", it).toString())) }
            }
        }
    }
    picking?.let { slot ->
        val models: ModelsViewModel = hiltViewModel()
        ModelPickerSheet(models, slot, onPicked = { e -> update(if (slot == ModelSlot.TEXT) c.copy(textModel = e.ref) else c.copy(imageModel = e.ref)) },
            selectedRef = if (slot == ModelSlot.TEXT) c.textModel else c.imageModel, onManageProviders = { picking = null; openProviders() }) { picking = null }
    }
}

@Composable
private fun InstructionsTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val sections = remember(c.instructionSections) { CharacterInstructions.sections(c) }
    val conflicts = remember(c) { CharacterInstructions.conflicts(c) }
    val references by vm.references.collectAsStateWithLifecycle()
    val documentCount = remember(references) { references.count { it.isDocument } }
    val advanced = c.instructionMode == "advanced"
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SettingsGroup(stringResource(R.string.char_instructions_mode), footer = stringResource(R.string.e9_character_instructions_hint)) {
                Column(Modifier.selectableGroup()) {
                    SettingsRadio(stringResource(R.string.e9_character_mode_simple), selected = !advanced) { update(c.copy(instructionMode = "simple")) }
                    SettingsRadio(stringResource(R.string.e9_character_mode_advanced), selected = advanced) { update(c.copy(instructionMode = "advanced")) }
                }
            }
        }
        if (conflicts.isNotEmpty())
            item {
                SettingsGroup(stringResource(R.string.e9_character_possible_conflicts)) {
                    conflicts.take(5).forEach { SettingsNote(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        if (advanced)
            item {
                SettingsGroup(stringResource(R.string.char_instruction_sections)) {
                    CharacterInstructions.sectionOrder.forEach { (key, title) ->
                        SettingsField {
                            Field(characterSectionTitle(key, title), sections[key].orEmpty(), 2) { text ->
                                val next = JSONObject(c.instructionSections.ifBlank { "{}" })
                                if (text.isBlank()) next.remove(key) else next.put(key, text)
                                update(c.copy(instructionSections = next.toString()))
                            }
                        }
                    }
                }
            }
        item {
            // "Імпортувати текст" pastes a file's TEXT into this field (edited like anything typed
            // here — one more thing to keep in sync by hand). "Додати файли" is a DIFFERENT action: the
            // file itself becomes a persistent, per-character attachment (CharacterReferenceStore,
            // the same mechanism appearance/photo references already use) that survives on its own,
            // reaches the model through the normal file/context pipeline (role-budgeted, never pasted
            // whole into CHARACTER_INSTRUCTIONS) and is managed on the "Зовнішність" tab.
            val importFile = dev.flak.ai.ui.components.rememberInstructionFileImporter { update(c.copy(instructions = it)) }
            val attachLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                uris.forEach { vm.addReference(it, emptyList()) }
            }
            val footer = listOfNotNull(
                documentCount.takeIf { it > 0 }?.let { stringResource(R.string.e9_character_attached_files, it) },
                stringResource(R.string.e9_character_last_change, DateFormat.getDateTimeInstance().format(Date(c.instructionsUpdated)), c.instructionVersion),
            ).joinToString("\n")
            SettingsGroup(footer = footer) {
                SettingsField { Field(stringResource(if (advanced) R.string.e9_character_additional_instructions else R.string.e9_character_custom_instructions), c.instructions, 8) { update(c.copy(instructions = it)) } }
                SettingsAction(stringResource(R.string.e9_character_add_files), FlakIcons.attach) { attachLauncher.launch(arrayOf("*/*")) }
                SettingsAction(stringResource(R.string.e9_character_import_text), FlakIcons.upload, onClick = importFile)
            }
        }
    }
}

/** The UI name of an instruction section; the English title stays the section's heading in the model's context. */
@Composable
private fun characterSectionTitle(key: String, fallback: String): String = when (key) {
    "CORE_IDENTITY" -> stringResource(R.string.char_sec_core_identity)
    "PERSONALITY" -> stringResource(R.string.char_personality)
    "BEHAVIOR" -> stringResource(R.string.char_sec_behavior)
    "COMMUNICATION_STYLE" -> stringResource(R.string.e9_character_communication_style)
    "VALUES" -> stringResource(R.string.e9_character_values)
    "PREFERENCES" -> stringResource(R.string.char_sec_preferences)
    "DISLIKES" -> stringResource(R.string.e9_character_dislikes)
    "BOUNDARIES" -> stringResource(R.string.e9_character_boundaries)
    "INITIATIVE" -> stringResource(R.string.e9_character_initiative)
    "RELATIONSHIP_BEHAVIOR" -> stringResource(R.string.char_sec_relationship)
    "MEMORY_BEHAVIOR" -> stringResource(R.string.agent_sec_memory_behavior)
    "TEMPORAL_CONTINUITY" -> stringResource(R.string.char_sec_time)
    "PHOTO_BEHAVIOR" -> stringResource(R.string.char_sec_photo)
    "VISUAL_IDENTITY" -> stringResource(R.string.e9_character_tab_appearance)
    "IMAGE_STYLE" -> stringResource(R.string.char_sec_image_style)
    "IMAGE_RULES" -> stringResource(R.string.char_sec_image_rules)
    "ADDITIONAL" -> stringResource(R.string.char_sec_additional)
    else -> fallback
}

@Composable
private fun CanonTab(c: Character, update: (Character) -> Unit) {
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SettingsGroup(footer = stringResource(R.string.e9_character_canon_hint)) {
                SettingsField { Field(stringResource(R.string.e9_character_canon), c.canon, 12) { update(c.copy(canon = it)) } }
            }
        }
    }
}


@Composable
private fun MemoryTab(vm: CharacterDetailViewModel, c: Character, update: (Character) -> Unit) {
    val memories by vm.memories.collectAsStateWithLifecycle()
    val readings by vm.readings.collectAsStateWithLifecycle()
    val subjectLabels = mapOf(
        MemorySubject.USER.name to stringResource(R.string.memory_subject_user),
        MemorySubject.OWNER.name to stringResource(R.string.memory_subject_owner, c.name),
        MemorySubject.BOTH.name to stringResource(R.string.memory_subject_both, c.name),
        MemorySubject.OTHER.name to stringResource(R.string.memory_subject_other),
        MemorySubject.UNKNOWN.name to stringResource(R.string.memory_subject_unknown),
    )
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryRecord?>(null) }
    var adding by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val shown = remember(memories, query) { if (query.isBlank()) memories else memories.filter { it.content.contains(query, true) } }
    val mode = MemoryMode.of(c.memoryMode)
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            // "Across this Character's chats" (section 26): this memory is scoped to the Character
            // itself (characterId), so ON already means shared across ALL of this persona's own
            // chats — never any other persona's — and OFF only stops that sharing; the persona's own
            // canon/profile/instructions stay available regardless (a separate, non-memory context part).
            SettingsGroup(
                stringResource(R.string.chat_settings_memory),
                footer = stringResource(
                    when (mode) {
                        MemoryMode.AUTOMATIC -> R.string.e9_character_memory_auto_hint
                        MemoryMode.MANUAL -> R.string.e9_character_memory_manual_hint
                        MemoryMode.OFF -> R.string.e9_character_memory_off_hint
                    }
                ),
            ) {
                Column(Modifier.selectableGroup()) {
                    listOf(MemoryMode.AUTOMATIC to R.string.char_auto, MemoryMode.MANUAL to R.string.e9_character_memory_manual_only, MemoryMode.OFF to R.string.char_disabled).forEach { (m, label) ->
                        SettingsRadio(stringResource(label), selected = mode == m) { update(c.copy(memoryMode = m.name)) }
                    }
                }
            }
        }
        item {
            SettingsGroup {
                SettingsField {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.e9_character_memory_search)) },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, shape = CircleShape)
                }
                SettingsAction(stringResource(R.string.settings_add), FlakIcons.add) { adding = true }
                if (memories.count { it.status == "ACTIVE" } > 1) SettingsAction(stringResource(R.string.e9_character_merge_similar), FlakIcons.memory) { vm.consolidate() }
                if (memories.isNotEmpty()) SettingsAction(stringResource(R.string.char_clear_all), FlakIcons.trash, destructive = true) { clearing = true }
            }
        }
        item { SettingsLabel(stringResource(R.string.char_memory_records)) }
        if (shown.isEmpty()) item { SettingsGroup { SettingsNote(stringResource(if (memories.isEmpty()) R.string.e9_character_memory_empty else R.string.search_empty_title)) } }
        items(shown, key = { it.id }) { m ->
            MemoryRecordCard(m, reading = m.id in readings, subjectLabel = subjectLabels[MemorySubject.of(m.subject).name] ?: stringResource(R.string.memory_subject_unknown), modifier = Modifier.animateItem(),
                pin = { vm.updateMemory(m.copy(pinned = !m.pinned)) },
                toggle = { vm.updateMemory(m.copy(status = if (m.status != "ACTIVE") "ACTIVE" else "DISABLED")) },
                edit = { editing = m }, delete = { vm.deleteMemory(m) })
        }
    }
    if (adding || editing != null) MemoryEditor(editing, c.name, dismiss = { adding = false; editing = null }) { content, type, certainty, subject, importance ->
        val e = editing
        if (e == null) vm.addMemory(content, type, certainty, subject) else vm.updateMemory(e.copy(content = content, type = type, certainty = certainty, subject = MemorySubject.of(subject).name, importance = importance), rewritten = e.content != content)
        adding = false
        editing = null
    }
    if (clearing) ConfirmDialog(stringResource(R.string.e9_character_clear_memory_title),
        stringResource(R.string.e9_character_clear_memory_body, memories.count { it.status == "ACTIVE" }), stringResource(R.string.char_clear), dismiss = { clearing = false }) { vm.clearMemory() }
}

/**
 * One memory record: its text, its badges wrapping onto as many lines as they need, and its actions in one row
 * under them. The badges sat in a scrolled row beside four action buttons, and on a phone the last ones were cut
 * off at the card's edge; tinted badges drew one colour pair's text on another pair's background.
 */
@Composable
internal fun MemoryRecordCard(m: MemoryRecord, reading: Boolean, subjectLabel: String, pin: () -> Unit, toggle: () -> Unit, edit: () -> Unit, delete: () -> Unit, modifier: Modifier = Modifier) {
    val disabled = m.status != "ACTIVE"
    val textEnd = SettingsKit.TextEdge - SettingsKit.RowOuter
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth().testTag("memory-card-${m.id}")) {
        Column(Modifier.padding(start = SettingsKit.TextEdge, top = dev.flak.ai.ui.theme.Tokens.Spacing.md, end = SettingsKit.RowOuter, bottom = SettingsKit.RowOuter),
            verticalArrangement = Arrangement.spacedBy(dev.flak.ai.ui.theme.Tokens.Spacing.sm)) {
            Text(m.content, Modifier.padding(end = textEnd), style = MaterialTheme.typography.bodyMedium,
                color = if (disabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            BadgeRow(Modifier.padding(end = textEnd).testTag("memory-badges-${m.id}")) {
                memoryBadges(m, reading, subjectLabel).forEach { (text, tone) -> Badge(text, tone, Modifier.testTag("memory-badge")) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                IconButton(pin) { Icon(if (m.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, stringResource(if (m.pinned) R.string.chat_unpin else R.string.chat_pin), Modifier.size(SettingsKit.IconSize)) }
                IconButton(toggle) { Icon(if (disabled) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, stringResource(if (disabled) R.string.char_enable else R.string.char_disable), Modifier.size(SettingsKit.IconSize)) }
                IconButton(edit) { Icon(Icons.Outlined.Edit, stringResource(R.string.char_edit), Modifier.size(SettingsKit.IconSize)) }
                IconButton(delete) { Icon(Icons.Outlined.Delete, stringResource(R.string.char_delete), Modifier.size(SettingsKit.IconSize), tint = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** A record's badges: kind, FlaK's reading, certainty, importance, origin and status, each in its tone. */
@Composable
private fun memoryBadges(m: MemoryRecord, reading: Boolean, subjectLabel: String): List<Pair<String, BadgeTone>> = buildList {
    add((memoryTypeRes(m.type)?.let { stringResource(it) } ?: m.type) to BadgeTone.NEUTRAL)
    add(subjectLabel to BadgeTone.NEUTRAL)
    if (reading) add(stringResource(R.string.e9_character_cert_reading) to BadgeTone.ACCENT)
    // A story event stays marked as one next to the reading.
    if (!reading || m.certainty == "FICTIONAL")
        add((memoryCertaintyRes(m.certainty)?.let { stringResource(it) } ?: m.certainty) to if (m.certainty == "INFERENCE" || m.certainty == "FICTIONAL") BadgeTone.ACCENT else BadgeTone.NEUTRAL)
    add("★".repeat(m.importance.coerceIn(1, 5)) to BadgeTone.MUTED)
    if (m.sourceConversationId != null) add(stringResource(R.string.e9_character_from_chat) to BadgeTone.MUTED)
    if (m.status == "CONSOLIDATED") add(stringResource(R.string.e9_character_merged) to BadgeTone.MUTED)
    // A newer fact replaced it (CTX-04): kept for the user to see, never sent to the model.
    else if (m.status == "SUPERSEDED") add(stringResource(R.string.e9_character_superseded) to BadgeTone.MUTED)
    else if (m.status != "ACTIVE") add(stringResource(R.string.e9_character_disabled_lower) to BadgeTone.MUTED)
}

@Composable
private fun MemoryEditor(existing: MemoryRecord?, ownerName: String, dismiss: () -> Unit, save: (String, String, String, String, Int) -> Unit) {
    var content by remember { mutableStateOf(existing?.content.orEmpty()) }
    var type by remember { mutableStateOf(existing?.type ?: "USER_DEFINED") }
    var certainty by remember { mutableStateOf(existing?.certainty ?: "USER_DEFINED") }
    var subject by remember { mutableStateOf(MemorySubject.of(existing?.subject).name) }
    var importance by remember { mutableIntStateOf(existing?.importance ?: 4) }
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("memory-editor")) {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (existing == null) R.string.e9_character_new_record else R.string.e9_character_memory_record), Modifier.padding(start = SettingsKit.TextEdge), style = MaterialTheme.typography.titleLarge)
            SettingsGroup { SettingsField { OutlinedTextField(content, { content = it }, Modifier.fillMaxWidth(), minLines = 3) } }
            SettingsGroup(stringResource(R.string.char_memory_type)) {
                Column(Modifier.selectableGroup()) { memoryTypeLabels.forEach { (key, label) -> SettingsRadio(stringResource(label), selected = type == key) { type = key } } }
            }
            SettingsGroup(stringResource(R.string.char_memory_certainty)) {
                Column(Modifier.selectableGroup()) { memoryCertaintyLabels.forEach { (key, label) -> SettingsRadio(stringResource(label), selected = certainty == key) { certainty = key } } }
            }
            SettingsGroup(stringResource(R.string.memory_subject_title)) {
                val subjects = listOf(
                    stringResource(R.string.memory_subject_user) to MemorySubject.USER.name,
                    stringResource(R.string.memory_subject_owner, ownerName) to MemorySubject.OWNER.name,
                    stringResource(R.string.memory_subject_both, ownerName) to MemorySubject.BOTH.name,
                    stringResource(R.string.memory_subject_other) to MemorySubject.OTHER.name,
                    stringResource(R.string.memory_subject_unknown) to MemorySubject.UNKNOWN.name,
                )
                Column(Modifier.selectableGroup()) { subjects.forEach { (label, key) -> SettingsRadio(label, selected = subject == key) { subject = key } } }
            }
            SettingsGroup {
                SettingsSlider(stringResource(R.string.e9_character_importance, importance), importance.toFloat(), "★".repeat(importance), 1f..5f, steps = 3) { importance = it.toInt() }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(dismiss) { Text(stringResource(R.string.char_cancel)) }
                TextButton({ save(content.trim(), type, certainty, subject, importance) }, enabled = content.isNotBlank()) { Text(stringResource(R.string.char_save)) }
            }
        }
    }
}

@Composable
private fun VisualTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val refs by vm.references.collectAsStateWithLifecycle()
    val hasFacePhoto by vm.hasFacePhoto.collectAsStateWithLifecycle()
    val generated by vm.generatedReferences.collectAsStateWithLifecycle()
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
    // Nothing tells the generator who she is: no photo of her is on and the description is empty, so every photo is another woman
    // (Yulia, 2026-10-18 backup: her one face reference was off). Said here, where it is fixed; the photo pipeline is unchanged.
    val noIdentity = photos.none { it.enabled } && listOf(v.face, v.body, v.hair, v.eyes, v.skin, v.features, v.visualCanon).all { it.isBlank() }
    // Every block has its own key: a warning on top comes and goes when a photo is switched, and with places for keys the list kept
    // the place, not the block — the switch moved the user one block on, to «Інше» and the description (the user, 2026-10-19).
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (noIdentity) item(key = "no-identity-warning") { SettingsGroup { SettingsNote(stringResource(R.string.char_no_identity_warning), Modifier.testTag("no-identity-warning"), color = MaterialTheme.colorScheme.error) } }
        // Photos are on, but none shows her face: the image model invents one (the user, 2026-10-19).
        else if (!hasFacePhoto) item(key = "no-face-photo-warning") { SettingsGroup { SettingsNote(stringResource(R.string.char_no_face_photo_warning), Modifier.testTag("no-face-photo-warning"), color = MaterialTheme.colorScheme.error) } }
        // Her face or body comes from a picture FlaK generated: new photos copy that generated look (IMG-49). A warning only.
        if (generated.isNotEmpty()) item(key = "generated-reference-warning") {
            val names = generated.map { it.name }.filter { it.isNotBlank() }
            val text = if (names.isEmpty()) stringResource(R.string.char_generated_reference_warning_unnamed)
                else stringResource(R.string.char_generated_reference_warning, names.joinToString(", "))
            SettingsGroup { SettingsNote(text, Modifier.testTag("generated-reference-warning"), color = MaterialTheme.colorScheme.error) }
        }
        item(key = "references") {
            SettingsGroup(stringResource(R.string.e9_character_refs_and_files), footer = stringResource(R.string.e9_character_refs_hint)) {
                refs.forEach { r ->
                    androidx.compose.runtime.key(r.id) {
                        ReferenceRow(r, vm, index = photos.indexOfFirst { it.id == r.id }, last = photos.lastIndex,
                            edit = { editing = r }, replace = { replacing = r; runCatching { filePicker.launch(types) } })
                    }
                }
                SettingsAction(stringResource(R.string.e9_character_add_photos), FlakIcons.gallery) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                SettingsAction(stringResource(R.string.e9_character_add_files), FlakIcons.files) { replacing = null; runCatching { filePicker.launch(types) } }
            }
        }
        item(key = "new-photo-tags") { SettingsGroup(stringResource(R.string.e9_character_new_photo_tags)) { TagChecks(newTags) { newTags = it } } }
        item(key = "appearance") {
            SettingsGroup(stringResource(R.string.e9_character_appearance_desc)) {
                SettingsField { Field(stringResource(R.string.e9_character_face), v.face, 2) { visual(v.copy(face = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_body), v.body) { visual(v.copy(body = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_hair), v.hair) { visual(v.copy(hair = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_eyes), v.eyes) { visual(v.copy(eyes = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_skin), v.skin) { visual(v.copy(skin = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_features), v.features, 2) { visual(v.copy(features = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_usual_outfit), v.defaultAppearance, 2) { visual(v.copy(defaultAppearance = it)) } }
                SettingsField { Field(stringResource(R.string.e9_character_visual_canon), v.visualCanon, 2) { visual(v.copy(visualCanon = it)) } }
            }
        }
        item(key = "photo-style") {
            SettingsGroup(stringResource(R.string.e9_character_photo_style)) {
                Column(Modifier.selectableGroup()) {
                    listOf("RAW_PHONE" to R.string.e9_character_style_phone, "NATURAL" to R.string.e9_character_style_natural, "EDITORIAL" to R.string.e9_character_style_editorial,
                        "CINEMATIC" to R.string.e9_character_style_cinematic, "ILLUSTRATION" to R.string.e9_character_style_illustration).forEach { (key, label) ->
                        SettingsRadio(stringResource(label), selected = v.preferredStyle == key) { visual(v.copy(preferredStyle = key)) }
                    }
                }
            }
        }
    }
    editing?.let { r -> ReferenceEditor(r, dismiss = { editing = null }) { tags, notes, inDefault -> vm.editReference(r, tags, notes, inDefault); editing = null } }
}

/** One reference photo or file inside the group's card: thumbnail, what it is, use switch, actions. */
@Composable
private fun ReferenceRow(r: CharacterReference, vm: CharacterDetailViewModel, index: Int, last: Int, edit: () -> Unit, replace: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var preview by remember(r.path) { mutableStateOf("") }
    if (r.isDocument) LaunchedEffect(r.path) { preview = vm.preview(r) }
    val useFileLabel = stringResource(R.string.e9_character_use_file, r.name)
    val noTagsLabel = stringResource(R.string.chat_no_tags)
    val thumb = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)
    Row(Modifier.fillMaxWidth().padding(start = SettingsKit.RowOuter + SettingsKit.RowInnerH, end = SettingsKit.RowOuter, top = 6.dp, bottom = 6.dp).alpha(if (r.enabled) 1f else 0.55f).testTag("character-reference"),
        verticalAlignment = Alignment.CenterVertically) {
        if (r.isDocument)
            Box(Modifier.size(56.dp).clip(thumb).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                Icon(if (r.mime == "application/pdf") Icons.Outlined.PictureAsPdf else Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        else AsyncImage(File(r.path), stringResource(R.string.e9_character_reference_cd, r.tagList.map { stringResource(it.labelRes()) }.joinToString()), contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp).clip(thumb))
        Spacer(Modifier.width(SettingsKit.LeadingGap))
        Column(Modifier.weight(1f)) {
            Text(r.name.ifBlank { File(r.path).name }, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(dev.flak.ai.domain.character.CharacterReferenceStore.typeLabel(r), r.size.takeIf { it > 0 }?.let { dev.flak.ai.ui.chat.formatSizeLocalized(it) }, if (r.isDocument) stringResource(ContextFileRole.of(r.docRole).labelRes()) else null).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!r.isDocument) {
                Text(
                    r.tagList.map { stringResource(it.labelRes()) }.joinToString(" · ").ifBlank { noTagsLabel } +
                        (if (!r.enabled) " · " + stringResource(R.string.e9_character_disabled_lower) else if (!r.inDefaultSet) " · " + stringResource(R.string.e9_character_not_in_default_set) else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (r.tagList.any { it.identity }) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reference-tags"),
                )
                if (r.notes.isNotBlank()) Text(r.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (!r.enabled) {
                Text(stringResource(R.string.e9_character_disabled_lower), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (preview.isNotBlank()) Text(preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Switch(r.enabled, { vm.setReferenceEnabled(r, it) }, Modifier.semantics { contentDescription = useFileLabel })
        Box {
            IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.e9_character_file_actions, r.name)) }
            dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                if (!r.isDocument) {
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.e9_character_tags_notes), { menu = false; edit() }, Icons.Outlined.Sell)
                    if (index > 0) dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.e9_character_move_up), { menu = false; vm.moveReference(r, -1) }, Icons.Outlined.ArrowUpward)
                    if (index in 0 until last) dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.e9_character_move_down), { menu = false; vm.moveReference(r, 1) }, Icons.Outlined.ArrowDownward)
                    HorizontalDivider()
                } else {
                    Text(stringResource(R.string.e9_character_file_role), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                    ContextFileRole.entries.forEach { role ->
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(role.labelRes()), { menu = false; vm.setReferenceRole(r, role) }, selected = ContextFileRole.of(r.docRole) == role)
                    }
                    HorizontalDivider()
                }
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.e9_character_replace), { menu = false; replace() }, Icons.Outlined.SwapHoriz)
                dev.flak.ai.ui.components.FlakMenuDivider()
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.char_delete), { menu = false; vm.deleteReference(r) }, Icons.Outlined.Delete, destructive = true)
            }
        }
    }
}

/** Several tags per photo (e.g. Обличчя + Волосся), one check row each. */
@Composable
private fun TagChecks(selected: List<ReferenceTag>, onChange: (List<ReferenceTag>) -> Unit) {
    ReferenceTag.entries.forEach { t ->
        SettingsCheck(stringResource(t.labelRes()), checked = t in selected, modifier = Modifier.testTag("tag-${t.name}")) { on -> onChange(if (on) selected + t else selected - t) }
    }
}

@Composable
private fun ReferenceEditor(r: CharacterReference, dismiss: () -> Unit, save: (List<ReferenceTag>, String, Boolean) -> Unit) {
    var tags by remember(r.id) { mutableStateOf(r.tagList) }
    var notes by remember(r.id) { mutableStateOf(r.notes) }
    var inDefault by remember(r.id) { mutableStateOf(r.inDefaultSet) }
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("reference-editor")) {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.e9_character_reference), Modifier.padding(start = SettingsKit.TextEdge), style = MaterialTheme.typography.titleLarge)
            SettingsGroup(stringResource(R.string.e9_character_what_photo_shows)) { TagChecks(tags) { tags = it } }
            SettingsGroup {
                SettingsField { OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_character_notes_optional)) }, minLines = 2) }
                SettingsCheck(stringResource(R.string.e9_character_in_default_set), checked = inDefault) { inDefault = it }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(dismiss) { Text(stringResource(R.string.char_cancel)) }
                TextButton({ save(tags, notes, inDefault) }) { Text(stringResource(R.string.char_save)) }
            }
        }
    }
}

@Composable
private fun PhotoTab(c: Character, vm: CharacterDetailViewModel, update: (Character) -> Unit) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    val cfg = remember(c.photoConfig) { runCatching { JSONObject(c.photoConfig.ifBlank { "{}" }) }.getOrDefault(JSONObject()) }
    fun config(key: String, value: Any) = update(c.copy(photoConfig = JSONObject(cfg.toString()).put(key, value).toString()))
    val autonomy = PhotoAutonomy.of(c.photoAutonomy)
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            val policy = PhotoPolicy.of(c)
            val summary = stringResource(R.string.e9_character_photo_policy, policy.minIntervalMinutes, policy.maxPerConversation,
                stringResource(if (policy.allowSpontaneous) R.string.e9_character_photo_can_initiate else R.string.e9_character_photo_request_only))
            SettingsGroup(stringResource(R.string.char_photo_initiative), footer = summary + "\n" + stringResource(R.string.e9_character_photo_hint)) {
                Column(Modifier.selectableGroup()) {
                    listOf(PhotoAutonomy.OFF to R.string.e9_character_photo_on_request, PhotoAutonomy.RARE to R.string.e9_character_photo_rare, PhotoAutonomy.NATURAL to R.string.e9_character_photo_natural,
                        PhotoAutonomy.FREQUENT to R.string.e9_character_photo_frequent, PhotoAutonomy.CUSTOM to R.string.e9_character_photo_custom).forEach { (a, label) ->
                        SettingsRadio(stringResource(label), selected = autonomy == a) { update(c.copy(photoAutonomy = a.name)) }
                    }
                }
            }
        }
        if (autonomy == PhotoAutonomy.CUSTOM)
            item {
                SettingsGroup(stringResource(R.string.char_photo_limits)) {
                    val interval = cfg.optInt("minimumPhotoInterval", 30)
                    val perChat = cfg.optInt("maximumPhotosPerConversation", 5)
                    SettingsSlider(stringResource(R.string.e9_character_min_interval, interval), interval.toFloat(), "", 0f..240f) { config("minimumPhotoInterval", it.toInt()) }
                    SettingsSlider(stringResource(R.string.e9_character_max_per_chat, perChat), perChat.toFloat(), "", 1f..50f) { config("maximumPhotosPerConversation", it.toInt()) }
                    listOf("allowSpontaneousPhotos" to R.string.char_video_autonomous, "requireExplicitUserRequest" to R.string.e9_character_photo_explicit_only, "allowSelfies" to R.string.e9_character_photo_selfies,
                        "allowFullBodyPhotos" to R.string.e9_character_photo_full_body, "allowEnvironmentPhotos" to R.string.e9_character_photo_environment, "allowOutfitPhotos" to R.string.e9_character_photo_outfit).forEach { (k, l) ->
                        SettingsSwitch(stringResource(l), null, cfg.optBoolean(k, k != "requireExplicitUserRequest")) { config(k, it) }
                    }
                }
            }
        item {
            SettingsGroup(stringResource(R.string.e9_character_quality)) {
                SettingsSwitch(stringResource(R.string.e9_character_natural_photos), stringResource(R.string.e9_character_natural_photos_hint), c.naturalPhoto) { update(c.copy(naturalPhoto = it)) }
                Column(Modifier.selectableGroup()) {
                    listOf("FAST" to R.string.e9_character_quality_fast, "BALANCED" to R.string.e9_character_quality_balanced, "HIGH" to R.string.e9_character_high, "MAX" to R.string.e9_character_quality_max).forEach { (key, label) ->
                        SettingsRadio(stringResource(label), selected = c.photoQuality == key) { update(c.copy(photoQuality = key)) }
                    }
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.e9_character_photo_history)) {
                if (photos.isEmpty()) SettingsNote(stringResource(R.string.e9_character_no_photos))
                photos.forEach { ph -> androidx.compose.runtime.key(ph.imageId) { PhotoHistoryRow(ph, vm) } }
            }
        }
    }
}

@Composable
private fun PhotoHistoryRow(ph: CharacterPhoto, vm: CharacterDetailViewModel) {
    var path by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ph.imageId) { vm.imagePath(ph) { path = it } }
    Row(Modifier.fillMaxWidth().padding(start = SettingsKit.RowOuter + SettingsKit.RowInnerH, end = SettingsKit.RowOuter, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        path?.let { AsyncImage(File(it), ph.scene, contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail))) }
        Spacer(Modifier.width(SettingsKit.LeadingGap))
        Column(Modifier.weight(1f)) {
            Text("${ph.photoType} · ${stringResource(if (ph.initiatedBy == "character") R.string.e9_character_initiated_by_character else R.string.e9_character_on_request)}", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
            Text(listOf(ph.scene, ph.outfit, ph.location).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ph.created)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton({ vm.markAsCanon(ph) }) { Text(stringResource(R.string.e9_character_as_canon)) }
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
    val auto = stringResource(R.string.char_video_auto)
    val onRequestOnly = CharacterMediaGuard.onRequestOnly(c)
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            val description = stringResource(R.string.char_video_description)
            val moduleOff = stringResource(R.string.char_video_module_disabled)
            SettingsGroup(footer = if (moduleEnabled) description else "$description\n$moduleOff") {
                SettingsSwitch(stringResource(R.string.char_video_enabled), null, settings.enabled) { set(settings.copy(enabled = it)) }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.char_video_model), footer = when {
                available.isEmpty() -> stringResource(R.string.char_video_no_models)
                selected == null -> stringResource(R.string.char_video_model_pick_hint)
                else -> null
            }) {
                Column(Modifier.selectableGroup()) {
                    SettingsRadio(stringResource(R.string.char_video_model_default), selected = c.videoModel.isBlank()) { update(c.copy(videoModel = "")) }
                    available.forEach { e -> SettingsRadio(e.displayName, e.providerName, selected = c.videoModel == e.ref) { update(c.copy(videoModel = e.ref)) } }
                }
            }
        }
        if (durations.isNotEmpty())
            item {
                SettingsGroup(stringResource(R.string.char_video_duration)) {
                    val current = settings.defaultDuration?.takeIf { it in durations }
                    Column(Modifier.selectableGroup()) {
                        SettingsRadio(stringResource(R.string.char_video_duration_shortest), selected = current == null) { set(settings.copy(defaultDuration = null)) }
                        durations.forEach { d -> SettingsRadio(stringResource(R.string.char_video_seconds, d), selected = current == d) { set(settings.copy(defaultDuration = d)) } }
                    }
                }
            }
        if (resolutions.isNotEmpty())
            item {
                SettingsGroup(stringResource(R.string.char_video_resolution)) {
                    val current = settings.resolution?.takeIf { it in resolutions }
                    Column(Modifier.selectableGroup()) {
                        SettingsRadio(auto, selected = current == null) { set(settings.copy(resolution = null)) }
                        resolutions.forEach { r -> SettingsRadio(r, selected = current == r) { set(settings.copy(resolution = r)) } }
                    }
                }
            }
        if (ratios.isNotEmpty())
            item {
                SettingsGroup(stringResource(R.string.char_video_aspect)) {
                    val current = settings.aspectRatio?.takeIf { it in ratios }
                    Column(Modifier.selectableGroup()) {
                        SettingsRadio(auto, selected = current == null) { set(settings.copy(aspectRatio = null)) }
                        ratios.forEach { r -> SettingsRadio(r, selected = current == r) { set(settings.copy(aspectRatio = r)) } }
                    }
                }
            }
        item {
            SettingsGroup {
                SettingsSwitch(stringResource(R.string.char_video_use_references), stringResource(R.string.char_video_use_references_hint), settings.useReferences) { set(settings.copy(useReferences = it)) }
                SettingsSwitch(stringResource(R.string.char_video_autonomous), stringResource(if (onRequestOnly) R.string.char_video_autonomous_on_request else R.string.char_video_autonomous_hint),
                    settings.autonomous && !onRequestOnly, enabled = settings.enabled && !onRequestOnly) { set(settings.copy(autonomous = it)) }
            }
        }
    }
}

@Composable
private fun StateTab(vm: CharacterDetailViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val loops by vm.loops.collectAsStateWithLifecycle()
    var resetting by remember { mutableStateOf(false) }
    var clearingStances by remember { mutableStateOf(false) }
    var raw by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<String?>(null) }
    val snapshot = state.snapshot()
    val relationship = Relationship.parse(state?.relationship ?: "{}")
    val scene = VisualScene.parse(state?.visualScene ?: "{}")
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SettingsGroup(stringResource(R.string.e9_character_current_state), footer = stringResource(R.string.e9_character_state_hint)) {
                SettingsValue(stringResource(R.string.char_state_mood), moodUa(snapshot.mood))
                SettingsValue(stringResource(R.string.char_state_energy), levelUa(snapshot.energy))
                SettingsValue(stringResource(R.string.char_state_stress), levelUa(snapshot.stress))
                if (snapshot.irritation > 0.35) SettingsValue(stringResource(R.string.char_state_irritation), levelUa(snapshot.irritation))
                SettingsValue(stringResource(R.string.char_state_enthusiasm), levelUa(snapshot.enthusiasm))
                SettingsValue(stringResource(R.string.char_state_openness), levelUa(snapshot.openness))
                if (snapshot.focus.isNotBlank()) SettingsValue(stringResource(R.string.char_state_focus), snapshot.focus)
                SettingsAction(stringResource(R.string.char_state_edit), FlakIcons.edit, modifier = Modifier.testTag("state-edit")) { editing = true }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.e9_character_relationships)) {
                if (relationship.label.isNotBlank()) SettingsValue(stringResource(R.string.char_rel_kind), relationshipUa(relationship.label))
                SettingsValue(stringResource(R.string.char_rel_familiarity), levelUa(relationship.familiarity))
                // Where it stands, as the model is told (Relationship.standing): a couple the user named is close by its label.
                SettingsValue(stringResource(R.string.char_rel_trust), levelUa(relationship.standing().trust))
                if (relationship.tension > 0.3) SettingsValue(stringResource(R.string.char_rel_tension), levelUa(relationship.tension))
                SettingsValue(stringResource(R.string.char_rel_closeness), levelUa(relationship.standing().closeness))
            }
        }
        item {
            SettingsGroup(stringResource(R.string.e9_character_scene)) {
                if (scene.location.isBlank() && scene.clothing.isBlank() && scene.action.isBlank()) SettingsNote(stringResource(R.string.e9_character_not_defined))
                if (scene.location.isNotBlank()) SettingsValue(stringResource(R.string.char_scene_place), scene.location)
                if (scene.clothing.isNotBlank()) SettingsValue(stringResource(R.string.char_scene_clothes), scene.clothing)
                if (scene.action.isNotBlank()) SettingsValue(stringResource(R.string.char_scene_action), scene.action)
            }
        }
        item {
            val s = state
            SettingsGroup(stringResource(R.string.e9_character_time)) {
                SettingsNote(
                    if (s == null || s.lastInteractionAt == 0L) stringResource(R.string.e9_character_never_talked)
                    else stringResource(R.string.e9_character_last_interaction, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastInteractionAt))) + "\n" +
                        android.text.format.DateUtils.getRelativeTimeSpanString(s.lastInteractionAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        // The positions that travel in the character's requests ("Where … stands now"); faded ones are not shown.
        item {
            val stances = StanceBook.current(snapshot.stances, System.currentTimeMillis())
            SettingsGroup(stringResource(R.string.e9_character_stances)) {
                if (stances.isEmpty()) SettingsNote(stringResource(R.string.e9_character_no_current_stances))
                stances.forEach { s ->
                    SettingsRow("${s.topic}: ${s.position}", stanceKindUa(s.kind) + (if (s.updated > 0) " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.updated)) else ""), chevron = false,
                        trailing = { TextButton({ vm.removeStance(s.topic, s.position) }) { Text(stringResource(R.string.char_state_remove_stance)) } })
                }
                if (stances.isNotEmpty() || snapshot.stances.isNotEmpty())
                    SettingsAction(stringResource(R.string.e9_character_clear_stances), FlakIcons.trash, destructive = true) { clearingStances = true }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.e9_character_open_topics)) {
                if (loops.isEmpty()) SettingsNote(stringResource(R.string.e9_character_no_open_topics))
                loops.forEach { l ->
                    SettingsRow(
                        l.summary,
                        // An open topic past its time is no longer told (CTX-11): shown as such, still the user's to reopen or finish.
                        "${l.type} · ${stringResource(if (l.status == "OPEN" && !dev.flak.ai.domain.character.OpenLoopLife.live(l, System.currentTimeMillis())) R.string.e9_character_loop_expired
                            else if (l.status == "OPEN") R.string.e9_character_loop_open else if (l.status == "RESOLVED") R.string.e9_character_loop_resolved else R.string.e9_character_loop_abandoned)}",
                        chevron = false,
                        trailing = {
                            if (l.status == "OPEN") TextButton({ vm.setLoop(l, "RESOLVED") }) { Text(stringResource(R.string.char_finish)) }
                            else TextButton({ vm.setLoop(l, "OPEN") }) { Text(stringResource(R.string.char_open)) }
                        },
                    )
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.char_state_tools)) {
                SettingsAction(stringResource(R.string.e9_character_view_context), FlakIcons.document) { vm.preview { preview = it } }
                SettingsAction(stringResource(if (raw) R.string.e9_character_hide_inspector else R.string.e9_character_inspector_json), FlakIcons.code) { raw = !raw }
                SettingsAction(stringResource(R.string.e9_character_reset_state), FlakIcons.refreshGlyph, destructive = true) { resetting = true }
            }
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
            stringResource(R.string.e9_character_clear_stances_title),
            stringResource(R.string.e9_character_clear_stances_body),
            stringResource(R.string.char_clear),
            dismiss = { clearingStances = false },
        ) {
            clearingStances = false
            vm.clearStances()
        }
    if (resetting) ConfirmDialog(stringResource(R.string.e9_character_reset_state_title), stringResource(R.string.e9_character_reset_state_body), stringResource(R.string.char_reset), dismiss = { resetting = false }) { vm.resetState() }
    if (editing) StateEditor(snapshot, relationship, dismiss = { editing = false }) { mood, levels, rel -> editing = false; vm.editState(mood, levels, rel) }
}

/** The moods offered as chips; any other the conversation wrote stays as it is, and the user may type their own. */
private val EDITABLE_MOODS = listOf("calm", "happy", "playful", "tender", "in love", "excited", "tired", "sad", "anxious", "irritated", "focused")

/** A level as one of five steps (the words the state is told in: very low … very high). */
private fun levelStep(v: Double) = (((v - 0.1) / 0.2).roundToInt()).coerceIn(0, 4)
private fun stepLevel(i: Int) = 0.1 + 0.2 * i

/**
 * «Змінити стан»: the user sets the character's mood, how it feels and where the relationship stands. Saved through
 * [ContinuityEngine.editState]; told from the next reply on, then the conversation moves it as before.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun StateEditor(snapshot: StateSnapshot, relationship: Relationship, dismiss: () -> Unit, save: (String, Map<String, Double>, Map<String, Double>) -> Unit) {
    var mood by remember { mutableStateOf(snapshot.mood) }
    val levels = remember { mutableStateMapOf("energy" to levelStep(snapshot.energy), "stress" to levelStep(snapshot.stress), "irritation" to levelStep(snapshot.irritation),
        "enthusiasm" to levelStep(snapshot.enthusiasm), "openness" to levelStep(snapshot.openness)) }
    val rel = remember { mutableStateMapOf("trust" to levelStep(relationship.trust), "closeness" to levelStep(relationship.closeness),
        "tension" to levelStep(relationship.tension), "familiarity" to levelStep(relationship.familiarity)) }
    val touched = remember { mutableStateListOf<String>() }
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("state-editor")) {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.char_state_edit_title), Modifier.padding(start = SettingsKit.TextEdge), style = MaterialTheme.typography.titleLarge)
            SettingsGroup(stringResource(R.string.char_state_mood), footer = stringResource(R.string.char_state_edit_hint)) {
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EDITABLE_MOODS.forEach { m -> FilterChip(mood.equals(m, ignoreCase = true), { mood = m }, { Text(moodUa(m)) }, Modifier.testTag("mood-$m")) }
                }
                SettingsField { OutlinedTextField(mood, { mood = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.char_state_mood_other)) }, singleLine = true) }
            }
            @Composable fun LevelSlider(title: String, key: String, values: MutableMap<String, Int>) =
                SettingsSlider(title, values.getValue(key).toFloat(), levelUa(stepLevel(values.getValue(key))), 0f..4f, Modifier.testTag("level-$key"), steps = 3) {
                    values[key] = it.roundToInt(); if (key !in touched) touched += key
                }
            SettingsGroup(stringResource(R.string.e9_character_current_state)) {
                LevelSlider(stringResource(R.string.char_state_energy), "energy", levels)
                LevelSlider(stringResource(R.string.char_state_stress), "stress", levels)
                LevelSlider(stringResource(R.string.char_state_irritation), "irritation", levels)
                LevelSlider(stringResource(R.string.char_state_enthusiasm), "enthusiasm", levels)
                LevelSlider(stringResource(R.string.char_state_openness), "openness", levels)
            }
            SettingsGroup(stringResource(R.string.e9_character_relationships)) {
                LevelSlider(stringResource(R.string.char_rel_trust), "trust", rel)
                LevelSlider(stringResource(R.string.char_rel_closeness), "closeness", rel)
                LevelSlider(stringResource(R.string.char_rel_tension), "tension", rel)
                LevelSlider(stringResource(R.string.char_rel_familiarity), "familiarity", rel)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(dismiss) { Text(stringResource(R.string.char_cancel)) }
                // Only what the user moved is written: an untouched slider keeps the exact value the conversation gave it.
                TextButton({ save(mood, levels.filterKeys { it in touched }.mapValues { stepLevel(it.value) }, rel.filterKeys { it in touched }.mapValues { stepLevel(it.value) }) },
                    Modifier.testTag("state-save")) { Text(stringResource(R.string.char_save)) }
            }
        }
    }
}

/**
 * Who the character is to the user, as one compact choice (chips, not a column of radios): the label goes to the model as
 * written for these ([RelationshipLabels]); «Свій варіант» takes the user's own words.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RelationshipChoice(label: String, set: (String) -> Unit) {
    val known = RelationshipLabels.keys
    var custom by remember { mutableStateOf(label !in known) }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 4.dp).testTag("relationship-choice"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        known.forEach { k -> FilterChip(!custom && label == k, { custom = false; set(k) }, { Text(relationshipUa(k)) }, Modifier.testTag("rel-${k.ifBlank { "none" }}")) }
        FilterChip(custom, { custom = true }, { Text(stringResource(R.string.e9_character_rel_custom)) }, Modifier.testTag("rel-custom"))
    }
    if (custom) SettingsField { OutlinedTextField(if (label in known) "" else label, { set(it.take(60)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_character_rel_custom_hint)) }, singleLine = true) }
}

@Composable
internal fun relationshipUa(key: String): String = when (key) {
    "" -> stringResource(R.string.e9_character_rel_none)
    "acquaintance" -> stringResource(R.string.e9_character_rel_acquaintance)
    "friend" -> stringResource(R.string.e9_character_rel_friend)
    "partner" -> stringResource(R.string.e9_character_rel_partner)
    "beloved" -> stringResource(R.string.e9_character_rel_beloved)
    "spouse" -> stringResource(R.string.e9_character_rel_spouse)
    "colleague" -> stringResource(R.string.e9_character_rel_colleague)
    "mentor" -> stringResource(R.string.e9_character_rel_mentor)
    "rival" -> stringResource(R.string.e9_character_rel_rival)
    else -> key
}

@Composable
private fun stanceKindUa(kind: StanceKind) =
    when (kind) {
        StanceKind.PREFERENCE -> stringResource(R.string.e9_character_stance_preference)
        StanceKind.STRONG_PREFERENCE -> stringResource(R.string.e9_character_stance_strong_preference)
        StanceKind.OPINION -> stringResource(R.string.e9_character_stance_opinion)
        StanceKind.DESIRE -> stringResource(R.string.e9_character_stance_desire)
        StanceKind.INTENTION -> stringResource(R.string.e9_character_stance_intention)
        StanceKind.DISCOMFORT -> stringResource(R.string.e9_character_stance_discomfort)
        StanceKind.UNCERTAINTY -> stringResource(R.string.e9_character_stance_uncertainty)
        StanceKind.BOUNDARY -> stringResource(R.string.e9_character_stance_boundary)
    }

@Composable
private fun levelUa(v: Double) =
    when {
        v < 0.2 -> stringResource(R.string.e9_character_level_very_low)
        v < 0.4 -> stringResource(R.string.e9_character_level_low)
        v < 0.6 -> stringResource(R.string.e9_character_level_moderate)
        v < 0.8 -> stringResource(R.string.e9_character_level_high)
        else -> stringResource(R.string.e9_character_level_very_high)
    }

@Composable
private fun moodUa(mood: String) =
    mapOf(
        "calm" to R.string.e9_character_mood_calm, "happy" to R.string.e9_character_mood_happy, "sad" to R.string.e9_character_mood_sad, "tired" to R.string.e9_character_mood_tired, "irritated" to R.string.e9_character_mood_irritated,
        "excited" to R.string.e9_character_mood_excited, "anxious" to R.string.e9_character_mood_anxious, "focused" to R.string.e9_character_mood_focused, "playful" to R.string.e9_character_mood_playful, "neutral" to R.string.e9_character_mood_neutral,
        "tender" to R.string.e9_character_mood_tender, "in love" to R.string.e9_character_mood_in_love,
    )[mood.lowercase()]?.let { stringResource(it) } ?: mood

@Composable
private fun SelectionContainerText(text: String) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)) {
            Text(text, Modifier.padding(12.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ChatsTab(vm: CharacterDetailViewModel, openChat: (Conversation) -> Unit, newChat: () -> Unit) {
    val chats by vm.chats.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { SettingsGroup { SettingsAction(stringResource(R.string.chat_new_chat_with_character), FlakIcons.newChat, onClick = newChat) } }
        item {
            SettingsGroup(stringResource(R.string.project_chats)) {
                if (chats.isEmpty()) SettingsNote(stringResource(R.string.e9_character_no_chats))
                chats.forEach { c ->
                    SettingsRow(shownChatTitle(c.title), DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.updated)),
                        icon = if (c.pinned) FlakIcons.pin else FlakIcons.chat, chevron = false) { openChat(c) }
                }
            }
        }
    }
}

