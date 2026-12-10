@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)

package dev.flak.ai.ui.shell

import androidx.compose.ui.platform.testTag

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.R
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.ui.agents.AgentEditorRoute
import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.LocalWindowLayout
import dev.flak.ai.ui.adaptive.ProvideWindowLayout
import dev.flak.ai.ui.agents.AgentsRoute
import dev.flak.ai.ui.characters.CharacterDetailRoute
import dev.flak.ai.ui.characters.CharactersRoute
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.connectors.*
import dev.flak.ai.ui.images.ImageViewerRoute
import dev.flak.ai.ui.images.ImagesRoute
import dev.flak.ai.ui.library.LibraryRoute
import dev.flak.ai.ui.models.ModelPickerSheet
import dev.flak.ai.ui.models.ModelsViewModel
import dev.flak.ai.ui.projects.ProjectDetailRoute
import dev.flak.ai.ui.projects.ProjectsRoute
import dev.flak.ai.ui.research.ResearchDetailRoute
import dev.flak.ai.ui.research.ResearchListRoute
import dev.flak.ai.ui.settings.SearchRoute
import dev.flak.ai.ui.settings.SettingsHome
import dev.flak.ai.ui.settings.SettingsSectionRoute
import dev.flak.ai.ui.settings.UsageRoute
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.themedIcon
import dev.flak.ai.domain.theme.ThemeSpec
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@HiltViewModel
class ShellViewModel
@Inject
constructor(
    private val dao: LumaDao,
    private val prefs: Preferences,
    private val themes: ThemeRepository,
    private val session: Session,
    private val engine: ChatEngine,
    private val characters: CharacterDao,
    val notices: Notices,
    private val gate: dev.flak.ai.domain.android.ConfirmationGate,
    private val appInfo: dev.flak.ai.domain.AppInfo,
    private val incognitoChats: dev.flak.ai.domain.IncognitoChats,
    private val updates: dev.flak.ai.domain.UpdateChecker,
    private val visibility: dev.flak.ai.domain.background.AppVisibility,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val rooms: dev.flak.ai.domain.room.RoomEngine? = null,
) : ViewModel() {
    val confirmation = gate.pending

    /** Notes of the version just installed by an update, shown once ("Що нового"). */
    val whatsNew = MutableStateFlow<List<dev.flak.ai.domain.ReleaseNote>?>(null)
    val version = appInfo.build.versionName

    /** Routes asked for from outside the navigation graph (e.g. "Доступне оновлення" → Про FlaK). */
    val navigation = MutableSharedFlow<String>(extraBufferCapacity = 2)

    init {
        // LAUNCH-01: a launch that came while FlaK was closed or locked is taken once the shell is on screen.
        viewModelScope.launch { session.launch.collect { if (it != null) session.takeLaunch()?.let(::launch) } }
        // A character whose chat the user opens is offered on the launcher icon's long press (her latest chat).
        viewModelScope.launch {
            session.current.collect { id ->
                val c = id?.let { runCatching { dao.conversation(it) }.getOrNull() } ?: return@collect
                if (c.kind != ConversationType.CHARACTER || c.incognito) return@collect
                val locked = prefs.values.first()["appLockEnabled"] == "true"
                c.ownerId?.let { characters.character(it) }?.let { dev.flak.ai.domain.launch.AppShortcuts.used(appContext, it, locked) }
            }
        }
        // The app lock on: no character's name or face stays on the launcher.
        viewModelScope.launch {
            prefs.values.map { it["appLockEnabled"] == "true" }.distinctUntilChanged().collect { locked ->
                if (locked) dev.flak.ai.domain.launch.AppShortcuts.removeAllCharacters(appContext)
            }
        }
        viewModelScope.launch { whatsNew.value = appInfo.unseenNotes() }
        // Temporary chats of an ended session (the process was closed) are deleted at start.
        viewModelScope.launch { runCatching { incognitoChats.purgeEnded { engine.cancelAndJoin(it) } } }
        // Update check: only when a source is set, at most once a day (cached), never installs anything.
        viewModelScope.launch {
            val state = runCatching { updates.checkIfDue() }.getOrNull() ?: return@launch
            if (state.available && updates.shouldAnnounce(state)) notices.post(AppLanguageSettings.text(appContext, R.string.shell_about_update_available, state.latest?.versionName.orEmpty()), AppLanguageSettings.text(appContext, R.string.shell_update_details)) { navigation.tryEmit("settings/about") }
        }
    }

    /** Leaving an open temporary chat waits for confirmation (its history is deleted). */
    val leave = session.leave

    fun cancelLeave() = session.cancelLeave()

    fun confirmLeave() {
        // Captured now: the dialog clears the request as soon as it closes.
        val request = session.leave.value ?: return
        viewModelScope.launch {
            request.incognitoId?.let { id -> incognitoChats.purge(id) { engine.cancelAndJoin(it) } }
            session.leaveConfirmed(request)
        }
    }

    /** A new temporary chat of the same kind as [target] (main chat by default). */
    fun newIncognito(target: Target = Target.Main) =
        session.leaving {
            // An owner's temporary chat is held like a new owner chat (newChatNow): until its row
            // exists, a message sent now waits for it instead of going into the chat left behind.
            if (target == Target.Main) session.openIncognito() else newChatNow(target, incognito = true)
        }

    fun dismissWhatsNew() {
        whatsNew.value = null
        viewModelScope.launch { appInfo.markSeen() }
    }

    fun respond(id: Int, allowed: Boolean) = gate.respond(id, allowed)

    fun shown(id: Int) = gate.shown(id)

    val conversations = dao.conversations().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val projects = dao.projects().map { it.filter { p -> !p.archived } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val current = session.current

    /** A notification asked to show a chat (see [Session.openAt]). */
    val chatRequest = session.chatRequest

    fun consumeChatRequest() = session.consumeChatRequest()

    fun visibleChat(id: String?) = visibility.showingChat(id)
    data class Appearance(val mode: String, val dynamic: Boolean, val palette: String, val imported: ThemeSpec?, val recover: Boolean)

    val appearance: StateFlow<Appearance?> =
        combine(prefs.values, themes.themes) { settings, installed ->
            val requested = settings["palette"] ?: "Default"
            val available = dev.flak.ai.domain.theme.BuiltinThemes.isBuiltin(requested) || requested in installed
            val selected = if (available) requested else "Default"
            Appearance(settings["theme"] ?: "System", settings["dynamic"] == "true", selected, installed[selected], !available)
        }.onEach { if (it.recover) prefs.set("palette", "Default") }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** What a new conversation belongs to; this is the only way conversation types are created. */
    sealed interface Target {
        data object Main : Target
        data object Unavailable : Target

        data class Project(val id: String) : Target

        data class Agent(val id: String) : Target

        data class Character(val id: String) : Target
    }

    fun newChat(target: Target = Target.Main) = session.leaving { newChatNow(target) }

    /**
     * LAUNCH-01: opens what a widget button, a shortcut or a share asked for, as the drawer's own actions do: a new main or temporary
     * chat (after the user agrees to close an open temporary one), or the character's latest chat; then the composer of that chat
     * does the action or takes what was shared.
     */
    fun launch(request: dev.flak.ai.domain.launch.Launch) {
        when (request) {
            is dev.flak.ai.domain.launch.Launch.Character -> viewModelScope.launch {
                // A shortcut of a character deleted since: it goes, and FlaK says so instead of opening an empty chat.
                if (runCatching { characters.character(request.id) }.getOrNull() == null) {
                    dev.flak.ai.domain.launch.AppShortcuts.removeCharacter(appContext, request.id)
                    notices.error(AppLanguageSettings.text(appContext, R.string.launch_character_missing))
                    return@launch
                }
                session.leaving { continueCharacterNow(request.id); session.showChat() }
            }
            is dev.flak.ai.domain.launch.Launch.Shared -> session.leaving {
                newChatNow(Target.Main)
                session.composerLaunch(dev.flak.ai.domain.launch.ComposerLaunch.Fill(request.text, request.uris))
            }
            is dev.flak.ai.domain.launch.Launch.Open -> session.leaving {
                if (request.action == dev.flak.ai.domain.launch.Launch.Action.TEMPORARY) session.openIncognito() else newChatNow(Target.Main)
                session.composerLaunch(dev.flak.ai.domain.launch.ComposerLaunch.Act(request.action))
            }
        }
    }

    /**
     * The character's latest chat, or a new one when she has none (CHAT-03; the user, 2026-10-24: «я можу спілкуватися і все ок а через
     * декілька годин пишу щось то персонаж пише типу це просто початок бесіди»). The chat button of the character list made a new,
     * empty chat on every tap — with no model chosen — so she met him with no history: 22.10 15:47–16:40 left five empty «Character 1» chats.
     * A new chat stays one tap away in the list's menu and in the chat itself.
     */
    fun continueCharacter(id: String) = session.leaving { continueCharacterNow(id) }

    private fun continueCharacterNow(id: String) {
        session.open(null)
        val pending = session.beginOwnerChat()
        viewModelScope.launch {
            val latest = runCatching { dao.ownerConversations(ConversationType.CHARACTER.name, id).filter { !it.incognito }.maxByOrNull { it.updated } }.getOrNull()
            if (latest != null) session.completeOwnerChat(pending, latest)
            else {
                session.completeOwnerChat(pending, null)
                newChatNow(Target.Character(id))
            }
        }
    }

    /** «Спільний чат персонажів» is on (Settings → Додаткові можливості): the drawer offers a new room. */
    val roomsEnabled: StateFlow<Boolean> = prefs.values.map { dev.flak.ai.domain.proactive.ExperimentalFeature.CHARACTER_ROOMS.enabled(it) }
        .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** The characters a room can be made of. */
    val roomCandidates: StateFlow<List<dev.flak.ai.data.Character>> = characters.characters().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** A new shared chat of [memberIds] (2–4 characters, in the order chosen), opened at once (ROOM-02). */
    fun newRoom(memberIds: List<String>) = session.leaving {
        session.open(null)
        val pending = session.beginOwnerChat()
        viewModelScope.launch {
            try {
                val members = memberIds.mapNotNull { characters.character(it) }
                val room = members.takeIf { it.size >= 2 }?.let { m -> Conversation.room(m.joinToString(", ") { it.name }, m.map { it.id }) }
                if (room != null) dao.save(room)
                session.completeOwnerChat(pending, room)
            } catch (e: kotlinx.coroutines.CancellationException) {
                session.completeOwnerChat(pending, null)
                throw e
            } catch (e: Exception) {
                session.completeOwnerChat(pending, null)
                notices.error(AppLanguageSettings.text(appContext, R.string.shell_cannot_open_chat), e.message.orEmpty())
            }
        }
    }

    private fun newChatNow(target: Target, incognito: Boolean = false) {
        if (target == Target.Unavailable) {
            notices.error(AppLanguageSettings.text(appContext, R.string.shell_cannot_open_chat))
            return
        }
        if (target == Target.Main) {
            // A fresh main chat is created lazily on first send; no blank rows pile up.
            session.open(null)
            return
        }
        // Cleared synchronously, before the suspending lookup below: dao.agent/character() switches
        // off the calling thread, and the screen navigates to Chat right after this call returns —
        // without this, session.current still names the PREVIOUSLY open conversation for however long
        // that lookup takes, and a message sent in that window would be saved to it by
        // ChatViewModel.ensureConversation() instead of to the new chat now loading (cross-owner
        // content landing in the wrong conversation, not just a stale screen).
        session.open(null)
        val pending = session.beginOwnerChat()
        viewModelScope.launch {
            try {
                val c =
                    when (target) {
                        Target.Main, Target.Unavailable -> return@launch
                        is Target.Project -> Conversation.project(target.id)
                        is Target.Agent -> dao.agent(target.id)?.let { Conversation.agent(it) }
                        // Opens with no model: the user picks one (ChatConfig.chooseModel); chats made before keep theirs.
                        is Target.Character -> characters.character(target.id)?.let { Conversation.character(it) }
                            ?.let { it.copy(chatConfig = it.config.copy(chooseModel = true).toJson()) }
                    }
                    ?.let { if (incognito) it.copy(incognito = true, title = AppLanguageSettings.text(appContext, R.string.shell_temporary_chat_title)) else it }
                if (c != null) dao.save(c)
                session.completeOwnerChat(pending, c)
            } catch (e: kotlinx.coroutines.CancellationException) {
                session.completeOwnerChat(pending, null)
                throw e
            } catch (e: Exception) {
                session.completeOwnerChat(pending, null)
                notices.error(AppLanguageSettings.text(appContext, R.string.shell_cannot_open_chat), e.message.orEmpty())
            }
        }
    }

    fun open(c: Conversation) = session.open(c.id)
    fun openAt(chatId: String, messageId: String) = session.openAt(chatId, messageId)

    fun openConversation(id: String) = session.open(id)

    fun rename(c: Conversation, title: String) = viewModelScope.launch { dao.renameConversation(c.id, title) }

    /** Pinned chats stay in the order they were pinned in; a temporary chat cannot be pinned. */
    fun togglePin(c: Conversation) =
        viewModelScope.launch {
            val fresh = dao.conversation(c.id) ?: return@launch
            if (fresh.incognito) {
                notices.post(AppLanguageSettings.text(appContext, R.string.shell_cannot_pin_temporary))
                return@launch
            }
            if (fresh.pinned) dao.pinConversation(c.id, false, 0) else dao.pinConversation(c.id, true, System.currentTimeMillis())
        }

    fun duplicate(c: Conversation) =
        viewModelScope.launch {
            if (c.incognito) return@launch
            val suffix = AppLanguageSettings.text(appContext, R.string.shell_copy_suffix)
            val baseTitle = if (c.title == dev.flak.ai.data.ConversationTitle.UNTITLED) "" else c.title
            val title = if (baseTitle.isBlank()) suffix.trim() else baseTitle + suffix
            val copy = c.copy(id = uid(), title = title, pinned = false, pinnedAt = 0, updated = System.currentTimeMillis())
            val active = setOf("Connecting", "Preparing", "Streaming", "ToolCall", "Thinking")
            dao.copyChat(copy, dao.history(c.id).map {
                it.copy(id = uid(), conversationId = copy.id, status = if (it.status in active) dev.flak.ai.domain.GenerationState.Cancelled.name else it.status)
            })
            session.open(copy.id)
            notices.post(AppLanguageSettings.text(appContext, R.string.shell_chat_duplicated))
        }

    fun delete(c: Conversation) =
        viewModelScope.launch {
            if (c.incognito) {
                // Closing a temporary chat from its menu: everything it created goes with it.
                rooms?.stop(c.id)
                incognitoChats.purge(c.id) { engine.cancelAndJoin(it) }
                session.leave.value?.let { session.cancelLeave() }
                session.forgetIncognito(c.id)
                notices.post(AppLanguageSettings.text(appContext, R.string.shell_temporary_chat_deleted))
                return@launch
            }
            rooms?.stop(c.id)
            engine.cancelAndJoin(c.id)
            engine.cancelAndJoin(dev.flak.ai.domain.ChatEngine.ownVideoKey(c.id))
            // Photo metadata and open topics have no foreign key to the chat: they go with it, in one
            // transaction (three separate writes left them behind when interrupted). The owner stays.
            dao.deleteChat(c.id)
            prefs.forgetConversations(listOf(c.id))
            if (session.current.value == c.id) session.open(null)
            notices.post(AppLanguageSettings.text(appContext, R.string.shell_chat_deleted))
        }

    /** HIST-02: the chat's whole archive, its one renderer and its title as the file name (ConversationFiles). */
    private val conversationFiles by lazy { dev.flak.ai.domain.history.ConversationFiles(appContext, dao, characters) }

    /** The whole chat as a file named by its title, handed to the system share sheet. */
    fun export(c: Conversation, format: dev.flak.ai.domain.files.FileFormat) = viewModelScope.launch {
        runCatching {
            val (artifact, _) = conversationFiles.export(c.id, format)
            val shared = withContext(Dispatchers.IO) {
                java.io.File(appContext.cacheDir, "exports/share/${dev.flak.ai.data.uid()}/${artifact.name}").apply {
                    parentFile!!.mkdirs(); java.io.File(artifact.path).copyTo(this, overwrite = true)
                }
            }
            // FlaK's own copy is only the source of this share: the shared copy is in the cache, under the chat's title.
            java.io.File(artifact.path).delete()
            dev.flak.ai.ui.components.shareFile(appContext, shared, format.mime)
        }.onFailure { notices.post(AppLanguageSettings.text(appContext, R.string.common_export_failed), it.message.orEmpty(), Notices.Tone.ERROR) }
    }

    /** The name «Зберегти як…» offers: the chat's title with the format's extension. */
    fun exportName(c: Conversation, format: dev.flak.ai.domain.files.FileFormat) = conversationFiles.fileName(conversationFiles.title(c), format)

    /** The whole chat written to where the user picked (the system's document picker: no storage permission). */
    fun exportTo(c: Conversation, format: dev.flak.ai.domain.files.FileFormat, uri: android.net.Uri) = viewModelScope.launch {
        runCatching {
            val (rendered, messages) = conversationFiles.render(c.id, format)
            val bytes = dev.flak.ai.domain.privacy.ExportGate.prepare(rendered, exportName(c, format))
            if (bytes == null) {
                withContext(Dispatchers.IO) { runCatching { android.provider.DocumentsContract.deleteDocument(appContext.contentResolver, uri) } }
                return@launch
            }
            withContext(Dispatchers.IO) { appContext.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) } }
            messages
        }.onSuccess { n -> notices.post(AppLanguageSettings.text(appContext, R.string.file_export_done, exportName(c, format), n), tone = Notices.Tone.SUCCESS) }
            .onFailure { notices.post(AppLanguageSettings.text(appContext, R.string.file_save_failed), it.message.orEmpty(), Notices.Tone.ERROR) }
    }
}

