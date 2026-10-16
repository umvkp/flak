@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.flak.ai.ui.chat

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Info
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.flak.ai.data.ConversationType
import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.LocalWindowLayout
import dev.flak.ai.ui.adaptive.readableWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.R
import dev.flak.ai.data.Message
import dev.flak.ai.data.uid
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.Brand
import dev.flak.ai.ui.theme.LocalDarkTheme
import dev.flak.ai.ui.theme.LocalReferenceChatPalette
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.themedIcon
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class ChatCallbacks(
    /** Null when navigation is a persistent pane (expanded windows). */
    val openDrawer: (() -> Unit)?,
    val newChat: () -> Unit,
    val pickModel: (String) -> Unit,
    val navigate: (String) -> Unit,
    val openImage: (String) -> Unit,
    val rename: () -> Unit,
    val togglePin: () -> Unit,
    val duplicate: () -> Unit,
    val delete: () -> Unit,
    val export: (Boolean) -> Unit,
    /** A new temporary chat of the same kind as the open one. */
    val newIncognito: () -> Unit = {},
    val openSettings: () -> Unit = {},
    /** Opens the chat's full context inspector. Defaults to settings when no inspector exists. */
    val openContext: () -> Unit = {},
    /** An agent chat's workspace actions (copy, export); null in other chats. */
    val workspace: ((dev.flak.ai.ui.agents.WorkspaceAction) -> Unit)? = null,
)

