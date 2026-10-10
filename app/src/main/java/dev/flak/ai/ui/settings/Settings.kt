@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.settings

import dev.flak.ai.ui.components.titleRes
import dev.flak.ai.ui.components.hintRes
import dev.flak.ai.ui.components.labelRes
import android.net.Uri
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.adaptivePadding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.domain.diagnosticsAllowed
import dev.flak.ai.data.*
import dev.flak.ai.domain.GenerationOptions
import dev.flak.ai.network.ConnectionStatus
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.images.ImageParamsSheet
import dev.flak.ai.domain.theme.ThemeSpec
import dev.flak.ai.ui.theme.LocalThemeMetrics
import dev.flak.ai.ui.theme.themedIcon
import dev.flak.ai.data.ThemeImportResult
import dev.flak.ai.R
import org.json.JSONArray
import org.json.JSONObject

val providerPresets =
    listOf(
        ProviderEntity(name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1", imagePath = "images"),
        ProviderEntity(name = "OpenAI", baseUrl = "https://api.openai.com/v1"),
        ProviderEntity(name = "Google Gemini", baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai"),
        ProviderEntity(name = "Anthropic", baseUrl = "https://api.anthropic.com/v1", protocol = "ANTHROPIC", chatPath = "messages"),
        ProviderEntity(name = "xAI", baseUrl = "https://api.x.ai/v1"),
        ProviderEntity(name = "Mistral", baseUrl = "https://api.mistral.ai/v1"),
        ProviderEntity(name = "Groq", baseUrl = "https://api.groq.com/openai/v1"),
        ProviderEntity(name = "OpenAI-compatible", baseUrl = "https://"),
        ProviderEntity(name = "Custom Provider", baseUrl = "https://"),
    )

private data class Section(val id: String, @androidx.annotation.StringRes val titleRes: Int, @androidx.annotation.StringRes val subtitleRes: Int, val icon: ImageVector, val accent: String, @androidx.annotation.StringRes val groupRes: Int)

private val sections =
    listOf(
        Section("general", R.string.settings_section_general, R.string.settings_section_general_subtitle, Icons.Outlined.Tune, "secondary", R.string.settings_group_basic),
        Section("appearance", R.string.settings_section_appearance, R.string.settings_section_appearance_subtitle, Icons.Outlined.Palette, "primary", R.string.settings_group_basic),
        Section("providers", R.string.settings_section_providers, R.string.settings_section_providers_subtitle, Icons.Outlined.Key, "tertiary", R.string.settings_group_ai),
        Section("models", R.string.settings_section_models, R.string.settings_section_models_subtitle, Icons.Outlined.SmartToy, "secondary", R.string.settings_group_ai),
        Section("modules", R.string.settings_section_modules, R.string.settings_section_modules_subtitle, Icons.Outlined.Extension, "primary", R.string.settings_group_ai),
        Section("chat", R.string.settings_section_chat, R.string.settings_section_chat_subtitle, Icons.Outlined.ChatBubbleOutline, "primary", R.string.settings_group_ai),
        Section("images", R.string.settings_section_images, R.string.settings_section_images_subtitle, Icons.Outlined.Image, "tertiary", R.string.settings_group_ai),
        Section("research", R.string.settings_section_research, R.string.settings_section_research_subtitle, Icons.Outlined.TravelExplore, "primary", R.string.settings_group_ai),
        Section("connectors", R.string.settings_section_connectors, R.string.settings_section_connectors_subtitle, Icons.Outlined.AccountTree, "secondary", R.string.settings_group_ai),
        Section("storage", R.string.settings_section_storage, R.string.settings_section_storage_subtitle, Icons.Outlined.Storage, "secondary", R.string.settings_group_data),
        Section("privacy", R.string.settings_section_privacy, R.string.settings_section_privacy_subtitle, Icons.Outlined.Shield, "primary", R.string.settings_group_data),
        Section("cleanup", R.string.settings_section_cleanup, R.string.settings_section_cleanup_subtitle, Icons.Outlined.CleaningServices, "error", R.string.settings_group_data),
        Section("experimental", R.string.exp_section, R.string.exp_section_subtitle, Icons.Outlined.Science, "tertiary", R.string.settings_group_system),
        Section("actions", R.string.settings_section_actions, R.string.settings_section_actions_subtitle, Icons.Outlined.PhoneAndroid, "primary", R.string.settings_group_system),
        Section("developer", R.string.settings_section_developer, R.string.settings_section_developer_subtitle, Icons.Outlined.Code, "secondary", R.string.settings_group_system),
        Section("about", R.string.settings_section_about, R.string.settings_section_about_subtitle, Icons.Outlined.Info, "primary", R.string.settings_group_system),
    )

@Composable
private fun sectionAccent(role: String): Color = when (role) {
    "secondary" -> MaterialTheme.colorScheme.secondary
    "tertiary" -> MaterialTheme.colorScheme.tertiary
    "error" -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.primary
}

/** Colored icon tile: a gentle diagonal tone shift, a faint top highlight and a small shadow — subtle depth, not 3D. */
@Composable
fun SettingsIconTile(icon: ImageVector, color: Color, size: androidx.compose.ui.unit.Dp = 40.dp) {
    val shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)
    val light = androidx.compose.ui.graphics.lerp(color, Color.White, 0.14f)
    val dark = androidx.compose.ui.graphics.lerp(color, Color.Black, 0.12f)
    Box(
        Modifier.size(size)
            .shadow(LocalThemeMetrics.current.elevation, shape, ambientColor = color.copy(alpha = 0.4f), spotColor = color.copy(alpha = 0.4f))
            .clip(shape)
            .background(Brush.linearGradient(listOf(light, dark)))
            .background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.16f), 0.45f to Color.Transparent)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (color.luminance() > 0.179f) Color.Black else Color.White, modifier = Modifier.size(LocalThemeMetrics.current.iconSize))
    }
}

/** Minimum height of a settings row (FlaK 3.0 E9; was 72dp). */
internal val SETTINGS_ROW_MIN_HEIGHT = 56.dp

/**
 * A settings row with a coloured icon tile. Unlike ListItem, which pins the tile and the chevron to
 * the top as soon as the description wraps to a second line, the tile, text and chevron stay
 * vertically centred in every row, so one- and two-line rows share the same rhythm.
 */
