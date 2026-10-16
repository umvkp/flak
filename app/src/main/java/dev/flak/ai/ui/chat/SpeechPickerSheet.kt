@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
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

/** One chip of the voice list (a language category) or one provider row. */
internal data class VoiceTab(val id: String?, val name: String, val count: Int)

/**
 * The voice list every voice choice uses (character profile, chat «Аудіо»), in two levels:
 * first the connected providers that offer voices (with how many voices and speech models), then
 * the voices of the chosen provider only — search within it, language categories, one section per
 * speech model, each voice with its model and a sample button; back returns to the providers.
 * Voices of different providers are never mixed. Only the exact saved voice is marked selected.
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
    // null: the provider list; otherwise the provider whose voices are shown.
    var provider by rememberSaveable { mutableStateOf<String?>(null) }
    // Category: the voice's language ("" = not stated by the provider).
    var languageTab by rememberSaveable { mutableStateOf<String?>(null) }
    val language = LocalConfiguration.current.locales[0]
    fun languageName(tag: String) = tag.takeIf { it.isNotBlank() }?.let { java.util.Locale.forLanguageTag(it).getDisplayName(language).replaceFirstChar { c -> c.titlecase(language) } }.orEmpty()
    fun lang(v: VoiceOption) = v.language.substringBefore('-').lowercase()
    fun matches(entry: CatalogEntry, voice: VoiceOption): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return listOf(voice.label, voice.id, voice.language, languageName(voice.language), entry.displayName, entry.entity.id)
            .any { it.contains(q, ignoreCase = true) }
    }
    val providers = remember(candidates) {
        candidates.groupBy { it.first.entity.providerId }.map { (id, list) ->
            Triple(id, list.first().first.providerName, list.size to list.sumOf { it.second.size })
        }.sortedBy { it.second.lowercase() }
    }
    val ofProvider = candidates.filter { it.first.entity.providerId == provider }
    val filtered = remember(ofProvider, query, language) {
        ofProvider.map { (entry, voices) -> entry to voices.filter { matches(entry, it) } }.filter { it.second.isNotEmpty() }
    }
    val unknownLanguage = stringResource(R.string.voice_picker_language_unknown)
    val allLanguages = stringResource(R.string.voice_picker_all_languages)
    val languages = remember(filtered, language, unknownLanguage, allLanguages) {
        val counts = filtered.flatMap { it.second }.groupingBy { lang(it) }.eachCount()
        listOf(VoiceTab(null, allLanguages, counts.values.sum())) +
            counts.entries.sortedWith(compareBy({ it.key.isEmpty() }, { -it.value })).map { (code, n) -> VoiceTab(code, languageName(code).ifBlank { unknownLanguage }, n) }
    }
    // A language this provider does not have is not a filter (no empty list by accident).
    val activeLanguage = languageTab?.takeIf { code -> languages.any { it.id == code } }
    val shown = filtered.map { (entry, voices) -> entry to voices.filter { activeLanguage == null || lang(it) == activeLanguage } }.filter { it.second.isNotEmpty() }
    val byKey = remember(candidates) { candidates.flatMap { (e, vs) -> vs.map { "${e.ref}|${it.id}" to (e to it) } }.toMap() }
    val recentShown = recent.mapNotNull { byKey[it] }

    @Composable
    fun VoiceRow(entry: CatalogEntry, voice: VoiceOption, section: String, withProvider: Boolean) {
        val key = "${entry.ref}|${voice.id}"
        val playing = preview?.key == key
        FlakSheetRow(
            voice.label,
            onClick = { onPick(entry, voice) },
            selected = selectedModel == entry.ref && selectedVoice == voice.id,
            subtitle = listOf(languageName(voice.language), entry.displayName, if (withProvider) entry.providerName else "").filter { it.isNotBlank() }.joinToString(" · "),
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
            val current = provider
            if (current == null) {
                FlakSheetTitle(title)
                LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("voice-providers")) {
                    if (noneRow != null) item(key = "none") {
                        FlakSheetRow(noneRow.first, onClick = { onPick(null, null) }, selected = selectedModel == null,
                            subtitle = noneRow.second, modifier = Modifier.testTag("speech-system"))
                    }
                    if (recentShown.isNotEmpty()) {
                        item(key = "recent-label") { FlakMenuSectionLabel(stringResource(R.string.voice_picker_recent)) }
                        items(recentShown, key = { "recent|" + it.first.ref + "|" + it.second.id }) { (entry, voice) -> VoiceRow(entry, voice, "recent", withProvider = true) }
                    }
                    if (providers.isEmpty()) item {
                        Text(stringResource(R.string.tools_audio_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                    } else item(key = "providers-label") { FlakMenuSectionLabel(stringResource(R.string.voice_picker_providers)) }
                    items(providers, key = { "provider-" + it.first }) { (id, name, counts) ->
                        val holdsSelection = candidates.any { it.first.entity.providerId == id && it.first.ref == selectedModel }
                        FlakSheetRow(
                            name,
                            onClick = { provider = id; query = ""; languageTab = null },
                            selected = holdsSelection,
                            subtitle = pluralStringResource(R.plurals.voice_picker_voices, counts.second, counts.second) + " · " +
                                pluralStringResource(R.plurals.voice_picker_models, counts.first, counts.first),
                            modifier = Modifier.testTag("voice-provider-$id"),
                            trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        )
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ provider = null; query = ""; languageTab = null }, Modifier.testTag("voice-back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.voice_picker_back))
                    }
                    Text(providers.firstOrNull { it.first == current }?.second.orEmpty(), style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, modifier = Modifier.testTag("voice-provider-title"))
                }
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("voice-search"),
                    placeholder = { Text(stringResource(R.string.voice_picker_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Outlined.Close, stringResource(R.string.model_search_clear), tint = dev.flak.ai.ui.theme.ClearIconColor) } },
                    singleLine = true,
                    shape = CircleShape,
                )
                if (languages.size > 2)
                    LazyRow(Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("voice-language-tabs"), contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(languages, key = { it.id ?: "all" }) { t ->
                            FilterChip(t.id == activeLanguage, { languageTab = t.id }, label = { Text(t.name + " · " + t.count, maxLines = 1) },
                                modifier = Modifier.testTag("voice-language-${t.id ?: "all"}"))
                        }
                    }
                LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("voice-list")) {
                    if (shown.isEmpty()) item {
                        Text(stringResource(R.string.voice_picker_nothing_found), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).testTag("voice-nothing"))
                    }
                    // One section per speech model of this provider.
                    shown.forEach { (entry, voices) ->
                        item(key = "model-" + entry.ref) { FlakMenuSectionLabel(entry.displayName) }
                        items(voices, key = { entry.ref + "|" + it.id }) { voice -> VoiceRow(entry, voice, "all", withProvider = false) }
                    }
                }
            }
        }
    }
}
