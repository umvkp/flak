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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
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
import dev.flak.ai.ui.models.ModelIdentity
import dev.flak.ai.ui.models.ModelIdentitySheet
import dev.flak.ai.ui.models.ModelTitleText
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.data.Message
import dev.flak.ai.data.uid
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.Brand
import dev.flak.ai.ui.theme.LocalDarkTheme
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
            onToggleWeb = vm::toggleWeb,
            onReasoning = vm::setReasoning,
            onVoice = if (voiceAvailable) ({ runCatching { voice.launch(voiceIntent) } }) else null,
            onPickModel = callbacks.pickModel,
        )
    val rememberAction: ((Message) -> Unit)? =
        if (state.ownerType == ConversationType.AGENT || state.ownerType == ConversationType.CHARACTER) vm::remember else null
    val photoActions = remember(vm, callbacks) { PhotoActions(vm::retryPhoto, regenerate = vm::regeneratePhoto, changeModel = { callbacks.pickModel("photo") }, changeTextModel = { callbacks.pickModel("text") }, useModel = vm::useSuggestedImageModel) }
    val saveImage = remember(vm) { { value: String -> vm.saveImage(value); Unit } }
    val researchCard: @Composable (String) -> Unit = { id -> dev.flak.ai.ui.research.ResearchCard(id, openReport = { callbacks.navigate("research/$it") }) }
    val useAsReference = remember(vm) { { value: String -> vm.useAsReference(value); Unit } }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    if (settingsOpen) ChatSettingsSheet(vm, state, callbacks.pickModel) { settingsOpen = false }
    val modelNames by vm.modelNames.collectAsStateWithLifecycle()
    val readingMessageId by vm.readingMessageId.collectAsStateWithLifecycle()
    val feedbackAction = remember(vm) { { message: Message, value: String -> vm.feedback(message, value); Unit } }
    val readAloudAction = remember(vm) { { message: Message, text: String -> vm.readAloud(message, text); Unit } }
    CompositionLocalProvider(
        LocalRememberMessage provides rememberAction,
        LocalDeviceActionSettings provides callbacks.navigate,
        LocalResumeDeviceAction provides vm::resumeDeviceAction,
        LocalPhotoActions provides photoActions,
        LocalSaveImage provides saveImage,
        LocalResearchCard provides researchCard,
        LocalUseAsReference provides useAsReference,
        dev.flak.ai.ui.models.LocalModelNames provides modelNames,
        LocalMessageFeedback provides feedbackAction,
        LocalReadAloud provides readAloudAction,
        LocalReadingMessageId provides readingMessageId,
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
    val conversationId = state.conversation?.id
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
    val follow = remember(conversationId) { mutableStateOf(savedViewport?.follow ?: true) }
    var viewportRestored by remember(conversationId) { mutableStateOf(savedViewport == null || savedViewport.follow) }
    LaunchedEffect(conversationId, composerHeight, items.size) {
        if (!viewportRestored && composerHeight > 0 && items.isNotEmpty()) {
            val reversed = items.asReversed()
            val keyIndex = savedViewport?.itemKey?.let { key -> reversed.indexOfFirst { it.key == key } } ?: -1
            val index = if (keyIndex >= 0) keyIndex else savedViewport?.index ?: 0
            list.scrollToItem(index.coerceIn(0, reversed.lastIndex), savedViewport?.offset ?: 0)
            androidx.compose.runtime.withFrameNanos { }
            val actualPosition = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == savedViewport?.itemKey }?.offset
            if (actualPosition != null && savedViewport?.anchorPosition != null) {
                list.scrollBy((savedViewport.anchorPosition - actualPosition).toFloat())
            }
            viewportRestored = true
        }
    }
    var leavingForViewer by remember(conversationId) { mutableStateOf(false) }
    fun currentViewport(): ChatViewport {
        val index = list.firstVisibleItemIndex
        // Accessibility/programmatic scrolling does not emit a drag interaction. The measured
        // position is authoritative when leaving for the viewer.
        val anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        return ChatViewport(items.asReversed().getOrNull(index)?.key, index, list.firstVisibleItemScrollOffset,
            follow.value && isNearEnd(list, with(density) { 56.dp.roundToPx() }), anchor?.offset)
    }
    LaunchedEffect(conversationId, list, items) {
        snapshotFlow { currentViewport() }.distinctUntilChanged().collect { viewport ->
            if (!leavingForViewer) onViewportChange(conversationId, viewport)
        }
    }
    val composerDp = with(density) { composerHeight.toDp() }
    Scaffold(
        topBar = { ChatTopBar(state, callbacks) },
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
        containerColor = MaterialTheme.colorScheme.surface,
    ) { padding ->
        // The list fills the whole area and scrolls under the composer; its bottom content padding
        // equals the composer's measured height, so the last line always ends above the input.
        // imePadding is applied once, here, for both.
        Box(Modifier.padding(padding).fillMaxSize().consumeWindowInsets(padding).imePadding()) {
            AnimatedContent(items.isEmpty(), transitionSpec = { fadeIn(motion.quick(220)).togetherWith(fadeOut(motion.quick(150))) }, label = "landing") { empty ->
                if (empty) Box(Modifier.fillMaxSize().padding(bottom = composerDp)) { Landing(state, callbacks, onSuggestion) }
                else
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
                        followState = follow,
                        onLoadEarlier = onLoadEarlier,
                    )
            }
            val atBottom by remember { derivedStateOf { !list.canScrollBackward } }
            // The list's bottom clearance (bottomInset + 20.dp, ChatScreen below) only exists at the
            // true scroll end — exactly where this button is hidden (!atBottom). At any other offset
            // the list fills the whole area behind it, so a centered button sits directly over
            // whatever message/image happens to be there. Sitting at BottomEnd (off the centered
            // readable column most content lives in) plus its own elevated, opaque-backed circle
            // keeps it legible over any content instead of relying on a gap that isn't there.
            androidx.compose.animation.AnimatedVisibility(
                items.isNotEmpty() && !atBottom,
                enter = scaleIn(LocalMotion.current.spring()) + fadeIn(LocalMotion.current.quick()),
                exit = scaleOut(LocalMotion.current.quick()) + fadeOut(LocalMotion.current.quick()),
                modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = composerDp + 12.dp, end = 16.dp),
            ) {
                SmallFloatingActionButton(
                    {
                        follow.value = true
                        scope.launch { list.scrollToItem(0, 0) }
                    },
                    modifier = Modifier.shadow(dev.flak.ai.ui.theme.LocalThemeMetrics.current.elevation, CircleShape, clip = false),
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp, pressedElevation = 8.dp),
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, "До останнього повідомлення")
                }
            }
            val surface = MaterialTheme.colorScheme.surface
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged {
                        if (composerHeight != it.height) {
                            composerHeight = it.height
                            onComposerHeight(with(density) { it.height.toDp() })
                        }
                    }
                    // Soft fade above an opaque base: text scrolling under it never shows through the input.
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to surface.copy(alpha = 0f), 0.18f to surface, 1f to surface))
                    .padding(top = 12.dp)
            ) {
                // Composer aligns with the readable chat column on wide windows.
                Composer(state, draft, draftGeneration, actions, Modifier.align(Alignment.BottomCenter).testTag("composer").readableWidth(ContentWidth.Chat + 24.dp).padding(start = 12.dp, end = 12.dp, top = 4.dp).navigationBarsPadding().padding(bottom = if (LocalWindowLayout.current.shortHeight) 4.dp else 8.dp))
            }
        }
    }
    editing?.let { message ->
        EditTextDialog("Редагувати повідомлення", message.text, singleLine = false, dismiss = { editing = null }) {
            onEdit(message, it)
            editing = null
        }
    }
}