@Composable
private fun SettingsTileRow(title: String, subtitle: String, icon: ImageVector, accent: Color, chevron: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 4.dp)
            .clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("settings-row")
            // FlaK 3.0 E9: compact rows — 56dp, a 34dp tile, one line of description.
            .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconTile(icon, accent, size = 34.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (chevron) {
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SettingsHome(onBack: () -> Unit, open: (String) -> Unit) {
    // Group sections by their localized group title. The grouping key here is the StringRes id
    // (boxed in a small holder so equals/hashCode stay stable across recompositions). Lazy
    // comparison uses the actual title text so the search box can filter across groups.
    val groups = remember { sections.groupBy { it.groupRes } }
    val searchIndex = sections.associateWith { stringResource(it.titleRes) + " " + stringResource(it.subtitleRes) }
    var query by remember { mutableStateOf("") }
    val filteredGroups = remember(query, groups, searchIndex) {
        if (query.isBlank()) groups
        else {
            val q = query.lowercase()
            groups.mapValues { (_, list) ->
                list.filter { s ->
                    searchIndex.getValue(s).lowercase().contains(q)
                }
            }.filter { it.value.isNotEmpty() }
        }
    }
    Scaffold(topBar = { ScreenTopBar(stringResource(R.string.settings_title), onBack) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // Compact search bar: 8dp vertical padding, 44dp touch height via min-touch, single
            // line, CircleShape. Text input uses bodySmall so the bar is a clearly secondary
            // element above the section list.
            Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                shape = CircleShape, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                Row(Modifier.height(44.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(themedIcon("search", Icons.Outlined.Search), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    androidx.compose.foundation.text.BasicTextField(
                        value = query, onValueChange = { query = it },
                        modifier = Modifier.weight(1f).testTag("settings-search"), singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { field -> Box {
                            if (query.isEmpty()) Text(stringResource(R.string.settings_search_placeholder), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            field()
                        } },
                    )
                    if (query.isNotEmpty()) IconButton({ query = "" }, Modifier.size(40.dp)) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.settings_search_clear), Modifier.size(18.dp))
                    }
                }
            }
            LazyColumn(
                contentPadding = adaptivePadding(ContentWidth.Form, top = 4.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filteredGroups.forEach { (groupRes, list) ->
                    item(key = "g-$groupRes") {
                        Text(
                            stringResource(groupRes),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp)
                        )
                    }
                    item(key = "c-$groupRes") {
                        Surface(
                            shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                list.forEach { s ->
                                    SettingsTileRow(stringResource(s.titleRes), stringResource(s.subtitleRes), s.icon, sectionAccent(s.accent), chevron = true) { open(s.id) }
                                }
                            }
                        }
                    }
                }
                if (filteredGroups.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Outlined.SearchOff, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(12.dp))
                                Text(stringResource(R.string.settings_search_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsSectionRoute(section: String, onBack: () -> Unit, pickModel: (ModelSlot) -> Unit, navigate: (String) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val title = sections.find { it.id == section }?.let { stringResource(it.titleRes) } ?: stringResource(R.string.settings_title)
    var providerEditor by remember { mutableStateOf<ProviderEntity?>(null) }
    var addingProvider by remember { mutableStateOf(false) }
    var manualModel by remember { mutableStateOf(false) }
    var imageParams by remember { mutableStateOf(false) }
    Scaffold(
        topBar = { ScreenTopBar(title, onBack) },
        floatingActionButton = {
            if (section == "providers") ExtendedFloatingActionButton(onClick = { addingProvider = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.settings_provider_add)) })
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).imePadding(), contentPadding = adaptivePadding(ContentWidth.Form, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (section) {
                "general" -> general(settings, vm)
                "appearance" -> appearance(settings, vm)
                "providers" -> item { ProvidersList(vm) { providerEditor = it } }
                "models" -> models(settings, vm, pickModel, onManual = { manualModel = true })
                "modules" -> {
                    dev.flak.ai.data.MediaModule.entries.forEach { module ->
                        item { SwitchRow(module.label, null, module.enabled(settings)) { vm.set(module.key, it.toString()) } }
                    }
                }
                "chat" -> chat(settings, vm)
                "experimental" -> item { ExperimentalFeatures(vm) }
                "images" -> {
                    val imageRouting = dev.flak.ai.data.ImageRoutingMode.effective(null, null, settings)
                    item {
                        ChoiceGroup(
                            stringResource(R.string.settings_images_routing_title),
                            stringResource(R.string.settings_images_routing_body),
                            dev.flak.ai.data.ImageRoutingMode.entries.map { Triple(it.name, stringResource(it.labelRes()), "") },
                            imageRouting.name,
                        ) { vm.set(dev.flak.ai.data.ImageRoutingMode.KEY, it) }
                    }
                    if (imageRouting != dev.flak.ai.data.ImageRoutingMode.NONE) item { OutlinedButton({ imageParams = true }, Modifier.listTextInset()) { Text(stringResource(R.string.settings_image_default_params)) } }
                    item { Hint(stringResource(R.string.settings_images_params_hint)) }
                    item {
                        ChoiceGroup(
                            stringResource(R.string.settings_adaptation_title),
                            stringResource(R.string.settings_adaptation_body),
                            dev.flak.ai.domain.visual.AdaptationMode.entries.filter { it != dev.flak.ai.domain.visual.AdaptationMode.INHERIT_GLOBAL }.map { Triple(it.name, stringResource(it.titleRes()), stringResource(it.hintRes())) },
                            dev.flak.ai.domain.visual.AdaptationMode.of(settings[dev.flak.ai.domain.visual.AdaptationMode.KEY]).name,
                        ) { vm.set(dev.flak.ai.domain.visual.AdaptationMode.KEY, it) }
                    }
                    item {
                        ChoiceGroup(
                            stringResource(R.string.settings_fidelity_title),
                            stringResource(R.string.settings_fidelity_body),
                            dev.flak.ai.domain.visual.FidelityMode.entries.map { Triple(it.name, stringResource(it.titleRes()), stringResource(it.hintRes())) },
                            dev.flak.ai.domain.visual.FidelityMode.of(settings[dev.flak.ai.domain.visual.FidelityMode.KEY]).name,
                        ) { vm.set(dev.flak.ai.domain.visual.FidelityMode.KEY, it) }
                    }
                    item {
                        dev.flak.ai.ui.components.ImagePresetPicker(
                            stringResource(R.string.image_preset_default_title),
                            dev.flak.ai.domain.visual.ImagePresetState.parse(settings[dev.flak.ai.domain.visual.ImagePresetState.KEY], dev.flak.ai.domain.visual.ImagePresetState.AUTO),
                            null,
                        ) { vm.set(dev.flak.ai.domain.visual.ImagePresetState.KEY, it.encode()) }
                    }
                }
                "agents" -> item { LaunchedEffect(Unit) { navigate("agents") } }
                "research" -> research(settings, vm, pickModel)
                "connectors" -> item { LaunchedEffect(Unit) { navigate("settings/connectors") } }
                "actions" -> deviceActions(settings, vm)
                "storage" -> item { StorageSection(vm) }
                "cleanup" -> item { CleanupSection(vm) }
                "privacy" -> item { PrivacySection(vm) }
                "developer" -> item { DeveloperSection(vm) }
                "diagnostics" -> item { DiagnosticsSection(vm) }
                "about" -> item { AboutSection(vm) }
            }
        }
    }
    if (addingProvider)
        dev.flak.ai.ui.components.FlakBottomSheet({ addingProvider = false }) {
            Text(stringResource(R.string.settings_new_provider), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                items(providerPresets) { p ->
                    ListItem(
                        headlineContent = { Text(p.name) },
                        supportingContent = { Text(p.baseUrl.takeIf { it != "https://" } ?: stringResource(R.string.e9_settings_provider_custom_base_url)) },
                        modifier = Modifier.clickable {
                            addingProvider = false
                            providerEditor = p.copy(id = uid())
                        },
                    )
                }
            }
        }
    providerEditor?.let { ProviderEditor(vm, it) { providerEditor = null } }
    if (manualModel) ManualModelSheet(vm) { manualModel = false }
    if (imageParams) {
        val images: dev.flak.ai.ui.images.ImagesViewModel = hiltViewModel()
        val draft by images.draft.collectAsStateWithLifecycle()
        val model by images.model.collectAsStateWithLifecycle()
        val raw by images.raw.collectAsStateWithLifecycle()
        ImageParamsSheet(model?.info, draft.parameters, raw, images::param, images::raw) { imageParams = false }
    }
}

/**
 * «Додаткові можливості (експериментально)». «Ініціативні повідомлення»: turning it on the first
 * time opens the character list (all unchecked); with nobody chosen it stays off. The list can be
 * changed any time and is kept when the feature is turned off.
 */
@Composable
internal fun ExperimentalFeatures(vm: SettingsViewModel) {
    val state by vm.proactive.collectAsStateWithLifecycle()
    val (settings, all) = state
    var picking by remember { mutableStateOf(false) }
    var enableAfterPick by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SwitchRow(stringResource(R.string.exp_proactive_title), stringResource(R.string.exp_proactive_description), settings.active) { on ->
            if (!on) vm.setProactive(false)
            else if (settings.characters.isEmpty()) { enableAfterPick = true; picking = true }
            else vm.setProactive(true)
        }
        val names = all.filter { it.id in settings.characters }.joinToString(", ") { it.name }.ifBlank { stringResource(R.string.exp_proactive_characters_none) }
        dev.flak.ai.ui.components.FlakSheetRow(stringResource(R.string.exp_proactive_characters, names), onClick = { enableAfterPick = false; picking = true },
            modifier = Modifier.testTag("proactive-characters"))
    }
    if (picking)
        ProactiveCharacterPicker(all, settings.characters,
            onDone = { chosen ->
                picking = false
                if (enableAfterPick) vm.setProactive(chosen.isNotEmpty(), chosen) else vm.setProactive(settings.enabled, chosen)
                enableAfterPick = false
            },
            dismiss = { picking = false; enableAfterPick = false })
}

/** The FlaK sheet with a checkbox per character, «Вибрати всіх» and «Готово». */
@Composable
internal fun ProactiveCharacterPicker(all: List<dev.flak.ai.data.Character>, initial: Set<String>, onDone: (Set<String>) -> Unit, dismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(initial) }
    dev.flak.ai.ui.components.FlakBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("proactive-picker")) {
            dev.flak.ai.ui.components.FlakSheetTitle(stringResource(R.string.exp_proactive_pick_title))
            if (all.isEmpty()) Hint(stringResource(R.string.exp_proactive_no_characters))
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(all, key = { it.id }) { c ->
                    dev.flak.ai.ui.components.FlakSheetRow(c.name, onClick = { chosen = if (c.id in chosen) chosen - c.id else chosen + c.id },
                        selected = c.id in chosen, modifier = Modifier.testTag("proactive-character-${c.id}"),
                        trailing = { androidx.compose.material3.Checkbox(c.id in chosen, { on -> chosen = if (on) chosen + c.id else chosen - c.id }) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ chosen = all.map { it.id }.toSet() }, enabled = all.isNotEmpty(), modifier = Modifier.testTag("proactive-select-all")) { Text(stringResource(R.string.exp_proactive_select_all)) }
                TextButton({ onDone(chosen) }, modifier = Modifier.testTag("proactive-done")) { Text(stringResource(R.string.exp_proactive_done)) }
            }
            if (chosen.isEmpty() && all.isNotEmpty()) Hint(stringResource(R.string.exp_proactive_need_one))
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.listTextInset(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) = FlakSwitchRow(title, subtitle, checked, onChange = onChange)

@Composable
fun SettingText(label: String, key: String, settings: Map<String, String>, vm: SettingsViewModel, default: String = "", number: Boolean = false, json: Boolean = false, hint: String? = null) {
    var value by remember(settings[key]) { mutableStateOf(settings[key] ?: default) }
    val valid = !json || runCatching { JSONObject(value.ifBlank { "{}" }) }.isSuccess
    val dismissKeyboard = rememberDismissKeyboard()
    OutlinedTextField(
        value,
        { value = if (number) it.filter(Char::isDigit).take(9) else it },
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        isError = !valid,
        singleLine = !json,
        minLines = if (json) 2 else 1,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text, imeAction = if (json) androidx.compose.ui.text.input.ImeAction.Default else androidx.compose.ui.text.input.ImeAction.Done),
        supportingText = if (!valid) ({ Text(stringResource(R.string.settings_invalid_json)) }) else hint?.let { { Text(it) } },
        trailingIcon = {
            if (value != (settings[key] ?: default) && valid) IconButton({
                dismissKeyboard()
                vm.set(key, value)
            }) { Icon(Icons.Outlined.Check, stringResource(R.string.settings_save)) }
        },
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = {
            if (valid) vm.set(key, value)
            dismissKeyboard()
        }),
    )
}

private fun LazyListScope.general(settings: Map<String, String>, vm: SettingsViewModel) {
    item { SettingText(stringResource(R.string.settings_display_name), "displayName", settings, vm) }
    item {
        val context = LocalContext.current
        var selected by remember { mutableStateOf(AppLanguageSettings.selected(context)) }
        SectionLabel(stringResource(R.string.setting_language))
        Column(Modifier.selectableGroup().testTag("app-language-setting")) {
            AppLanguage.entries.forEach { language ->
                val label = stringResource(when (language) {
                    AppLanguage.SYSTEM -> R.string.setting_language_system
                    AppLanguage.UKRAINIAN -> R.string.setting_language_uk
                    AppLanguage.ENGLISH -> R.string.setting_language_en
                    AppLanguage.RUSSIAN -> R.string.setting_language_ru
                })
                ListItem(
                    headlineContent = { Text(label) },
                    leadingContent = { RadioButton(selected == language, null) },
                    modifier = Modifier.fillMaxWidth().selectable(selected == language, role = androidx.compose.ui.semantics.Role.RadioButton) {
                        if (selected != language) {
                            AppLanguageSettings.set(context, language)
                            selected = language
                            var current: Context? = context
                            while (current is ContextWrapper && current !is Activity) current = current.baseContext
                            (current as? Activity)?.recreate()
                        }
                    },
                )
            }
        }
    }
    item { Hint(stringResource(R.string.settings_general_about_hint)) }
}

private fun LazyListScope.appearance(settings: Map<String, String>, vm: SettingsViewModel) {
    item {
        SectionLabel(stringResource(R.string.settings_theme_label))
        Row(Modifier.listTextInset().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("System" to stringResource(R.string.e9_settings_theme_system), "Light" to stringResource(R.string.e9_settings_theme_light), "Dark" to stringResource(R.string.e9_settings_theme_dark)).forEach { (v, l) ->
                FilterChip((settings["theme"] ?: "System") == v, { vm.set("theme", v) }, { Text(l) })
            }
        }
    }
    item { SwitchRow(stringResource(R.string.e9_settings_dynamic_colors), stringResource(R.string.e9_settings_dynamic_colors_hint), settings["dynamic"] == "true") { vm.set("dynamic", it.toString()) } }
    item { AppearanceThemes(settings["palette"] ?: "Default", vm) }
    item { Hint(stringResource(R.string.e9_settings_animations_hint)) }
}

@Composable
private fun AppearanceThemes(selected: String, vm: SettingsViewModel) {
    val installed by vm.installedThemes.collectAsStateWithLifecycle()
    val metrics = LocalThemeMetrics.current
    var duplicate by remember { mutableStateOf<Pair<Uri, ThemeImportResult.Duplicate>?>(null) }
    var details by remember { mutableStateOf<ThemeSpec?>(null) }
    var deleting by remember { mutableStateOf<ThemeSpec?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importTheme(uri) { result -> if (result is ThemeImportResult.Duplicate) duplicate = uri to result }
    }
    val importedLabel = stringResource(R.string.e9_settings_theme_imported_label)
    SectionLabel(stringResource(R.string.settings_themes_label))
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("theme-list")) {
        Column(Modifier.padding(vertical = 4.dp)) {
            ThemeListRow("Default", stringResource(R.string.e9_settings_theme_default_name), stringResource(R.string.e9_settings_theme_builtin), Color(0xFF006A60), selected == "Default", false, { vm.selectTheme("Default") }, {}, {})
            ThemeListRow("Mint", "FlaK Mint", stringResource(R.string.e9_settings_theme_builtin_dark), Color(0xFF4FB393), selected == "Mint", false, { vm.selectTheme("Mint") }, {}, {})
            installed.values.sortedWith(compareBy<ThemeSpec> { it.name.lowercase() }.thenBy { it.id }).forEach { theme ->
                key(theme.id) {
                    val swatch = theme.preview["primary"] ?: theme.colors["primary"] ?: "#82D5C8"
                    ThemeListRow(theme.id, theme.name, theme.author.ifBlank { importedLabel }, Color((swatch.substring(1).toLong(16) or 0xFF000000L).toInt()), selected == theme.id, true,
                        { vm.selectTheme(theme.id) }, { details = theme }, { deleting = theme })
                }
            }
        }
    }
    Spacer(Modifier.height(metrics.sectionSpacing))
    OutlinedButton({ picker.launch(arrayOf("*/*")) }, Modifier.listTextInset().testTag("theme-import")) { Icon(Icons.Outlined.FileOpen, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.settings_theme_import)) }
    if (selected == "Mint") Hint(stringResource(R.string.e9_settings_theme_mint_hint))
    duplicate?.let { (uri, result) ->
        AlertDialog(
            onDismissRequest = { duplicate = null },
            title = { Text(stringResource(R.string.settings_theme_update_title)) },
            text = { Text(stringResource(R.string.settings_theme_update_body, result.existing.name, result.existing.version, result.candidate.version)) },
            confirmButton = { TextButton({ duplicate = null; vm.importTheme(uri, replace = true) {} }) { Text(stringResource(R.string.settings_theme_replace)) } },
            dismissButton = { TextButton({ duplicate = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    details?.let { theme ->
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text(theme.name) },
            text = { Text("${theme.author.ifBlank { stringResource(R.string.settings_theme_author_unknown) }} · ${theme.version}\n${theme.description.ifBlank { stringResource(R.string.settings_theme_no_description) }}\nID: ${theme.id}\n${stringResource(R.string.e9_settings_theme_schema)} 1 · ${theme.capabilities.sorted().joinToString()}") },
            confirmButton = { TextButton({ details = null; vm.selectTheme(theme.id) }) { Text(stringResource(R.string.settings_theme_apply)) } },
            dismissButton = { TextButton({ details = null }) { Text(stringResource(R.string.settings_theme_close)) } },
        )
    }
    deleting?.let { theme ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.settings_theme_delete_title)) },
            text = { Text(theme.name) },
            confirmButton = { TextButton({ deleting = null; vm.deleteTheme(theme.id) }) { Text(stringResource(R.string.settings_theme_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

@Composable
private fun ThemeListRow(id: String, name: String, subtitle: String, swatch: Color, selected: Boolean, imported: Boolean, apply: () -> Unit, details: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = apply).testTag("theme-row-$id").padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(swatch))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Outlined.Check, stringResource(R.string.model_picker_selected), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        if (imported) Box {
            IconButton({ menu = true }, Modifier.size(48.dp)) { Icon(themedIcon("more", Icons.Outlined.MoreVert), stringResource(R.string.model_actions)) }
            dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.settings_theme_apply)) }, { menu = false; apply() })
                DropdownMenuItem({ Text(stringResource(R.string.settings_theme_details)) }, { menu = false; details() })
                dev.flak.ai.ui.components.FlakMenuDivider()
                DropdownMenuItem({ Text(stringResource(R.string.settings_theme_delete), color = MaterialTheme.colorScheme.error) }, { menu = false; delete() })
            }
        } else Spacer(Modifier.width(48.dp))
    }
}