@Composable
fun ChatRoute(vm: ChatViewModel, callbacks: ChatCallbacks, onComposerHeight: (androidx.compose.ui.unit.Dp) -> Unit = {}) {
    val state by vm.state.collectAsStateWithLifecycle()
    DisposableEffect(state.conversation?.id) { onDispose { stopVoicePlayback() } }
    val draft by vm.draft.collectAsStateWithLifecycle()
    val draftGeneration by vm.draftGeneration.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val notificationsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> vm.notificationPermission(granted) }
    LaunchedEffect(vm) {
        vm.effects.collect {
            when (it) {
                is ChatEffect.Navigate -> callbacks.navigate(it.route)
                ChatEffect.PickModel -> callbacks.pickModel("text")
                ChatEffect.PickSpeech -> callbacks.pickModel("audio")
                ChatEffect.RequestNotifications -> if (android.os.Build.VERSION.SDK_INT >= 33) runCatching { notificationsPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }
    val focus by vm.focus.collectAsStateWithLifecycle()
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uris.forEach(vm::attach) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ChatViewModel.MAX_IMAGES)) { uris -> uris.forEach(vm::attach) }
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraUri?.let { vm.attach(android.net.Uri.parse(it)) } }
    val voice =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { spoken ->
                vm.updateDraft(if (draft.isBlank()) spoken else "$draft $spoken")
            }
        }
    val voiceIntent = remember { Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM) }
    val voiceAvailable = remember { voiceIntent.resolveActivity(context.packageManager) != null }
    val actions =
        ComposerActions(
            onDraft = vm::updateDraft,
            onSend = vm::send,
            onStop = vm::stop,
            onAttachCamera = {
                val file = File(context.filesDir, "media/${uid()}.jpg").apply { parentFile!!.mkdirs() }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                cameraUri = uri.toString()
                runCatching { camera.launch(uri) }
            },
            onAttachGallery = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onAttachFile = { files.launch(arrayOf("*/*")) },
            onPaste = {
                val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                clip?.getItemAt(0)?.let { item -> if (item.uri != null) vm.attach(item.uri) else vm.pasteText(item.coerceToText(context).toString()) }
            },
            onRemoveAttachment = vm::removeAttachment,
            onMode = vm::setMode,
            onReasoning = vm::setReasoning,
            onVoice = if (voiceAvailable) ({ runCatching { voice.launch(voiceIntent) } }) else null,
            onPickModel = callbacks.pickModel,
            onRequestPreset = vm::chooseRequestPreset,
        )
    val rememberAction: ((Message) -> Unit)? =
        if (state.ownerType == ConversationType.AGENT || state.ownerType == ConversationType.CHARACTER ||
            state.ownerType == ConversationType.MAIN && state.ordinaryMemory) vm::remember else null
    val photoActions = remember(vm, callbacks) { PhotoActions(vm::retryPhoto, regenerate = vm::regeneratePhoto, changeModel = { m -> vm.beginGeneratorChange(m); callbacks.pickModel("photo") }, changeTextModel = { callbacks.pickModel("text") }, useModel = vm::useSuggestedImageModel, alternative = vm::suggestAlternative, stopVideo = vm::stopOwnVideo) }
    val saveImage = remember(vm) { { value: String -> vm.saveImage(value); Unit } }
    val alternative by vm.alternative.collectAsStateWithLifecycle()
    alternative?.let { AlternativeDialog(it, onConfirm = vm::confirmAlternative, onDismiss = vm::dismissAlternative) }
    val researchCard: @Composable (String) -> Unit = { id -> dev.flak.ai.ui.research.ResearchCard(id, openReport = { callbacks.navigate("research/$it") }) }
    val useAsReference = remember(vm) { { value: String -> vm.useAsReference(value); Unit } }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    if (settingsOpen) ChatSettingsSheet(vm, state, callbacks.pickModel) { settingsOpen = false }
    val modelNames by vm.modelNames.collectAsStateWithLifecycle()
    val readingMessageId by vm.readingMessageId.collectAsStateWithLifecycle()
    val voiceJobs by vm.voiceJobs.collectAsStateWithLifecycle()
    val feedbackAction = remember(vm) { { message: Message, value: String -> vm.feedback(message, value); Unit } }
    val readAloudAction = remember(vm) { { message: Message, text: String -> vm.readAloud(message, text); Unit } }
    val roleMarkAction = remember(vm) { { message: Message, model: Boolean -> vm.markRole(message, model); Unit } }
    val developmentAction = remember(vm) { { message: Message -> vm.keepAsDevelopment(message); Unit } }
    CompositionLocalProvider(
        LocalRememberMessage provides rememberAction,
        LocalTurnUsage provides vm::turnUsage,
        LocalDeviceActionSettings provides callbacks.navigate,
        LocalResumeDeviceAction provides vm::resumeDeviceAction,
        LocalPhotoActions provides photoActions,
        LocalSaveImage provides saveImage,
        LocalResearchCard provides researchCard,
        LocalUseAsReference provides useAsReference,
        dev.flak.ai.ui.models.LocalModelNames provides modelNames,
        LocalMessageFeedback provides feedbackAction,
        LocalRoleMark provides roleMarkAction.takeIf { state.ownerType == ConversationType.CHARACTER },
        LocalBrandedWaiting provides (state.ownerType != ConversationType.CHARACTER),
        LocalModelOwnMark provides developmentAction.takeIf { state.ownerType == ConversationType.CHARACTER },
        LocalReadAloud provides readAloudAction,
        LocalReadingMessageId provides readingMessageId,
        LocalVoiceJobs provides voiceJobs,
    ) {
        ChatScreen(
            state,
            draft,
            draftGeneration,
            actions,
            callbacks.copy(openSettings = { settingsOpen = true }),
            onRetry = vm::retry,
            onContinue = vm::continueAnswer,
            onEdit = vm::edit,
            onBranch = vm::branch,
            onDelete = vm::delete,
            onSuggestion = { text, mode ->
                vm.setMode(mode)
                if (text.isNotBlank()) vm.updateDraft(text)
            },
            focus = focus,
            onFocused = vm::focused,
            onLoadEarlier = vm::loadEarlier,
            onComposerHeight = onComposerHeight,
            savedViewport = vm.viewport(state.conversation?.id),
            onViewportChange = { id, viewport -> vm.saveViewport(id, viewport) },
        )
    }
}

