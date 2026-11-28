@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.chat

import dev.flak.ai.ui.components.*
import kotlinx.coroutines.launch

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.ImageRoutingMode
import dev.flak.ai.domain.visual.AdaptationMode
import dev.flak.ai.domain.visual.FidelityMode
import dev.flak.ai.R

/**
 * This chat's own settings. Every row starts at "Глобально" (the value from Settings); choosing
 * something else changes only this chat. "Як у глобальних налаштуваннях" clears them all.
 */
@Composable
fun ChatSettingsSheet(vm: ChatViewModel, state: ChatUiState, pickModel: (String) -> Unit, dismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun openPicker(slot: String) { scope.launch { sheetState.hide(); dismiss(); pickModel(slot) } }
    val config = state.config
    val references by vm.characterReferences.collectAsStateWithLifecycle()
    val global by vm.globalDefaults.collectAsStateWithLifecycle()
    fun update(transform: (ChatConfig) -> ChatConfig) = vm.updateConfig(transform)
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = sheetState, modifier = Modifier.testTag("chat-settings")) {
        // SettingsKit, like every settings sub-screen: one group per setting, the first option of a
        // choice follows the global setting, single choices as radio rows (the chips wrapped unevenly).
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.chat_settings), Modifier.padding(start = SettingsKit.TextEdge), style = MaterialTheme.typography.titleLarge)
            SettingsGroup(footer = stringResource(
                if (config.inheritsEverything && state.conversation?.modelOverride.isNullOrBlank()) R.string.chat_settings_inherits
                else R.string.chat_settings_custom
            )) {
                SettingsAction(stringResource(R.string.chat_settings_use_global), FlakIcons.refreshGlyph,
                    enabled = !config.copy(references = null).inheritsEverything || !state.conversation?.modelOverride.isNullOrBlank(), onClick = vm::useGlobalDefaults)
            }
            SettingsGroup {
                ModelLink(stringResource(R.string.chat_model), state.model, stringResource(R.string.chat_pick_model), "chat-settings-model-picker") { openPicker("text") }
                if (state.ownerType == ConversationType.CHARACTER) SettingInfo(stringResource(R.string.chat_character), state.agentName.orEmpty(), stringResource(R.string.chat_settings_character_hint))
                if (state.ownerType == ConversationType.AGENT) SettingInfo(stringResource(R.string.chat_agent), state.agentName.orEmpty(), stringResource(R.string.chat_settings_agent_hint))
            }

            val on = stringResource(R.string.chat_settings_on)
            val off = stringResource(R.string.chat_settings_off)
            val enabled = stringResource(R.string.chat_enabled)
            val disabled = stringResource(R.string.chat_disabled)
            Choice(
                stringResource(R.string.chat_settings_image_adaptation),
                stringResource(R.string.chat_settings_global_value, stringResource(AdaptationMode.of(global.adaptation).titleRes())),
                AdaptationMode.entries.filter { it != AdaptationMode.INHERIT_GLOBAL }.map { it.name to stringResource(it.titleRes()) },
                config.adaptation,
            ) { v -> update { it.copy(adaptation = v) } }
            Choice(stringResource(R.string.chat_settings_web_search), stringResource(R.string.chat_settings_global_value, if (global.web) on else off), listOf("true" to enabled, "false" to disabled), config.web?.toString()) { v -> update { it.copy(web = v?.toBooleanStrict()) } }
            Choice(stringResource(R.string.chat_settings_tools), stringResource(R.string.chat_settings_global_value, on), listOf("true" to enabled, "false" to disabled), config.tools?.toString()) { v -> update { it.copy(tools = v?.toBooleanStrict()) } }
            // OSINT-04: research tools and rules in the main and project chats (a character and an agent have their own).
            if (state.ownerType != ConversationType.CHARACTER && state.ownerType != ConversationType.AGENT && state.ownerType != ConversationType.ROOM)
                Choice(stringResource(R.string.chat_settings_analysis), stringResource(R.string.chat_settings_global_value, on), listOf("true" to enabled, "false" to disabled), config.analysis?.toString()) { v -> update { it.copy(analysis = v?.toBooleanStrict()) } }
            val info = state.model?.info
            if (info?.reasoning?.supported == true)
                Choice(
                    stringResource(R.string.chat_settings_reasoning),
                    // A character's own default is what the chat falls back to before the global one.
                    state.ownerReasoning?.let { stringResource(R.string.chat_settings_character_value, chatEffortLabel(it.takeUnless { v -> v == dev.flak.ai.domain.REASONING_AS_MODEL })) }
                        ?: stringResource(R.string.chat_settings_global_value, chatEffortLabel(global.reasoning)),
                    listOf("" to stringResource(R.string.chat_settings_as_model), "none" to disabled) + info.reasoning.efforts.map { it to chatEffortLabel(it) },
                    config.reasoning,
                ) { v -> update { it.copy(reasoning = v) } }
            Temperature(config.temperature, global.temperature, state.textDialect, info, state.model?.entity?.id.orEmpty()) { v -> update { it.copy(temperature = v) } }
            Instructions(config.system.orEmpty()) { v -> update { it.copy(system = v.takeIf { t -> t.isNotBlank() }) } }

            SettingsLabel(stringResource(R.string.chat_mode_image))
            dev.flak.ai.ui.components.ImagePresetPicker(
                stringResource(R.string.image_preset_chat_title),
                dev.flak.ai.domain.visual.ImagePresetState.parse(config.imagePreset),
                stringResource(R.string.image_preset_global_value,
                    dev.flak.ai.domain.visual.ImagePresetState.parse(global.imagePreset, dev.flak.ai.domain.visual.ImagePresetState.AUTO).let { selected ->
                        when (selected.mode) {
                            dev.flak.ai.domain.visual.PresetMode.AUTO -> stringResource(R.string.tools_image_preset_auto)
                            dev.flak.ai.domain.visual.PresetMode.SYSTEM -> stringResource(R.string.tools_image_preset_none)
                            else -> dev.flak.ai.ui.components.imagePresetSummary(selected.presets)
                        }
                    }),
            ) { next -> update { it.copy(imagePreset = if (next.mode == dev.flak.ai.domain.visual.PresetMode.INHERIT) null else next.encode()) } }
            Choice(
                stringResource(R.string.chat_settings_image_generation),
                stringResource(R.string.chat_settings_global_value, stringResource(ImageRoutingMode.effective(null, null, mapOf(ImageRoutingMode.KEY to (global.imageRoutingMode ?: ""), dev.flak.ai.data.ModelSlot.IMAGE.key to global.legacyImageModel.orEmpty())).labelRes())),
                ImageRoutingMode.entries.map { it.name to stringResource(it.labelRes()) },
                config.imageRoutingMode ?: if (config.imageModel != null) ImageRoutingMode.SEPARATE_GENERATOR.name else null,
            ) { v -> vm.chooseImageRoutingMode(v?.let(ImageRoutingMode::valueOf)) }
            if (state.imageRoutingMode != ImageRoutingMode.NONE)
                SettingsGroup { ModelLink(stringResource(R.string.chat_settings_image_generator), state.imageModel, stringResource(R.string.chat_pick_image_model)) { openPicker("photo") } }
            Choice(stringResource(R.string.chat_settings_fidelity), stringResource(R.string.chat_settings_global_value, stringResource(FidelityMode.of(global.fidelity).titleRes())), FidelityMode.entries.map { it.name to stringResource(it.titleRes()) }, config.fidelity) { v -> update { it.copy(fidelity = v) } }
            if (state.ownerType == ConversationType.CHARACTER || state.ownerType == ConversationType.AGENT)
                Choice(stringResource(R.string.chat_settings_memory), stringResource(R.string.chat_settings_global_value, on), listOf("true" to stringResource(R.string.chat_settings_memory_use), "false" to stringResource(R.string.chat_settings_memory_skip)), config.memory?.toString()) { v -> update { it.copy(memory = v?.toBooleanStrict()) } }
            if (state.ownerType == ConversationType.CHARACTER) ReferencePicker(references, config.references, vm::selectReferences)
        }
    }
}