@Composable
private fun ModelSlotRow(vm: SettingsViewModel, slot: ModelSlot, settings: Map<String, String>, pickModel: (ModelSlot) -> Unit) {
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val ref = settings[slot.key].orEmpty()
    val entry = catalog.find { it.ref == ref }
    ListItem(
        headlineContent = { Text(slot.label) },
        supportingContent = {
            // Name · provider, then the exact id: similar models differ only at the end of the id.
            val identity = entry?.let { dev.flak.ai.ui.models.ModelIdentity.of(it) }
            Column {
                Text(identity?.let { "${it.title} · ${it.provider}" } ?: if (ref.isNotBlank()) stringResource(R.string.e9_settings_model_not_in_catalog, ref.substringAfter('|')) else stringResource(R.string.model_picker_none))
                if (identity?.hasDisplayName == true) dev.flak.ai.ui.models.ModelIdText(identity.id)
            }
        },
        trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
        modifier = Modifier.clickable { pickModel(slot) },
    )
}

/** «Допоміжні завдання»: what the helper model does now and how its check went (docs/COST_OPTIMIZATION.md). */
@Composable
private fun HelperModelState(vm: SettingsViewModel, settings: Map<String, String>) {
    val ref = settings[ModelSlot.HELPER.key].orEmpty()
    if (!ref.contains('|')) {
        Hint(stringResource(R.string.helper_model_hint_none))
        return
    }
    val on = settings[dev.flak.ai.domain.HelperModels.MODE_ON] == ref
    val results = dev.flak.ai.domain.HelperModels.results(settings[dev.flak.ai.domain.HelperModels.TRIAL].orEmpty(), ref)
    val size = dev.flak.ai.domain.HelperModels.TRIAL_SIZE
    Column {
        Hint(when {
            on -> stringResource(R.string.helper_model_on)
            results.size >= size -> stringResource(R.string.helper_model_trial_done, results.size)
            else -> stringResource(R.string.helper_model_trial, results.size, size)
        })
        results.groupBy { it.purpose }.forEach { (purpose, rows) ->
            val judged = rows.filter { it.agree != null }
            val label = usagePurposeLabel(purpose)
            if (judged.isNotEmpty()) Hint(stringResource(R.string.helper_model_agreement, label, judged.count { it.agree == true }, judged.size))
            if (rows.size > judged.size) Hint(stringResource(R.string.helper_model_not_judged, label, rows.size - judged.size))
        }
        SwitchRow(stringResource(R.string.helper_model_use), stringResource(R.string.helper_model_use_hint), on) { vm.setHelperOn(it) }
        Row(Modifier.listTextInset(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(vm::restartHelperCheck) { Text(stringResource(R.string.helper_model_restart)) }
            OutlinedButton(vm::clearHelper) { Text(stringResource(R.string.helper_model_clear)) }
        }
    }
}

private fun LazyListScope.models(settings: Map<String, String>, vm: SettingsViewModel, pickModel: (ModelSlot) -> Unit, onManual: () -> Unit) {
    // Order: Текст → Зображення → Відео → Дослідження → Embeddings. IMAGE is the global default
    // image generator: it is saved as a global preference and applied to new chats and characters
    // unless they set their own image model. A per-chat pick (chatVm.chooseImageModel) updates
    // only that chat's config and never overwrites the global value.
    ModelSlot.entries.filter { it != ModelSlot.EMBEDDING && it.enabled(settings) }.forEach { slot -> item(key = slot.name) { ModelSlotRow(vm, slot, settings, pickModel) } }
    item(key = "helper-model") { HelperModelState(vm, settings) }
    item { Hint(stringResource(R.string.e9_settings_embeddings_hint)) }
    item { SwitchRow(stringResource(R.string.e9_settings_catalog_auto_refresh), stringResource(R.string.e9_settings_catalog_auto_refresh_hint), settings["catalogAutoRefresh"] != "false") { vm.setAutoRefresh(it) } }
    item { OutlinedButton(onManual, Modifier.listTextInset()) { Text(stringResource(R.string.e9_settings_add_model_manually)) } }
    item { Hint(stringResource(R.string.e9_settings_manual_capabilities_hint)) }
}

private fun LazyListScope.chat(settings: Map<String, String>, vm: SettingsViewModel) {
    item { SwitchRow("Streaming", stringResource(R.string.e9_settings_streaming_hint), settings["streaming"] != "false") { vm.set("streaming", it.toString()) } }
    item {
        SwitchRow(
            stringResource(R.string.e9_settings_cross_chat_memory),
            stringResource(R.string.e9_settings_cross_chat_memory_hint),
            settings["ordinaryChatMemory"] == "true",
        ) { vm.set("ordinaryChatMemory", it.toString()) }
    }
    item {
        SectionLabel(stringResource(R.string.e9_settings_context_strategy))
        FlowRow(Modifier.listTextInset().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("FULL" to stringResource(R.string.e9_settings_context_full), "LAST_N_MESSAGES" to stringResource(R.string.e9_settings_context_last_n), "TOKEN_WINDOW" to stringResource(R.string.e9_settings_context_token_window), "SUMMARY_PLUS_RECENT" to stringResource(R.string.e9_settings_context_summary_recent)).forEach { (v, l) ->
                FilterChip((settings["context"] ?: dev.flak.ai.domain.DEFAULT_CONTEXT_STRATEGY.name) == v, { vm.set("context", v) }, { Text(l) })
            }
        }
        SettingText(
            stringResource(if ((settings["context"] ?: "") == "TOKEN_WINDOW") R.string.e9_settings_context_token_limit else R.string.e9_settings_context_message_count),
            "contextLimit",
            settings,
            vm,
            "40",
            number = true,
            hint = stringResource(R.string.e9_settings_context_hint),
        )
    }
    item { SectionLabel(stringResource(R.string.e9_settings_generation_params)) }
    item { GenerationEditor(settings, vm) }
    item { SectionLabel("Raw parameters") }
    item { SettingText(stringResource(R.string.e9_settings_raw_params_label), "rawParams", settings, vm, "{}", json = true, hint = stringResource(R.string.e9_settings_raw_params_hint)) }
}

@Composable
private fun GenerationEditor(settings: Map<String, String>, vm: SettingsViewModel) {
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val info = catalog.find { it.ref == settings[ModelSlot.TEXT.key] }?.info
    val options = remember(settings["generation"]) { GenerationOptions.fromJson(settings["generation"]) }
    fun save(transform: (JSONObject) -> Unit) {
        val o = options.toJson()
        transform(o)
        vm.set("generation", o.toString())
    }
    val known = info?.parametersKnown == true
    Hint(
        if (info == null) stringResource(R.string.e9_settings_generation_pick_model)
        else if (known) stringResource(R.string.e9_settings_generation_known, info.name)
        else stringResource(R.string.e9_settings_generation_unknown, info.name)
    )
    fun shown(p: String) = info == null || !known || info.supports(p)
    if (shown("temperature")) SliderSetting("Temperature", options.temperature, 0f..2f) { v -> save { if (v == null) it.remove("temperature") else it.put("temperature", v) } }
    if (shown("top_p")) SliderSetting("Top P", options.topP, 0f..1f) { v -> save { if (v == null) it.remove("top_p") else it.put("top_p", v) } }
    if (shown("frequency_penalty")) SliderSetting("Frequency penalty", options.frequencyPenalty, -2f..2f) { v -> save { if (v == null) it.remove("frequency_penalty") else it.put("frequency_penalty", v) } }
    if (shown("presence_penalty")) SliderSetting("Presence penalty", options.presencePenalty, -2f..2f) { v -> save { if (v == null) it.remove("presence_penalty") else it.put("presence_penalty", v) } }
    NumberSetting(stringResource(R.string.e9_settings_max_tokens), options.maxTokens?.toString().orEmpty()) { v -> save { if (v == null) it.remove("max_tokens") else it.put("max_tokens", v) } }
    if (shown("seed")) NumberSetting("Seed", options.seed?.toString().orEmpty()) { v -> save { if (v == null) it.remove("seed") else it.put("seed", v) } }
    if (shown("stop")) {
        var stop by remember(options.stop) { mutableStateOf(options.stop.joinToString("\n")) }
        OutlinedTextField(stop, { stop = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_stop_sequences)) }, minLines = 1, trailingIcon = {
            if (stop != options.stop.joinToString("\n")) IconButton({ save { o -> val list = stop.lines().filter { l -> l.isNotEmpty() }; if (list.isEmpty()) o.remove("stop") else o.put("stop", JSONArray(list)) } }) { Icon(Icons.Outlined.Check, stringResource(R.string.settings_save)) }
        })
    }
    if (info?.reasoning?.supported == true) {
        SectionLabel(stringResource(R.string.e9_settings_reasoning_default))
        Row(Modifier.horizontalScroll(rememberScrollState()).listTextInset().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf("") + (if (info.reasoning.mandatory) emptyList() else listOf("none")) + info.reasoning.efforts).distinct().forEach { e ->
                FilterChip((settings["reasoning"] ?: "") == e, { vm.set("reasoning", e) }, { Text(dev.flak.ai.ui.chat.effortLabel(e.ifBlank { null })) })
            }
        }
    }
    NumberSetting(stringResource(R.string.e9_settings_web_results), settings["webResults"] ?: "5") { v -> vm.set("webResults", (v ?: 5).toString()) }
}

