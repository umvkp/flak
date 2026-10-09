@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.flak.ai.ui.chat

import dev.flak.ai.ui.models.displayName
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.domain.visual.ImagePreset
import dev.flak.ai.domain.visual.ImagePresetState
import dev.flak.ai.domain.visual.PresetMode
import dev.flak.ai.ui.components.ToolGlyph
import dev.flak.ai.ui.components.ToolGlyphIcon
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.LocalThemeShapes
import kotlinx.coroutines.launch

/**
 * Shared "Інструменти" sheet, used for all chat types: regular chat, character, agent, project.
 *
 * The sheet shows the same cards in the same order with the same behavior everywhere. It does
 * not branch on owner type, does not show owner-specific entries, and never inserts a tool name
 * into the input field.
 *
 *   1. Image generation — opens the per-chat image model picker. Mode is set automatically once
 *      the user picks a generator.
 *   2. Image presets — collapsible under the image card (sticky for the chat).
 *   3. Video generation — opens the per-chat video model picker.
 *   4. Deep Research — opens the per-chat research model picker.
 *
 * Cards are compact (12dp internal padding, 36dp icon, 4dp vertical gap) and there are no
 * dividers between them. Web search and reasoning are not part of this sheet — web access is
 * owned by the character's profile (or the project/agent it inherits from), reasoning effort is
 * owned by the per-chat model and adjusted from the chat settings sheet.
 */