@Composable
internal fun chatEffortLabel(v: String?): String =
    when (v) {
        null, "" -> stringResource(R.string.chat_settings_effort_model_default)
        "none" -> stringResource(R.string.chat_settings_off)
        "low" -> stringResource(R.string.chat_settings_effort_low)
        "medium" -> stringResource(R.string.chat_settings_effort_medium)
        "high" -> stringResource(R.string.chat_settings_effort_high)
        "minimal" -> stringResource(R.string.chat_settings_effort_minimal)
        "max" -> stringResource(R.string.chat_settings_effort_max)
        "xhigh" -> stringResource(R.string.chat_settings_effort_xhigh)
        else -> v
    }

/** A model row: display name · provider, then the exact id; everything wraps, nothing is cut. */
@Composable
private fun ModelLink(title: String, entry: dev.flak.ai.data.CatalogEntry?, empty: String, tag: String = "chat-settings-image-picker", onClick: () -> Unit) {
    val identity = entry?.let { dev.flak.ai.ui.models.ModelIdentity.of(it) }
    SettingsRow(
        title,
        identity?.let { "${it.title} · ${it.provider}" } ?: empty,
        icon = FlakIcons.model,
        modifier = Modifier.testTag(tag),
        extra = if (identity?.hasDisplayName == true) ({ dev.flak.ai.ui.models.ModelIdText(identity.id, color = MaterialTheme.colorScheme.onSurfaceVariant) }) else null,
        onClick = onClick,
    )
}

