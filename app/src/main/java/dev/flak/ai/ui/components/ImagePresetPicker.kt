@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.flak.ai.ui.components

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.flak.ai.domain.visual.ImagePreset
import dev.flak.ai.domain.visual.ImagePresetState
import dev.flak.ai.domain.visual.PresetMode
import dev.flak.ai.R

@Composable
fun imagePresetDisplayName(preset: ImagePreset): String = stringResource(when (preset) {
    ImagePreset.REAL_PHOTO -> R.string.image_preset_real_photo
    ImagePreset.RAW_PHONE -> R.string.image_preset_raw_phone
    ImagePreset.PRESERVE_FRAME -> R.string.image_preset_preserve_frame
    ImagePreset.CANDID -> R.string.image_preset_candid
    ImagePreset.MINIMAL_PROCESSING -> R.string.image_preset_minimal_processing
})

@Composable
fun imagePresetSummary(presets: Set<ImagePreset>): String {
    val labels = mutableListOf<String>()
    ImagePreset.entries.forEach { if (it in presets) labels += imagePresetDisplayName(it) }
    return labels.joinToString(" + ")
}

/**
 * Shared selector for the global default and the chat scope.
 *
 * Single selection in every scope: the product decision (Tools row, chat settings, global
 * settings) is one visual intent at a time, so the sticky Tools radio list and these chips can
 * never disagree about what is selected. The compiler still accepts persisted preset sets from
 * earlier builds; this UI simply never produces a new combination.
 */
@Composable
fun ImagePresetPicker(
    title: String,
    state: ImagePresetState,
    inheritLabel: String?,
    /** Settings: one SettingsKit group of radio rows, like every other single choice there. */
    asGroup: Boolean = false,
    onChange: (ImagePresetState) -> Unit,
) {
    if (asGroup) {
        SettingsGroup(title, Modifier.testTag("image-preset-picker")) {
            Column(Modifier.selectableGroup()) {
                if (inheritLabel != null) SettingsRadio(inheritLabel, selected = state.mode == PresetMode.INHERIT) { onChange(ImagePresetState.INHERIT) }
                SettingsRadio(stringResource(R.string.tools_image_preset_auto), selected = state.mode == PresetMode.AUTO) { onChange(ImagePresetState.AUTO) }
                SettingsRadio(stringResource(R.string.tools_image_preset_none), selected = state.mode == PresetMode.SYSTEM) { onChange(ImagePresetState.SYSTEM) }
                ImagePreset.entries.forEach { preset ->
                    val selected = state.mode == PresetMode.CUSTOM && preset in state.presets
                    SettingsRadio(imagePresetDisplayName(preset), selected = selected, modifier = Modifier.testTag("image-preset-chip-${preset.name}")) {
                        if (!selected) onChange(ImagePresetState(PresetMode.CUSTOM, setOf(preset)))
                    }
                }
            }
        }
        return
    }
    Column(Modifier.testTag("image-preset-picker"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (inheritLabel != null)
                FilterChip(state.mode == PresetMode.INHERIT, { onChange(ImagePresetState.INHERIT) }, { Text(inheritLabel) })
            FilterChip(state.mode == PresetMode.AUTO, { onChange(ImagePresetState.AUTO) }, { Text(stringResource(R.string.tools_image_preset_auto)) })
            FilterChip(state.mode == PresetMode.SYSTEM, { onChange(ImagePresetState.SYSTEM) }, { Text(stringResource(R.string.tools_image_preset_none)) })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ImagePreset.entries.forEach { preset ->
                val selected = state.mode == PresetMode.CUSTOM && preset in state.presets
                FilterChip(selected, { if (!selected) onChange(ImagePresetState(PresetMode.CUSTOM, setOf(preset))) },
                    { Text(imagePresetDisplayName(preset)) }, modifier = Modifier.testTag("image-preset-chip-${preset.name}"))
            }
        }
    }
}