@Composable
fun ChatScreen(
    state: ChatUiState,
    draft: String,
    draftGeneration: Int,
    actions: ComposerActions,
    callbacks: ChatCallbacks,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onEdit: (Message, String) -> Unit,
    onBranch: (Message) -> Unit,
    onDelete: (Message) -> Unit,
    onSuggestion: (String, ComposerMode) -> Unit,
    focus: String? = null,
    onFocused: (String) -> Unit = {},
    onLoadEarlier: () -> Unit = {},
    onComposerHeight: (androidx.compose.ui.unit.Dp) -> Unit = {},
    savedViewport: ChatViewport? = null,
    onViewportChange: (String?, ChatViewport) -> Unit = { _, _ -> },
) {
    val items = remember(state.messages) { chatItems(state.messages) }
    // The composer and the top bar never read the messages: they get the same instance while nothing
    // else changes, so a streamed token (a new messages list) does not recompose them.
    val chromeKey = state.copy(messages = emptyList(), contextTokens = 0)
    val chrome = remember(chromeKey) { chromeKey }
    val conversationId = state.conversation?.id
    val selectionState = remember(conversationId) { ChatSelectionState() }
    val list = remember(conversationId) {
        val reversed = items.asReversed()
        val anchoredIndex = savedViewport?.itemKey?.let { key -> reversed.indexOfFirst { it.key == key } } ?: -1
        val index = if (anchoredIndex >= 0) anchoredIndex else savedViewport?.index ?: 0
        LazyListState(index.coerceIn(0, (items.size - 1).coerceAtLeast(0)), savedViewport?.offset ?: 0)
    }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<Message?>(null) }
    val motion = LocalMotion.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Real measured composer height (grows with multiline input, attachments, Send↔Stop never changes it).
    var composerHeight by remember { mutableIntStateOf(0) }
    // Whether the thread follows its end (new text stays visible above the composer).
    // Navigation to the media viewer disposes this screen. Preserve the user's scrolled-away
    // choice alongside LazyListState, or the initial size effect will snap back to the newest item.
    // The one owner of the list position (ChatScrollController): follow, pins, glide, jump, restore.
    val nearEndPx = with(density) { 56.dp.roundToPx() }
    val glideStepPx = with(density) { 40.dp.roundToPx() }
    val scroll = remember(conversationId) { ChatScrollController(list, savedViewport?.follow ?: true, nearEndPx, glideStepPx) }
    var viewportRestored by remember(conversationId) { mutableStateOf(savedViewport == null || savedViewport.follow) }
    LaunchedEffect(conversationId, composerHeight, items.size) {
        if (!viewportRestored && composerHeight > 0 && items.isNotEmpty() && savedViewport != null) {
            scroll.restore(savedViewport, items.asReversed())
            viewportRestored = true
        }
    }
    var leavingForViewer by remember(conversationId) { mutableStateOf(false) }
    fun currentViewport(): ChatViewport = scroll.viewport(items.asReversed())
    LaunchedEffect(conversationId, list, items) {
        snapshotFlow { currentViewport() }.distinctUntilChanged().collect { viewport ->
            if (!leavingForViewer) onViewportChange(conversationId, viewport)
        }
    }
    val composerDp = with(density) { composerHeight.toDp() }
    val imeBottom = rememberImeBottom()
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
        containerColor = if (LocalReferenceChatPalette.current) ChatSurfaceTokens.darkBackground else MaterialTheme.colorScheme.surface,
    ) { padding ->
        // The chat uses a Column so the top bar is a real first child at the top of the layout,
        // not an alignment that Compose may relocate inside an AnimatedContent transition. The
        // message list / landing then take the remaining vertical space (weight=1f) and never
        // overlap the bar. imePadding is applied once on the outer Column for both the list and
        // the composer.
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .consumeWindowInsets(padding)
                // One bottom inset: the keyboard when it is open, the navigation bar otherwise.
                // The composer used its own navigationBarsPadding, which imePadding consumed the
                // moment the keyboard passed the bar: the composer lost the bar's height in one
                // frame, the list's bottom padding followed and the messages jumped.
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)),
        ) {
            // Scaffold's safeDrawing inset already clears the status bar. Adding
            // statusBarsPadding here applied that inset twice on Pixel 10.
            ChatTopBar(
                chrome,
                callbacks,
                Modifier
                    .fillMaxWidth(),
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // «До останнього» (floating, below) shows only once the user has left the end (follow off):
                // while following, the list is pinned to the end and a button there would only flicker
                // in and out with a streaming reply.
                // Keyed on the list: a new chat (or the first load) gets a new LazyListState.
                val showJump = items.isNotEmpty() && scroll.showJump
                AnimatedContent(items.isEmpty(), transitionSpec = { fadeIn(motion.quick(220)).togetherWith(fadeOut(motion.quick(150))) }, label = "landing") { empty ->
                    if (empty) Box(Modifier.fillMaxSize().padding(bottom = composerDp)) { Landing(state, callbacks, onSuggestion) }
                    else
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalChatSelectionState provides selectionState,
                            LocalImeBottom provides imeBottom,
                            // Every chat shows its reply at an even pace (StreamReveal.kt): main, character, project and agent.
                            LocalSmoothStreaming provides true,
                        ) {
                        MessageList(
                            items,
                            state,
                            list,
                            onRetry,
                            onContinue,
                            onEdit = { editing = it },
                            onBranch,
                            { path ->
                                onViewportChange(conversationId, currentViewport())
                                leavingForViewer = true
                                callbacks.openImage(path)
                            },
                            onDelete,
                            bottomInset = composerDp,
                            focus = focus,
                            onFocused = onFocused,
                        scroll = scroll,
                        onLoadEarlier = onLoadEarlier,
                    )
                    }
            }
            val surface = if (LocalReferenceChatPalette.current) ChatSurfaceTokens.darkBackground else MaterialTheme.colorScheme.surface
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .testTag("composer-backdrop")
                    // The whole backdrop: notices stay above it.
                    .onSizeChanged { onComposerHeight(with(density) { it.height.toDp() }) }
                    // Soft fade above an opaque base: text scrolling under it never shows through the
                    // input.
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to surface.copy(alpha = 0f), 1f to surface, startY = 0f, endY = with(density) { ChatSurfaceTokens.composerFade.toPx() }))
                    .padding(top = ChatSurfaceTokens.composerFade)
            ) {
              Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter)) {
                // The list's end clearance: the composer and the fade above it.
                val fadePx = with(density) { ChatSurfaceTokens.composerFade.roundToPx() }
                Box(Modifier.fillMaxWidth().onSizeChanged { if (composerHeight != it.height + fadePx) composerHeight = it.height + fadePx }) {
                    // Composer aligns with the readable chat column on wide windows.
                    Composer(chrome, draft, draftGeneration, actions, Modifier.align(Alignment.BottomCenter).testTag("composer").readableWidth(ContentWidth.Chat + ChatSurfaceTokens.composerSideInset * 2).padding(start = ChatSurfaceTokens.composerSideInset, end = ChatSurfaceTokens.composerSideInset, top = 4.dp).padding(bottom = if (LocalWindowLayout.current.shortHeight) 4.dp else 8.dp))
                }
              }
            }
            // «До останнього» floats just above the composer, off the readable column (End). It is
            // shown only after the user left the end (follow off and not at the bottom), so it never
            // sits over the newest reply, its actions or an error card. It used to sit on an opaque
            // strip added to the composer backdrop: the strip hid the end of the reply above it —
            // with Gboard open it read as a dark block over the answer (Pixel 10, rc.9, MiniMax-M3).
            androidx.compose.animation.AnimatedVisibility(
                showJump,
                enter = scaleIn(LocalMotion.current.spring()) + fadeIn(LocalMotion.current.quick()),
                exit = scaleOut(LocalMotion.current.quick()) + fadeOut(LocalMotion.current.quick()),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = composerDp + ChatSurfaceTokens.jumpButtonGap),
            ) {
                SmallFloatingActionButton(
                    { scope.launch { scroll.jumpToLatest() } },
                    modifier = Modifier.testTag("chat-jump-to-latest")
                        .shadow(dev.flak.ai.ui.theme.LocalThemeMetrics.current.elevation, CircleShape, clip = false),
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp, pressedElevation = 8.dp),
                ) {
                    Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.chat_scroll_to_latest))
                }
            }

            }
        }
    }
    editing?.let { message ->
        EditTextDialog(stringResource(R.string.chat_edit_message), message.text, singleLine = false, dismiss = { editing = null }) {
            onEdit(message, it)
            editing = null
        }
    }
}