/** The chat toolbar's New Chat keeps the active owner; only a main chat starts a main chat. */
internal fun newChatTarget(conversation: Conversation?): ShellViewModel.Target = when (conversation?.kind) {
    ConversationType.CHARACTER -> conversation.ownerId?.let(ShellViewModel.Target::Character) ?: ShellViewModel.Target.Unavailable
    ConversationType.AGENT -> conversation.ownerId?.let(ShellViewModel.Target::Agent) ?: ShellViewModel.Target.Unavailable
    ConversationType.PROJECT -> conversation.ownerId?.let(ShellViewModel.Target::Project) ?: ShellViewModel.Target.Unavailable
    else -> ShellViewModel.Target.Main
}

object Routes {
    const val CHAT = "chat"
}

@Composable
fun FlakApp(shell: ShellViewModel = hiltViewModel()) {
    val appearance by shell.appearance.collectAsStateWithLifecycle()
    val selected = appearance ?: return
    FlakTheme(selected.mode, selected.dynamic, selected.palette, selected.imported) {
        val renderer = rememberMarkdownRenderer()
        CompositionLocalProvider(LocalMarkdown provides renderer, LocalNotices provides shell.notices) {
            ProvideWindowLayout { Shell(shell) }
            dev.flak.ai.ui.components.MetadataExportHost()
        }
    }
}

