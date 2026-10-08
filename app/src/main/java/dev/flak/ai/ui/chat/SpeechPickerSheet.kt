@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.R
import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.domain.character.VoiceOption
import dev.flak.ai.ui.components.FlakBottomSheet
import dev.flak.ai.ui.components.FlakMenuSectionLabel
import dev.flak.ai.ui.components.FlakSheetRow
import dev.flak.ai.ui.components.FlakSheetTitle
import dev.flak.ai.ui.models.displayName

/** «Аудіо»: the speech model and voice «Озвучити» uses in this chat, or the system voice. */
@Composable
fun SpeechPickerSheet(vm: ChatViewModel, dismiss: () -> Unit) {
    val candidates by vm.speechCandidates.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    SpeechPickerContent(state.config.speechModel, state.config.speechVoice, candidates,
        onPick = { entry, voice -> vm.chooseSpeech(entry, voice); dismiss() }, dismiss = dismiss)
}

@Composable
internal fun SpeechPickerContent(
    model: String?,
    voice: String?,
    candidates: List<Pair<CatalogEntry, List<VoiceOption>>>,
    onPick: (CatalogEntry?, String?) -> Unit,
    dismiss: () -> Unit,
) {
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.7f
    FlakBottomSheet(onDismissRequest = dismiss) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxHeight).padding(bottom = 16.dp).testTag("speech-picker")) {
            item { FlakSheetTitle(stringResource(R.string.tools_audio)) }
            item {
                FlakSheetRow(stringResource(R.string.tools_audio_system), onClick = { onPick(null, null) }, selected = model == null,
                    subtitle = stringResource(R.string.tools_audio_system_hint), modifier = Modifier.testTag("speech-system"))
            }
            if (candidates.isEmpty()) item {
                Text(stringResource(R.string.tools_audio_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
            }
            candidates.forEach { (entry, voices) ->
                item(key = "model-" + entry.ref) { FlakMenuSectionLabel(entry.displayName + " · " + entry.providerName) }
                items(voices, key = { entry.ref + "|" + it.id }) { option ->
                    val selected = model == entry.ref && (voice == option.id || (voice == null && option == voices.first()))
                    FlakSheetRow(option.label, onClick = { onPick(entry, option.id) }, selected = selected,
                        modifier = Modifier.testTag("speech-${entry.entity.id}-${option.id}"))
                }
            }
        }
    }
}
