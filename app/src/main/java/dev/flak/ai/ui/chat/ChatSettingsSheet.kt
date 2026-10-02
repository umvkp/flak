@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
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
    val config = state.config
    val references by vm.characterReferences.collectAsStateWithLifecycle()
    val global by vm.globalDefaults.collectAsStateWithLifecycle()
    fun update(transform: (ChatConfig) -> ChatConfig) = vm.updateConfig(transform)
    ModalBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("chat-settings")) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Налаштування чату", style = MaterialTheme.typography.titleLarge)
            Text(
                if (config.inheritsEverything && state.conversation?.modelOverride.isNullOrBlank()) "Цей чат використовує глобальні налаштування. Зміни тут діють лише в цьому чаті."
                else "У чату є власні налаштування; інші чати й глобальні налаштування не змінюються.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(vm::useGlobalDefaults, enabled = !config.copy(references = null).inheritsEverything || !state.conversation?.modelOverride.isNullOrBlank()) { Text("Як у глобальних налаштуваннях") }

            ModelLink("Модель", state.model, "Оберіть модель") { pickModel("text") }
            if (state.ownerType == ConversationType.CHARACTER) SettingInfo("Персонаж", state.agentName.orEmpty(), "Чат належить цьому персонажу; інший персонаж — новий чат.")
            if (state.ownerType == ConversationType.AGENT) SettingInfo("Агент", state.agentName.orEmpty(), "Інструкції та інструменти агента діють і тут.")

            Choice(
                "Адаптація запиту на зображення",
                "Глобально (${AdaptationMode.of(global.adaptation).title})",
                AdaptationMode.entries.filter { it != AdaptationMode.INHERIT_GLOBAL }.map { it.name to it.title },
                config.adaptation,
            ) { v -> update { it.copy(adaptation = v) } }
            Choice("Веб-пошук", "Глобально (${onOff(global.web)})", listOf("true" to "Увімкнено", "false" to "Вимкнено"), config.web?.toString()) { v -> update { it.copy(web = v?.toBooleanStrict()) } }
            Choice("Інструменти", "Глобально (увімкнено)", listOf("true" to "Увімкнено", "false" to "Вимкнено"), config.tools?.toString()) { v -> update { it.copy(tools = v?.toBooleanStrict()) } }
            val info = state.model?.info
            if (info?.reasoning?.supported == true)
                Choice(
                    "Міркування",
                    "Глобально (${chatEffortLabel(global.reasoning)})",
                    listOf("" to "Як у моделі", "none" to "Вимкнено") + info.reasoning.efforts.map { it to chatEffortLabel(it) },
                    config.reasoning,
                ) { v -> update { it.copy(reasoning = v) } }
            Temperature(config.temperature, global.temperature) { v -> update { it.copy(temperature = v) } }
            Instructions(config.system.orEmpty()) { v -> update { it.copy(system = v.takeIf { t -> t.isNotBlank() }) } }

            Text("Зображення", style = MaterialTheme.typography.titleMedium)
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
                "Генерація зображень",
                "Глобально (${ImageRoutingMode.effective(null, null, mapOf(ImageRoutingMode.KEY to (global.imageRoutingMode ?: ""), dev.flak.ai.data.ModelSlot.IMAGE.key to global.legacyImageModel.orEmpty())).label})",
                ImageRoutingMode.entries.map { it.name to it.label },
                config.imageRoutingMode ?: if (config.imageModel != null) ImageRoutingMode.SEPARATE_GENERATOR.name else null,
            ) { v -> vm.chooseImageRoutingMode(v?.let(ImageRoutingMode::valueOf)) }
            if (state.imageRoutingMode != ImageRoutingMode.NONE)
                ModelLink("Генератор зображень", state.imageModel, "Оберіть модель зображень") { pickModel("photo") }
            Choice("Точність генерації", "Глобально (${FidelityMode.of(global.fidelity).title})", FidelityMode.entries.map { it.name to it.title }, config.fidelity) { v -> update { it.copy(fidelity = v) } }
            if (state.ownerType == ConversationType.CHARACTER || state.ownerType == ConversationType.AGENT)
                Choice("Пам’ять", "Глобально (увімкнено)", listOf("true" to "Використовувати", "false" to "Не використовувати"), config.memory?.toString()) { v -> update { it.copy(memory = v?.toBooleanStrict()) } }
            if (state.ownerType == ConversationType.CHARACTER) ReferencePicker(references, config.references, vm::selectReferences)
        }
    }
}

private fun onOff(v: Boolean) = if (v) "увімкнено" else "вимкнено"

