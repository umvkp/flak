@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import dev.flak.ai.ui.models.displayName
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import coil.compose.AsyncImage
import dev.flak.ai.ui.components.ChatTextKeyboardOptions
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.LocalThemeShapes
import dev.flak.ai.ui.theme.LocalReferenceChatPalette
import dev.flak.ai.ui.theme.themedIcon
import dev.flak.ai.ui.components.ToolGlyph
import dev.flak.ai.ui.components.ToolGlyphIcon
import dev.flak.ai.R
import dev.flak.ai.domain.visual.ImagePresetState
import java.io.File

data class ComposerActions(
    val onDraft: (String) -> Unit,
    val onSend: () -> Unit,
    val onStop: () -> Unit,
    val onAttachCamera: () -> Unit,
    val onAttachGallery: () -> Unit,
    val onAttachFile: () -> Unit,
    val onPaste: () -> Unit,
    val onRemoveAttachment: (Attachment) -> Unit,
    val onMode: (ComposerMode) -> Unit,
    val onReasoning: (String?) -> Unit,
    val onVoice: (() -> Unit)?,
    val onPickModel: (String) -> Unit,
    val onRequestPreset: (dev.flak.ai.domain.visual.ImagePresetState) -> Unit = {},
    /** VOICE-01: a long press on the microphone records a voice message (a tap still dictates, when the phone can). */
    val onRecordStart: (() -> Unit)? = null,
    val onRecordCancel: () -> Unit = {},
    val onRecordSend: () -> Unit = {},
)