@Composable
private fun SettingInfo(title: String, value: String, hint: String) =
    SettingsRow(title, value, chevron = false, extra = { Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) })

/** A single choice where the first option is "follow the global setting" (null). */
@Composable
private fun Choice(title: String, globalLabel: String, options: List<Pair<String, String>>, selected: String?, onSelect: (String?) -> Unit) {
    SettingsGroup(title, Modifier.testTag("chat-choice-$title")) {
        Column(Modifier.selectableGroup()) {
            SettingsRadio(globalLabel, selected = selected == null) { onSelect(null) }
            options.forEach { (value, label) -> SettingsRadio(label, selected = selected == value) { onSelect(value) } }
        }
    }
}

@Composable
private fun Temperature(value: Double?, global: Double?, dialect: dev.flak.ai.domain.Dialect?, info: dev.flak.ai.domain.ModelInfo?, model: String, onChange: (Double?) -> Unit) {
    var local by remember(value) { mutableFloatStateOf((value ?: global ?: 1.0).toFloat()) }
    val supported = dialect == null || dev.flak.ai.domain.TemperatureRule.supported(dialect, info, model)
    SettingsGroup(stringResource(R.string.chat_settings_temperature), Modifier.testTag("chat-temperature")) {
        Column(Modifier.selectableGroup()) {
            SettingsRadio(stringResource(R.string.chat_settings_global_value, global?.let { "%.1f".format(it) } ?: stringResource(R.string.chat_settings_effort_model_default)), selected = value == null) { onChange(null) }
            SettingsRadio(stringResource(R.string.chat_settings_custom_value), selected = value != null) { onChange(value ?: global ?: 1.0) }
        }
        if (value != null)
            SettingsSlider(stringResource(R.string.chat_settings_temperature), local, "%.1f".format(local), 0f..2f, Modifier.testTag("chat-temperature-slider"), steps = 19,
                onChangeFinished = { onChange(temperatureStep(local)) }) { local = temperatureStep(it).toFloat() }
        // The value is kept for this chat either way; only the request leaves out what the model rejects.
        when {
            !supported -> SettingsNote(stringResource(R.string.chat_settings_temperature_unsupported), Modifier.testTag("chat-temperature-unsupported"))
            dialect == dev.flak.ai.domain.Dialect.ANTHROPIC -> SettingsNote(stringResource(R.string.chat_settings_temperature_anthropic), Modifier.testTag("chat-temperature-anthropic"))
        }
    }
}