@Composable
private fun SliderSetting(label: String, value: Double?, range: ClosedFloatingPointRange<Float>, onChange: (Double?) -> Unit) {
    var local by remember(value) { mutableStateOf(value?.toFloat()) }
    Column(Modifier.listTextInset()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Text(local?.let { "%.2f".format(it) } ?: stringResource(R.string.e9_settings_default_value), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Switch(local != null, { on -> local = if (on) (range.start + range.endInclusive) / 2f else null; onChange(local?.toDouble()) }, Modifier.padding(start = 8.dp))
        }
        local?.let { v -> Slider(v, { local = it }, valueRange = range, onValueChangeFinished = { onChange(local?.let { Math.round(it * 100) / 100.0 }) }) }
    }
}

@Composable
private fun NumberSetting(label: String, value: String, onChange: (Long?) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        text,
        { text = it.filter(Char::isDigit).take(12) },
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        trailingIcon = { if (text != value) IconButton({ onChange(text.toLongOrNull()) }) { Icon(Icons.Outlined.Check, stringResource(R.string.settings_save)) } },
    )
}

private fun LazyListScope.research(settings: Map<String, String>, vm: SettingsViewModel, pickModel: (ModelSlot) -> Unit) {
    item { ModelSlotRow(vm, ModelSlot.RESEARCH, settings, pickModel) }
    item { SectionLabel(stringResource(R.string.settings_default)) }
    item {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val options = listOf("QUICK" to stringResource(R.string.e9_settings_research_quick), "STANDARD" to stringResource(R.string.e9_settings_research_standard), "DEEP" to stringResource(R.string.e9_settings_research_deep))
            options.forEachIndexed { i, (key, label) ->
                SegmentedButton((settings["researchDepth"] ?: "STANDARD") == key, { vm.set("researchDepth", key) }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label) }
            }
        }
    }
    item { SwitchRow(stringResource(R.string.e9_settings_research_auto_start), stringResource(R.string.e9_settings_research_auto_start_hint), settings["researchAutoStart"] == "true") { vm.set("researchAutoStart", it.toString()) } }
    item { SwitchRow(stringResource(R.string.e9_settings_research_project_files), stringResource(R.string.e9_settings_research_project_files_hint), settings["researchProjectFiles"] != "false") { vm.set("researchProjectFiles", it.toString()) } }
    item { SectionLabel(stringResource(R.string.e9_settings_search_backend)) }
    item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                dev.flak.ai.domain.research.SEARCH_BACKEND_DUCKDUCKGO to "",
                "Tavily" to "https://api.tavily.com/search",
                "Brave" to "https://api.search.brave.com/res/v1/web/search",
                "Serper" to "https://google.serper.dev/search",
                "Custom" to "",
            ).forEach { (name, url) ->
                val label = if (name == dev.flak.ai.domain.research.SEARCH_BACKEND_DUCKDUCKGO) stringResource(R.string.e9_settings_duckduckgo_no_key) else name
                FilterChip((settings["searchBackend"] ?: dev.flak.ai.domain.research.SEARCH_BACKEND_DUCKDUCKGO) == name, {
                    vm.set("searchBackend", name)
                    if (url.isNotBlank()) vm.set("searchEndpoint", url)
                }, { Text(label) })
            }
        }
    }
    val ddgSelected = (settings["searchBackend"] ?: dev.flak.ai.domain.research.SEARCH_BACKEND_DUCKDUCKGO) == dev.flak.ai.domain.research.SEARCH_BACKEND_DUCKDUCKGO
    if (ddgSelected) {
        item { Hint(stringResource(R.string.e9_settings_duckduckgo_hint)) }
    } else {
        item { SettingText("Endpoint", "searchEndpoint", settings, vm, "https://api.tavily.com/search", hint = "Custom: POST {query, max_results} → {results:[{title,url,content}]}") }
        item { SearchKeyField(vm) }
    }
    item { Hint(stringResource(R.string.e9_settings_native_search_hint)) }
    item { SectionLabel(stringResource(R.string.e9_settings_research_params)) }
    item { SettingText(stringResource(R.string.e9_settings_research_max_steps), "researchSteps", settings, vm, "6", number = true) }
    item { SettingText(stringResource(R.string.e9_settings_research_max_sources), "maxSources", settings, vm, "12", number = true) }
    item { SettingText(stringResource(R.string.e9_settings_research_parallel), "researchParallelism", settings, vm, "2", number = true) }
    item { SettingText(stringResource(R.string.e9_settings_research_budget), "researchBudget", settings, vm, "32000", number = true, hint = stringResource(R.string.e9_settings_research_budget_hint)) }
    item { SettingText(stringResource(R.string.e9_settings_research_timeout), "researchTimeout", settings, vm, "15", number = true) }
    item { ResearchCostEstimate(settings, vm) }
}