@Composable
private fun ChatTopBar(state: ChatUiState, callbacks: ChatCallbacks, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    val c = state.conversation
    val dark = LocalDarkTheme.current
    val controlColor = if (dark) ChatSurfaceTokens.darkControl else MaterialTheme.colorScheme.surfaceContainerHigh
    val controlInk = if (dark) ChatSurfaceTokens.darkControlInk else MaterialTheme.colorScheme.onSurface
    // Pinned to the top of the screen under the system status bar. The pill is rendered INLINE in
    // this Row (menu · pill · actions) instead of as a separate floating element, so it can never
    // drift over a chat message. The middle slot is weighted; menu and actions stay at fixed size.
    Row(
        modifier.fillMaxWidth().padding(top = ChatSurfaceTokens.topControlOffset, start = ChatSurfaceTokens.topControlSideInset, end = ChatSurfaceTokens.topControlSideInset).testTag("chat-header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        callbacks.openDrawer?.let { open ->
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(ChatSurfaceTokens.topControlSize).testTag("chat-header-menu-surface")) {
                IconButton(open, modifier = Modifier.size(ChatSurfaceTokens.topControlSize)) {
                    Icon(themedIcon("menu", dev.flak.ai.ui.components.FlakIcons.menu), stringResource(R.string.chat_open_menu), tint = MaterialTheme.colorScheme.onSurface)
                }
            }
        } ?: Spacer(Modifier.size(ChatSurfaceTokens.topControlSize))
        // The pill lives in the flexible middle of the row, between the menu and the actions.
        // The weighted middle slot takes only the space left by the fixed action buttons.
        // Keep height content-sized: fillMaxHeight here consumes the chat viewport.
        Box(
            Modifier.weight(1f).padding(start = 8.dp, end = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            ActiveContextPill(state, onClick = callbacks.openContext, modifier = Modifier.fillMaxWidth())
        }
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("chat-header-actions-surface")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(callbacks.newChat, modifier = Modifier.size(ChatSurfaceTokens.topControlSize)) {
                Icon(Icons.Outlined.EditNote, stringResource(R.string.chat_new_chat), tint = MaterialTheme.colorScheme.onSurface)
            }
            Box {
                IconButton({ menu = true }, modifier = Modifier.size(ChatSurfaceTokens.topControlSize)) {
                    Icon(Icons.Outlined.MoreVert, stringResource(R.string.chat_actions), tint = MaterialTheme.colorScheme.onSurface)
                }
                dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_settings), { menu = false; callbacks.openSettings() }, Icons.Outlined.Tune)
                    // An owner's temporary chat (a character, an agent, a project): the drawer's long press makes only the
                    // main one, and since bebcd54 nothing on this screen called newIncognito, so a character had none at all.
                    if (c != null && !c.incognito && c.kind != ConversationType.MAIN)
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.shell_new_temporary_chat), { menu = false; callbacks.newIncognito() },
                            Icons.Outlined.VisibilityOff, modifier = Modifier.testTag("chat-new-temporary"))
                    if (c != null) {
                        if (!c.incognito) {
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_rename), { menu = false; callbacks.rename() }, Icons.Outlined.DriveFileRenameOutline)
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_pin), { menu = false; callbacks.togglePin() }, Icons.Outlined.PushPin, selected = c.pinned)
                        }
                        dev.flak.ai.ui.components.FlakMenuDivider()
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_share_markdown), { menu = false; callbacks.export(false) }, Icons.Outlined.Share)
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_export_json), { menu = false; callbacks.export(true) }, Icons.Outlined.DataObject)
                        callbacks.workspace?.takeIf { c.kind == ConversationType.AGENT }?.let { act ->
                            dev.flak.ai.ui.components.FlakMenuDivider()
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ws_copy_context), { menu = false; act(dev.flak.ai.ui.agents.WorkspaceAction.COPY_CONTEXT) }, Icons.Outlined.ContentCopy)
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ws_copy_work), { menu = false; act(dev.flak.ai.ui.agents.WorkspaceAction.COPY_WORK) }, Icons.Outlined.ContentCopy)
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ws_copy_result), { menu = false; act(dev.flak.ai.ui.agents.WorkspaceAction.COPY_RESULT) }, Icons.Outlined.ContentCopy)
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ws_export_result), { menu = false; act(dev.flak.ai.ui.agents.WorkspaceAction.EXPORT_RESULT) }, Icons.Outlined.Share)
                            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.agent_ws_export_all), { menu = false; act(dev.flak.ai.ui.agents.WorkspaceAction.EXPORT_ALL) }, Icons.Outlined.FolderZip)
                        }
                        dev.flak.ai.ui.components.FlakMenuDivider()
                        if (c.incognito) dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_close_temporary_chat), { menu = false; callbacks.delete() }, Icons.Outlined.Close, destructive = true)
                        else dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_delete), { menu = false; callbacks.delete() }, Icons.Outlined.Delete, destructive = true)
                    }
                }
            }
            }
        }
    }
}

