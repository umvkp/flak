@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.domain.visual.ImagePreset
import dev.flak.ai.domain.visual.ImagePresetState
import dev.flak.ai.domain.visual.PresetMode
import dev.flak.ai.ui.components.ToolGlyph
import dev.flak.ai.ui.components.ToolGlyphIcon
import dev.flak.ai.ui.theme.LocalMotion

@Composable
internal fun ToolsSheet(state: ChatUiState, actions: ComposerActions, dismiss: () -> Unit) {
    val motion = LocalMotion.current
    var imageConfigurationOpen by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    ModalBottomSheet(dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.tools_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            ListItem(
                headlineContent = { Text(stringResource(R.string.tools_deep_research)) },
                supportingContent = { Text(stringResource(R.string.tools_deep_research_subtitle) + (state.researchModel?.let { " · ${it.info.name}" } ?: "")) },
                leadingContent = { ToolGlyphIcon(ToolGlyph.RESEARCH) },
                trailingContent = { RadioButton(state.mode == ComposerMode.RESEARCH, null) },
                modifier = Modifier.clickable {
                    actions.onMode(if (state.mode == ComposerMode.RESEARCH) ComposerMode.CHAT else ComposerMode.RESEARCH)
                    dismiss()
                },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.tools_create_image)) },
                supportingContent = {
                    val modelSubtitle = if (state.imageAvailability == dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED)
                    stringResource(R.string.tools_image_unavailable) else when (state.imageRoutingMode) {
                    dev.flak.ai.data.ImageRoutingMode.PRIMARY_MODEL -> when {
                        state.imageModel == null -> stringResource(R.string.tools_choose_image_model)
                        state.imageAvailability != dev.flak.ai.domain.context.ModelResolver.ImageAvailability.AVAILABLE -> stringResource(R.string.tools_image_generator_unavailable)
                        state.imageModel == state.model -> stringResource(R.string.tools_primary_model, state.imageModel.info.name)
                        else -> stringResource(R.string.tools_generator_model, state.imageModel.info.name)
                    }
                    dev.flak.ai.data.ImageRoutingMode.SEPARATE_GENERATOR -> state.imageModel?.info?.name ?: stringResource(R.string.tools_separate_generator_missing)
                    dev.flak.ai.data.ImageRoutingMode.NONE -> stringResource(R.string.tools_image_off)
                    }
                    Column {
                        Text(modelSubtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (state.selectedPresetMode.mode != PresetMode.INHERIT) {
                            val label = when (state.selectedPresetMode.mode) {
                                PresetMode.AUTO -> stringResource(R.string.tools_image_preset_auto)
                                PresetMode.SYSTEM -> stringResource(R.string.tools_image_preset_none)
                                else -> dev.flak.ai.ui.components.imagePresetSummary(state.selectedPresetMode.presets)
                            }
                            Text(stringResource(R.string.tools_image_preset_value, label), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
                leadingContent = { ToolGlyphIcon(ToolGlyph.IMAGE) },
                // "photo" is the same chat-scoped image-model slot ChatSettingsSheet's own "Модель
                // зображень" row uses — a first-class way to change the image generator right from
                // here, not only from that other sheet, without resetting the mode toggle or this
                // conversation's own referents/state.
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.imageRoutingMode != dev.flak.ai.data.ImageRoutingMode.NONE)
                            IconButton({ imageConfigurationOpen = !imageConfigurationOpen }, Modifier.testTag("image-tool-config")) {
                                Icon(Icons.Outlined.Edit, stringResource(R.string.tools_image_configuration))
                            }
                        RadioButton(state.mode == ComposerMode.IMAGE, null)
                    }
                },
                modifier = Modifier.clickable(enabled = state.imageAvailability != dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED) {
                    actions.onMode(if (state.mode == ComposerMode.IMAGE) ComposerMode.CHAT else ComposerMode.IMAGE)
                    dismiss()
                },
            )
            AnimatedVisibility(
                imageConfigurationOpen,
                enter = expandVertically(motion.quick(220)) + fadeIn(motion.quick(220)),
                exit = shrinkVertically(motion.quick(180)) + fadeOut(motion.quick(120)),
            ) {
                Column(Modifier.testTag("image-tool-config-content")) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.tools_change_image_model)) },
                        supportingContent = { Text(state.imageModel?.info?.name ?: stringResource(R.string.tools_choose_image_model)) },
                        leadingContent = { ToolGlyphIcon(ToolGlyph.MODEL) },
                        trailingContent = { Icon(Icons.Default.ChevronRight, null) },
                        modifier = Modifier.clickable { actions.onPickModel("photo"); dismiss() },
                    )
                    Text(stringResource(R.string.tools_image_preset), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                    Column(Modifier.selectableGroup()) {
                        val options = listOf(
                            ImagePresetState.AUTO to stringResource(R.string.tools_image_preset_auto),
                            ImagePresetState.SYSTEM to stringResource(R.string.tools_image_preset_none),
                            ImagePresetState.INHERIT to stringResource(R.string.tools_image_preset_inherit),
                        ) + ImagePreset.entries.map { ImagePresetState(PresetMode.CUSTOM, setOf(it)) to dev.flak.ai.ui.components.imagePresetDisplayName(it) }
                        options.forEach { (selection, label) ->
                            val selected = selection == state.selectedPresetMode
                            ListItem(
                                headlineContent = { Text(label) },
                                leadingContent = { RadioButton(selected, null) },
                                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                modifier = Modifier.fillMaxWidth().testTag("image-preset-${selection.mode}-${selection.presets.firstOrNull()?.name ?: "none"}")
                                    .selectable(selected = selected, role = Role.RadioButton) { actions.onRequestPreset(selection) },
                            )
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp, horizontal = 24.dp))
            ListItem(
                headlineContent = { Text(stringResource(R.string.tools_web_search)) },
                supportingContent = {
                    Text(
                        if (state.canWeb) stringResource(R.string.tools_web_available)
                        else stringResource(R.string.tools_web_unavailable)
                    )
                },
                leadingContent = { ToolGlyphIcon(ToolGlyph.WEB) },
                trailingContent = { Switch(state.web, { actions.onToggleWeb() }, enabled = state.canWeb) },
                modifier = Modifier.clickable(enabled = state.canWeb) { actions.onToggleWeb() },
            )
            val reasoning = state.model?.info?.reasoning
            if (reasoning?.supported == true) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.tools_reasoning)) },
                    supportingContent = { Text(stringResource(R.string.tools_reasoning_hint)) },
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
                headlineContent = { Text(stringResource(R.string.tools_model)) },
                supportingContent = { Text(state.model?.info?.name ?: stringResource(R.string.tools_model_missing)) },
                leadingContent = { ToolGlyphIcon(ToolGlyph.MODEL) },
                modifier = Modifier.clickable {
                    dismiss()
                    actions.onPickModel("text")
                },
            )
        }
    }
}