@Composable
private fun ResearchCostEstimate(settings: Map<String, String>, vm: SettingsViewModel) {
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val info = catalog.find { it.ref == (settings[ModelSlot.RESEARCH.key]?.takeIf { it.isNotBlank() } ?: settings[ModelSlot.TEXT.key]) }?.info
    val budget = settings["researchBudget"]?.toIntOrNull() ?: 32000
    val price = info?.pricing?.let { p -> if (p.prompt != null && p.completion != null) (p.prompt * 0.8 + p.completion * 0.2) * budget else null }
    Hint(
        if (price != null) stringResource(R.string.e9_settings_research_cost_estimate, "%.3f".format(price), budget, info?.name.orEmpty())
        else stringResource(R.string.e9_settings_research_cost_unavailable)
    )
}

@Composable
private fun SearchKeyField(vm: SettingsViewModel) {
    val hint by vm.searchKeyHint.collectAsStateWithLifecycle()
    var key by remember { mutableStateOf("") }
    OutlinedTextField(
        key,
        { key = it },
        Modifier.fillMaxWidth(),
        label = { Text(if (hint.isNotBlank()) stringResource(R.string.e9_settings_search_key_saved_label, hint) else stringResource(R.string.e9_settings_search_key_label)) },
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        trailingIcon = {
            Row {
                if (key.isNotBlank()) IconButton({ vm.saveSearchKey(key); key = "" }) { Icon(Icons.Outlined.Check, stringResource(R.string.e9_settings_save_key)) }
                else if (hint.isNotBlank()) IconButton({ vm.saveSearchKey("") }) { Icon(Icons.Outlined.Delete, stringResource(R.string.e9_settings_delete_key)) }
            }
        },
    )
}