/** Vertical padding inside the header's model selector. */
private val SelectorPadding = 4.dp

/**
 * A text style's real line height at the current font scale. With Android 14+ non-linear font
 * scaling Compose scales an sp line height in proportion to the (scaled) font size, not by itself.
 */
private fun androidx.compose.ui.unit.Density.lineHeightDp(style: androidx.compose.ui.text.TextStyle): androidx.compose.ui.unit.Dp =
    if (style.fontSize.isSp && style.lineHeight.isSp) style.fontSize.toDp() * (style.lineHeight.value / style.fontSize.value) else style.lineHeight.toDp()

/**
 * "New chat" moves into the overflow menu when the window is narrow for its font size (effective
 * width in text units), so the model name keeps the header's width. Pure; unit-tested.
 */
internal fun compactChatActions(widthDp: Float, fontScale: Float) = widthDp / fontScale.coerceAtLeast(1f) < 340f

@Composable
private fun ChatTopBar(state: ChatUiState, callbacks: ChatCallbacks) {
    var menu by remember { mutableStateOf(false) }
    var modelDetails by remember { mutableStateOf(false) }
    val c = state.conversation
    val density = androidx.compose.ui.platform.LocalDensity.current
    val compact = compactChatActions(LocalWindowLayout.current.widthDp.value, density.fontScale)
    val typography = MaterialTheme.typography
    // Room for the name plus a two-line model subtitle at the current font scale. Computed from the
    // font scale only (not from the name), so switching models never changes the bar's height.
    val barHeight =
        with(density) {
            maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, lineHeightDp(typography.labelLarge) + lineHeightDp(typography.labelSmall) * 2 + SelectorPadding * 2 + 4.dp)
        }
    CenterAlignedTopAppBar(
        navigationIcon = { callbacks.openDrawer?.let { open -> IconButton(open) { Icon(themedIcon("menu", Icons.Default.Menu), "Відкрити меню") } } },
        title = {
            // Takes all the width the bar leaves between its icons (capped only for readability on
            // wide windows); the same width for short and long model names, so the bar never moves.
            // Tap: change the model. Long press (or the accessibility action): its full identity.
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier =
                    Modifier.widthIn(max = ContentWidth.HeaderSelector)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClickLabel = "Змінити модель",
                            onLongClickLabel = "Деталі моделі",
                            onLongClick = { if (state.model != null) modelDetails = true },
                            onClick = { callbacks.pickModel("text") },
                        )
                        .testTag("chat-header-selector"),
            ) {
                Row(Modifier.padding(start = 14.dp, end = 8.dp, top = SelectorPadding, bottom = SelectorPadding), verticalAlignment = Alignment.CenterVertically) {
                    if (state.ownerType == ConversationType.AGENT || state.ownerType == ConversationType.CHARACTER) {
                        Surface(
                            shape = CircleShape,
                            color = if (state.ownerType == ConversationType.CHARACTER) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(28.dp).semantics { contentDescription = if (state.ownerType == ConversationType.CHARACTER) "Персонаж" else "Агент" },
                        ) {
                            val avatarPath = dev.flak.ai.domain.character.CharacterAvatarStore.path(state.ownerAvatar)
                            if (avatarPath != null) AsyncImage(File(avatarPath), state.agentName ?: "Персонаж", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Box(contentAlignment = Alignment.Center) {
                                Text(if (state.ownerAvatar.startsWith("avatar:")) state.agentName?.take(1)?.uppercase() ?: "?"
                                    else state.ownerAvatar.ifBlank { state.agentName?.take(1)?.uppercase() ?: "?" }, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    if (state.incognito) {
                        Icon(Icons.Outlined.VisibilityOff, "Тимчасовий чат", Modifier.size(18.dp).testTag("incognito-indicator"), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (state.incognito && state.agentName == null) "Тимчасовий чат" else state.agentName ?: c?.title?.takeIf { it != "Новий чат" } ?: "FlaK",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // Display name from the provider's metadata (the exact id when there is none);
                        // wraps to a second line before it is ever cut.
                        val model = state.model
                        if (model != null)
                            ModelTitleText(ModelIdentity.of(model), Modifier.testTag("chat-header-model"), MaterialTheme.typography.labelSmall, MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        else Text("Оберіть модель", Modifier.testTag("chat-header-model"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Default.ArrowDropDown, "Змінити модель")
                }
            }
        },
        actions = {
            if (!compact) IconButton(callbacks.newChat) { Icon(Icons.Outlined.EditNote, "Новий чат") }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Дії з чатом") }
                DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)) {
                    if (compact) MenuRow(Icons.Outlined.EditNote, "Новий чат") { menu = false; callbacks.newChat() }
                    state.model?.let { MenuRow(Icons.Outlined.Info, "Деталі моделі") { menu = false; modelDetails = true } }
                    MenuRow(Icons.Outlined.Tune, "Налаштування чату") { menu = false; callbacks.openSettings() }
                    if (!state.incognito) MenuRow(Icons.Outlined.VisibilityOff, "Тимчасовий чат") { menu = false; callbacks.newIncognito() }
                    if (c != null) {
                        HorizontalDivider()
                        if (!c.incognito) {
                            MenuRow(Icons.Outlined.DriveFileRenameOutline, "Перейменувати") { menu = false; callbacks.rename() }
                            MenuRow(Icons.Outlined.PushPin, if (c.pinned) "Відкріпити" else "Закріпити") { menu = false; callbacks.togglePin() }
                            MenuRow(Icons.Outlined.ContentCopy, "Дублювати") { menu = false; callbacks.duplicate() }
                        }
                        MenuRow(Icons.Outlined.Share, "Поділитися Markdown") { menu = false; callbacks.export(false) }
                        MenuRow(Icons.Outlined.DataObject, "Експорт JSON") { menu = false; callbacks.export(true) }
                        HorizontalDivider()
                        if (c.incognito) MenuRow(Icons.Outlined.Close, "Закрити тимчасовий чат", MaterialTheme.colorScheme.error) { menu = false; callbacks.delete() }
                        else MenuRow(Icons.Outlined.Delete, "Видалити", MaterialTheme.colorScheme.error) { menu = false; callbacks.delete() }
                    }
                }
            }
        },
        expandedHeight = barHeight,
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.testTag("chat-header"),
    )
    val model = state.model
    if (modelDetails && model != null) ModelIdentitySheet(ModelIdentity.of(model)) { modelDetails = false }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    DropdownMenuItem({ Text(label, color = tint) }, onClick, leadingIcon = { Icon(icon, null, tint = tint) })
}

@Composable
private fun Landing(state: ChatUiState, callbacks: ChatCallbacks, onSuggestion: (String, ComposerMode) -> Unit) {
    val dark = LocalDarkTheme.current
    // Centered when it fits; scrollable on short windows (landscape + keyboard, large fonts).
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val minHeight = maxHeight
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = minHeight).readableWidth(ContentWidth.Chat).padding(horizontal = 28.dp, vertical = 12.dp), verticalArrangement = Arrangement.Center) {
        Text(
            if (state.greetingName.isNotBlank()) "Привіт, ${state.greetingName}" else "Привіт",
            style = MaterialTheme.typography.displaySmall.copy(brush = Brand.textBrush(dark)),
        )
        Text(
            when {
                state.agentName != null -> "${state.agentName} готовий до роботи"
                state.projectName != null -> "Проєкт «${state.projectName}»"
                else -> "Чим можу допомогти?"
            },
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
        )
        Spacer(Modifier.height(28.dp))
        if (!state.hasProviders)
            OutlinedCard(onClick = { callbacks.navigate("settings/providers") }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Key, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Під’єднайте провайдера", style = MaterialTheme.typography.titleMedium)
                        Text("OpenRouter, OpenAI, Gemini, Anthropic, xAI, Mistral, Groq або власний endpoint. Ключ зберігається зашифровано.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        else if (state.model == null)
            OutlinedCard(onClick = { callbacks.pickModel("text") }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.SmartToy, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Text("Оберіть текстову модель", style = MaterialTheme.typography.titleMedium)
                }
            }
        else
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Suggestion(Icons.Outlined.Image, "Створити зображення") { onSuggestion("", ComposerMode.IMAGE) }
                Suggestion(Icons.Outlined.TravelExplore, "Deep Research") { onSuggestion("", ComposerMode.RESEARCH) }
                Suggestion(Icons.Outlined.EditNote, "Допоможи з текстом") { onSuggestion("Допоможи покращити цей текст:\n", ComposerMode.CHAT) }
                Suggestion(Icons.Outlined.Lightbulb, "Поясни тему") { onSuggestion("Поясни простими словами: ", ComposerMode.CHAT) }
                Suggestion(Icons.Outlined.Code, "Код") { onSuggestion("Напиши код, який ", ComposerMode.CHAT) }
            }
    }
    }
}

