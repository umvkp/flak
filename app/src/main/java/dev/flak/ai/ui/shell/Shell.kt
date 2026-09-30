@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)

package dev.flak.ai.ui.shell

import androidx.compose.ui.platform.testTag

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import dagger.hilt.android.lifecycle.HiltViewModel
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
import dev.flak.ai.ui.theme.LocalThemeShapes
import dev.flak.ai.ui.theme.LocalThemeMetrics
import dev.flak.ai.ui.theme.LocalThemeVisualColors
import dev.flak.ai.ui.theme.themedIcon
import dev.flak.ai.domain.theme.ThemeSpec
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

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
) : ViewModel() {
    val confirmation = gate.pending

    /** Notes of the version just installed by an update, shown once ("Що нового"). */
    val whatsNew = MutableStateFlow<dev.flak.ai.domain.ReleaseNote?>(null)
    val version = appInfo.build.versionName

    /** Routes asked for from outside the navigation graph (e.g. "Доступне оновлення" → Про FlaK). */
    val navigation = MutableSharedFlow<String>(extraBufferCapacity = 2)

    init {
        viewModelScope.launch { whatsNew.value = appInfo.unseenNotes() }
        // Temporary chats of an ended session (the process was closed) are deleted at start.
        viewModelScope.launch { runCatching { incognitoChats.purgeEnded { engine.cancelAndJoin(it) } } }
        // Update check: only when a source is set, at most once a day (cached), never installs anything.
        viewModelScope.launch {
            val state = runCatching { updates.checkIfDue() }.getOrNull() ?: return@launch
            if (state.available && updates.shouldAnnounce(state)) notices.post("Доступна FlaK ${state.latest?.versionName}", "Детальніше") { navigation.tryEmit("settings/about") }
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
            viewModelScope.launch {
                when (target) {
                    Target.Main -> session.openIncognito()
                    else -> {
                        val base =
                            when (target) {
                                is Target.Project -> Conversation.project(target.id)
                                is Target.Agent -> dao.agent(target.id)?.let { Conversation.agent(it) }
                                is Target.Character -> characters.character(target.id)?.let { Conversation.character(it) }
                                Target.Main -> null
                            } ?: return@launch
                        val c = base.copy(incognito = true, title = "Тимчасовий чат")
                        dao.save(c)
                        session.opened(c)
                    }
                }
            }
        }

    fun dismissWhatsNew() {
        whatsNew.value = null
        viewModelScope.launch { appInfo.markSeen() }
    }

    fun respond(id: Int, allowed: Boolean) = gate.respond(id, allowed)

    val conversations = dao.conversations().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val projects = dao.projects().map { it.filter { p -> !p.archived } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val current = session.current

    /** A notification asked to show a chat (see [Session.openAt]). */
    val chatRequest = session.chatRequest

    fun consumeChatRequest() = session.consumeChatRequest()

    fun visibleChat(id: String?) = visibility.showingChat(id)

    /** ownerId → avatar glyph for agent/character chats in the drawer. */
    val ownerGlyphs =
        combine(dao.agents(), characters.characters()) { agents, chars ->
            agents.associate { it.id to it.avatar.ifBlank { "🤖" } } + chars.associate { it.id to it.avatar.ifBlank { it.name.take(1).uppercase() } }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    data class Appearance(val mode: String, val dynamic: Boolean, val palette: String, val imported: ThemeSpec?, val recover: Boolean)

    val appearance: StateFlow<Appearance?> =
        combine(prefs.values, themes.themes) { settings, installed ->
            val requested = settings["palette"] ?: "Default"
            val available = requested == "Default" || requested == "Mint" || requested in installed
            val selected = if (available) requested else "Default"
            Appearance(settings["theme"] ?: "System", settings["dynamic"] == "true", selected, installed[selected], !available)
        }.onEach { if (it.recover) prefs.set("palette", "Default") }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** What a new conversation belongs to; this is the only way conversation types are created. */
    sealed interface Target {
        data object Main : Target

        data class Project(val id: String) : Target

        data class Agent(val id: String) : Target

        data class Character(val id: String) : Target
    }

    fun newChat(target: Target = Target.Main) = session.leaving { newChatNow(target) }

    private fun newChatNow(target: Target) {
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
        viewModelScope.launch {
            val c =
                when (target) {
                    Target.Main -> return@launch
                    is Target.Project -> Conversation.project(target.id)
                    is Target.Agent -> dao.agent(target.id)?.let { Conversation.agent(it) }
                    is Target.Character -> characters.character(target.id)?.let { Conversation.character(it) }
                } ?: return@launch
            dao.save(c)
            session.open(c.id)
        }
    }

    fun open(c: Conversation) = session.open(c.id)

    fun rename(c: Conversation, title: String) = viewModelScope.launch { dao.save(c.copy(title = title)) }

    /** Pinned chats stay in the order they were pinned in; a temporary chat cannot be pinned. */
    fun togglePin(c: Conversation) =
        viewModelScope.launch {
            val fresh = dao.conversation(c.id) ?: return@launch
            if (fresh.incognito) {
                notices.post("Тимчасовий чат не можна закріпити")
                return@launch
            }
            dao.save(if (fresh.pinned) fresh.copy(pinned = false, pinnedAt = 0) else fresh.copy(pinned = true, pinnedAt = System.currentTimeMillis()))
        }

    fun duplicate(c: Conversation) =
        viewModelScope.launch {
            if (c.incognito) return@launch
            val copy = c.copy(id = uid(), title = c.title + " · копія", pinned = false, pinnedAt = 0, updated = System.currentTimeMillis())
            dao.save(copy)
            dao.history(c.id).forEach { dao.save(it.copy(id = uid(), conversationId = copy.id)) }
            session.open(copy.id)
            notices.post("Чат продубльовано")
        }

    fun delete(c: Conversation) =
        viewModelScope.launch {
            if (c.incognito) {
                // Closing a temporary chat from its menu: everything it created goes with it.
                incognitoChats.purge(c.id) { engine.cancelAndJoin(it) }
                session.leave.value?.let { session.cancelLeave() }
                session.forgetIncognito(c.id)
                notices.post("Тимчасовий чат видалено")
                return@launch
            }
            engine.cancelAndJoin(c.id)
            // CharacterPhoto has no cascading foreign key to Conversation, so deleting just this
            // chat would otherwise leave its photo metadata behind forever (harmless no-op for a
            // non-character chat: the query simply matches nothing).
            characters.deletePhotosFor(c.id)
            // Deleting a conversation never deletes its owner (agent/character/project).
            dao.delete(c)
            if (session.current.value == c.id) session.open(null)
            notices.post("Чат видалено")
        }

    fun export(c: Conversation, json: Boolean, onResult: (String) -> Unit) =
        viewModelScope.launch { onResult(ConversationExport.render(c, dao.history(c.id), json)) }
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
        CompositionLocalProvider(LocalMarkdown provides renderer) { ProvideWindowLayout { Shell(shell) } }
    }
}

@Composable
private fun Shell(shell: ShellViewModel) {
    val reducedMotion = LocalMotion.current.reduced
    val nav = rememberNavController()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var transient by remember { mutableStateOf<Notices.Notice?>(null) }
    var transientVisible by remember { mutableStateOf(false) }
    var chatComposerHeight by remember { mutableStateOf(96.dp) }
    val context = LocalContext.current
    val chatVm: ChatViewModel = hiltViewModel()
    val modelsVm: ModelsViewModel = hiltViewModel()
    var picker by remember { mutableStateOf<ModelSlot?>(null) }
    // Text model chosen from inside a chat: owner-typed chats get a per-conversation override.
    var chatPicker by remember { mutableStateOf(false) }
    var chatImagePicker by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Conversation?>(null) }
    var deleting by remember { mutableStateOf<Conversation?>(null) }
    LaunchedEffect(Unit) {
        shell.notices.events.collect { n ->
            if (n.transient) {
                if (transientVisible && transient?.text == n.text && transient?.icon == n.icon) return@collect
                snackbar.currentSnackbarData?.dismiss()
                transient = n
                transientVisible = true
                return@collect
            }
            transientVisible = false
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val result = snackbar.showSnackbar(n.text, actionLabel = n.actionLabel,
                    withDismissAction = n.action != null || n.details.isNotBlank(),
                    duration = if (n.action != null || n.details.isNotBlank() || n.text.length > 60) SnackbarDuration.Long else SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) n.action?.invoke()
            }
        }
    }
    LaunchedEffect(transient?.id) {
        if (transient == null) return@LaunchedEffect
        delay(2_400)
        transientVisible = false
        if (!reducedMotion) delay(180)
        transient = null
    }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: Routes.CHAT
    val visibleConversation by shell.current.collectAsStateWithLifecycle()
    LaunchedEffect(route, visibleConversation) {
        shell.visibleChat(visibleConversation.takeIf { route == Routes.CHAT })
    }
    fun go(target: String) {
        scope.launch { drawer.close() }
        if (target == Routes.CHAT) nav.popBackStack(Routes.CHAT, inclusive = false)
        else nav.navigate(target) { launchSingleTop = true }
    }
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    LaunchedEffect(Unit) { shell.navigation.collect { go(it) } }
    val chatRequest by shell.chatRequest.collectAsStateWithLifecycle()
    LaunchedEffect(chatRequest) {
        if (chatRequest != 0L) {
            go(Routes.CHAT)
            shell.consumeChatRequest()
        }
    }
    val whatsNew by shell.whatsNew.collectAsStateWithLifecycle()
    whatsNew?.let { note ->
        dev.flak.ai.ui.settings.WhatsNewDialog(
            note,
            shell.version,
            onDismiss = shell::dismissWhatsNew,
            onAll = {
                shell.dismissWhatsNew()
                go("settings/about")
            },
        )
    }
    val layout = LocalWindowLayout.current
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
            )
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    // Leaving a screen always hides the keyboard.
    LaunchedEffect(route) { focusManager.clearFocus() }
    // DEVICE FAIL (dev.15): opening the drawer with the composer focused left Gboard up, covering
    // the drawer. Keyed on drawer.isOpen (not the button click) so this also covers the swipe-to-open
    // gesture, not just the hamburger tap — same clearFocus() the tap-outside/route-change paths
    // above already use to hide the keyboard, so closing the drawer leaves the composer free to
    // refocus and reopen the keyboard normally, same as before this fix.
    LaunchedEffect(drawer.isOpen) { if (drawer.isOpen) focusManager.clearFocus() }
    val mainContent: @Composable () -> Unit = {
        // A tap on empty space (not consumed by a control) dismisses the keyboard, as in Gemini.
        Box(Modifier.pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) }) {
            SharedTransitionLayout {
                NavHost(
                    nav,
                    Routes.CHAT,
                    enterTransition = { if (reducedMotion) fadeIn(tween(0)) else fadeIn(tween(220, delayMillis = 40)) + slideInHorizontally(tween(260, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))) { it / 10 } },
                    exitTransition = { fadeOut(tween(if (reducedMotion) 0 else 120)) },
                    popEnterTransition = { fadeIn(tween(if (reducedMotion) 0 else 220)) },
                    popExitTransition = { if (reducedMotion) fadeOut(tween(0)) else fadeOut(tween(160)) + slideOutHorizontally(tween(240)) { it / 10 } },
                ) {
                    composable(Routes.CHAT) {
                        val current by shell.current.collectAsStateWithLifecycle()
                        val chats by shell.conversations.collectAsStateWithLifecycle()
                        val c = chats.find { it.id == current }
                        CompositionLocalProvider(LocalImageSharedScope provides this@SharedTransitionLayout, LocalImageVisibilityScope provides this) { ChatRoute(
                            chatVm,
                            ChatCallbacks(
                                openDrawer = if (layout.persistentNavigation) null else ({ scope.launch { drawer.open() } }),
                                newChat = { shell.newChat() },
                                pickModel = { slot ->
                                    when {
                                        slot == "photo" -> chatImagePicker = true
                                        ModelSlot.of(slot) == ModelSlot.TEXT -> chatPicker = true
                                        else -> picker = ModelSlot.of(slot)
                                    }
                                },
                                navigate = ::go,
                                openImage = { value -> nav.navigate("viewer?path=${java.net.URLEncoder.encode(value.substringAfter('|'), "UTF-8")}&conversationId=${java.net.URLEncoder.encode(current.orEmpty(), "UTF-8")}") },
                                rename = { renaming = c },
                                togglePin = { c?.let(shell::togglePin) },
                                duplicate = { c?.let(shell::duplicate) },
                                delete = { deleting = c },
                                export = { json -> c?.let { shell.export(it, json) { text -> shareText(context, text) } } },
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
                            ),
                            onComposerHeight = { chatComposerHeight = it },
                        ) }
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
                            start = { agent ->
                                shell.newChat(ShellViewModel.Target.Agent(agent.id))
                                go(Routes.CHAT)
                            },
                        )
                    }
                    composable("agent/{id}") { e -> AgentEditorRoute(e.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() }) }
                    composable("characters") {
                        CharactersRoute(
                            onBack = { nav.popBackStack() },
                            open = { nav.navigate("character/$it") },
                            start = { id ->
                                shell.newChat(ShellViewModel.Target.Character(id))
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
                            sharedScope = this@SharedTransitionLayout,
                            animatedScope = this,
                            onBack = { nav.popBackStack() },
                            pickModel = { picker = ModelSlot.IMAGE },
                            open = { nav.navigate("image/$it") },
                            toChat = { go(Routes.CHAT) },
                        )
                    }
                    composable("image/{id}",
                        enterTransition = { fadeIn(tween(if (reducedMotion) 0 else 220)) },
                        popExitTransition = { fadeOut(tween(if (reducedMotion) 0 else 180)) }) { e ->
                        ImageViewerRoute(
                            e.arguments?.getString("id").orEmpty(),
                            sharedScope = this@SharedTransitionLayout,
                            animatedScope = this,
                            onBack = { nav.popBackStack() },
                            toChat = { go(Routes.CHAT) },
                        )
                    }
                    composable("viewer?path={path}&conversationId={conversationId}",
                        enterTransition = { fadeIn(tween(if (reducedMotion) 0 else 220)) },
                        popExitTransition = { fadeOut(tween(if (reducedMotion) 0 else 180)) }) { e -> ImageViewerRoute(path = e.arguments?.getString("path").orEmpty(), conversationId = e.arguments?.getString("conversationId").orEmpty(), sharedScope = this@SharedTransitionLayout, animatedScope = this, onBack = { nav.popBackStack() }) }
                    composable("library") {
                        LibraryRoute(
                            onBack = { nav.popBackStack() },
                            openImage = { path -> nav.navigate("viewer?path=${java.net.URLEncoder.encode(path, "UTF-8")}&conversationId=") },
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
                        )
                    }
                    composable("settings") { SettingsHome(onBack = { nav.popBackStack() }, open = { if (it == "agents") nav.navigate("agents") else nav.navigate("settings/$it") }) }
                    composable("settings/{section}") { e ->
                        SettingsSectionRoute(e.arguments?.getString("section").orEmpty(), onBack = { nav.popBackStack() }, pickModel = { picker = it }, navigate = { nav.navigate(it) })
                    }
                    composable("usage") { UsageRoute(onBack = { nav.popBackStack() }) }
                }
            }
            val noticeBottom = if (route == Routes.CHAT) chatComposerHeight + 8.dp else 24.dp
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).imePadding().padding(bottom = noticeBottom))
            AnimatedVisibility(
                visible = transientVisible && transient != null,
                modifier = Modifier.align(Alignment.BottomCenter).imePadding().padding(bottom = noticeBottom),
                enter = if (reducedMotion) EnterTransition.None else fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 3 },
                exit = if (reducedMotion) ExitTransition.None else fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 3 },
            ) {
                transient?.let { notice ->
                    val visuals = LocalThemeVisualColors.current
                    Surface(shape = RoundedCornerShape(LocalThemeShapes.current.notice), color = visuals.noticeBackground,
                        tonalElevation = dev.flak.ai.ui.theme.LocalThemeMetrics.current.elevation) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (notice.icon == Notices.Icon.IMAGE) Icon(Icons.Outlined.Image, contentDescription = null,
                                tint = visuals.noticeText, modifier = Modifier.size(18.dp))
                            Text(notice.text, color = visuals.noticeText, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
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
    if (chatPicker)
        ModelPickerSheet(modelsVm, ModelSlot.TEXT, onPicked = { chatVm.chooseModel(it) }, onManageProviders = {
            chatPicker = false
            go("settings/providers")
        }) { chatPicker = false }
    val pendingAction by shell.confirmation.collectAsStateWithLifecycle()
    pendingAction?.let { p -> ActionConfirmationSheet(p, onDecision = { shell.respond(p.id, it) }) }
    if (chatImagePicker)
        ModelPickerSheet(modelsVm, ModelSlot.IMAGE, onPicked = { chatVm.chooseImageModel(it) }, onManageProviders = {
            chatImagePicker = false
            go("settings/providers")
        }) { chatImagePicker = false }
    renaming?.let { c ->
        EditTextDialog("Назва чату", c.title, dismiss = { renaming = null }) {
            shell.rename(c, it)
            renaming = null
        }
    }
    deleting?.let { c ->
        if (c.incognito) ConfirmDialog("Закрити тимчасовий чат?", "Історія цього чату буде видалена.", confirm = "Закрити", dismiss = { deleting = null }) { shell.delete(c) }
        else ConfirmDialog("Видалити «${c.title}»?", "Повідомлення цього чату буде видалено з пристрою.", dismiss = { deleting = null }) { shell.delete(c) }
    }
    // Leaving an open temporary chat (another chat, a new chat, a notification): confirm first.
    val leave by shell.leave.collectAsStateWithLifecycle()
    if (leave != null)
        ConfirmDialog("Закрити тимчасовий чат?", "Історія цього чату буде видалена.", confirm = "Закрити", dismiss = shell::cancelLeave) { shell.confirmLeave() }
}

/** Modal sheet on compact/medium windows; a persistent pane (kept left of a vertical fold) on expanded. */
@Composable
private fun DrawerSheet(content: @Composable ColumnScope.() -> Unit) {
    val layout = LocalWindowLayout.current
    if (layout.persistentNavigation) {
        val width = layout.fold?.takeIf { it.vertical && it.left > 240.dp }?.left?.coerceAtMost(ContentWidth.NavigationPane) ?: ContentWidth.NavigationPane
        PermanentDrawerSheet(Modifier.width(width), drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow, content = content)
    } else {
        // Reference drawer leaves roughly one fifth of the chat visible on a phone.
        val phoneWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
        ModalDrawerSheet(Modifier.width((phoneWidth * 0.8f).coerceAtMost(320.dp)),
            drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            drawerShape = RoundedCornerShape(topEnd = LocalThemeShapes.current.sheet,
                bottomEnd = LocalThemeShapes.current.sheet), content = content)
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
) {
    val chats by shell.conversations.collectAsStateWithLifecycle()
    val current by shell.current.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var moreExpanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(route) {
        if (route.startsWith("research") || route.startsWith("image") || route == "library") moreExpanded = true
    }
    DrawerSheet {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            item {
                Row(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    FlakMark(size = 32.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("FlaK", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    Surface(onClick = { onNavigate("search") }, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Box(Modifier.size(LocalThemeMetrics.current.rowHeight), contentAlignment = Alignment.Center) { Icon(themedIcon("search", Icons.Outlined.Search), "Пошук", Modifier.size(LocalThemeMetrics.current.iconSize)) }
                    }
                }
            }
            item { NavRow(Icons.Outlined.Folder, "Проєкти", route.startsWith("project")) { onNavigate("projects") } }
            item { NavRow(Icons.Outlined.SmartToy, "Агенти", route.startsWith("agent")) { onNavigate("agents") } }
            item { NavRow(themedIcon("character", Icons.Outlined.Face), "Персонажі", route.startsWith("character")) { onNavigate("characters") } }
            item(key = "secondary-navigation") {
                Column(Modifier.animateContentSize()) {
                    Row(
                        Modifier.fillMaxWidth().height(34.dp).testTag("drawer-more").combinedClickable(onClick = { moreExpanded = !moreExpanded }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.width(12.dp))
                        Text("Інше", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AnimatedVisibility(moreExpanded) {
                        Column {
                            NavRow(Icons.Outlined.TravelExplore, "Deep Research", route.startsWith("research")) { onNavigate("research") }
                            NavRow(themedIcon("image", dev.flak.ai.ui.components.ReferenceGlyphs.images), "Зображення", route.startsWith("image")) { onNavigate("images") }
                            NavRow(dev.flak.ai.ui.components.ReferenceGlyphs.library, "Бібліотека", route == "library") { onNavigate("library") }
                        }
                    }
                }
            }
            item(key = "chat-divider") { HorizontalDivider(Modifier.padding(top = 10.dp, bottom = 2.dp)) }
            // Temporary chats never appear in history.
            val visible = chats.filter { !it.incognito && (it.title != "Новий чат" || it.draft.isNotBlank() || it.id == current) }
            val pinned = visible.filter { it.pinned }.sortedByDescending { it.pinnedAt }
            val recent = visible.filterNot { it.pinned }
            val groups =
                listOf(
                    "Закріплені" to pinned,
                    "Нещодавні" to recent.filter { it.kind == ConversationType.MAIN || it.kind == ConversationType.PROJECT },
                    "Чати з агентами" to recent.filter { it.kind == ConversationType.AGENT },
                    "Чати з персонажами" to recent.filter { it.kind == ConversationType.CHARACTER },
                )
            if (visible.isEmpty()) {
                item { DrawerLabel("Нещодавні") }
                item { Text("Тут з’являться ваші розмови", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            groups.filter { it.second.isNotEmpty() }.forEach { (label, group) ->
            item(key = "label:$label") { DrawerLabel(label) }
            items(group, key = { it.id }) { c ->
                var menu by remember { mutableStateOf(false) }
                Box {
                    Surface(
                        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip),
                        color = if (current == c.id && route == Routes.CHAT) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent,
                        modifier =
                            Modifier.fillMaxWidth().height((LocalThemeMetrics.current.rowHeight - 4.dp).coerceAtLeast(40.dp)).testTag("drawer-chat").combinedClickable(
                                onClick = { onOpenChat(c) },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    menu = true
                                },
                                onLongClickLabel = "Дії з чатом",
                            ),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val chatIcon = when (c.kind) {
                                ConversationType.AGENT -> Icons.Outlined.SmartToy
                                ConversationType.CHARACTER -> Icons.Outlined.Face
                                ConversationType.PROJECT -> Icons.Outlined.Folder
                                else -> Icons.Outlined.ChatBubbleOutline
                            }
                            Icon(chatIcon, null, Modifier.size(LocalThemeMetrics.current.iconSize), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            if (c.pinned) {
                                Icon(Icons.Outlined.PushPin, "Закріплено", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)) {
                        DropdownMenuItem({ Text("Перейменувати") }, { menu = false; onRename(c) }, leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) })
                        DropdownMenuItem({ Text(if (c.pinned) "Відкріпити" else "Закріпити") }, { menu = false; shell.togglePin(c) }, leadingIcon = { Icon(Icons.Outlined.PushPin, null) })
                        DropdownMenuItem({ Text("Дублювати") }, { menu = false; shell.duplicate(c) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) })
                        DropdownMenuItem({ Text("Видалити", color = MaterialTheme.colorScheme.error) }, { menu = false; onDelete(c) }, leadingIcon = { Icon(themedIcon("delete", Icons.Outlined.Delete), null, tint = MaterialTheme.colorScheme.error) })
                    }
                }
            }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = onNewChat, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact), color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f).height(44.dp)) {
                Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Icon(Icons.Outlined.EditNote, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(7.dp))
                    Text("Новий чат", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimary)
                }
            }
            IconButton(onNewIncognito) { Icon(Icons.Outlined.VisibilityOff, "Новий тимчасовий чат") }
            IconButton({ onNavigate("settings") }) { Icon(themedIcon("settings", Icons.Outlined.Settings), "Налаштування") }
            IconButton({ onNavigate("usage") }) { Icon(Icons.Outlined.QueryStats, "Використання") }
        }
    }
}

/** Compact confirmation before a real device action (user control, not content moderation). */
@Composable
private fun ActionConfirmationSheet(p: dev.flak.ai.domain.android.PendingConfirmation, onDecision: (Boolean) -> Unit) {
    val haptics = LocalHapticFeedback.current
    ModalBottomSheet(onDismissRequest = { onDecision(false) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Text("${p.requester} хоче виконати дію", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(p.title, style = MaterialTheme.typography.headlineSmall)
            if (p.detail.isNotBlank()) Text(p.detail, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp))
            if (p.risk == dev.flak.ai.domain.android.ActionRisk.SENSITIVE)
                Text("Ця дія впливає на зовнішній світ або ваші дані.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ onDecision(false) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Скасувати") }
                Button({ haptics.performHapticFeedback(HapticFeedbackType.Confirm); onDecision(true) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(p.confirmLabel) }
            }
        }
    }
}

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

@Composable
private fun DrawerLabel(text: String) {
    Text(text, Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun NavRow(icon: ImageVector, label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.height((LocalThemeMetrics.current.rowHeight - 4.dp).coerceAtLeast(40.dp)), shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip), color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(LocalThemeMetrics.current.iconSize), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
