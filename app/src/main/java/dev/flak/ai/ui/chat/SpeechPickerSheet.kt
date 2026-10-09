@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.R
import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.domain.SpeechPreview
import dev.flak.ai.domain.character.VoiceOption
import dev.flak.ai.ui.components.FlakBottomSheet
import dev.flak.ai.ui.components.FlakMenuSectionLabel
import dev.flak.ai.ui.components.FlakSheetRow
import dev.flak.ai.ui.components.FlakSheetTitle
import dev.flak.ai.ui.models.displayName

/** «Аудіо» of a chat: the voice «Озвучити» uses. A character chat follows the profile voice unless it has its own. */
@Composable
fun SpeechPickerSheet(vm: ChatViewModel, dismiss: () -> Unit) {
    val candidates by vm.speechCandidates.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val recent by vm.speechRecent.collectAsStateWithLifecycle()
    val preview by vm.speechPreviewState.collectAsStateWithLifecycle()
    val character = state.ownerType == dev.flak.ai.data.ConversationType.CHARACTER
    VoicePickerContent(
        title = stringResource(R.string.tools_audio),
        selectedModel = state.config.speechModel,
        selectedVoice = state.config.speechVoice,
        candidates = candidates,
        recent = recent,
        // In a character chat «none of its own» means the character's profile voice (one source).
        noneRow = if (character) stringResource(R.string.voice_picker_profile) to stringResource(R.string.voice_picker_profile_hint)
            else stringResource(R.string.tools_audio_system) to stringResource(R.string.tools_audio_system_hint),
        preview = preview,
        onPreview = vm::previewSpeech,
        onPick = { entry, voice -> vm.chooseSpeech(entry, voice?.id); dismiss() },
        dismiss = { vm.stopSpeechPreview(); dismiss() },
    )
}

/** One provider tab of the voice list. */
internal data class VoiceTab(val id: String?, val name: String, val count: Int)

/**
 * The voice list every voice choice uses (character profile, chat «Аудіо»), laid out like the
 * model picker: title, search, provider tabs with counts, recent voices, then each speech model
 * with its voices. A row names the voice, its language, model and provider, and has a sample button.
 * Only the exact saved voice is marked selected; nothing else stands in for it.
 */