@Composable
fun Composer(state: ChatUiState, draft: String, draftGeneration: Int, actions: ComposerActions, modifier: Modifier = Modifier,
    /** ExperimentalFeature.SMOOTH_KEYBOARD: the field keeps its text in a TextFieldState (as ChatGPT's composer does). */
    stateField: Boolean = false,
    /** VOICE-01: how long the voice message being recorded has run; the composer is its recording row meanwhile. */
    recordingMs: Long? = null,
    /** Grows when the start screen asks for the cursor in the field (UI-48: «Код» writes its prompt there). */
    focusRequests: Int = 0) {
    val motion = LocalMotion.current
    val haptics = LocalHapticFeedback.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var attachSheet by remember { mutableStateOf(false) }
    var toolsSheet by remember { mutableStateOf(false) }
    val openAttachSheet = rememberImeSafeOpener { attachSheet = true }
    val openToolsSheet = rememberImeSafeOpener { toolsSheet = true }
    val currentDraftGeneration = rememberUpdatedState(draftGeneration)
    // The field keeps its own value (caret, IME composition). [draft] reaches it only when it is a
    // change from outside (Send, voice, «@» completion): a [draft] still catching up with what was
    // typed is one of [typed] and is ignored, so no keystroke is ever replaced by a stale copy.
    var field by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    var handledGeneration by remember { mutableIntStateOf(draftGeneration) }
    val typed = remember { ArrayDeque<String>() }
    val shownField = if (handledGeneration != draftGeneration) TextFieldValue(draft, TextRange(draft.length)) else field
    LaunchedEffect(draftGeneration) {
        handledGeneration = draftGeneration
        typed.clear()
        if (field.text != draft) field = TextFieldValue(draft, TextRange(draft.length))
    }
    LaunchedEffect(draft) {
        if (draft != field.text && draft !in typed) field = TextFieldValue(draft, TextRange(draft.length))
    }
    fun edit(value: TextFieldValue) {
        handledGeneration = draftGeneration
        field = value
        if (value.text != draft) {
            typed.addLast(value.text)
            while (typed.size > 64) typed.removeFirst()
        }
        actions.onDraft(value.text)
    }
    // The state-held field (stateField): its text, caret and IME composition live in the TextFieldState, outside composition; the
    // draft follows it, and a change from outside (Send, voice, «@» completion) is set into it — the same rule as [field] above.
    val textState = androidx.compose.foundation.text.input.rememberTextFieldState(draft)
    val currentDraft = rememberUpdatedState(draft)
    if (stateField) {
        LaunchedEffect(draftGeneration) {
            typed.clear()
            if (textState.text.toString() != draft) textState.setTextAndPlaceCursorAtEnd(draft)
        }
        LaunchedEffect(draft) {
            if (draft != textState.text.toString() && draft !in typed) textState.setTextAndPlaceCursorAtEnd(draft)
        }
        LaunchedEffect(textState) {
            snapshotFlow { textState.text.toString() }.collect { text ->
                if (text == currentDraft.value) return@collect
                typed.addLast(text)
                while (typed.size > 64) typed.removeFirst()
                actions.onDraft(text)
            }
        }
    }
    val fieldText = if (stateField) textState.text.toString() else shownField.text
    val mentionSuggestions = remember(fieldText, state.mentionables) { dev.flak.ai.domain.Mentions.suggestions(fieldText, state.mentionables) }
    // The main, project and agent chats send like ChatGPT (the user, 2026-10-17: «як у ChatGPT: після надсилання ховай клавіатуру
    // в головному чаті»; 2026-10-25: «зроби мабуть так само як у головному чаті щоб всюди однотипно було»): the keyboard goes down
    // and the screen is the reply's. A character chat and a room are messengers: they keep the field and the keyboard (RC6).
    val lettingGo = letsKeyboardGoAfterSend(state.conversation?.kind ?: state.ownerType)
    fun sendKeepingFocus() {
        actions.onSend()
        if (lettingGo) { focusManager.clearFocus(); keyboard?.hide() }
    }
    val sendsCancellation = state.running && state.attachments.isEmpty() && MultimodalIntentRouter.cancelsImageAction(draft, hasPendingAction = true)
    // A shared chat is a group chat: the user writes while a member types, as in any messenger; Stop is there with an empty field (ROOM-10).
    val writesInRoom = state.running && state.ownerType == dev.flak.ai.data.ConversationType.ROOM && (draft.isNotBlank() || state.attachments.isNotEmpty())
    val canSend = (!state.running || sendsCancellation || writesInRoom) && !state.attaching && (draft.isNotBlank() || state.attachments.isNotEmpty())
    Surface(
        // Its height is its content's at once, as a typed line or an attachment row comes (UI-49): animated, it moved the
        // list's bottom padding every frame and the whole thread was laid out again with it.
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(if (dev.flak.ai.ui.theme.LocalThemeLayout.current.singleRowComposer) dev.flak.ai.ui.theme.LocalThemeShapes.current.input else ChatSurfaceTokens.composerRadius),
        color = if (LocalReferenceChatPalette.current) ChatSurfaceTokens.darkControl else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (LocalReferenceChatPalette.current) androidx.compose.ui.graphics.Color.White else MaterialTheme.colorScheme.onSurface,
        border = if (!LocalReferenceChatPalette.current && dev.flak.ai.ui.theme.LocalThemeLayout.current.dividedRows) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
            AnimatedVisibility(state.attachments.isNotEmpty() || state.attaching, enter = fadeIn(motion.quick(140)), exit = fadeOut(motion.quick(100))) {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(state.attachments, key = { index, a -> "$index|${a.value}" }, contentType = { _, _ -> "attachment" }) { _, a -> AttachmentPreview(a, { actions.onRemoveAttachment(a) }, Modifier.animateItem()) }
                    if (state.attaching) item(key = "loading", contentType = "loading") {
                        Box(Modifier.size(64.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
            // «@ім'я»: agents and characters that complete what is being typed.
            if (mentionSuggestions.isNotEmpty())
                LazyRow(Modifier.testTag("mention-suggestions"), contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(mentionSuggestions, key = { it.type + it.id }, contentType = { "mention" }) { c ->
                        Surface(
                            onClick = {
                                val completed = dev.flak.ai.domain.Mentions.complete(fieldText, c.name)
                                if (stateField) textState.setTextAndPlaceCursorAtEnd(completed) else edit(TextFieldValue(completed, TextRange(completed.length)))
                            },
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("mention-${c.id}"),
                        ) {
                            Text(
                                "@" + c.name + " · " + stringResource(if (c.type == dev.flak.ai.domain.Mention.AGENT) R.string.mention_kind_agent else R.string.mention_kind_character),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            // No in-input mode card (removed in the 1.0 chat/image pass, reintroduced by rc.4 and
            // removed again in rc.13): the active mode shows in the hint, the Send glyph, the
            // highlighted Tools button and its sheet, whose radio of the active mode leaves it.
            // Entering a mode puts the cursor in the field, so the keyboard opens for the request.
            val fieldFocus = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(state.mode) { if (state.mode != ComposerMode.CHAT) runCatching { fieldFocus.requestFocus() } }
            // The prompt replaces the draft, and the field is made again for it (key(draftGeneration)): ask once it is there.
            var focusHandled by remember { mutableIntStateOf(0) }
            LaunchedEffect(focusRequests, draftGeneration) {
                if (focusRequests > focusHandled) { withFrameNanos { }; runCatching { fieldFocus.requestFocus() }; focusHandled = focusRequests }
            }
            val fieldBox: @Composable (Modifier) -> Unit = { boxModifier -> Box(boxModifier) {
                if (fieldText.isEmpty())
                    Text(
                        when (state.mode) {
                            ComposerMode.IMAGE -> stringResource(R.string.chat_placeholder_image)
                            ComposerMode.VIDEO -> stringResource(R.string.chat_placeholder_video)
                            ComposerMode.AUDIO -> stringResource(R.string.chat_placeholder_audio)
                            ComposerMode.RESEARCH -> stringResource(R.string.chat_placeholder_research)
                            ComposerMode.CHAT -> when (state.ownerType) {
                                dev.flak.ai.data.ConversationType.ROOM -> stringResource(R.string.room_placeholder)
                                dev.flak.ai.data.ConversationType.CHARACTER -> stringResource(R.string.chat_placeholder_message)
                                else -> stringResource(R.string.chat_placeholder_ask, state.agentName ?: "FlaK")
                            }
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                // Keep the same field/IME connection across Send. Ignore callbacks retained by the
                // previous draft generation instead of recreating the focused field.
                val fieldDescription = stringResource(R.string.chat_message_field)
                val containerHeightDp = with(androidx.compose.ui.platform.LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
                val fieldModifier = Modifier.fillMaxWidth()
                        .focusRequester(fieldFocus)
                        // Short windows (landscape + keyboard) keep most of the height for the chat.
                        .heightIn(min = 24.dp, max = if (containerHeightDp > 0.dp && containerHeightDp < 560.dp) 96.dp else 200.dp)
                        .onPreviewKeyEvent { e ->
                            // Hardware keyboard: Enter sends, Shift+Enter inserts a newline.
                            if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed && e.nativeKeyEvent.device?.isVirtual == false) {
                                if (canSend) sendKeepingFocus()
                                true
                            } else false
                        }
                        .semantics { contentDescription = fieldDescription }
                if (stateField)
                    BasicTextField(
                        state = textState,
                        modifier = fieldModifier,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = ChatTextKeyboardOptions,
                        lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.MultiLine(maxHeightInLines = 10),
                    )
                else BasicTextField(
                    shownField,
                    { value -> if (draftGeneration == currentDraftGeneration.value) edit(value) },
                    fieldModifier,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = ChatTextKeyboardOptions,
                    maxLines = 10,
                )
            } }
            val attachButton: @Composable () -> Unit = {
                IconButton({
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    openAttachSheet()
                }) {
                    Icon(themedIcon("attach", dev.flak.ai.ui.components.FlakIcons.attach), stringResource(R.string.chat_attach_description))
                }
            }
            val toolsButton: @Composable () -> Unit = {
                // A mode is on: the Tools button is highlighted and says which one, so a mode entered
                // from the start screen is visible without a card inside the field.
                val modeOn = state.mode != ComposerMode.CHAT
                val modeState = if (modeOn) stringResource(state.mode.labelRes) else ""
                IconButton(
                    openToolsSheet,
                    Modifier.testTag("composer-tools").semantics { if (modeOn) stateDescription = modeState },
                    colors = if (modeOn) IconButtonDefaults.filledTonalIconButtonColors() else IconButtonDefaults.iconButtonColors(),
                ) { Icon(dev.flak.ai.ui.components.FlakIcons.tools, stringResource(R.string.chat_tools_and_modes)) }
            }
            val chipsRow: @Composable (Modifier) -> Unit = { chipsModifier ->
                Row(chipsModifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    // In-input Image/Deep Research/Web chips removed: the Tools sheet (Tune) selects
                    // those modes, and web search is switched in the chat settings sheet.
                    AnimatedVisibility(state.mode == ComposerMode.CHAT && state.reasoning != null && state.reasoning != "none", enter = scaleIn(motion.spring()) + fadeIn(motion.quick()), exit = scaleOut(motion.quick()) + fadeOut(motion.quick())) {
                        ActiveChip(Icons.Outlined.Psychology, stringResource(R.string.chat_reasoning_chip, effortLabel(state.reasoning))) { actions.onReasoning(null) }
                    }
                }
            }
            val voiceButton: @Composable RowScope.() -> Unit = {
                AnimatedVisibility(draft.isEmpty() && !state.running && state.audioModuleEnabled && (actions.onVoice != null || actions.onRecordStart != null) && state.attachments.isEmpty(), enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
                    // A tap dictates into the field; a long press records a voice message (VOICE-01). Without dictation a tap records too.
                    val recordLabel = stringResource(R.string.chat_voice_record)
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).testTag("composer-voice")
                            .combinedClickable(
                                role = androidx.compose.ui.semantics.Role.Button,
                                onClickLabel = stringResource(if (actions.onVoice != null) R.string.chat_voice_input else R.string.chat_voice_record),
                                onLongClickLabel = recordLabel,
                                onLongClick = actions.onRecordStart?.let { start -> { haptics.performHapticFeedback(HapticFeedbackType.LongPress); start() } },
                                onClick = { (actions.onVoice ?: actions.onRecordStart)?.invoke() },
                            ),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Mic, stringResource(R.string.chat_voice_input)) }
                }
            }
            val sendButton: @Composable () -> Unit = {
                SendButton(state.running && !sendsCancellation && !writesInRoom, canSend, state.mode) {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    if (state.running && !sendsCancellation && !writesInRoom) actions.onStop() else sendKeepingFocus()
                }
            }
            // A theme's single-row composer (after the Kimi composer the user gave): one capsule row — attach, the field, tools, voice, send — not
            // a field above a row of buttons; the same controls, the same field and focus, about one row less of height.
            if (recordingMs != null) VoiceRecordingRow(recordingMs, actions)
            else if (dev.flak.ai.ui.theme.LocalThemeLayout.current.singleRowComposer) {
                if (state.mode == ComposerMode.CHAT && state.reasoning != null && state.reasoning != "none") chipsRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = ChatSurfaceTokens.composerActionRowHeight).padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.height(ChatSurfaceTokens.composerActionRowHeight), contentAlignment = Alignment.Center) { attachButton() }
                    fieldBox(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 11.dp))
                    Row(Modifier.height(ChatSurfaceTokens.composerActionRowHeight), verticalAlignment = Alignment.CenterVertically) {
                        toolsButton()
                        voiceButton()
                        sendButton()
                    }
                }
            } else {
                fieldBox(Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                Row(Modifier.fillMaxWidth().height(ChatSurfaceTokens.composerActionRowHeight).padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    attachButton()
                    toolsButton()
                    chipsRow(Modifier.weight(1f))
                    voiceButton()
                    sendButton()
                }
            }
        }
    }
    if (attachSheet) AttachSheet(actions, state) { attachSheet = false }
    if (toolsSheet) ToolsSheet(state, actions) { toolsSheet = false }
}

/** VOICE-01: the composer while a voice message records — its time, cancel and send, in the row's own height. */
@Composable
private fun VoiceRecordingRow(ms: Long, actions: ComposerActions) {
    val clock = voiceClock(ms)
    val described = stringResource(R.string.chat_voice_recording, clock)
    Row(
        Modifier.fillMaxWidth().height(ChatSurfaceTokens.composerActionRowHeight).padding(start = 18.dp, end = 10.dp).testTag("voice-recording")
            .semantics { contentDescription = described; liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error))
        Spacer(Modifier.width(10.dp))
        Text(clock, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        IconButton(actions.onRecordCancel, Modifier.testTag("voice-record-cancel")) { Icon(Icons.Outlined.Close, stringResource(R.string.chat_voice_record_cancel)) }
        FilledIconButton(actions.onRecordSend, Modifier.testTag("voice-record-send")) { Icon(Icons.Outlined.ArrowUpward, stringResource(R.string.chat_voice_record_send)) }
    }
}

/** Reasoning effort as shown in chips and settings; unknown provider values pass through as-is. */
@Composable
fun effortLabel(effort: String?): String =
    when (effort) {
        "minimal" -> stringResource(R.string.chat_effort_minimal)
        "low" -> stringResource(R.string.chat_effort_low)
        "medium" -> stringResource(R.string.chat_effort_medium)
        "high" -> stringResource(R.string.chat_effort_high)
        "xhigh" -> stringResource(R.string.chat_effort_xhigh)
        "max" -> stringResource(R.string.chat_effort_max)
        "none" -> stringResource(R.string.chat_effort_none)
        null, "" -> stringResource(R.string.chat_effort_default)
        else -> effort
    }

@Composable
private fun ActiveChip(icon: ImageVector, label: String, onClose: () -> Unit) {
    InputChip(
        selected = true,
        onClick = onClose,
        label = { Text(label, maxLines = 1) },
        leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
        trailingIcon = { Icon(Icons.Outlined.Close, stringResource(R.string.chat_chip_disable, label), Modifier.size(16.dp)) },
        shape = CircleShape,
    )
}

/** How strong the accent of a send disc with nothing to send is. */
internal const val SEND_IDLE_ALPHA = 0.45f

/** Send ↔ stop morph: the container keeps its place, the glyph cross-fades with a spring. */
@Composable
private fun SendButton(running: Boolean, enabled: Boolean, mode: ComposerMode, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val active = running || enabled
    val scale by animateFloatAsState(if (active) 1f else 0.92f, motion.spring(stiffness = 700f), label = "scale")
    // Reference: a 32dp disc flush with the action row; the platform minimum touch target still
    // wraps it, so the visual size shrinks without shrinking the tap area.
    // The send disc is the theme's accent in every state (the user, 2026-10-25: «зроби кнопку відправки теж в акцентному
    // кольорі»); with nothing to send it is the accent dimmed, never the grey of a disabled Material button.
    val scheme = MaterialTheme.colorScheme
    val disabledBg = androidx.compose.ui.graphics.lerp(scheme.surfaceContainerHigh, scheme.primary, SEND_IDLE_ALPHA)
    val disabledInk = if (dev.flak.ai.ui.theme.contrastRatio(scheme.onPrimary, disabledBg) >= 3.0f) {
        scheme.onPrimary
    } else if (dev.flak.ai.ui.theme.contrastRatio(androidx.compose.ui.graphics.Color.White, disabledBg) >= 3.0f) {
        androidx.compose.ui.graphics.Color.White
    } else {
        androidx.compose.ui.graphics.Color.Black
    }
    FilledIconButton(
        onClick,
        enabled = active,
        modifier = Modifier.size(ChatSurfaceTokens.composerSendSize).focusProperties { canFocus = false },
        shape = CircleShape,
        colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
            containerColor = scheme.primary, contentColor = scheme.onPrimary,
            disabledContainerColor = disabledBg, disabledContentColor = disabledInk,
        ),
    ) {
        AnimatedContent(
            running,
            modifier = Modifier.scale(scale),
            transitionSpec = { (scaleIn(motion.spring(stiffness = 800f)) + fadeIn(motion.quick(120))).togetherWith(scaleOut(motion.quick(120)) + fadeOut(motion.quick(120))) },
            label = "send",
        ) { isRunning ->
            if (isRunning) Icon(themedIcon("stop", dev.flak.ai.ui.components.FlakIcons.stop), stringResource(R.string.chat_stop_generation), Modifier.size(20.dp))
            else
                Icon(
                    when (mode) {
                        ComposerMode.IMAGE -> themedIcon("image", Icons.Outlined.AutoAwesome)
                        ComposerMode.VIDEO -> Icons.Outlined.Videocam
                        ComposerMode.AUDIO -> Icons.Outlined.GraphicEq
                        ComposerMode.RESEARCH -> Icons.AutoMirrored.Filled.ArrowForward
                        ComposerMode.CHAT -> themedIcon("send", dev.flak.ai.ui.components.FlakIcons.send)
                    },
                    stringResource(
                        when (mode) {
                            ComposerMode.IMAGE -> R.string.chat_create_image
                            ComposerMode.VIDEO -> R.string.chat_create_video
                            ComposerMode.AUDIO -> R.string.chat_create_audio
                            ComposerMode.RESEARCH -> R.string.chat_create_research_plan
                            ComposerMode.CHAT -> R.string.chat_send
                        }
                    ),
                    Modifier.size(20.dp),
                )
        }
    }
}

@Composable
private fun AttachmentPreview(a: Attachment, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier) {
        if (a.isImage)
            AsyncImage(File(a.path), a.name, Modifier.size(64.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)), contentScale = ContentScale.Crop)
        else
            Surface(Modifier.height(64.dp).widthIn(min = 64.dp, max = 180.dp), shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (a.isVideo) Icons.Outlined.Videocam else if (a.isAudio) Icons.Outlined.AudioFile else Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(a.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        IconButton(
            onClick = onRemove,
            modifier = Modifier.align(Alignment.TopEnd).size(48.dp),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.inverseSurface,
                    modifier = Modifier.size(22.dp),
                ) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.chat_remove_attachment, a.name), Modifier.padding(4.dp), tint = MaterialTheme.colorScheme.inverseOnSurface)
                }
            }
        }
    }
}