/** Where the greeting's centre sits on the start screen: slightly above the middle (optical centre). */
internal const val LANDING_OPTICAL_CENTER = 0.42f

@Composable
internal fun Landing(state: ChatUiState, callbacks: ChatCallbacks, onSuggestion: (String, ComposerMode) -> Unit) {
    val dark = LocalDarkTheme.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screen = maxHeight
        // The greeting keeps its place whatever comes below it (a provider card, the model choice or
        // the suggestions): only the block under it changes. Scrollable on short windows.
        Layout(
            content = {
                Column(Modifier.testTag("landing-greeting")) {
                    Text(
                        if (state.greetingName.isNotBlank()) stringResource(R.string.chat_greeting_named, state.greetingName) else stringResource(R.string.chat_greeting),
                        style = MaterialTheme.typography.displaySmall.copy(brush = Brand.textBrush(dark)),
                    )
                    Text(
                        when {
                            // A character's gender is unknown: the agent phrase ("готовий") misgendered characters.
                            state.agentName != null && state.ownerType == ConversationType.CHARACTER -> stringResource(R.string.chat_character_ready, state.agentName)
                            state.agentName != null -> stringResource(R.string.chat_agent_ready, state.agentName)
                            state.projectName != null -> stringResource(R.string.chat_project_title, state.projectName)
                            else -> stringResource(R.string.chat_how_can_i_help)
                        },
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    )
                }
                Column(Modifier.testTag("landing-actions"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!state.hasProviders)
                        LandingAction(Icons.Outlined.Key, stringResource(R.string.chat_connect_provider), stringResource(R.string.chat_connect_provider_short), "landing-connect-provider") { callbacks.navigate("settings/providers") }
                    else if (state.model == null)
                        LandingAction(Icons.Outlined.SmartToy, stringResource(R.string.chat_pick_text_model), null, "landing-pick-model") { callbacks.pickModel("text") }
                    else {
                        // The chat's model, one tap from the start screen.
                        Surface(
                            onClick = { callbacks.pickModel("text") },
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.testTag("landing-model"),
                        ) {
                            Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.SmartToy, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text(dev.flak.ai.ui.models.ModelIdentity.of(state.model).title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 260.dp))
                                Icon(Icons.Outlined.ArrowDropDown, stringResource(R.string.landing_change_model), Modifier.size(20.dp))
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val textHelpPrompt = stringResource(R.string.chat_suggest_text_help_prompt)
                            val explainPrompt = stringResource(R.string.chat_suggest_explain_prompt)
                            val codePrompt = stringResource(R.string.chat_suggest_code_prompt)
                            // Without an image generator the choice opens first; choosing one turns image mode on.
                            Suggestion(Icons.Outlined.Image, stringResource(R.string.chat_create_image), "landing-image") {
                                if (state.imageModel == null) callbacks.pickModel("image") else onSuggestion("", ComposerMode.IMAGE)
                            }
                            Suggestion(Icons.Outlined.TravelExplore, stringResource(R.string.chat_mode_research), "landing-research") { onSuggestion("", ComposerMode.RESEARCH) }
                            Suggestion(Icons.Outlined.EditNote, stringResource(R.string.chat_suggest_text_help)) { onSuggestion(textHelpPrompt, ComposerMode.CHAT) }
                            Suggestion(Icons.Outlined.Lightbulb, stringResource(R.string.chat_suggest_explain)) { onSuggestion(explainPrompt, ComposerMode.CHAT) }
                            Suggestion(Icons.Outlined.Code, stringResource(R.string.chat_suggest_code)) { onSuggestion(codePrompt, ComposerMode.CHAT) }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).readableWidth(ContentWidth.Chat).padding(horizontal = 28.dp).testTag("landing"),
        ) { measurables, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity)
            val greeting = measurables[0].measure(loose)
            val actions = measurables[1].measure(loose)
            val gap = 28.dp.roundToPx()
            val edge = 12.dp.roundToPx()
            val height = screen.roundToPx()
            val top = (height * LANDING_OPTICAL_CENTER - greeting.height / 2f).toInt().coerceAtLeast(edge)
            val total = maxOf(height, top + greeting.height + gap + actions.height + edge)
            layout(constraints.maxWidth, total) {
                greeting.place(0, top)
                actions.place(0, top + greeting.height + gap)
            }
        }
    }
}