@Composable
internal fun ToolsSheet(state: ChatUiState, actions: ComposerActions, dismiss: () -> Unit) {
    val motion = LocalMotion.current
    var imageConfigurationOpen by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    // Screen configuration stays fixed while the IME animates; containerSize does not.
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val sheetHeight = remember(configuration.orientation, configuration.screenWidthDp) { configuration.screenHeightDp.dp * 0.65f }
    // The sheet takes the height of its collapsed content (at most 65% of the screen), fixed at the
    // first layout: no blank space under a short list, and the presets open under the image row
    // inside the same height (the rest scrolls) instead of moving the sheet.
    var contentHeight by remember(configuration.orientation, configuration.screenWidthDp) { mutableStateOf<androidx.compose.ui.unit.Dp?>(null) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    fun pick(slot: String) {
        if (closing) return
        closing = true
        scope.launch {
            sheetState.hide()
            dismiss()
            actions.onPickModel(slot)
        }
    }
    dev.flak.ai.ui.components.FlakBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        // Preset expansion changes the scroll document, not the sheet animation anchors.
        Column(
            Modifier.fillMaxWidth()
                .then(contentHeight?.let { Modifier.height(it) } ?: Modifier.heightIn(max = sheetHeight))
                .onSizeChanged { if (contentHeight == null && !imageConfigurationOpen) contentHeight = with(density) { it.height.toDp() } }
                .verticalScroll(scroll).padding(bottom = 16.dp).testTag("tools-scroll"),
        ) {
            dev.flak.ai.ui.components.FlakSheetTitle(stringResource(R.string.tools_title))

            // ── Chat model (first): the existing text-model picker, for this chat only ──
            ToolCard(
                icon = ToolGlyph.MODEL,
                title = stringResource(R.string.tools_chat_model),
                subtitle = state.model?.let { dev.flak.ai.ui.models.ModelIdentity.of(it).title } ?: stringResource(R.string.chat_pick_text_model),
                trailing = null,
                onClick = { pick("text") },
            )

            // ── Image generation ────────────────────────────────────────────
            ToolCard(
                icon = ToolGlyph.IMAGE,
                title = stringResource(R.string.tools_create_image),
                selected = state.mode == ComposerMode.IMAGE,
                subtitle = when {
                    state.imageAvailability == dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED ->
                        stringResource(R.string.tools_image_unavailable)
                    state.imageModel == null -> stringResource(R.string.tools_choose_image_model)
                    state.imageAvailability == dev.flak.ai.domain.context.ModelResolver.ImageAvailability.UNSUPPORTED_GENERATION ->
                        stringResource(R.string.tools_image_generator_unavailable)
                    state.imageModel == state.model -> stringResource(R.string.tools_primary_model, state.imageModel.displayName)
                    else -> stringResource(R.string.tools_generator_model, state.imageModel.displayName)
                },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.imageRoutingMode != dev.flak.ai.data.ImageRoutingMode.NONE)
                            IconButton(
                                onClick = { imageConfigurationOpen = !imageConfigurationOpen },
                                modifier = Modifier.size(32.dp).testTag("image-tool-config"),
                            ) {
                                Icon(
                                    if (imageConfigurationOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                    stringResource(R.string.tools_image_configuration),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        // The radio of the ACTIVE mode exits back to Normal chat — the in-input
                        // mode chip is gone, so this existing control is the way back.
                        RadioButton(state.mode == ComposerMode.IMAGE,
                            if (state.mode == ComposerMode.IMAGE) ({ actions.onMode(ComposerMode.CHAT) }) else null,
                            modifier = Modifier.size(32.dp).testTag("tool-radio-image"))
                    }
                },
                onClick = {
                    if (state.imageAvailability != dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED) {
                        // Open the per-chat image model picker. The composer follows the model
                        // choice — see ChatViewModel.chooseImageModel — so the tool name is
                        // never inserted into the input field.
                        pick("image")
                    }
                },
            )

            // ── Image presets (collapse under the image card) ──────────────
            AnimatedVisibility(
                imageConfigurationOpen,
                enter = expandVertically(motion.quick(220)) + fadeIn(motion.quick(220)),
                exit = shrinkVertically(motion.quick(180)) + fadeOut(motion.quick(120)),
            ) {
                Column(Modifier.padding(horizontal = 24.dp).testTag("image-tool-config-content")) {
                    Text(
                        stringResource(R.string.tools_image_preset),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                    )
                    Column(Modifier.selectableGroup()) {
                        val options = listOf(
                            ImagePresetState.AUTO to stringResource(R.string.tools_image_preset_auto),
                            ImagePresetState.SYSTEM to stringResource(R.string.tools_image_preset_none),
                        ) + ImagePreset.entries.map { ImagePresetState(PresetMode.CUSTOM, setOf(it)) to dev.flak.ai.ui.components.imagePresetDisplayName(it) }
                        options.forEach { (selection, label) ->
                            val selected = selection.mode == state.selectedPresetMode.mode &&
                                (selection.mode != PresetMode.CUSTOM || selection.presets.first() == state.selectedPresetMode.presets.minByOrNull { it.ordinal })
                            PresetOption(
                                label = label,
                                selected = selected,
                                onClick = { actions.onRequestPreset(selection) },
                                testTag = "image-preset-${selection.mode}-${selection.presets.firstOrNull()?.name ?: "none"}",
                            )
                        }
                    }
                }
            }

            // ── Video generation ────────────────────────────────────────────
            if (state.videoModuleEnabled) ToolCard(
                icon = ToolGlyph.VIDEO,
                title = stringResource(R.string.tools_create_video),
                selected = state.mode == ComposerMode.VIDEO,
                subtitle = when {
                    state.videoModel == null -> stringResource(R.string.tools_choose_video_model)
                    state.videoAvailability == dev.flak.ai.domain.context.ModelResolver.ImageAvailability.UNSUPPORTED_GENERATION ->
                        stringResource(R.string.tools_video_generator_unavailable)
                    else -> state.videoModel.displayName
                },
                trailing = { RadioButton(state.mode == ComposerMode.VIDEO, null, modifier = Modifier.size(32.dp).testTag("tool-radio-video")) },
                onClick = {
                    // Open the per-chat video model picker. chooseVideoModel then switches the
                    // composer to video mode; nothing is ever written into the input field.
                    pick("video")
                },
            )

            // ── Audio: the speech model «Озвучити» uses in this chat ──────────
            if (state.audioModuleEnabled) ToolCard(
                icon = ToolGlyph.AUDIO,
                title = stringResource(R.string.tools_audio),
                selected = state.mode == ComposerMode.AUDIO,
                subtitle = state.speechLabel ?: stringResource(R.string.tools_audio_system),
                // The radio makes the composer «Створити аудіо»; the card itself picks the voice.
                trailing = {
                    RadioButton(state.mode == ComposerMode.AUDIO,
                        { actions.onMode(if (state.mode == ComposerMode.AUDIO) ComposerMode.CHAT else ComposerMode.AUDIO) },
                        modifier = Modifier.size(32.dp).testTag("tool-radio-audio"))
                },
                onClick = { pick("audio") },
            )

            // ── Deep Research (last; the most disruptive tool) ─────────────
            ToolCard(
                icon = ToolGlyph.RESEARCH,
                title = stringResource(R.string.tools_deep_research),
                selected = state.mode == ComposerMode.RESEARCH,
                subtitle = state.researchModel?.let { stringResource(R.string.tools_generator_model, it.displayName) }
                    ?: stringResource(R.string.tools_choose_research_model),
                trailing = {
                    RadioButton(state.mode == ComposerMode.RESEARCH,
                        if (state.mode == ComposerMode.RESEARCH) ({ actions.onMode(ComposerMode.CHAT) }) else null,
                        modifier = Modifier.size(32.dp).testTag("tool-radio-research"))
                },
                onClick = {
                    // Open the per-chat research model picker. chooseResearchModel then
                    // switches the composer to research mode.
                    pick("research")
                },
            )
        }
    }
}

/** One tool: the shared sheet row (FlakMenus.kt); the active mode is a tinted row. */
@Composable
private fun ToolCard(
    icon: ToolGlyph,
    title: String,
    subtitle: String,
    trailing: @Composable (() -> Unit)?,
    onClick: (() -> Unit)?,
    selected: Boolean = false,
) {
    dev.flak.ai.ui.components.FlakSheetRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        selected = selected,
        leading = { ToolGlyphIcon(icon, Modifier.size(dev.flak.ai.ui.components.FlakMenuTokens.iconSize)) },
        trailing = trailing,
        modifier = Modifier.testTag("tool-card-${title}"),
    )
}

@Composable
private fun PresetOption(label: String, selected: Boolean, onClick: () -> Unit, testTag: String) {
    val selectedBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    Surface(
        selected = selected,
        onClick = onClick,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        color = if (selected) selectedBg else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .heightIn(min = 36.dp)
            .testTag(testTag),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
