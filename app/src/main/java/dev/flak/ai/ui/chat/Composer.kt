@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusProperties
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.flak.ai.ui.components.ChatTextKeyboardOptions
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.LocalThemeShapes
import dev.flak.ai.ui.theme.LocalDarkTheme
import dev.flak.ai.ui.theme.LocalReferenceChatPalette
import dev.flak.ai.ui.theme.themedIcon
import dev.flak.ai.ui.components.ToolGlyph
import dev.flak.ai.ui.components.ToolGlyphIcon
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
    val onToggleWeb: () -> Unit,
    val onReasoning: (String?) -> Unit,
    val onVoice: (() -> Unit)?,
    val onPickModel: (String) -> Unit,
    val onRequestPreset: (dev.flak.ai.domain.visual.ImagePresetState) -> Unit = {},
)

@Composable
fun Composer(state: ChatUiState, draft: String, draftGeneration: Int, actions: ComposerActions, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val haptics = LocalHapticFeedback.current
    var attachSheet by remember { mutableStateOf(false) }
    var toolsSheet by remember { mutableStateOf(false) }
    val effectiveImagePreset = dev.flak.ai.domain.visual.ImagePresetState.resolve(
        state.globalImagePreset,
        dev.flak.ai.domain.visual.ImagePresetState.parse(state.config.imagePreset),
        state.requestPreset,
    )
    val sendsCancellation = state.running && state.attachments.isEmpty() && MultimodalIntentRouter.cancelsImageAction(draft, hasPendingAction = true)
    val canSend = (!state.running || sendsCancellation) && (draft.isNotBlank() || state.attachments.isNotEmpty())
    Surface(
        modifier.fillMaxWidth().animateContentSize(motion.spring()),
        shape = RoundedCornerShape(ChatSurfaceTokens.composerRadius),
        color = if (LocalReferenceChatPalette.current) ChatSurfaceTokens.darkControl else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (LocalReferenceChatPalette.current) androidx.compose.ui.graphics.Color.White else MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(top = 6.dp, bottom = 6.dp)) {
            AnimatedVisibility(state.attachments.isNotEmpty() || state.attaching, enter = expandVertically(motion.spring()) + fadeIn(motion.quick()), exit = shrinkVertically(motion.spring()) + fadeOut(motion.quick())) {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.attachments, key = { it.value }) { a -> AttachmentPreview(a, { actions.onRemoveAttachment(a) }, Modifier.animateItem()) }
                    if (state.attaching) item(key = "loading") {
                        Box(Modifier.size(64.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                if (draft.isEmpty())
                    Text(
                        when (state.mode) {
                            ComposerMode.IMAGE -> "Опишіть зображення"
                            ComposerMode.RESEARCH -> "Що дослідити?"
                            ComposerMode.CHAT -> if (state.agentName != null) "Запитайте ${state.agentName}" else "Запитайте FlaK"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                // DEVICE FAIL: right after Send clears the draft, a trailing IME callback (autocorrect
                // finalizing its own composition, predictive text) could still fire onValueChange with
                // the IME's own STALE pre-clear buffer, visually reviving already-sent text even though
                // this field's `draft` input had already gone back to "". Keying on draftGeneration (bumped
                // only on a send/clear, never on a normal keystroke) forces Compose to fully discard and
                // recreate this text field — and its IME connection — so a stale callback from the OLD
                // instance can never reach the new one.
                key(draftGeneration) {
                BasicTextField(
                    draft,
                    actions.onDraft,
                    Modifier.fillMaxWidth()
                        // Short windows (landscape + keyboard) keep most of the height for the chat.
                        .heightIn(min = 24.dp, max = if (LocalWindowInfo.current.containerSize.height < 1400) 96.dp else 200.dp)
                        .onPreviewKeyEvent { e ->
                            // Hardware keyboard: Enter sends, Shift+Enter inserts a newline.
                            if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed && e.nativeKeyEvent.device?.isVirtual == false) {
                                if (canSend) actions.onSend()
                                true
                            } else false
                        }
                        .semantics { contentDescription = "Повідомлення" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = ChatTextKeyboardOptions,
                    maxLines = 10,
                )
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    attachSheet = true
                }) {
                    Icon(themedIcon("attach", Icons.Default.Add), "Додати файл, фото або вміст буфера")
                }
                IconButton({ toolsSheet = true }) { Icon(Icons.Outlined.Tune, "Інструменти і режими") }
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    AnimatedVisibility(state.mode != ComposerMode.CHAT, enter = scaleIn(motion.spring()) + fadeIn(motion.quick()), exit = scaleOut(motion.quick()) + fadeOut(motion.quick())) {
                        ActiveChip(
                            if (state.mode == ComposerMode.IMAGE) Icons.Outlined.Image else Icons.Outlined.TravelExplore,
                            state.mode.label,
                        ) { actions.onMode(ComposerMode.CHAT) }
                    }
                    AnimatedVisibility(state.requestPreset.mode != dev.flak.ai.domain.visual.PresetMode.INHERIT, enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
                        ActiveChip(Icons.Outlined.Image, if (state.requestPreset.mode == dev.flak.ai.domain.visual.PresetMode.SYSTEM) "SYSTEM" else state.requestPreset.presets.joinToString(" + ") { it.label }) {
                            actions.onRequestPreset(dev.flak.ai.domain.visual.ImagePresetState.INHERIT)
                        }
                    }
                    AnimatedVisibility(state.requestPreset.mode == dev.flak.ai.domain.visual.PresetMode.INHERIT &&
                        (state.mode == ComposerMode.IMAGE || effectiveImagePreset.mode == dev.flak.ai.domain.visual.PresetMode.CUSTOM),
                        enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
                        AssistChip(
                            onClick = { toolsSheet = true },
                            label = { Text(if (effectiveImagePreset.mode == dev.flak.ai.domain.visual.PresetMode.SYSTEM) "SYSTEM" else effectiveImagePreset.presets.joinToString(" + ") { it.label }, maxLines = 1) },
                            leadingIcon = { Icon(Icons.Outlined.Image, null, Modifier.size(18.dp)) },
                        )
                    }
                    AnimatedVisibility(state.mode == ComposerMode.CHAT && state.web, enter = scaleIn(motion.spring()) + fadeIn(motion.quick()), exit = scaleOut(motion.quick()) + fadeOut(motion.quick())) {
                        ActiveChip(Icons.Outlined.Language, "Веб") { actions.onToggleWeb() }
                    }
                    AnimatedVisibility(state.mode == ComposerMode.CHAT && state.reasoning != null && state.reasoning != "none", enter = scaleIn(motion.spring()) + fadeIn(motion.quick()), exit = scaleOut(motion.quick()) + fadeOut(motion.quick())) {
                        ActiveChip(Icons.Outlined.Psychology, "Міркування · ${effortLabel(state.reasoning)}") { actions.onReasoning(null) }
                    }
                }
                AnimatedVisibility(draft.isEmpty() && !state.running && actions.onVoice != null && state.attachments.isEmpty(), enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
                    IconButton({ actions.onVoice?.invoke() }) { Icon(Icons.Outlined.Mic, "Голосовий ввід") }
                }
                SendButton(state.running && !sendsCancellation, canSend, state.mode) {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    if (state.running && !sendsCancellation) actions.onStop() else actions.onSend()
                }
            }
        }
    }
    if (attachSheet) AttachSheet(actions, state) { attachSheet = false }
    if (toolsSheet) ToolsSheet(state, actions) { toolsSheet = false }
}

fun effortLabel(effort: String?) =
    when (effort) {
        "minimal" -> "мінімум"
        "low" -> "низьке"
        "medium" -> "середнє"
        "high" -> "високе"
        "xhigh" -> "дуже високе"
        "max" -> "максимум"
        "none" -> "вимкнено"
        null, "" -> "за замовчуванням"
        else -> effort
    }

@Composable
private fun ActiveChip(icon: ImageVector, label: String, onClose: () -> Unit) {
    InputChip(
        selected = true,
        onClick = onClose,
        label = { Text(label, maxLines = 1) },
        leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
        trailingIcon = { Icon(Icons.Default.Close, "Вимкнути $label", Modifier.size(16.dp)) },
        shape = CircleShape,
    )
}

/** Send ↔ stop morph: the container keeps its place, the glyph cross-fades with a spring. */
@Composable
private fun SendButton(running: Boolean, enabled: Boolean, mode: ComposerMode, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val active = running || enabled
    val scale by animateFloatAsState(if (active) 1f else 0.92f, motion.spring(stiffness = 700f), label = "scale")
    FilledIconButton(
        onClick,
        enabled = active,
        modifier = Modifier.padding(end = 4.dp).size(44.dp).focusProperties { canFocus = false },
        shape = CircleShape,
    ) {
        AnimatedContent(
            running,
            modifier = Modifier.scale(scale),
            transitionSpec = { (scaleIn(motion.spring(stiffness = 800f)) + fadeIn(motion.quick(120))).togetherWith(scaleOut(motion.quick(120)) + fadeOut(motion.quick(120))) },
            label = "send",
        ) { isRunning ->
            if (isRunning) Icon(themedIcon("stop", Icons.Default.Stop), "Зупинити генерацію")
            else
                Icon(
                    when (mode) {
                        ComposerMode.IMAGE -> themedIcon("image", Icons.Outlined.AutoAwesome)
                        ComposerMode.RESEARCH -> Icons.AutoMirrored.Filled.ArrowForward
                        ComposerMode.CHAT -> themedIcon("send", Icons.Default.ArrowUpward)
                    },
                    when (mode) {
                        ComposerMode.IMAGE -> "Створити зображення"
                        ComposerMode.RESEARCH -> "Створити план дослідження"
                        ComposerMode.CHAT -> "Надіслати"
                    },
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
                    Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(a.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        Surface(
            onClick = onRemove,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.inverseSurface,
            modifier = Modifier.align(Alignment.TopEnd).offset(6.dp, (-6).dp).size(22.dp),
        ) {
            Icon(Icons.Default.Close, "Прибрати ${a.name}", Modifier.padding(4.dp), tint = MaterialTheme.colorScheme.inverseOnSurface)
        }
    }
}

@Composable
private fun AttachSheet(actions: ComposerActions, state: ChatUiState, dismiss: () -> Unit) {
    ModalBottomSheet(dismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(
                    Triple(ToolGlyph.CAMERA, "Камера", actions.onAttachCamera),
                    Triple(ToolGlyph.GALLERY, "Галерея", actions.onAttachGallery),
                    Triple(ToolGlyph.FILES, "Файли", actions.onAttachFile),
                    Triple(ToolGlyph.CLIPBOARD, "Буфер", actions.onPaste),
                )
                .forEach { (icon, label, action) ->
                    Surface(
                        onClick = {
                            dismiss()
                            action()
                        },
                        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.weight(1f).height(92.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) { ToolGlyphIcon(icon) }
                            Spacer(Modifier.height(8.dp))
                            Text(label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
        }
        val vision = state.model?.info?.capabilities?.vision
        Text(
            when {
                state.model == null -> "Оберіть модель, щоб бачити, які вкладення вона приймає."
                vision == true -> "${state.model.info.name} приймає зображення. PDF, TXT, Markdown, код, JSON, CSV, DOCX, XLSX, PPTX додаються як текст."
                else -> "${state.model.info.name} не приймає зображення. Документи додаються як текст."
            },
            Modifier.padding(20.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ToolsSheet(state: ChatUiState, actions: ComposerActions, dismiss: () -> Unit) {
    ModalBottomSheet(dismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("Інструменти", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            ListItem(
                headlineContent = { Text("Deep Research") },
                supportingContent = { Text("План → пошук → джерела → звіт з цитатами" + (state.researchModel?.let { " · ${it.info.name}" } ?: "")) },
                leadingContent = { ToolGlyphIcon(ToolGlyph.RESEARCH) },
                trailingContent = { RadioButton(state.mode == ComposerMode.RESEARCH, null) },
                modifier = Modifier.clickable {
                    actions.onMode(if (state.mode == ComposerMode.RESEARCH) ComposerMode.CHAT else ComposerMode.RESEARCH)
                    dismiss()
                },
            )
            ListItem(
                headlineContent = { Text("Створити зображення") },
                supportingContent = { Text(if (state.imageAvailability == dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED)
                    "Генерацію зображень вимкнено" else when (state.imageRoutingMode) {
                    dev.flak.ai.data.ImageRoutingMode.PRIMARY_MODEL -> when {
                        state.imageModel == null -> "Оберіть генератор зображень"
                        state.imageAvailability != dev.flak.ai.domain.context.ModelResolver.ImageAvailability.AVAILABLE -> "Генератор зображень недоступний"
                        state.imageModel == state.model -> "Основна модель · ${state.imageModel.info.name}"
                        else -> "Генератор · ${state.imageModel.info.name}"
                    }
                    dev.flak.ai.data.ImageRoutingMode.SEPARATE_GENERATOR -> state.imageModel?.info?.name ?: "Окремий генератор не вибрано"
                    dev.flak.ai.data.ImageRoutingMode.NONE -> "Генерацію вимкнено"
                }) },
                leadingContent = { ToolGlyphIcon(ToolGlyph.IMAGE) },
                // "photo" is the same chat-scoped image-model slot ChatSettingsSheet's own "Модель
                // зображень" row uses — a first-class way to change the image generator right from
                // here, not only from that other sheet, without resetting the mode toggle or this
                // conversation's own referents/state.
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.imageRoutingMode != dev.flak.ai.data.ImageRoutingMode.NONE)
                            IconButton({ actions.onPickModel("photo"); dismiss() }) { Icon(Icons.Outlined.Edit, "Змінити модель зображень") }
                        RadioButton(state.mode == ComposerMode.IMAGE, null)
                    }
                },
                modifier = Modifier.clickable(enabled = state.imageAvailability != dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED) {
                    actions.onMode(if (state.mode == ComposerMode.IMAGE) ComposerMode.CHAT else ComposerMode.IMAGE)
                    dismiss()
                },
            )
            Column(Modifier.padding(horizontal = 24.dp)) {
                dev.flak.ai.ui.components.ImagePresetPicker("Image presets · наступний запит", state.requestPreset, "Як у цьому чаті", actions.onRequestPreset)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp, horizontal = 24.dp))
            ListItem(
                headlineContent = { Text("Пошук в інтернеті") },
                supportingContent = {
                    Text(
                        if (state.canWeb) "Відповіді з джерелами та цитатами"
                        else "Недоступно для цієї моделі: потрібен OpenRouter, Anthropic, вбудований пошук моделі або tool calling + ключ пошуку"
                    )
                },
                leadingContent = { ToolGlyphIcon(ToolGlyph.WEB) },
                trailingContent = { Switch(state.web, { actions.onToggleWeb() }, enabled = state.canWeb) },
                modifier = Modifier.clickable(enabled = state.canWeb) { actions.onToggleWeb() },
            )
            val reasoning = state.model?.info?.reasoning
            if (reasoning?.supported == true) {
                ListItem(
                    headlineContent = { Text("Міркування") },
                    supportingContent = { Text("Модель думає перед відповіддю. Зміст міркувань не показується.") },
                    leadingContent = { ToolGlyphIcon(ToolGlyph.REASONING) },
                )
                Row(Modifier.padding(horizontal = 24.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val options = buildList {
                        add(null)
                        if (!reasoning.mandatory) add("none")
                        addAll(reasoning.efforts.filter { it != "none" })
                    }
                    options.forEach { effort ->
                        FilterChip(state.reasoning == effort, { actions.onReasoning(effort) }, label = { Text(effortLabel(effort)) })
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp, horizontal = 24.dp))
            ListItem(
                headlineContent = { Text("Модель") },
                supportingContent = { Text(state.model?.info?.name ?: "Не вибрано") },
                leadingContent = { ToolGlyphIcon(ToolGlyph.MODEL) },
                modifier = Modifier.clickable {
                    dismiss()
                    actions.onPickModel("text")
                },
            )
        }
    }
}