@Composable
private fun DrawerLabel(text: String) {
    Text(
        text,
        Modifier.padding(start = 14.dp, top = 16.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * One nav row, ChatGPT-style: 40dp height, transparent background (selected state is just a
 * subtle tint at 6% alpha, never a filled box), 18dp outline icon, single-line body text. The
 * selected colour is the row's container at 6% alpha — enough to read the position, never enough
 * to compete with the chat list below.
 */
@Composable
private fun NavRow(icon: ImageVector, label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val selectedBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
    Surface(
        onClick = onClick,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) selectedBg else Color.Transparent,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            // Every drawer icon has one colour (the user, 2026-10-16: grey and green icons side by side); the row's background
            // and the label's weight say which is selected.
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(14.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Medium else androidx.compose.ui.text.font.FontWeight.Normal,
                ),
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ActionConfirmationSheet(p: dev.flak.ai.domain.android.PendingConfirmation, onShown: () -> Unit, onDecision: (Boolean) -> Unit) {
    val haptics = LocalHapticFeedback.current
    // Only the two buttons decide. A scrim tap, Back, a swipe or a system-driven dismissal (e.g.
    // while the keyboard closes) used to be recorded as "the user cancelled" although the user
    // never saw or answered the sheet; now the sheet simply stays until a button is tapped.
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden })
    dev.flak.ai.ui.components.FlakBottomSheet(
        onDismissRequest = {},
        sheetState = state,
        sheetGesturesEnabled = false,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        modifier = Modifier.testTag("action-confirmation-sheet"),
    ) {
        // Composed inside the sheet's own window: the request is really on screen.
        LaunchedEffect(p.id) { onShown() }
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            // Hierarchy: who asks · what · the exact parameters · risk · decision.
            Text(stringResource(R.string.shell_action_requested, p.requester), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Text(p.title, style = MaterialTheme.typography.headlineSmall)
            if (p.detail.isNotBlank()) Surface(
                shape = dev.flak.ai.ui.components.FlakMenuTokens.rowShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) { Text(p.detail, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) }
            if (p.risk == dev.flak.ai.domain.android.ActionRisk.SENSITIVE)
                Text(stringResource(R.string.shell_action_sensitive), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp))
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ onDecision(false) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.common_cancel)) }
                Button({ haptics.performHapticFeedback(HapticFeedbackType.Confirm); onDecision(true) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(p.confirmLabel) }
            }
        }
    }
}