@Composable
internal fun VoicePickerContent(
    title: String,
    selectedModel: String?,
    selectedVoice: String?,
    candidates: List<Pair<CatalogEntry, List<VoiceOption>>>,
    recent: List<String> = emptyList(),
    /** Title and hint of the row for "no voice of its own"; null hides it (the character profile). */
    noneRow: Pair<String, String>? = null,
    preview: SpeechPreview.State? = null,
    onPreview: ((CatalogEntry, VoiceOption) -> Unit)? = null,
    onPick: (CatalogEntry?, VoiceOption?) -> Unit,
    dismiss: () -> Unit,
) {
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.85f
    var query by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf<String?>(null) }
    // Category: the voice's language ("" = not stated by the provider).
    var languageTab by rememberSaveable { mutableStateOf<String?>(null) }
    val language = LocalConfiguration.current.locales[0]
    fun languageName(tag: String) = tag.takeIf { it.isNotBlank() }?.let { java.util.Locale.forLanguageTag(it).getDisplayName(language).replaceFirstChar { c -> c.titlecase(language) } }.orEmpty()
    fun matches(entry: CatalogEntry, voice: VoiceOption): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return listOf(voice.label, voice.id, voice.language, languageName(voice.language), entry.displayName, entry.entity.id, entry.providerName)
            .any { it.contains(q, ignoreCase = true) }
    }
    val filtered = remember(candidates, query, language) {
        candidates.map { (entry, voices) -> entry to voices.filter { matches(entry, it) } }.filter { it.second.isNotEmpty() }
    }
    val allLabel = stringResource(R.string.model_picker_all_models)
    val tabs = remember(filtered, allLabel) {
        listOf(VoiceTab(null, allLabel, filtered.sumOf { it.second.size })) +
            filtered.groupBy { it.first.entity.providerId }.map { (id, list) -> VoiceTab(id, list.first().first.providerName, list.sumOf { it.second.size }) }
    }
    val byProvider = filtered.filter { tab == null || it.first.entity.providerId == tab }
    val unknownLanguage = stringResource(R.string.voice_picker_language_unknown)
    val allLanguages = stringResource(R.string.voice_picker_all_languages)
    val languages = remember(byProvider, language, unknownLanguage, allLanguages) {
        val counts = byProvider.flatMap { it.second }.groupingBy { it.language.substringBefore('-').lowercase() }.eachCount()
        listOf(VoiceTab(null, allLanguages, counts.values.sum())) +
            counts.entries.sortedWith(compareBy({ it.key.isEmpty() }, { -it.value })).map { (code, n) -> VoiceTab(code, languageName(code).ifBlank { unknownLanguage }, n) }
    }
    // A language the current provider tab does not have is not a filter (no empty list by accident).
    val activeLanguage = languageTab?.takeIf { code -> languages.any { it.id == code } }
    val shown = byProvider.map { (entry, voices) -> entry to voices.filter { activeLanguage == null || it.language.substringBefore('-').lowercase() == activeLanguage } }
        .filter { it.second.isNotEmpty() }
    val byKey = remember(candidates) { candidates.flatMap { (e, vs) -> vs.map { "${e.ref}|${it.id}" to (e to it) } }.toMap() }
    val recentShown = if (query.isBlank()) recent.mapNotNull { byKey[it] }.filter { tab == null || it.first.entity.providerId == tab }
        .filter { activeLanguage == null || it.second.language.substringBefore('-').lowercase() == activeLanguage } else emptyList()

    @Composable
    fun VoiceRow(entry: CatalogEntry, voice: VoiceOption, section: String) {
        val key = "${entry.ref}|${voice.id}"
        val playing = preview?.key == key
        FlakSheetRow(
            voice.label,
            onClick = { onPick(entry, voice) },
            selected = selectedModel == entry.ref && selectedVoice == voice.id,
            subtitle = listOf(languageName(voice.language), entry.displayName, entry.providerName).filter { it.isNotBlank() }.joinToString(" · "),
            modifier = Modifier.testTag("voice-$section-${entry.entity.id}-${voice.id}"),
            trailing = onPreview?.let {
                {
                    IconButton({ it(entry, voice) }, Modifier.testTag("voice-preview-${entry.entity.id}-${voice.id}")) {
                        when {
                            playing && preview?.phase == SpeechPreview.Phase.PREPARING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            playing -> Icon(Icons.Outlined.Stop, stringResource(R.string.voice_picker_stop_sample))
                            else -> Icon(Icons.Outlined.PlayArrow, stringResource(R.string.voice_picker_play_sample, voice.label))
                        }
                    }
                }
            },
        )
    }

    FlakBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).testTag("speech-picker")) {
            FlakSheetTitle(title)
            OutlinedTextField(
                query,
                { query = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("voice-search"),
                placeholder = { Text(stringResource(R.string.voice_picker_search)) },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Outlined.Close, stringResource(R.string.model_search_clear)) } },
                singleLine = true,
                shape = CircleShape,
            )
            if (tabs.size > 2)
                LazyRow(Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("voice-provider-tabs"), contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(tabs, key = { it.id ?: "all" }) { t ->
                        FilterChip(t.id == tab, { tab = t.id }, label = { Text(t.name + " · " + t.count, maxLines = 1) },
                            modifier = Modifier.testTag("voice-provider-${t.id ?: "all"}"))
                    }
                }
            if (languages.size > 2)
                LazyRow(Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("voice-language-tabs"), contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(languages, key = { it.id ?: "all" }) { t ->
                        FilterChip(t.id == activeLanguage, { languageTab = t.id }, label = { Text(t.name + " · " + t.count, maxLines = 1) },
                            modifier = Modifier.testTag("voice-language-${t.id ?: "all"}"))
                    }
                }
            LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("voice-list")) {
                if (noneRow != null && query.isBlank()) item(key = "none") {
                    FlakSheetRow(noneRow.first, onClick = { onPick(null, null) }, selected = selectedModel == null,
                        subtitle = noneRow.second, modifier = Modifier.testTag("speech-system"))
                }
                if (recentShown.isNotEmpty()) {
                    item(key = "recent-label") { FlakMenuSectionLabel(stringResource(R.string.voice_picker_recent)) }
                    items(recentShown, key = { "recent|" + it.first.ref + "|" + it.second.id }) { (entry, voice) -> VoiceRow(entry, voice, "recent") }
                }
                if (candidates.isEmpty()) item {
                    Text(stringResource(R.string.tools_audio_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                } else if (shown.isEmpty()) item {
                    Text(stringResource(R.string.voice_picker_nothing_found), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).testTag("voice-nothing"))
                }
                shown.forEach { (entry, voices) ->
                    item(key = "model-" + entry.ref) { FlakMenuSectionLabel(entry.displayName + " · " + entry.providerName) }
                    items(voices, key = { entry.ref + "|" + it.id }) { voice -> VoiceRow(entry, voice, "all") }
                }
            }
        }
    }
}