/** One compact start action: a single row, the hint on one line (FlaK 3.0 E6). */
@Composable
private fun LandingAction(icon: ImageVector, title: String, hint: String?, tag: String, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel), modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Suggestion(icon: ImageVector, label: String, tag: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = if (tag != null) Modifier.testTag(tag) else Modifier, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel), color = MaterialTheme.colorScheme.surfaceContainerLow, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun MessageList(
    items: List<ChatItem>,
    state: ChatUiState,
    list: LazyListState,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onEdit: (Message) -> Unit,
    onBranch: (Message) -> Unit,
    onOpenImage: (String) -> Unit,
    onDelete: (Message) -> Unit,
    bottomInset: androidx.compose.ui.unit.Dp = 0.dp,
    focus: String? = null,
    onFocused: (String) -> Unit = {},
    scroll: ChatScrollController,
    onLoadEarlier: () -> Unit = {},
) {
    // Bottom anchor: the list is laid out bottom-up (reverseLayout), so the newest message always sits
    // at index 0 and "at the bottom" is the fixed point (index 0, offset 0) — never a moving target.
    // A still-growing last message extends its far (top) edge, never its near (bottom, anchored) one,
    // so once pinned at (0, 0) it stays flush with the composer through any amount of growth with no
    // per-frame re-measuring or re-scrolling: no coarse "jump to the unmeasured end" trick, and none of
    // its known quirks (a forward-laid list's own layout bookkeeping going stale under fast, sustained
    // growth of its last item, or that same trick ignoring contentPadding on the way there). The
    // user's own drag switches following off at once and decides again when the scroll settles (near
    // the end → follow); programmatic scrolls never change it.
    val reversedItems = remember(items) { items.asReversed() }
    // History prepend: ChatViewModel.loadEarlier() previously had nothing calling it anywhere in
    // the UI — a conversation past its initial window (PAGE messages) had no way to reach its own
    // older history at all. That is a missing TRIGGER, not an "anchor jumps" bug: the list's own
    // stable per-item keys already keep the visible window anchored once more messages appear at
    // the far (historical, high-index in this reversed layout) end — Compose's LazyColumn re-uses
    // the same composables for the same keys regardless of how many more items exist further away.
    // So this asks the ViewModel for more data once the user has scrolled close to the oldest
    // currently-loaded message; it never scrolls, waits, or re-pins anything itself. Restarting on
    // items.size keeps `reversedItems.lastIndex` current and self-terminates once loadEarlier()
    // stops actually growing the list (nothing left to load).
    LaunchedEffect(list, items.size) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .map { it >= reversedItems.lastIndex - 20 }
            .distinctUntilChanged()
            .collect { nearOldestLoaded -> if (nearOldestLoaded) onLoadEarlier() }
    }
    // Every move of the list goes through ChatScrollController (one owner, docs/CHAT_UI_STABILIZATION.md §3).
    LaunchedEffect(scroll) { scroll.trackUser() }
    LaunchedEffect(scroll) { scroll.runGlides() }
    if (LocalSmoothStreaming.current) LaunchedEffect(scroll) { scroll.holdWhileReading() }
    val reducedMotion = LocalMotion.current.reduced
    LaunchedEffect(scroll) { scroll.keepAnchor(animated = !reducedMotion) }
    // DEVICE FAIL (dev.20 section 42): this used to force `follow = true` on ANY size change,
    // including a background tool-card/image/reply appended to the CURRENT turn while the user had
    // deliberately scrolled up to reread earlier history — yanking their viewport back down mid-read.
    // A new user-authored message is the one unambiguous "take me to the bottom" signal (the user
    // just acted, expecting a reply); any other new item (an assistant reply, a tool card, an image)
    // only keeps the thread pinned if it was ALREADY following — it never steals the reading position.
    // Pixel 10 recording (19:34): after Send the new message appeared below the visible end and one
    // or two frames later the whole thread jumped up. The list keeps its position by the key of the
    // first visible item, so the item inserted at index 0 (reverse layout) stayed under the edge;
    // an effect then re-pinned index 0 only after that frame was drawn. The anchor is now requested
    // during composition, so the insertion's own measure pass already shows the new message at the
    // end and the thread simply moves up with it. requestScrollToItem (never scrollToItem: it forced
    // a remeasure mid-layout, the Regenerate crash) is meant to be called from composition.
    // The user's own message is pinned at once; a reply row that appears under it while following
    // («Пише…», a tool card) is scrolled into view smoothly instead: pinned at once it lifted the
    // whole thread by its height in one frame (Pixel 10 rc.6 recording).
    scroll.onNewestComposed(items.lastOrNull())?.let { apply -> SideEffect(apply) }
    // Opened from a notification: show that result (its end, when it is the last item).
    LaunchedEffect(focus, items.size) {
        val target = focus ?: return@LaunchedEffect
        val index = items.indexOfFirst { it.key == target }
        if (index >= 0) {
            scroll.focus(index, items.lastIndex)
            onFocused(target)
        }
    }
    // Reverse layout keeps item 0 anchored while the IME changes the viewport. Scrolling to item 0
    // on every measured IME frame made the list jump between images behind modal sheets, because
    // those sheets take focus and close the keyboard. Only repair a genuinely displaced anchor
    // after the composer itself changes size; insertion/focus handling above covers new messages.
    // Declared here, not inside BoxWithConstraints: an effect in that subcomposition is created
    // during the measure pass, and bottomInset changes on every IME frame.
    LaunchedEffect(scroll.follow, bottomInset) { scroll.repinIfFollowing() }
    // Reverse layout anchors the growing newest item at index 0. Repeated timed scrolls compete
    // with IME and image-card remeasurement, so only actual insertion/viewport changes repin it.
    // Full-width list (scrollable everywhere) whose content sits in a readable centered column.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // The theme's side margin (ThemeLayout): 16dp for FlaK's palettes and FlaK Graphite; a narrow phone never gets more.
    val themeSide = dev.flak.ai.ui.theme.LocalThemeLayout.current.chatSideInset
    val side = ((maxWidth - ContentWidth.Chat) / 2).coerceAtLeast(if (maxWidth < 360.dp) minOf(ChatSurfaceTokens.compactSideInset, themeSide) else themeSide)
    LazyColumn(
        state = list,
        reverseLayout = true,
        // The sent message's rise (ChatScrollController.riseOffset): drawn lower and sliding up, never laid out twice.
        modifier = Modifier.fillMaxSize().graphicsLayer { translationY = scroll.riseOffset }.testTag("chat-list"),
        // +20dp: a small visual gap above the composer, never a hardcoded stand-in for its height.
        // contentPadding's top/bottom stay tied to the screen's visual top/bottom regardless of
        // reverseLayout, so "bottom" here is still the gap just above the composer.
        contentPadding = PaddingValues(start = side, end = side, top = ChatSurfaceTokens.topScrollClearance, bottom = bottomInset + ChatSurfaceTokens.listEndGap + with(androidx.compose.ui.platform.LocalDensity.current) { scroll.turnSpace.toDp() }),
        // Bottom-aligned: a short conversation sits on the composer like the end of a long one.
        // spacedBy without an alignment packs at the top, so after the first message of a new chat
        // the message went up under the top bar with the screen empty down to the composer
        // (Pixel 10, rc.10 recording).
        verticalArrangement = Arrangement.spacedBy(ChatSurfaceTokens.messageGap, Alignment.Bottom),
    ) {
        items(reversedItems, key = { it.key }, contentType = { it::class }) { item ->
            // No placement animation: items change height while rendering/streaming, and animating
            // those moves made scrolling look jerky. New messages still fade in.
            when (item) {
                is ChatItem.User -> UserBubble(item.message, onEdit, onBranch, onOpenImage, onDelete)
                is ChatItem.Assistant -> AssistantMessage(item, state.running, onRetry, onContinue, onBranch, onOpenImage, onDelete)
                is ChatItem.Tool -> Box { ToolCard(item.message) }
                is ChatItem.ContextReset -> ContextResetDivider()
            }
        }
    }
    }
}

/**
 * Whether a newly appended item should pull the thread back to the end even if the user had
 * scrolled away to reread earlier history. Only the user's own new message expresses that intent
 * unambiguously (they just acted, expecting a reply); any other addition — an assistant reply, a
 * tool card, an image finishing — must never steal the reading position on its own; it only keeps
 * the thread pinned when the thread was ALREADY following (checked separately by the caller).
 */
internal fun shouldForceFollow(newLastItem: ChatItem?): Boolean = newLastItem is ChatItem.User

/** The newest message (index 0, since the list is laid out bottom-up) is fully in view. */
internal fun isNearEnd(list: LazyListState, slackPx: Int): Boolean {
    if (list.layoutInfo.totalItemsCount == 0) return true
    return list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= slackPx
}