@Composable
private fun Shell(shell: ShellViewModel) {
    val reducedMotion = LocalMotion.current.reduced
    val nav = rememberNavController()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var styledSnackbar by remember { mutableStateOf<Notices.Notice?>(null) }
    var chatComposerHeight by remember { mutableStateOf(96.dp) }
    val context = LocalContext.current
    val chatVm: ChatViewModel = hiltViewModel()
    val modelsVm: ModelsViewModel = hiltViewModel()
    var picker by remember { mutableStateOf<ModelSlot?>(null) }
    // Text model chosen from inside a chat: owner-typed chats get a per-conversation override.
    var chatPicker by remember { mutableStateOf(false) }
    var chatImagePicker by remember { mutableStateOf(false) }
    // "image" (Tools, start screen) enters Image Mode; "photo" (chat settings, a failed photo) only sets the generator.
    var chatImagePickerEntersMode by remember { mutableStateOf(false) }
    var chatBriefPicker by remember { mutableStateOf(false) }
    var chatVideoPicker by remember { mutableStateOf(false) }
    var chatResearchPicker by remember { mutableStateOf(false) }
    var chatSpeechPicker by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Conversation?>(null) }
    var deleting by remember { mutableStateOf<Conversation?>(null) }
    var pickingRoom by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        shell.notices.events.collectLatest { n ->
            snackbar.currentSnackbarData?.dismiss()
            styledSnackbar = n
            // Transient confirmations (no diagnostics to read, success/info tone) auto-dismiss in
            // ~2 s; anything with details or an error/warning tone stays long enough to read.
            val fast = n.details.isBlank() && n.tone in setOf(Notices.Tone.SUCCESS, Notices.Tone.INFO)
            try {
                val result = kotlinx.coroutines.coroutineScope {
                    if (fast) launch {
                        kotlinx.coroutines.delay(2_000)
                        if (styledSnackbar?.id == n.id) snackbar.currentSnackbarData?.dismiss()
                    }
                    snackbar.showSnackbar(n.text, actionLabel = n.actionLabel,
                        withDismissAction = n.action != null || n.details.isNotBlank(),
                        duration = when {
                            fast -> SnackbarDuration.Indefinite
                            n.action != null || n.details.isNotBlank() || n.text.length > 60 -> SnackbarDuration.Long
                            else -> SnackbarDuration.Short
                        })
                }
                if (result == SnackbarResult.ActionPerformed) n.action?.invoke()
            } finally {
                if (styledSnackbar?.id == n.id) styledSnackbar = null
            }
        }
    }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: Routes.CHAT
    val visibleConversation by shell.current.collectAsStateWithLifecycle()
    LaunchedEffect(route, visibleConversation) {
        shell.visibleChat(visibleConversation.takeIf { route == Routes.CHAT })
    }
    val layout = LocalWindowLayout.current
    fun go(target: String) {
        fun navigateNow() {
            if (target == Routes.CHAT) {
                if (route != Routes.CHAT && !nav.popBackStack(Routes.CHAT, inclusive = false)) {
                    nav.navigate(Routes.CHAT) { launchSingleTop = true }
                }
            } else if (target != route) {
                nav.navigate(target) { launchSingleTop = true }
            }
        }
        if (!drawer.isClosed && !layout.persistentNavigation) {
            scope.launch {
                try { drawer.close() } finally { navigateNow() }
            }
        } else {
            navigateNow()
        }
    }
    // Back in a chat shows the chat list; Back on that list leaves FlaK, as a messenger does (UI-27, the user's choice). Every
    // chat is this one destination, so Back left FlaK from any chat at once. A list the user opened closes on Back as before.
    var listFromBack by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(drawer.isClosed) { if (drawer.isClosed) listFromBack = false }
    BackHandler(drawer.isOpen && !listFromBack && !layout.persistentNavigation) { scope.launch { drawer.close() } }
    BackHandler(route == Routes.CHAT && drawer.isClosed && !layout.persistentNavigation) {
        listFromBack = true
        scope.launch { drawer.open() }
    }
    // Left from the list: FlaK comes back to the chat, not to the list.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { if (listFromBack) scope.launch { drawer.snapTo(DrawerValue.Closed) } }
    LaunchedEffect(Unit) { shell.navigation.collect { go(it) } }
    val chatRequest by shell.chatRequest.collectAsStateWithLifecycle()
    LaunchedEffect(chatRequest) {
        if (chatRequest != 0L) {
            go(Routes.CHAT)
            shell.consumeChatRequest()
        }
    }
    val whatsNew by shell.whatsNew.collectAsStateWithLifecycle()
    whatsNew?.takeIf { it.isNotEmpty() }?.let { notes ->
        dev.flak.ai.ui.settings.WhatsNewDialog(
            notes,
            shell.version,
            onDismiss = shell::dismissWhatsNew,
            onAll = {
                shell.dismissWhatsNew()
                go("settings/about")
            },
        )
    }
    val drawerBody: @Composable () -> Unit = {
            DrawerContent(
                shell,
                route,
                onNewChat = {
                    shell.newChat()
                    go(Routes.CHAT)
                },
                onNewIncognito = {
                    shell.newIncognito()
                    go(Routes.CHAT)
                },
                onOpenChat = {
                    shell.open(it)
                    go(Routes.CHAT)
                },
                onNavigate = ::go,
                onRename = { renaming = it },
                onDelete = { deleting = it },
                onNewRoom = { pickingRoom = true },
            )
    }
    if (pickingRoom) {
        val candidates by shell.roomCandidates.collectAsStateWithLifecycle()
        dev.flak.ai.ui.room.RoomPicker(candidates, onCreate = { ids ->
            pickingRoom = false
            shell.newRoom(ids)
            go(Routes.CHAT)
        }, dismiss = { pickingRoom = false })
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    // Leaving a screen always hides the keyboard.
    LaunchedEffect(route) { focusManager.clearFocus() }
    // DEVICE FAIL (dev.15): opening the drawer with the composer focused left Gboard up, covering
    // the drawer. Keyed on drawer.isOpen (not the button click) so this also covers the swipe-to-open
    // gesture, not just the hamburger tap. Closing the drawer leaves the composer free to
    // refocus and reopen the keyboard normally, same as before this fix.
    LaunchedEffect(drawer.isOpen) { if (drawer.isOpen) focusManager.clearFocus() }
    val motion = LocalMotion.current
    val topLevelDrawerRoutes = remember {
        setOf("usage", "settings", "images", "library", "projects", "characters", "agents", "research", "search")
    }
    val mainContent: @Composable () -> Unit = {
        Box {
            NavHost(
                    nav,
                    Routes.CHAT,
                    enterTransition = {
                        if (targetState.destination.route in topLevelDrawerRoutes) fadeIn(motion.emphasized(180))
                        else fadeIn(motion.emphasized(220)) + slideInHorizontally(motion.emphasized(240)) { it / 12 }
                    },
                    exitTransition = { fadeOut(motion.quick(140)) },
                    popEnterTransition = { fadeIn(motion.emphasized(180)) },
                    popExitTransition = {
                        if (initialState.destination.route in topLevelDrawerRoutes && targetState.destination.route == Routes.CHAT) {
                            fadeOut(motion.quick(160))
                        } else {
                            fadeOut(motion.quick(160)) + slideOutHorizontally(motion.emphasized(220)) { it / 12 }
                        }
                    },
                ) {
                    composable(Routes.CHAT) {
                        val current by shell.current.collectAsStateWithLifecycle()
                        val chats by shell.conversations.collectAsStateWithLifecycle()
                        val c = chats.find { it.id == current }
                        val workspaceVm: dev.flak.ai.ui.agents.AgentWorkspaceViewModel = androidx.hilt.navigation.compose.hiltViewModel()
                        // SCR-18 (audit 9.5.0): kept through a rotation in the system's file picker, which recreates FlaK; a PDF became a .pdf of text.
                        var exportFormat by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(dev.flak.ai.domain.files.FileFormat.TXT) }
                        val chatFileTarget = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { uri: android.net.Uri? ->
                            if (uri != null) c?.let { shell.exportTo(it, exportFormat, uri) }
                        }
                        val zipTarget = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")) { uri: android.net.Uri? ->
                            val id = current
                            if (uri != null && id != null) workspaceVm.exportAll(id, uri)
                        }
                        ChatRoute(
                            chatVm,
                            ChatCallbacks(
                                openDrawer = if (layout.persistentNavigation) null else ({ scope.launch { drawer.open() } }),
                                newChat = { shell.newChat(newChatTarget(c)) },
                                pickModel = { slot ->
                                    when {
                                        slot == "photo" || slot == "image" -> { chatImagePickerEntersMode = slot == "image"; chatImagePicker = true }
                                        slot == "video" -> chatVideoPicker = true
                                        slot == "research" -> chatResearchPicker = true
                                        ModelSlot.of(slot) == ModelSlot.PHOTO_BRIEF -> chatBriefPicker = true
                                        slot == "audio" -> chatSpeechPicker = true
                                        ModelSlot.of(slot) == ModelSlot.TEXT -> chatPicker = true
                                        else -> picker = ModelSlot.of(slot)
                                    }
                                },
                                navigate = ::go,
                                openImage = { value -> nav.navigate("viewer?path=${android.net.Uri.encode(value.substringAfter('|'))}&conversationId=${android.net.Uri.encode((c?.id ?: current).orEmpty())}") },
                                rename = { renaming = c },
                                togglePin = { c?.let(shell::togglePin) },
                                duplicate = { c?.let(shell::duplicate) },
                                delete = { deleting = c },
                                export = { format -> c?.let { shell.export(it, format) } },
                                saveAs = { format -> c?.let { chat -> exportFormat = format; runCatching { chatFileTarget.launch(shell.exportName(chat, format)) } } },
                                workspace = c?.takeIf { it.kind == ConversationType.AGENT }?.let { chat ->
                                    { action: dev.flak.ai.ui.agents.WorkspaceAction ->
                                        if (action == dev.flak.ai.ui.agents.WorkspaceAction.EXPORT_ALL) zipTarget.launch(dev.flak.ai.ui.agents.AgentWorkspaceViewModel.zipName(chat.title))
                                        else workspaceVm.run(chat.id, action)
                                    }
                                },
                                newIncognito = {
                                    shell.newIncognito(
                                        when (c?.kind) {
                                            ConversationType.CHARACTER -> c.ownerId?.let { ShellViewModel.Target.Character(it) }
                                            ConversationType.AGENT -> c.ownerId?.let { ShellViewModel.Target.Agent(it) }
                                            ConversationType.PROJECT -> c.ownerId?.let { ShellViewModel.Target.Project(it) }
                                            else -> null
                                        } ?: ShellViewModel.Target.Main
                                    )
                                },
                                 openContext = {
                                     when (c?.kind) {
                                         ConversationType.CHARACTER -> c.ownerId?.let { go("character/$it") }
                                         ConversationType.AGENT -> c.ownerId?.let { go("agent/$it") }
                                         ConversationType.PROJECT -> c.ownerId?.let { go("project/$it") }
                                         else -> Unit
                                     }
                                 },
                                openImageWithConversation = { value, chatId ->
                                    nav.navigate("viewer?path=${android.net.Uri.encode(value.substringAfter('|'))}&conversationId=${android.net.Uri.encode(chatId.ifBlank { (c?.id ?: current).orEmpty() })}")
                                },
                            ),
                            onComposerHeight = { chatComposerHeight = it },
                        )
                    }
                    composable("projects") { ProjectsRoute(onBack = { nav.popBackStack() }, open = { nav.navigate("project/$it") }) }
                    composable("project/{id}") { e ->
                        ProjectDetailRoute(
                            e.arguments?.getString("id").orEmpty(),
                            onBack = { nav.popBackStack() },
                            openChat = { conversation ->
                                shell.open(conversation)
                                go(Routes.CHAT)
                            },
                            newChat = { projectId, agentId ->
                                shell.newChat(if (agentId != null) ShellViewModel.Target.Agent(agentId) else ShellViewModel.Target.Project(projectId))
                                go(Routes.CHAT)
                            },
                            navigate = { nav.navigate(it) },
                        )
                    }
                    composable("agents") {
                        AgentsRoute(
                            onBack = { nav.popBackStack() },
                            edit = { nav.navigate("agent/$it") },
                            openChat = { go(Routes.CHAT) },
                            start = { agent ->
                                shell.newChat(ShellViewModel.Target.Agent(agent.id))
                                go(Routes.CHAT)
                            },
                        )
                    }
                    // SCR-07 (audit 9.5.0): «Створити агента проєкту» passes its project; undeclared, the query was dropped and the agent
                    // was made outside the project.
                    composable("agent/{id}?project={project}", arguments = listOf(androidx.navigation.navArgument("project") {
                        type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null
                    })) { e ->
                        val agentId = e.arguments?.getString("id").orEmpty()
                        AgentEditorRoute(agentId, onBack = { nav.popBackStack() }, openRuns = { nav.navigate("agent/$agentId/runs") })
                    }
                    composable("agent/{id}/runs") {
                        dev.flak.ai.ui.agents.AgentRunsRoute(onBack = { nav.popBackStack() }, openChat = { conversationId ->
                            shell.openConversation(conversationId)
                            go(Routes.CHAT)
                        })
                    }
                    composable("characters") {
                        CharactersRoute(
                            onBack = { nav.popBackStack() },
                            open = { nav.navigate("character/$it") },
                            start = { id ->
                                shell.newChat(ShellViewModel.Target.Character(id))
                                go(Routes.CHAT)
                            },
                            continueChat = { id ->
                                shell.continueCharacter(id)
                                go(Routes.CHAT)
                            },
                        )
                    }
                    composable("character/{id}") {
                        CharacterDetailRoute(
                            onBack = { nav.popBackStack() },
                            openChat = { conversation ->
                                shell.open(conversation)
                                go(Routes.CHAT)
                            },
                            newChat = { id ->
                                shell.newChat(ShellViewModel.Target.Character(id))
                                go(Routes.CHAT)
                            },
                            openProviders = { go("settings/providers") },
                        )
                    }
                    composable("character-actions/{id}") {
                        CharacterDetailRoute(
                            onBack = { nav.popBackStack() },
                            openChat = { conversation -> shell.open(conversation); go(Routes.CHAT) },
                            newChat = { id -> shell.newChat(ShellViewModel.Target.Character(id)); go(Routes.CHAT) },
                            openProviders = { go("settings/providers") },
                            focusActions = true,
                        )
                    }
                    composable("research") { ResearchListRoute(onBack = { nav.popBackStack() }, open = { nav.navigate("research/$it") }, pickModel = { picker = ModelSlot.RESEARCH }) }
                    composable("research/{id}") { e -> ResearchDetailRoute(e.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() }) }
                    composable("images") {
                        ImagesRoute(
                            onBack = { nav.popBackStack() },
                            pickModel = { picker = ModelSlot.IMAGE },
                            open = { nav.navigate("image/$it") },
                            toChat = { go(Routes.CHAT) },
                        )
                    }
                    composable("image/{id}",
                        enterTransition = { fadeIn(motion.quick(220)) },
                        popExitTransition = { fadeOut(motion.quick(180)) }) { e ->
                        ImageViewerRoute(
                            e.arguments?.getString("id").orEmpty(),
                            onBack = { nav.popBackStack() },
                            toChat = { go(Routes.CHAT) },
                        )
                    }
                    composable(
                        "viewer?path={path}&conversationId={conversationId}",
                        arguments = listOf(
                            androidx.navigation.navArgument("path") { type = androidx.navigation.NavType.StringType; defaultValue = "" },
                            androidx.navigation.navArgument("conversationId") { type = androidx.navigation.NavType.StringType; defaultValue = "" },
                        ),
                        enterTransition = { fadeIn(motion.quick(220)) },
                        popExitTransition = { fadeOut(motion.quick(180)) },
                    ) { e -> ImageViewerRoute(path = e.arguments?.getString("path").orEmpty(), conversationId = e.arguments?.getString("conversationId").orEmpty(), onBack = { nav.popBackStack() }) }
                    composable("library") {
                        LibraryRoute(
                            onBack = { nav.popBackStack() },
                            openImage = { path -> nav.navigate("viewer?path=${android.net.Uri.encode(path)}&conversationId=") },
                            openChat = { id ->
                                shell.open(Conversation(id = id))
                                go(Routes.CHAT)
                            },
                        )
                    }
                    composable("search") {
                        SearchRoute(
                            onBack = { nav.popBackStack() },
                            openChat = { id ->
                                shell.open(Conversation(id = id))
                                go(Routes.CHAT)
                            },
                            navigate = { nav.navigate(it) },
                            openMessage = { chat, message -> shell.openAt(chat, message); go(Routes.CHAT) },
                        )
                    }
                    composable("settings") { SettingsHome(onBack = { nav.popBackStack() }, open = { id -> if (id == "agents") nav.navigate("agents") else nav.navigate("settings/$id") }) }
                    composable("settings/connectors") {
                        ConnectorsRoute(
                            onBack = { nav.popBackStack() },
                            openGoogle = { nav.navigate("settings/connectors/google") },
                        )
                    }
                    composable("settings/connectors/google") {
                        GoogleConnectorRoute(
                            onBack = { nav.popBackStack() },
                            openDrive = { nav.navigate("settings/connectors/google/drive") },
                            openDocs = { nav.navigate("settings/connectors/google/docs") },
                            openSheets = { nav.navigate("settings/connectors/google/sheets") },
                        )
                    }
                    composable("settings/connectors/google/drive") {
                        DrivePickerRoute(
                            kind = DrivePickerKind.Drive,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("settings/connectors/google/docs") {
                        DrivePickerRoute(
                            kind = DrivePickerKind.Docs,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("settings/connectors/google/sheets") {
                        DrivePickerRoute(
                            kind = DrivePickerKind.Sheets,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("settings/{section}") { e ->
                        SettingsSectionRoute(e.arguments?.getString("section").orEmpty(), onBack = { nav.popBackStack() }, pickModel = { picker = it }, navigate = { nav.navigate(it) })
                    }
                    composable("usage") { UsageRoute(onBack = { nav.popBackStack() }) }
                }
            val noticeBottom = if (route == Routes.CHAT) chatComposerHeight + 8.dp else 24.dp
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).imePadding().padding(bottom = noticeBottom)) { data ->
                val notice = styledSnackbar?.takeIf { it.text == data.visuals.message && it.actionLabel == data.visuals.actionLabel }
                    ?: Notices.Notice(data.visuals.message, actionLabel = data.visuals.actionLabel)
                FlakNotice(notice, onAction = data::performAction, onDismiss = data::dismiss,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
        }
    }
    if (layout.persistentNavigation) {
        // Expanded windows: navigation pane stays visible; no redundant menu button.
        PermanentNavigationDrawer(drawerContent = drawerBody, content = mainContent)
    } else {
        ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = route == Routes.CHAT || drawer.isOpen, drawerContent = drawerBody, content = mainContent)
    }
    picker?.let { slot ->
        ModelPickerSheet(modelsVm, slot, onManageProviders = {
            picker = null
            go("settings/providers")
        }) { picker = null }
    }
    val pendingAction by shell.confirmation.collectAsStateWithLifecycle()
    pendingAction?.let { p -> key(p.id) { ActionConfirmationSheet(p, onShown = { shell.shown(p.id) }, onDecision = { shell.respond(p.id, it) }) } }
    if (chatPicker || chatImagePicker || chatVideoPicker || chatResearchPicker) {
        // MODEL-01: each chat picker checks the model this chat uses (ChatUiState, resolved as its requests are), not the app's default.
        val chatModels by chatVm.state.collectAsStateWithLifecycle()
        if (chatPicker)
            ModelPickerSheet(modelsVm, ModelSlot.TEXT, onPicked = { chatVm.chooseModel(it) }, selectedRef = chatModels.model?.ref.orEmpty(), onManageProviders = {
                chatPicker = false
                go("settings/providers")
            }) { chatPicker = false }
        if (chatImagePicker)
            ModelPickerSheet(modelsVm, ModelSlot.IMAGE, onPicked = { chatVm.chooseImageModel(it, enterImageMode = chatImagePickerEntersMode) }, selectedRef = chatModels.imageModel?.ref.orEmpty(), onManageProviders = {
                chatImagePicker = false
                chatVm.cancelGeneratorChange()
                go("settings/providers")
            }) { chatImagePicker = false; chatVm.cancelGeneratorChange() }
        if (chatVideoPicker)
            ModelPickerSheet(modelsVm, ModelSlot.VIDEO, onPicked = { chatVm.chooseVideoModel(it) }, selectedRef = chatModels.videoModel?.ref.orEmpty(), onManageProviders = {
                chatVideoPicker = false
                go("settings/providers")
            }) { chatVideoPicker = false }
        if (chatResearchPicker)
            ModelPickerSheet(modelsVm, ModelSlot.RESEARCH, onPicked = { chatVm.chooseResearchModel(it) }, selectedRef = chatModels.researchModel?.ref.orEmpty(), onManageProviders = {
                chatResearchPicker = false
                go("settings/providers")
            }) { chatResearchPicker = false }
    }
    if (chatBriefPicker) {
        // The model that writes her photo's brief: hers when she has one (read first by ModelResolver.photoBrief), else the default.
        val own by chatVm.characterBriefModel.collectAsStateWithLifecycle()
        val hers = !own.isNullOrBlank()
        ModelPickerSheet(modelsVm, ModelSlot.PHOTO_BRIEF, onPicked = { e -> if (hers) chatVm.chooseCharacterBriefModel(e) else modelsVm.select(ModelSlot.PHOTO_BRIEF, e) },
            selectedRef = own?.takeIf { hers }, onManageProviders = {
                chatBriefPicker = false
                go("settings/providers")
            }) { chatBriefPicker = false }
    }
    if (chatSpeechPicker) dev.flak.ai.ui.chat.SpeechPickerSheet(chatVm) { chatSpeechPicker = false }
    renaming?.let { c ->
        EditTextDialog(stringResource(R.string.shell_chat_title), shownChatTitle(c.title), dismiss = { renaming = null }) {
            shell.rename(c, it)
            renaming = null
        }
    }
    deleting?.let { c ->
        if (c.incognito) ConfirmDialog(stringResource(R.string.shell_close_temporary_title), stringResource(R.string.shell_close_temporary_body), confirm = stringResource(R.string.shell_close), dismiss = { deleting = null }) { shell.delete(c) }
        else ConfirmDialog(stringResource(R.string.shell_delete_chat_title, shownChatTitle(c.title)), stringResource(R.string.shell_delete_chat_body), dismiss = { deleting = null }) { shell.delete(c) }
    }
    // Leaving an open temporary chat (another chat, a new chat, a notification): confirm first.
    val leave by shell.leave.collectAsStateWithLifecycle()
    if (leave != null)
        ConfirmDialog(stringResource(R.string.shell_close_temporary_title), stringResource(R.string.shell_close_temporary_body), confirm = stringResource(R.string.shell_close), dismiss = shell::cancelLeave) { shell.confirmLeave() }
}

/** Modal sheet on compact/medium windows; a persistent pane (kept left of a vertical fold) on expanded. */
@Composable
private fun DrawerSheet(content: @Composable ColumnScope.() -> Unit) {
    val layout = LocalWindowLayout.current
    if (layout.persistentNavigation) {
        val width = layout.fold?.takeIf { it.vertical && it.left > 240.dp }?.left?.coerceAtMost(ContentWidth.NavigationPane) ?: ContentWidth.NavigationPane
        PermanentDrawerSheet(Modifier.width(width), drawerContainerColor = MaterialTheme.colorScheme.surface, content = content)
    } else {
        // Reference drawer leaves roughly one fifth of the chat visible on a phone.
        // The window's width (split screen and pop-up windows included), not the display's.
        val phoneWidth = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() }
        ModalDrawerSheet(Modifier.width((phoneWidth * 0.85f).coerceAtMost(340.dp)),
            drawerContainerColor = MaterialTheme.colorScheme.surface,
            drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp), content = content)
    }
}