private fun chatEffortLabel(v: String?) =
    when (v) {
        null, "" -> "як у моделі"
        "none" -> "вимкнено"
        "low" -> "низькі"
        "medium" -> "середні"
        "high" -> "високі"
        "minimal" -> "мінімальні"
        else -> v
    }

/** A model row: display name · provider, then the exact id; everything wraps, nothing is cut. */
@Composable
private fun ModelLink(title: String, entry: dev.flak.ai.data.CatalogEntry?, empty: String, onClick: () -> Unit) {
    val identity = entry?.let { dev.flak.ai.ui.models.ModelIdentity.of(it) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)).clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(identity?.let { "${it.title} · ${it.provider}" } ?: empty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (identity?.hasDisplayName == true) dev.flak.ai.ui.models.ModelIdText(identity.id, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Outlined.ChevronRight, null)
    }
}

@Composable
private fun SettingInfo(title: String, value: String, hint: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(value, style = MaterialTheme.typography.bodyMedium)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A row of choices where the first one is "follow the global setting" (null). */
@Composable
private fun Choice(title: String, globalLabel: String, options: List<Pair<String, String>>, selected: String?, onSelect: (String?) -> Unit) {
    Column(Modifier.testTag("chat-choice-$title"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected == null, { onSelect(null) }, { Text(globalLabel) })
            options.forEach { (value, label) -> FilterChip(selected == value, { onSelect(value) }, { Text(label) }) }
        }
    }
}

@Composable
private fun Temperature(value: Double?, global: Double?, onChange: (Double?) -> Unit) {
    var local by remember(value) { mutableFloatStateOf((value ?: global ?: 1.0).toFloat()) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Температура", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(value == null, { onChange(null) }, { Text("Глобально (${global?.let { "%.1f".format(it) } ?: "як у моделі"})") })
            FilterChip(value != null, { onChange(value ?: global ?: 1.0) }, { Text(if (value != null) "%.1f".format(value) else "Своя") })
        }
        if (value != null) Slider(local, { local = (it * 10).toInt() / 10f }, valueRange = 0f..2f, steps = 19, onValueChangeFinished = { onChange(local.toDouble()) })
    }
}

@Composable
private fun Instructions(value: String, onSave: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    val importFile = dev.flak.ai.ui.components.rememberInstructionFileImporter { text = it }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            text,
            { text = it },
            Modifier.fillMaxWidth().testTag("chat-instructions"),
            label = { Text("Інструкції для цього чату") },
            supportingText = { Text("Додаються до контексту лише цього чату; інструкції персонажа чи агента не замінюють.") },
            minLines = 2,
            trailingIcon = { if (text != value) TextButton({ onSave(text) }) { Text("Зберегти") } },
        )
        TextButton(importFile, Modifier.align(Alignment.End)) { Text("Імпортувати з файлу (TXT, MD, PDF…)") }
    }
}

/**
 * Which character references this chat's generations use. Default: the character's default set;
 * "Вибрати всі" / "Очистити" / "Як у персонажа" change it for this chat only.
 */
@Composable
private fun ReferencePicker(all: List<CharacterReference>, selected: List<String>?, onChange: (List<String>?) -> Unit) {
    val effective = selected ?: all.filter { it.inDefaultSet }.map { it.id }
    Column(Modifier.testTag("reference-picker"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Референси персонажа", style = MaterialTheme.typography.titleMedium)
        Text(
            if (selected == null) "Набір персонажа за замовчуванням" else "Вибрано для цього чату: ${effective.size}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (all.isEmpty()) Text("У персонажа ще немає увімкнених фото-референсів.", style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ onChange(all.map { it.id }) }, enabled = all.isNotEmpty()) { Text("Вибрати всі") }
            TextButton({ onChange(emptyList()) }, enabled = all.isNotEmpty()) { Text("Очистити") }
            TextButton({ onChange(null) }, enabled = selected != null) { Text("Як у персонажа") }
        }
        val counters = mutableMapOf<dev.flak.ai.data.ReferenceTag, Int>()
        all.forEach { r ->
            val primary = r.tagList.firstOrNull() ?: dev.flak.ai.data.ReferenceTag.OTHER
            val n = (counters[primary] ?: 0) + 1
            counters[primary] = n
            val checked = r.id in effective
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)).clickable { onChange(if (checked) effective - r.id else effective + r.id) }.padding(vertical = 4.dp).testTag("ref-${r.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked, { onChange(if (it) effective + r.id else effective - r.id) })
                coil.compose.AsyncImage(r.path, null, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("${primary.label} #$n", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        (r.tagList.joinToString(" · ") { it.label }.ifBlank { "Без тегів" }) + " · " + r.name.ifBlank { "фото" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