@Composable
private fun ProvidersList(vm: SettingsViewModel, edit: (ProviderEntity) -> Unit) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Hint(stringResource(R.string.e9_settings_keys_encrypted_hint))
        if (providers.isEmpty()) EmptyState(stringResource(R.string.e9_settings_no_providers), stringResource(R.string.e9_settings_no_providers_hint))
        providers.forEach { p ->
            val result = results[p.id]
            Surface(onClick = { edit(p) }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium)
                            Text(p.baseUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (p.id in testing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        else OutlinedButton({ vm.test(p) }) { Text(stringResource(R.string.settings_provider_test)) }
                    }
                    result?.let { r ->
                        Spacer(Modifier.height(8.dp))
                        val ok = r.status == ConnectionStatus.Connected
                        Badge(
                            if (ok) stringResource(R.string.e9_settings_connected_models, r.models) else r.status.label,
                            if (ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                            if (ok) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        )
                        if (!ok && r.detail.isNotBlank()) Text(r.detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderEditor(vm: SettingsViewModel, p: ProviderEntity, close: () -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var url by remember { mutableStateOf(p.baseUrl) }
    var key by remember { mutableStateOf("") }
    var keyHint by remember { mutableStateOf("") }
    var hasHeaders by remember { mutableStateOf(false) }
    var protocol by remember { mutableStateOf(p.protocol) }
    var models by remember { mutableStateOf(p.modelsPath) }
    var chat by remember { mutableStateOf(p.chatPath) }
    var images by remember { mutableStateOf(p.imagePath) }
    var org by remember { mutableStateOf(p.organization) }
    var project by remember { mutableStateOf(p.project) }
    var headers by remember { mutableStateOf<String?>(null) }
    var advanced by remember { mutableStateOf(p.name in setOf("Custom Provider", "OpenAI-compatible")) }
    var deleting by remember { mutableStateOf(false) }
    val existing = vm.providers.collectAsStateWithLifecycle().value.any { it.id == p.id }
    LaunchedEffect(p.id) {
        keyHint = vm.keyHint(p.id)
        hasHeaders = vm.hasHeaders(p.id)
    }
    val headersValid = headers == null || runCatching { JSONObject(headers!!.ifBlank { "{}" }) }.isSuccess
    val urlValid = url.startsWith("https://") && url.length > 10
    dev.flak.ai.ui.components.FlakBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Fields scroll; the action row stays pinned above the keyboard.
        Column(Modifier.fillMaxWidth().imePadding().padding(bottom = 16.dp)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (existing) p.name else stringResource(R.string.settings_new_provider), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_name)) }, singleLine = true)
            OutlinedTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Base URL (HTTPS)") }, singleLine = true, isError = !urlValid)
            OutlinedTextField(
                key,
                { key = it },
                Modifier.fillMaxWidth(),
                label = { Text(if (keyHint.isNotBlank()) stringResource(R.string.e9_settings_api_key_saved, keyHint) else "API key") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
            )
            TextButton({ advanced = !advanced }) { Text(stringResource(if (advanced) R.string.e9_settings_hide_advanced else R.string.e9_settings_show_advanced)) }
            if (advanced) {
                Text(stringResource(R.string.e9_settings_api_compatibility), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(protocol == "OPENAI", { protocol = "OPENAI"; if (chat == "messages") chat = "chat/completions" }, { Text("OpenAI-compatible") })
                    FilterChip(protocol == "ANTHROPIC", { protocol = "ANTHROPIC"; if (chat == "chat/completions") chat = "messages" }, { Text("Anthropic Messages") })
                }
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text("Models endpoint") }, singleLine = true)
                OutlinedTextField(chat, { chat = it }, Modifier.fillMaxWidth(), label = { Text("Chat endpoint") }, singleLine = true)
                OutlinedTextField(images, { images = it }, Modifier.fillMaxWidth(), label = { Text("Image endpoint") }, singleLine = true)
                OutlinedTextField(org, { org = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_organization_id)) }, singleLine = true)
                OutlinedTextField(project, { project = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_project_id)) }, singleLine = true)
                OutlinedTextField(
                    headers ?: "",
                    { headers = it },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(if (hasHeaders) R.string.e9_settings_headers_saved else R.string.e9_settings_headers_encrypted)) },
                    isError = !headersValid,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        }
            val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (existing) TextButton({ deleting = true }) { Text(stringResource(R.string.settings_delete), color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.weight(1f))
                Button(
                    {
                        keyboard?.hide()
                        vm.saveProvider(
                            p.copy(name = name.trim(), baseUrl = url.trimEnd('/'), protocol = protocol, modelsPath = models.trim(), chatPath = chat.trim(), imagePath = images.trim(), organization = org.trim(), project = project.trim()),
                            key,
                            headers?.takeIf { it.isNotBlank() },
                            test = true,
                            done = close,
                        )
                    },
                    enabled = name.isNotBlank() && urlValid && headersValid,
                ) { Text(stringResource(R.string.e9_settings_save_and_test)) }
            }
        }
    }
    if (deleting) ConfirmDialog(stringResource(R.string.e9_settings_delete_provider_title, p.name), stringResource(R.string.e9_settings_delete_provider_body), dismiss = { deleting = false }) {
        vm.deleteProvider(p)
        close()
    }
}