@Composable
private fun Suggestion(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel), color = MaterialTheme.colorScheme.surfaceContainerLow, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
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
    followState: MutableState<Boolean> = remember { mutableStateOf(true) },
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
    var follow by followState
    val nearEndPx = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.roundToPx() }
    val reversedItems = remember(items) { items.asReversed() }
    // The list's own available height (set below, from the real layout pass rather than read directly
    // off BoxWithConstraints — a value effects key off directly, mid-measure as the keyboard animates
    // open/closed, which raced scrollToItem's own forced remeasure against the measure pass already in
    // progress and crashed with "performMeasureAndLayout called during measure layout").
    var viewportHeight by remember { mutableIntStateOf(0) }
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
    LaunchedEffect(list) {
        var userScroll = false
        launch {
            list.interactionSource.interactions.collect {
                if (it is androidx.compose.foundation.interaction.DragInteraction.Start) {
                    userScroll = true
                    follow = false
                }
            }
        }
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && userScroll) {
                // Decide on the settled layout (after the fling's last frame).
                androidx.compose.runtime.withFrameNanos { }
                follow = isNearEnd(list, nearEndPx)
                userScroll = false
            }
        }
    }
    // DEVICE FAIL (dev.20 section 42): this used to force `follow = true` on ANY size change,
    // including a background tool-card/image/reply appended to the CURRENT turn while the user had
    // deliberately scrolled up to reread earlier history — yanking their viewport back down mid-read.
    // A new user-authored message is the one unambiguous "take me to the bottom" signal (the user
    // just acted, expecting a reply); any other new item (an assistant reply, a tool card, an image)
    // only keeps the thread pinned if it was ALREADY following — it never steals the reading position.
    var lastObservedKey by rememberSaveable(state.conversation?.id) { mutableStateOf(items.lastOrNull()?.key) }
    LaunchedEffect(items.lastOrNull()?.key) {
        val newest = items.lastOrNull()
        val inserted = lastObservedKey != null && newest?.key != lastObservedKey
        lastObservedKey = newest?.key
        if (inserted && shouldForceFollow(newest)) follow = true
        if (inserted && follow) list.scrollToItem(0, 0)
    }
    // Opened from a notification: show that result (its end, when it is the last item).
    LaunchedEffect(focus, items.size) {
        val target = focus ?: return@LaunchedEffect
        val index = items.indexOfFirst { it.key == target }
        if (index >= 0) {
            follow = index == items.lastIndex
            if (follow) list.scrollToItem(0, 0) else list.scrollToItem(items.lastIndex - index)
            onFocused(target)
        }
    }
    // Reverse layout anchors the growing newest item at index 0. Repeated timed scrolls compete
    // with IME and image-card remeasurement, so only actual insertion/viewport changes repin it.
    // Full-width list (scrollable everywhere) whose content sits in a readable centered column.
    BoxWithConstraints(Modifier.fillMaxSize().onSizeChanged { viewportHeight = it.height }) {
    val side = ((maxWidth - ContentWidth.Chat) / 2).coerceAtLeast(if (maxWidth < 360.dp) 14.dp else 20.dp)
    // The list's own available height changes whenever the keyboard opens or closes (the shared
    // imePadding'd Box above grows or shrinks) or the composer resizes (bottomInset, part of
    // contentPadding). A still-scrolled (0, 0) position doesn't reinterpret itself for a new viewport
    // size on its own — worth a fresh, explicit re-pin, not just a hope that layout keeps up — and this
    // is the one case the streaming-only periodic safety net above doesn't cover, since it can happen
    // well after a reply has finished and that net has stopped running. The keyboard's own open/close
    // is usually animated (several frames of gradually changing height), so this restarts several
    // times in a row; the frame wait before acting keeps each restart's scrollToItem off the same
    // synchronous call stack as the measure pass that produced the new height.
    LaunchedEffect(follow, viewportHeight, bottomInset) {
        if (follow) {
            androidx.compose.runtime.withFrameNanos { }
            if (follow) list.scrollToItem(0, 0)
        }
    }
    LazyColumn(
        state = list,
        reverseLayout = true,
        modifier = Modifier.fillMaxSize().testTag("chat-list"),
        // +20dp: a small visual gap above the composer, never a hardcoded stand-in for its height.
        // contentPadding's top/bottom stay tied to the screen's visual top/bottom regardless of
        // reverseLayout, so "bottom" here is still the gap just above the composer.
        contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = bottomInset + 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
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