/** The slider's 0.1 step as an exact decimal: 0.7f is 0.699999988 as a Double and truncated to 0.6 before. */
internal fun temperatureStep(value: Float): Double = Math.round(value * 10.0) / 10.0

@Composable
private fun Instructions(value: String, onSave: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    val importFile = dev.flak.ai.ui.components.rememberInstructionFileImporter { text = it }
    SettingsGroup(stringResource(R.string.chat_settings_instructions), footer = stringResource(R.string.chat_settings_instructions_hint)) {
        SettingsField {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("chat-instructions"), label = { Text(stringResource(R.string.chat_settings_instructions)) }, minLines = 2)
        }
        SettingsAction(stringResource(R.string.chat_save), FlakIcons.check, enabled = text != value) { onSave(text) }
        SettingsAction(stringResource(R.string.chat_settings_import_file), FlakIcons.upload, onClick = importFile)
    }
}

/**
 * Which character references this chat's generations use. Default: the character's default set;
 * "Вибрати всі" / "Очистити" / "Як у персонажа" change it for this chat only.
 */
@Composable
private fun ReferencePicker(all: List<CharacterReference>, selected: List<String>?, onChange: (List<String>?) -> Unit) {
    val effective = selected ?: all.filter { it.inDefaultSet }.map { it.id }
    SettingsGroup(
        stringResource(R.string.chat_settings_references),
        Modifier.testTag("reference-picker"),
        footer = if (selected == null) stringResource(R.string.chat_settings_references_default) else stringResource(R.string.chat_settings_references_selected, effective.size),
    ) {
        if (all.isEmpty()) SettingsNote(stringResource(R.string.chat_settings_references_empty))
        val counters = mutableMapOf<dev.flak.ai.data.ReferenceTag, Int>()
        all.forEach { r ->
            val primary = r.tagList.firstOrNull() ?: dev.flak.ai.data.ReferenceTag.OTHER
            val n = (counters[primary] ?: 0) + 1
            counters[primary] = n
            val checked = r.id in effective
            val divided = dev.flak.ai.ui.theme.LocalThemeLayout.current.dividedRows
            Row(
                Modifier.fillMaxWidth()
                    .let { if (divided) it else it.padding(horizontal = SettingsKit.RowOuter) }
                    .clip(if (divided) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row))
                    .toggleable(checked, role = Role.Checkbox) { on -> onChange(if (on) effective + r.id else effective - r.id) }
                    .padding(horizontal = if (divided) SettingsKit.RowOuter + SettingsKit.RowInnerH else SettingsKit.RowInnerH, vertical = 6.dp)
                    .testTag("ref-${r.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                coil.compose.AsyncImage(r.path, null, Modifier.size(44.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)), contentScale = ContentScale.Crop)
                Spacer(Modifier.width(SettingsKit.LeadingGap))
                Column(Modifier.weight(1f)) {
                    Text("${stringResource(primary.labelRes())} #$n", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        (r.tagList.map { stringResource(it.labelRes()) }.joinToString(" · ").ifBlank { stringResource(R.string.chat_no_tags) }) + " · " + r.name.ifBlank { stringResource(R.string.chat_photo_fallback) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Checkbox(checked, null)
            }
        }
        SettingsAction(stringResource(R.string.chat_select_all), FlakIcons.check, enabled = all.isNotEmpty()) { onChange(all.map { it.id }) }
        SettingsAction(stringResource(R.string.chat_clear), FlakIcons.close, enabled = all.isNotEmpty(), iconTint = dev.flak.ai.ui.theme.ClearIconColor,
            modifier = Modifier.testTag("chat-clear-references")) { onChange(emptyList()) }
        SettingsAction(stringResource(R.string.chat_settings_as_character), FlakIcons.person, enabled = selected != null) { onChange(null) }
    }
}