@Composable
private fun ManualModelSheet(vm: SettingsViewModel, close: () -> Unit) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    var provider by remember { mutableStateOf(providers.firstOrNull()?.id.orEmpty()) }
    var id by remember { mutableStateOf("") }
    var vision by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    var reasoning by remember { mutableStateOf(false) }
    var embeddings by remember { mutableStateOf(false) }
    var context by remember { mutableStateOf("") }
    var params by remember { mutableStateOf("temperature,top_p,max_tokens") }
    dev.flak.ai.ui.components.FlakBottomSheet(close) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.e9_settings_manual_model), style = MaterialTheme.typography.titleLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                providers.forEach { p -> FilterChip(provider == p.id, { provider = p.id }, { Text(p.name) }) }
            }
            OutlinedTextField(id, { id = it.trim() }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_exact_model_id)) }, singleLine = true)
            OutlinedTextField(context, { context = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_context_tokens)) }, singleLine = true)
            listOf(stringResource(R.string.e9_settings_accepts_images) to vision, stringResource(R.string.e9_settings_generates_images) to image, "Tool calling" to tools, "Reasoning" to reasoning, "Embeddings" to embeddings).forEachIndexed { i, (label, value) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(value, { v ->
                        when (i) {
                            0 -> vision = v
                            1 -> image = v
                            2 -> tools = v
                            3 -> reasoning = v
                            else -> embeddings = v
                        }
                    })
                    Text(label)
                }
            }
            OutlinedTextField(params, { params = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_supported_params)) })
            Button({
                vm.saveManualModel(provider, id, vision, image, tools, reasoning, embeddings, context.toIntOrNull() ?: 0, params)
                close()
            }, enabled = provider.isNotBlank() && id.isNotBlank(), modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.settings_save)) }
        }
    }
}

@Composable
private fun StorageSection(vm: SettingsViewModel) {
    val stats by vm.storage.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadStorage() }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(vm::backup) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::restore) }
    fun mb(bytes: Long) = "%.1f MB".format(bytes / 1024.0 / 1024.0)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        stats?.let {
            Text(stringResource(R.string.e9_settings_storage_database, mb(it.database), it.messages), Modifier.listTextInset(), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.e9_settings_storage_media, mb(it.media)), Modifier.listTextInset(), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.e9_settings_storage_cache, mb(it.cache)), Modifier.listTextInset(), style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedButton(vm::clearCache, Modifier.listTextInset()) { Text(stringResource(R.string.e9_settings_clear_cache)) }
        SectionLabel(stringResource(R.string.settings_backup))
        Button({ backup.launch("FlaK-backup.zip") }, Modifier.listTextInset()) { Text(stringResource(R.string.e9_settings_export_backup)) }
        OutlinedButton({ restore.launch(arrayOf("application/zip", "application/octet-stream")) }, Modifier.listTextInset()) { Text(stringResource(R.string.e9_settings_import_backup)) }
        Hint(stringResource(R.string.e9_settings_backup_hint))
    }
}

private data class CleanupItem(val action: CleanupAction, @androidx.annotation.StringRes val titleRes: Int, val icon: ImageVector, val chatsOption: Boolean = false)

private val cleanupItems =
    listOf(
        CleanupItem(CleanupAction.CHATS, R.string.e9_settings_cleanup_chats, Icons.Outlined.DeleteSweep),
        CleanupItem(CleanupAction.PROJECTS, R.string.e9_settings_cleanup_projects, Icons.Outlined.FolderDelete),
        CleanupItem(CleanupAction.AGENTS, R.string.e9_settings_cleanup_agents, Icons.Outlined.PersonRemove, chatsOption = true),
        CleanupItem(CleanupAction.CHARACTERS, R.string.e9_settings_cleanup_characters, Icons.Outlined.NoAccounts, chatsOption = true),
        CleanupItem(CleanupAction.MEMORY, R.string.e9_settings_cleanup_memory, Icons.Outlined.Psychology),
        CleanupItem(CleanupAction.WEB_LEARNING, R.string.e9_settings_cleanup_web_learning, Icons.Outlined.TravelExplore),
    )

@Composable
private fun cleanupSubtitle(action: CleanupAction, n: dev.flak.ai.domain.CleanupCounts?): String =
    when (action) {
        CleanupAction.CHATS -> stringResource(R.string.e9_settings_cleanup_chats_sub) + (n?.let { " · ${it.chats}" } ?: "")
        CleanupAction.PROJECTS -> stringResource(R.string.e9_settings_cleanup_projects_sub) + (n?.let { " · ${it.projects}" } ?: "")
        CleanupAction.AGENTS -> stringResource(R.string.e9_settings_cleanup_agents_sub) + (n?.let { " · ${it.agents}" } ?: "")
        CleanupAction.CHARACTERS -> stringResource(R.string.e9_settings_cleanup_characters_sub) + (n?.let { " · ${it.characters}" } ?: "")
        CleanupAction.MEMORY -> stringResource(R.string.e9_settings_cleanup_memory_sub) + (n?.let { " · " + stringResource(R.string.e9_settings_cleanup_memory_records, it.memories) } ?: "")
        CleanupAction.WEB_LEARNING -> stringResource(R.string.e9_settings_cleanup_web_learning_sub) + (n?.let { " · ${it.webKnowledge}" } ?: "")
    }

@Composable
private fun cleanupDetails(action: CleanupAction, n: dev.flak.ai.domain.CleanupCounts?, withChats: Boolean): Pair<String, String> {
    val all = stringResource(R.string.e9_settings_cleanup_all)
    fun c(v: Int?) = v?.toString() ?: all
    return when (action) {
        CleanupAction.CHATS -> stringResource(R.string.e9_settings_cleanup_chats_what, c(n?.chats)) to stringResource(R.string.e9_settings_cleanup_chats_kept)
        CleanupAction.PROJECTS -> stringResource(R.string.e9_settings_cleanup_projects_what, c(n?.projects), c(n?.projectChats), c(n?.projectFiles)) to stringResource(R.string.e9_settings_cleanup_projects_kept)
        CleanupAction.AGENTS ->
            (stringResource(R.string.e9_settings_cleanup_agents_what, c(n?.agents)) + if (withChats) " " + stringResource(R.string.e9_settings_cleanup_agents_with_chats, c(n?.agentChats)) else ".") to
                stringResource(R.string.e9_settings_cleanup_agents_kept)
        CleanupAction.CHARACTERS ->
            (stringResource(R.string.e9_settings_cleanup_characters_what, c(n?.characters)) + if (withChats) " " + stringResource(R.string.e9_settings_cleanup_characters_with_chats, c(n?.characterChats)) else ".") to
                stringResource(R.string.e9_settings_cleanup_characters_kept)
        CleanupAction.MEMORY ->
            stringResource(R.string.e9_settings_cleanup_memory_what) to
                stringResource(R.string.e9_settings_cleanup_memory_kept)
        CleanupAction.WEB_LEARNING ->
            stringResource(R.string.e9_settings_cleanup_web_what, c(n?.webKnowledge)) to
                stringResource(R.string.e9_settings_cleanup_web_kept)
    }
}

