@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.flak.ai.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.flak.ai.domain.visual.ImagePreset
import dev.flak.ai.domain.visual.ImagePresetState
import dev.flak.ai.domain.visual.PresetMode

/** Shared selector for global defaults, chat scope and the next image request. */
@Composable
fun ImagePresetPicker(
    title: String,
    state: ImagePresetState,
    inheritLabel: String?,
    onChange: (ImagePresetState) -> Unit,
) {
    Column(Modifier.testTag("image-preset-picker"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (inheritLabel != null)
                FilterChip(state.mode == PresetMode.INHERIT, { onChange(ImagePresetState.INHERIT) }, { Text(inheritLabel) })
            FilterChip(state.mode == PresetMode.SYSTEM, { onChange(ImagePresetState.SYSTEM) }, { Text("SYSTEM · без пресету") })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ImagePreset.entries.forEach { preset ->
                val selected = state.mode == PresetMode.CUSTOM && preset in state.presets
                FilterChip(selected, {
                    val next = if (selected) state.presets - preset else (if (state.mode == PresetMode.CUSTOM) state.presets else emptySet()) + preset
                    onChange(if (next.isEmpty()) ImagePresetState.SYSTEM else ImagePresetState(PresetMode.CUSTOM, next))
                }, { Text(preset.label) })
            }
        }
    }
}