private data class AttachSource(val icon: ToolGlyph, val label: String, val sub: String, val action: () -> Unit)

@Composable
private fun AttachSheet(actions: ComposerActions, state: ChatUiState, dismiss: () -> Unit) {
    // The user, 2026-10-18: «оцю частину нижню треба переробити бо точно така ж у всіх китайських додатках». Not a row of four
    // equal tiles: what to add, one line on what the model will see, and each source with what it is for.
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            Text(stringResource(R.string.chat_attach_title), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
            val vision = state.model?.info?.capabilities?.vision
            Text(
                when {
                    state.model == null -> stringResource(R.string.chat_attach_hint_no_model)
                    vision == true -> stringResource(R.string.chat_attach_sees_images, state.model.displayName)
                    else -> stringResource(R.string.chat_attach_no_images, state.model.displayName)
                },
                Modifier.padding(start = 4.dp, top = 2.dp, bottom = 12.dp).testTag("attach-model-line"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column {
                    listOf(
                        AttachSource(ToolGlyph.CAMERA, stringResource(R.string.chat_attach_camera), stringResource(R.string.chat_attach_camera_sub), actions.onAttachCamera),
                        AttachSource(ToolGlyph.GALLERY, stringResource(R.string.chat_attach_gallery), stringResource(R.string.chat_attach_gallery_sub), actions.onAttachGallery),
                        AttachSource(ToolGlyph.FILES, stringResource(R.string.chat_attach_files), stringResource(R.string.chat_attach_files_sub), actions.onAttachFile),
                        AttachSource(ToolGlyph.CLIPBOARD, stringResource(R.string.chat_attach_clipboard), stringResource(R.string.chat_attach_clipboard_sub), actions.onPaste),
                    ).forEachIndexed { index, (icon, label, sub, action) ->
                        if (index > 0) androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 68.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { dismiss(); action() }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .testTag("attach-${icon.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) { ToolGlyphIcon(icon) }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.bodyLarge)
                                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Whether Send lets the keyboard go (UI-16): the main, project and agent chats do, as ChatGPT; a character chat and a room keep it. */
internal fun letsKeyboardGoAfterSend(kind: dev.flak.ai.data.ConversationType?): Boolean =
    kind != dev.flak.ai.data.ConversationType.CHARACTER && kind != dev.flak.ai.data.ConversationType.ROOM