@Composable
private fun CleanupSection(vm: SettingsViewModel) {
    val busy by vm.cleaning.collectAsStateWithLifecycle()
    val counts by vm.cleanupCounts.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadCleanupCounts() }
    var pending by remember { mutableStateOf<CleanupItem?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Hint(stringResource(R.string.e9_settings_cleanup_hint))
        Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 6.dp)) {
                cleanupItems.forEach { item ->
                    SettingsTileRow(stringResource(item.titleRes), cleanupSubtitle(item.action, counts), item.icon, MaterialTheme.colorScheme.error, enabled = !busy) { pending = item }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    pending?.let { item ->
        var withChats by remember(item) { mutableStateOf(true) }
        val (what, kept) = cleanupDetails(item.action, counts, withChats)
        AlertDialog(
            onDismissRequest = { pending = null },
            icon = { Icon(item.icon, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(item.titleRes) + "?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(what)
                    Text(kept, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (item.chatsOption)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { withChats = !withChats }) {
                            Checkbox(withChats, { withChats = it })
                            Text(stringResource(R.string.e9_settings_cleanup_also_chats))
                        }
                    Text(stringResource(R.string.char_confirm_delete_body), style = MaterialTheme.typography.labelLarge)
                }
            },
            confirmButton = {
                Button(
                    {
                        vm.cleanup(item.action, withChats)
                        pending = null
                    },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text(stringResource(if (item.action == CleanupAction.MEMORY || item.action == CleanupAction.WEB_LEARNING) R.string.settings_clear else R.string.settings_delete)) }
            },
            dismissButton = { TextButton({ pending = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

@Composable
private fun PrivacySection(vm: SettingsViewModel) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val hasDeviceLock = context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SwitchRow(
            stringResource(R.string.app_lock_setting),
            stringResource(if (hasDeviceLock) R.string.app_lock_setting_hint else R.string.app_lock_requires_device_lock),
            settings["appLockEnabled"] == "true",
        ) { enabled -> if (!enabled || hasDeviceLock) vm.set("appLockEnabled", enabled.toString()) }
        Text(stringResource(R.string.e9_settings_privacy_no_tracking), Modifier.listTextInset(), style = MaterialTheme.typography.titleMedium)
        Hint(stringResource(R.string.e9_settings_privacy_endpoints))
        providers.forEach { Text("• ${it.name}: ${it.baseUrl}", Modifier.listTextInset(), style = MaterialTheme.typography.bodyMedium) }
        Text(stringResource(R.string.e9_settings_privacy_search, settings["searchEndpoint"] ?: "https://api.tavily.com/search"), Modifier.listTextInset(), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.e9_settings_privacy_sources), Modifier.listTextInset(), style = MaterialTheme.typography.bodyMedium)
        Hint(stringResource(R.string.e9_settings_privacy_no_moderation))
        Hint(stringResource(R.string.e9_settings_privacy_no_backup))
    }
}

@Composable
private fun DeveloperSection(vm: SettingsViewModel) {
    val inspections by vm.client.inspections.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<dev.flak.ai.network.Inspection?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.about_diagnostics))
        DiagnosticsSection(vm)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        if (diagnosticsAllowed) {
            // In-memory switches only (both logs are already process-lifetime, capped, in-memory
            // state that a restart clears regardless) — a quick way to pause collection mid-session
            // without needing a different build.
            var diagnosticsOn by remember { mutableStateOf(dev.flak.ai.domain.background.JobLog.enabled) }
            var inspectorOn by remember { mutableStateOf(vm.client.inspecting) }
            SwitchRow(stringResource(R.string.about_diagnostics), stringResource(R.string.e9_settings_job_log_hint), diagnosticsOn) {
                diagnosticsOn = it
                dev.flak.ai.domain.background.JobLog.enabled = it
            }
            SwitchRow("Network Inspector", stringResource(R.string.e9_settings_inspector_hint), inspectorOn) {
                inspectorOn = it
                vm.client.inspecting = it
            }
        }
        // A plain Row let a narrow window or a large font scale squeeze "Скинути каталоги" until its
        // own label wrapped and the button collapsed vertically; FlowRow wraps whole buttons onto a
        // second line instead, so no single button is ever narrower than its label needs.
        FlowRow(Modifier.listTextInset(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(vm.client::clearInspections) { Text(stringResource(R.string.e9_settings_clear_log)) }
            OutlinedButton(vm::clearCache) { Text(stringResource(R.string.e9_settings_clear_cache)) }
            OutlinedButton(vm::clearCatalogs) { Text(stringResource(R.string.e9_settings_reset_catalogs)) }
            if (diagnosticsAllowed)
                OutlinedButton({
                    scope.launch {
                        val text = devLogExport(vm, inspections)
                        dev.flak.ai.ui.components.shareText(context, text, "flak-log-${System.currentTimeMillis()}.md") { vm.notify(it) }
                    }
                }) { Text(stringResource(R.string.e9_settings_export_log)) }
        }
        if (!diagnosticsAllowed) Hint(stringResource(R.string.e9_settings_inspector_unavailable))
        else {
            SectionLabel("Network Inspector")
            Hint(stringResource(R.string.e9_settings_inspector_recent, inspections.size))
            inspections.forEach { i ->
                Surface(onClick = { open = i }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row {
                            Badge(if (i.status == 0) "ERR" else i.status.toString(), if (i.status in 200..299) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer)
                            Spacer(Modifier.width(8.dp))
                            Text("${i.method} · ${i.provider}${if (i.model.isNotBlank()) " · ${i.model}" else ""}", style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Text(i.endpoint, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${stringResource(R.string.e9_settings_ms_format, i.duration)} · ${java.text.DateFormat.getTimeInstance().format(java.util.Date(i.time))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    open?.let { i ->
        dev.flak.ai.ui.components.FlakBottomSheet({ open = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${i.method} ${i.endpoint}", style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.e9_settings_inspection_status, i.status, i.duration, i.provider, i.model), style = MaterialTheme.typography.labelMedium)
                Text("Request headers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                SelectionContainer { Text(i.requestHeaders, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                Text("Request body", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (i.requestTruncated) Text(stringResource(R.string.network_inspector_request_truncated), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                SelectionContainer { Text(pretty(i.request), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                Text("Response headers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                SelectionContainer { Text(i.responseHeaders, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                Text("Response body", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                SelectionContainer { Text(pretty(i.response), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

private fun pretty(text: String): String = runCatching { JSONObject(text).toString(2) }.getOrDefault(text).take(30000)

/**
 * Timestamped lifecycle/network log for pasting into ChatGPT/Claude when reporting a bug: device
 * and connection diagnostics, the job lifecycle trail (id/state/provider/model transitions, never
 * content) and recent network requests (method/endpoint/status/duration, headers and bodies with
 * secrets already masked by ProviderClient — never raw here). Deliberately excludes message/file
 * content, matching what "Копіювати діагностику" already excludes.
 */
private suspend fun devLogExport(vm: SettingsViewModel, inspections: List<dev.flak.ai.network.Inspection>): String {
    val stamp = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
    return buildString {
        appendLine("# FlaK log export — ${stamp.format(java.util.Date())}")
        appendLine()
        appendLine("## Diagnostics")
        vm.diagnostics.rows().forEach { appendLine("- ${it.label}: ${it.value}") }
        appendLine()
        appendLine("## Job lifecycle (FlaK/Job, most recent last)")
        if (dev.flak.ai.domain.background.JobLog.events.isEmpty()) appendLine("(empty)")
        else dev.flak.ai.domain.background.JobLog.events.takeLast(500).forEach { appendLine("- $it") }
        appendLine()
        appendLine("## Network Inspector (most recent first, secrets masked)")
        if (inspections.isEmpty()) appendLine("(empty)")
        else
            inspections.forEach { i ->
                appendLine("- ${stamp.format(java.util.Date(i.time))} ${i.method} ${i.endpoint} · status=${i.status} · ${i.duration}ms · ${i.provider}${if (i.model.isNotBlank()) "/${i.model}" else ""}")
            }
    }
}

/** A labelled single choice with a short description per option and an info button. */
@Composable
private fun ChoiceGroup(title: String, info: String, options: List<Triple<String, String, String>>, selected: String, onSelect: (String) -> Unit) {
    var explain by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("choice-$title")) {
        Row(Modifier.padding(start = ListTextInset), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            IconButton({ explain = true }) { Icon(Icons.Outlined.Info, stringResource(R.string.e9_settings_what_is_this, title), Modifier.size(20.dp)) }
        }
        Column(Modifier.selectableGroup()) {
            options.forEach { (key, label, hint) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected = key == selected, onClick = { onSelect(key) }, role = androidx.compose.ui.semantics.Role.RadioButton).padding(horizontal = ListTextInset, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = key == selected, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (explain) AlertDialog(onDismissRequest = { explain = false }, title = { Text(title) }, text = { Text(info) }, confirmButton = { TextButton({ explain = false }) { Text(stringResource(R.string.about_got_it)) } })
}