@Composable
private fun DrawerContent(
    shell: ShellViewModel,
    route: String,
    onNewChat: () -> Unit,
    onNewIncognito: () -> Unit,
    onOpenChat: (Conversation) -> Unit,
    onNavigate: (String) -> Unit,
    onRename: (Conversation) -> Unit,
    onDelete: (Conversation) -> Unit,
    onNewRoom: () -> Unit = {},
) {
    val chats by shell.conversations.collectAsStateWithLifecycle()
    val current by shell.current.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    DrawerSheet {
        // ChatGPT-style header: app name on the left, one circular search button on the right.
        // The profile/account affordance is no longer pinned to the header; it lives in the
        // bottom row alongside Settings so the header stays minimal and the primary CTA is
        // unmistakably the search.
        Row(
            Modifier.fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The FlaK mark and the FLAK wordmark (the identity of 2026-10-23), in the theme's text colour.
            dev.flak.ai.ui.components.FlakMark(Modifier.testTag("drawer-logo"), size = 28.dp, decorative = true)
            Spacer(Modifier.width(12.dp))
            dev.flak.ai.ui.components.FlakWordmark(Modifier.testTag("drawer-title"), height = 11.dp)
            Spacer(Modifier.weight(1f))
            Surface(
                onClick = { onNavigate("search") },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(themedIcon("search", dev.flak.ai.ui.components.FlakIcons.search), stringResource(R.string.shell_search), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        // Primary navigation block: Зображення, Бібліотека, Проекти, Персонажі, Агенти, …
        // 8dp vertical gap between rows (ChatGPT's drawer is tight), no card backgrounds.
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            NavRow(themedIcon("image", dev.flak.ai.ui.components.FlakIcons.image), stringResource(R.string.shell_images), route.startsWith("image")) { onNavigate("images") }
            NavRow(dev.flak.ai.ui.components.FlakIcons.library, stringResource(R.string.shell_library), route == "library") { onNavigate("library") }
            NavRow(dev.flak.ai.ui.components.FlakIcons.projects, stringResource(R.string.shell_projects), route.startsWith("project")) { onNavigate("projects") }
            NavRow(themedIcon("character", dev.flak.ai.ui.components.FlakIcons.characters), stringResource(R.string.shell_characters), route.startsWith("character")) { onNavigate("characters") }
            NavRow(dev.flak.ai.ui.components.FlakIcons.agents, stringResource(R.string.shell_agents), route.startsWith("agent")) { onNavigate("agents") }
            NavRow(dev.flak.ai.ui.components.FlakIcons.research, stringResource(R.string.shell_deep_research), route.startsWith("research")) { onNavigate("research") }
            // «Спільний чат персонажів» (experimental): a room of several characters and the user.
            val rooms by shell.roomsEnabled.collectAsStateWithLifecycle()
            if (rooms) NavRow(themedIcon("character", dev.flak.ai.ui.components.FlakIcons.characters), stringResource(R.string.room_new), false,
                Modifier.testTag("drawer-new-room"), onClick = onNewRoom)
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        // Chat list: pinned group + a single flat "Recent" group, like ChatGPT's single Recent
        // section. Incognito / "Новий чат" sentinels stay hidden.
        val (visible, pinned, recent) = remember(chats, current) {
            val v = chats.filter { !it.incognito && (!dev.flak.ai.data.ConversationTitle.isUntitled(it.title) || it.draft.isNotBlank() || it.id == current) }
            val p = v.filter { it.pinned }.sortedByDescending { it.pinnedAt }
            val r = v.filterNot { it.pinned }
            Triple(v, p, r)
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            if (visible.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Text(
                        stringResource(R.string.shell_no_conversations),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                if (pinned.isNotEmpty()) {
                    item(key = "pinned", contentType = "header") { DrawerLabel(stringResource(R.string.shell_pinned_group)) }
                    items(pinned, key = { "pinned-${it.id}" }, contentType = { "chat" }) { c -> ChatRow(c, current, route, haptics, onOpenChat, onRename, shell, onDelete) }
                }
                if (recent.isNotEmpty()) {
                    item(key = "recent", contentType = "header") { DrawerLabel(stringResource(R.string.shell_recent)) }
                    items(recent, key = { "recent-${it.id}" }, contentType = { "chat" }) { c -> ChatRow(c, current, route, haptics, onOpenChat, onRename, shell, onDelete) }
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        // Bottom: big "Новий чат" pill FIRST on the left, then small circular buttons for the
        // remaining destinations (settings, usage). Long-press New chat starts a temporary chat
        // without reintroducing the removed VisibilityOff icon.
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f).height(48.dp).combinedClickable(onClick = onNewChat,
                    onLongClick = onNewIncognito, onLongClickLabel = stringResource(R.string.shell_new_temporary_chat)),
            ) {
                Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Icon(dev.flak.ai.ui.components.FlakIcons.newChat, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.shell_new_chat), style = MaterialTheme.typography.labelLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
            val usageActive = route == "usage"
            Surface(
                onClick = { onNavigate("usage") },
                shape = CircleShape,
                color = if (usageActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(dev.flak.ai.ui.components.FlakIcons.usage, stringResource(R.string.shell_usage), Modifier.size(20.dp),
                        tint = if (usageActive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
                }
            }
            val settingsActive = route.startsWith("settings")
            Surface(
                onClick = { onNavigate("settings") },
                shape = CircleShape,
                color = if (settingsActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(themedIcon("settings", dev.flak.ai.ui.components.FlakIcons.settings), stringResource(R.string.shell_settings), Modifier.size(20.dp),
                        tint = if (settingsActive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
private fun ChatRow(
    c: Conversation,
    current: String?,
    route: String,
    haptics: androidx.compose.ui.hapticfeedback.HapticFeedback,
    onOpenChat: (Conversation) -> Unit,
    onRename: (Conversation) -> Unit,
    shell: ShellViewModel,
    onDelete: (Conversation) -> Unit,
) {
    val selected = current == c.id && route == Routes.CHAT
    val selectedBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
    var menu by remember { mutableStateOf(false) }
    Box {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (selected) selectedBg else Color.Transparent,
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .testTag("drawer-chat")
                .combinedClickable(
                    onClick = { onOpenChat(c) },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    },
                    onLongClickLabel = stringResource(R.string.shell_chat_actions),
                ),
        ) {
            Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                val chatIcon = when (c.kind) {
                    ConversationType.AGENT -> dev.flak.ai.ui.components.FlakIcons.agents
                    ConversationType.CHARACTER -> dev.flak.ai.ui.components.FlakIcons.characters
                    ConversationType.PROJECT -> dev.flak.ai.ui.components.FlakIcons.projects
                    else -> dev.flak.ai.ui.components.FlakIcons.chat
                }
                // One proportion with the navigation rows above: 40dp row, 20dp icon, 14dp gap.
                Icon(chatIcon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(14.dp))
                if (c.pinned) {
                    Icon(Icons.Outlined.PushPin, stringResource(R.string.shell_pinned), Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    shownChatTitle(c.title),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Medium else androidx.compose.ui.text.font.FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) 1f else 0.85f),
                )
            }
        }
        // The chat's own ⋮ menu's rows (the user, 2026-10-23: «Зроби так же компактно як … в самому чаті»): Material's row is 48 dp.
        dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }, Modifier.testTag("drawer-chat-menu")) {
            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.shell_rename), { menu = false; onRename(c) }, Icons.Outlined.DriveFileRenameOutline)
            dev.flak.ai.ui.components.FlakMenuItem(stringResource(if (c.pinned) R.string.shell_unpin else R.string.shell_pin), { menu = false; shell.togglePin(c) }, Icons.Outlined.PushPin)
            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.shell_duplicate), { menu = false; shell.duplicate(c) }, Icons.Outlined.ContentCopy)
            dev.flak.ai.ui.components.FlakMenuDivider()
            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.common_delete), { menu = false; onDelete(c) }, themedIcon("delete", Icons.Outlined.Delete), destructive = true)
        }
    }
}

/** Compact confirmation before a real device action (user control, not content moderation). */


@Composable
fun ProjectGlyph(p: Project, size: androidx.compose.ui.unit.Dp = 22.dp) {
    val color = if (p.color != 0L) Color(p.color.toInt()) else MaterialTheme.colorScheme.primary
    Surface(shape = RoundedCornerShape(7.dp), color = color.copy(alpha = 0.22f), modifier = Modifier.size(size)) {
        Box(contentAlignment = Alignment.Center) {
            if (p.icon.isNotBlank()) Text(p.icon, style = MaterialTheme.typography.labelMedium)
            else Text(p.name.take(1).uppercase(), style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}
