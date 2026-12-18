@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.settings

import android.net.Uri
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import kotlinx.coroutines.launch
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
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
        Section("general", R.string.settings_section_general, R.string.settings_section_general_subtitle, FlakIcons.tools, "primary", R.string.settings_group_basic),
        Section("appearance", R.string.settings_section_appearance, R.string.settings_section_appearance_subtitle, FlakIcons.palette, "primary", R.string.settings_group_basic),
        Section("providers", R.string.settings_section_providers, R.string.settings_section_providers_subtitle, FlakIcons.key, "primary", R.string.settings_group_ai),
        Section("models", R.string.settings_section_models, R.string.settings_section_models_subtitle, FlakIcons.model, "primary", R.string.settings_group_ai),
        Section("modules", R.string.settings_section_modules, R.string.settings_section_modules_subtitle, FlakIcons.modules, "primary", R.string.settings_group_ai),
        Section("chat", R.string.settings_section_chat, R.string.settings_section_chat_subtitle, FlakIcons.chat, "primary", R.string.settings_group_ai),
        Section("images", R.string.settings_section_images, R.string.settings_section_images_subtitle, FlakIcons.image, "primary", R.string.settings_group_ai),
        Section("web", R.string.settings_section_web, R.string.settings_section_web_subtitle, FlakIcons.web, "primary", R.string.settings_group_ai),
        Section("research", R.string.settings_section_research, R.string.settings_section_research_subtitle, FlakIcons.research, "primary", R.string.settings_group_ai),
        Section("connectors", R.string.settings_section_connectors, R.string.settings_section_connectors_subtitle, FlakIcons.connectors, "primary", R.string.settings_group_ai),
        Section("storage", R.string.settings_section_storage, R.string.settings_section_storage_subtitle, FlakIcons.storage, "primary", R.string.settings_group_data),
        Section("privacy", R.string.settings_section_privacy, R.string.settings_section_privacy_subtitle, FlakIcons.shield, "primary", R.string.settings_group_data),
        Section("cleanup", R.string.settings_section_cleanup, R.string.settings_section_cleanup_subtitle, FlakIcons.trash, "error", R.string.settings_group_data),
        Section("experimental", R.string.exp_section, R.string.exp_section_subtitle, FlakIcons.flask, "primary", R.string.settings_group_system),
        Section("actions", R.string.settings_section_actions, R.string.settings_section_actions_subtitle, FlakIcons.phone, "primary", R.string.settings_group_system),
        Section("developer", R.string.settings_section_developer, R.string.settings_section_developer_subtitle, FlakIcons.code, "primary", R.string.settings_group_system),
        Section("about", R.string.settings_section_about, R.string.settings_section_about_subtitle, FlakIcons.about, "primary", R.string.settings_group_system),
    )

/**
 * Every section's tile is the theme's accent, one colour (the user, 2026-10-25: «іконки в головному меню налаштувань
 * різнокольорові не залежно від теми … вигляд розбитий»: primary, secondary and tertiary were three tones); «Очищення» and its
 * rows are always the Clear red, bright («нехай буде завжди червоним просто зроби яскравішим більш червоним»).
 */
@Composable
private fun sectionAccent(role: String): Color = if (role == "error") dev.flak.ai.ui.theme.ClearIconColor else MaterialTheme.colorScheme.primary

/** Each section's tile colour by its id, as the settings home draws it. */
@Composable
internal fun sectionTileColors(): Map<String, Color> = sections.associate { it.id to sectionAccent(it.accent) }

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
        // White on the Clear red, as every red action button; on another colour the more readable of black and white.
        Icon(icon, null, tint = if (color == dev.flak.ai.ui.theme.ClearIconColor || color.luminance() <= 0.179f) Color.White else Color.Black,
            modifier = Modifier.size(LocalThemeMetrics.current.iconSize))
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
    val divided = dev.flak.ai.ui.theme.LocalThemeLayout.current.dividedRows
    Row(
        Modifier.fillMaxWidth()
            .let { if (divided) it else it.padding(horizontal = 4.dp) }
            .clip(if (divided) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("settings-row")
            // FlaK 3.0 E9: compact rows — 56dp, a 34dp tile, one line of description.
            .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
            .padding(horizontal = if (divided) 18.dp else 14.dp, vertical = 8.dp),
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
    val resources = LocalResources.current
    val searchIndex = remember(resources) {
        sections.associateWith { resources.getString(it.titleRes) + " " + resources.getString(it.subtitleRes) }
    }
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
            dev.flak.ai.ui.components.FlakSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.settings_search_placeholder),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                clearContentDescription = stringResource(R.string.settings_search_clear),
                fieldTestTag = "settings-search",
            )
            LazyColumn(
                contentPadding = adaptivePadding(ContentWidth.Form, top = 4.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filteredGroups.forEach { (groupRes, list) ->
                    // The same group as every sub-screen (SettingsKit): label, card, rows.
                    item(key = "c-$groupRes", contentType = "group") {
                        SettingsGroup(stringResource(groupRes)) {
                            list.forEach { s ->
                                key(s.id) {
                                    SettingsTileRow(stringResource(s.titleRes), stringResource(s.subtitleRes), s.icon, sectionAccent(s.accent), chevron = true) { open(s.id) }
                                }
                            }
                        }
                    }
                }
                if (filteredGroups.isEmpty()) {
                    item(key = "empty", contentType = "empty") {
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
            if (section == "providers") FlakExtendedFab(stringResource(R.string.settings_provider_add), Icons.Outlined.Add, onClick = { addingProvider = true })
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).imePadding(), contentPadding = adaptivePadding(ContentWidth.Form, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (section) {
                "general" -> general(settings, vm)
                "appearance" -> appearance(settings, vm)
                "providers" -> item { ProvidersList(vm) { providerEditor = it } }
                "models" -> models(settings, vm, pickModel, onManual = { manualModel = true })
                "modules" -> item {
                    SettingsGroup {
                        dev.flak.ai.data.MediaModule.entries.forEach { module ->
                            SettingsSwitch(stringResource(module.labelRes()), null, module.enabled(settings)) { vm.set(module.key, it.toString()) }
                        }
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
                            footer = stringResource(R.string.settings_images_params_hint),
                            extra = { if (imageRouting != dev.flak.ai.data.ImageRoutingMode.NONE) SettingsRow(stringResource(R.string.settings_image_default_params), icon = FlakIcons.tools) { imageParams = true } },
                        ) { vm.set(dev.flak.ai.data.ImageRoutingMode.KEY, it) }
                    }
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
                            asGroup = true,
                        ) { vm.set(dev.flak.ai.domain.visual.ImagePresetState.KEY, it.encode()) }
                    }
                }
                "agents" -> item(key = "redirect-agents") {
                    LaunchedEffect(Unit) {
                        onBack()
                        navigate("agents")
                    }
                }
                "research" -> research(settings, vm, pickModel, navigate)
                "web" -> webSearch(settings, vm)
                "connectors" -> item(key = "redirect-connectors") {
                    LaunchedEffect(Unit) {
                        onBack()
                        navigate("settings/connectors")
                    }
                }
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
                items(providerPresets, key = { "${it.name}|${it.baseUrl}" }) { p ->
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
 * changed any time and is kept when the feature is turned off. The user sets the silence and the
 * nights; «Зараз» says, per character, when it may write and what the latest look did.
 */
@Composable
internal fun ExperimentalFeatures(vm: SettingsViewModel) {
    val state by vm.proactive.collectAsStateWithLifecycle()
    val last by vm.proactiveLast.collectAsStateWithLifecycle()
    val statuses by vm.proactiveStatus.collectAsStateWithLifecycle()
    val looking by vm.proactiveLooking.collectAsStateWithLifecycle()
    val (settings, all) = state
    var picking by remember { mutableStateOf(false) }
    var enableAfterPick by remember { mutableStateOf(false) }
    LaunchedEffect(settings, last) { vm.refreshProactiveStatus() }
    val values by vm.settings.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val smooth = dev.flak.ai.domain.proactive.ExperimentalFeature.SMOOTH_KEYBOARD
        SettingsGroup {
            SettingsSwitch(stringResource(smooth.titleRes), stringResource(smooth.descriptionRes), smooth.enabled(values),
                modifier = Modifier.testTag("exp-smooth-keyboard")) { on -> vm.set(smooth.key, on.toString()) }
            val composeText = dev.flak.ai.domain.proactive.ExperimentalFeature.COMPOSE_TEXT
            SettingsSwitch(stringResource(composeText.titleRes), stringResource(composeText.descriptionRes), composeText.enabled(values),
                modifier = Modifier.testTag("exp-compose-text")) { on -> vm.set(composeText.key, on.toString()) }
        }
        SettingsGroup {
            val rooms = dev.flak.ai.domain.proactive.ExperimentalFeature.CHARACTER_ROOMS
            SettingsSwitch(stringResource(rooms.titleRes), stringResource(rooms.descriptionRes), rooms.enabled(values),
                modifier = Modifier.testTag("exp-rooms")) { on -> vm.set(rooms.key, on.toString()) }
        }
        SettingsGroup {
            SettingsSwitch(stringResource(R.string.exp_proactive_title), stringResource(R.string.exp_proactive_description), settings.active) { on ->
                if (!on) vm.setProactive(false)
                else if (settings.characters.isEmpty()) { enableAfterPick = true; picking = true }
                else vm.setProactive(true)
            }
            val names = all.filter { it.id in settings.characters }.joinToString(", ") { it.name }.ifBlank { stringResource(R.string.exp_proactive_characters_none) }
            SettingsRow(stringResource(R.string.exp_proactive_characters, names), modifier = Modifier.testTag("proactive-characters")) { enableAfterPick = false; picking = true }
        }
        if (settings.active) {
            SettingsGroup(stringResource(R.string.exp_proactive_pause_title), Modifier.testTag("proactive-pause"), footer = stringResource(R.string.exp_proactive_pause_footer)) {
                Column(Modifier.selectableGroup()) {
                    dev.flak.ai.domain.proactive.ProactivePolicy.PAUSE_CHOICES.forEach { h ->
                        SettingsRadio(pluralStringResource(R.plurals.exp_proactive_hours, h, h), selected = h == settings.pauseHours,
                            modifier = Modifier.testTag("proactive-pause-$h")) { vm.setProactivePause(h) }
                    }
                }
            }
            SettingsGroup {
                SettingsSwitch(stringResource(R.string.exp_proactive_nights), stringResource(R.string.exp_proactive_nights_hint), settings.quietNights,
                    modifier = Modifier.testTag("proactive-nights")) { vm.setProactiveQuietNights(it) }
                if (settings.quietNights) {
                    // One window for every character; the system time picker, the start after the end crosses midnight.
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val is24 = android.text.format.DateFormat.is24HourFormat(context)
                    fun pick(minutes: Int, onPicked: (Int) -> Unit) =
                        android.app.TimePickerDialog(context, { _, h, m -> onPicked(h * 60 + m) }, minutes / 60, minutes % 60, is24).show()
                    SettingsRow(stringResource(R.string.exp_proactive_quiet_from), quietTime(settings.quietFrom), modifier = Modifier.testTag("proactive-quiet-from")) {
                        pick(settings.quietFrom) { vm.setProactiveQuietWindow(it, settings.quietTo) }
                    }
                    SettingsRow(stringResource(R.string.exp_proactive_quiet_to), quietTime(settings.quietTo), modifier = Modifier.testTag("proactive-quiet-to")) {
                        pick(settings.quietTo) { vm.setProactiveQuietWindow(settings.quietFrom, it) }
                    }
                }
            }
            val names = all.associate { it.id to it.name }
            SettingsGroup(stringResource(R.string.exp_proactive_status_title), Modifier.testTag("proactive-status")) {
                statuses.forEach { s -> SettingsRow(s.character.name, proactiveStatusText(s), chevron = false, modifier = Modifier.testTag("proactive-status-${s.character.id}")) }
                SettingsNote(proactiveLastText(last, names, statuses), Modifier.testTag("proactive-last"))
                SettingsAction(
                    stringResource(if (looking) R.string.exp_proactive_now_running else R.string.exp_proactive_now),
                    subtitle = stringResource(R.string.exp_proactive_now_hint),
                    enabled = !looking,
                    modifier = Modifier.testTag("proactive-now"),
                    trailing = if (looking) ({ androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }) else null,
                ) { vm.proactiveNow() }
            }
        }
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

/** A minute of the day as the device shows time (24 h or AM/PM). */
@Composable
private fun quietTime(minutes: Int): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    val c = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, minutes / 60); set(java.util.Calendar.MINUTE, minutes % 60) }
    return android.text.format.DateFormat.getTimeFormat(context).format(c.time)
}

/** A moment of a look: the time today, the date and time otherwise. */
@Composable
private fun proactiveTime(at: Long): String {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    return remember(at, locale) {
        val today = java.util.Calendar.getInstance().let { c -> c.get(java.util.Calendar.YEAR) to c.get(java.util.Calendar.DAY_OF_YEAR) }
        val then = java.util.Calendar.getInstance().apply { timeInMillis = at }.let { c -> c.get(java.util.Calendar.YEAR) to c.get(java.util.Calendar.DAY_OF_YEAR) }
        java.text.SimpleDateFormat(if (then == today) "HH:mm" else "d MMM HH:mm", locale).format(java.util.Date(at))
    }
}

@Composable
private fun proactiveStatusText(s: dev.flak.ai.domain.proactive.ProactiveMessenger.Status): String {
    val at = s.readyAt?.let { proactiveTime(it) }.orEmpty()
    return when (s.verdict) {
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.CONSIDER -> stringResource(R.string.exp_proactive_status_ready)
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.TOO_SOON -> stringResource(R.string.exp_proactive_status_pause, at)
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.QUIET_HOURS -> stringResource(R.string.exp_proactive_status_night, at)
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.CONSIDERED_RECENTLY -> stringResource(R.string.exp_proactive_status_considered, at)
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.DAILY_LIMIT -> stringResource(R.string.exp_proactive_status_daily)
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.ALL_DAILY_LIMIT -> stringResource(R.string.exp_proactive_status_all_daily)
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.NO_ANSWER -> stringResource(R.string.exp_proactive_status_unanswered)
        dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.NO_CONVERSATION -> stringResource(R.string.exp_proactive_status_no_chat)
    }
}

@Composable
private fun proactiveLastText(
    last: dev.flak.ai.domain.proactive.ProactiveLook?,
    names: Map<String, String>,
    statuses: List<dev.flak.ai.domain.proactive.ProactiveMessenger.Status> = emptyList(),
): String {
    if (last == null) return stringResource(R.string.exp_proactive_last_never)
    val at = proactiveTime(last.at)
    val name = names[last.characterId].orEmpty()
    return when (last.result) {
        dev.flak.ai.domain.proactive.ProactiveLook.Result.NOBODY_DUE ->
            if (statuses.isNotEmpty() && statuses.all { it.verdict == dev.flak.ai.domain.proactive.ProactivePolicy.Verdict.NO_CONVERSATION })
                stringResource(R.string.exp_proactive_last_no_chat, at)
            else stringResource(R.string.exp_proactive_last_nobody, at)
        dev.flak.ai.domain.proactive.ProactiveLook.Result.SENT -> stringResource(R.string.exp_proactive_last_sent, at, name)
        dev.flak.ai.domain.proactive.ProactiveLook.Result.CHARACTER_SKIPPED -> stringResource(R.string.exp_proactive_last_skipped, at, name)
        dev.flak.ai.domain.proactive.ProactiveLook.Result.REPEAT -> stringResource(R.string.exp_proactive_last_repeat, at, name)
        dev.flak.ai.domain.proactive.ProactiveLook.Result.CHAT_CHANGED -> stringResource(R.string.exp_proactive_last_changed, at)
        dev.flak.ai.domain.proactive.ProactiveLook.Result.NO_MODEL -> stringResource(R.string.exp_proactive_last_no_model, at, name)
        dev.flak.ai.domain.proactive.ProactiveLook.Result.FAILED -> stringResource(R.string.exp_proactive_last_failed, at, last.detail.substringBefore(':').ifBlank { "?" })
    }
}

/** The FlaK sheet with a checkbox per character, «Вибрати всіх» and «Готово». */
@Composable
internal fun ProactiveCharacterPicker(all: List<dev.flak.ai.data.Character>, initial: Set<String>, onDone: (Set<String>) -> Unit, dismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(initial) }
    dev.flak.ai.ui.components.FlakBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(bottom = 16.dp).testTag("proactive-picker")) {
            dev.flak.ai.ui.components.FlakSheetTitle(stringResource(R.string.exp_proactive_pick_title))
            if (all.isEmpty()) Hint(stringResource(R.string.exp_proactive_no_characters))
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(all, key = { it.id }) { c ->
                    dev.flak.ai.ui.components.FlakSheetRow(c.name, onClick = { chosen = if (c.id in chosen) chosen - c.id else chosen + c.id },
                        selected = c.id in chosen, modifier = Modifier.testTag("proactive-character-${c.id}"),
                        trailing = {
                            val checked = c.id in chosen
                            androidx.compose.material3.Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                                modifier = Modifier.semantics {
                                    toggleableState = ToggleableState(checked)
                                },
                            )
                        })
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
private fun Hint(text: String) = SettingsFooter(text)

@Composable
fun SettingText(label: String, key: String, settings: Map<String, String>, vm: SettingsViewModel, default: String = "", number: Boolean = false, json: Boolean = false, hint: String? = null, multiline: Boolean = false) {
    var value by remember(settings[key]) { mutableStateOf(settings[key] ?: default) }
    val valid = !json || runCatching { JSONObject(value.ifBlank { "{}" }) }.isSuccess
    val dismissKeyboard = rememberDismissKeyboard()
    OutlinedTextField(
        value,
        { value = if (number) it.filter(Char::isDigit).take(9) else it },
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        isError = !valid,
        singleLine = !json && !multiline,
        minLines = if (multiline) 4 else if (json) 2 else 1,
        maxLines = if (multiline) 14 else Int.MAX_VALUE,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text, imeAction = if (json || multiline) androidx.compose.ui.text.input.ImeAction.Default else androidx.compose.ui.text.input.ImeAction.Done),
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
    // «Про мене» (the user, 2026-10-30): who they are and what their work is, sent as written to the main, project and agent
    // chats (AboutUser). The security preset is the user's own list of their work, theirs to edit or delete.
    item {
        val preset = stringResource(R.string.settings_about_user_preset_security)
        SettingsGroup(stringResource(R.string.settings_about_user), footer = stringResource(R.string.settings_about_user_hint)) {
            SettingsField(Modifier.testTag("about-user")) {
                SettingText(stringResource(R.string.settings_about_user_label), dev.flak.ai.domain.context.AboutUser.KEY, settings, vm, multiline = true)
            }
            SettingsAction(stringResource(R.string.settings_about_user_add_security), Icons.Outlined.Add, modifier = Modifier.testTag("about-user-security")) {
                val current = settings[dev.flak.ai.domain.context.AboutUser.KEY].orEmpty().trim()
                if (!current.contains(preset.take(40))) vm.set(dev.flak.ai.domain.context.AboutUser.KEY, if (current.isEmpty()) preset else current + "\n\n" + preset)
            }
        }
    }
    item {
        val context = LocalContext.current
        var selected by remember { mutableStateOf(AppLanguageSettings.selected(context)) }
        SettingsGroup(stringResource(R.string.setting_language), footer = stringResource(R.string.settings_general_about_hint)) {
            Column(Modifier.selectableGroup().testTag("app-language-setting")) {
                AppLanguage.entries.forEach { language ->
                    val label = stringResource(when (language) {
                        AppLanguage.SYSTEM -> R.string.setting_language_system
                        AppLanguage.UKRAINIAN -> R.string.setting_language_uk
                        AppLanguage.ENGLISH -> R.string.setting_language_en
                        AppLanguage.RUSSIAN -> R.string.setting_language_ru
                    })
                    SettingsRadio(label, selected = selected == language) {
                        if (selected != language) {
                            AppLanguageSettings.set(context, language)
                            selected = language
                            var current: Context? = context
                            while (current is ContextWrapper && current !is Activity) current = current.baseContext
                            (current as? Activity)?.recreate()
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.appearance(settings: Map<String, String>, vm: SettingsViewModel) {
    item {
        SettingsGroup(stringResource(R.string.settings_theme_label)) {
            Column(Modifier.selectableGroup()) {
                listOf("System" to stringResource(R.string.e9_settings_theme_system), "Light" to stringResource(R.string.e9_settings_theme_light), "Dark" to stringResource(R.string.e9_settings_theme_dark)).forEach { (v, l) ->
                    SettingsRadio(l, selected = (settings["theme"] ?: "System") == v) { vm.set("theme", v) }
                }
            }
            SettingsSwitch(stringResource(R.string.e9_settings_dynamic_colors), stringResource(R.string.e9_settings_dynamic_colors_hint), settings["dynamic"] == "true") { vm.set("dynamic", it.toString()) }
        }
    }
    item { AppearanceThemes(settings["palette"] ?: "Default", vm) }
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
    val footer = listOfNotNull(stringResource(R.string.e9_settings_theme_mint_hint).takeIf { selected == "Mint" }, stringResource(R.string.e9_settings_animations_hint)).joinToString("\n\n")
    SettingsGroup(stringResource(R.string.settings_themes_label), Modifier.testTag("theme-list"), footer = footer) {
        ThemeListRow("Default", stringResource(R.string.e9_settings_theme_default_name), stringResource(R.string.e9_settings_theme_builtin), Color(0xFF006A60), selected == "Default", false, { vm.selectTheme("Default") }, {}, {})
        ThemeListRow("Antigravity", stringResource(R.string.e9_settings_theme_antigravity_name), stringResource(R.string.e9_settings_theme_builtin), Color(0xFF5899FF), selected == "Antigravity", false, { vm.selectTheme("Antigravity") }, {}, {})
        ThemeListRow("AntigravityGreen", stringResource(R.string.e9_settings_theme_antigravity_green_name), stringResource(R.string.e9_settings_theme_builtin), Color(0xFF10B981), selected == "AntigravityGreen", false, { vm.selectTheme("AntigravityGreen") }, {}, {})
        ThemeListRow("Mint", stringResource(R.string.e9_settings_theme_mint_name), stringResource(R.string.e9_settings_theme_builtin_dark), Color(0xFF4FB393), selected == "Mint", false, { vm.selectTheme("Mint") }, {}, {})
        dev.flak.ai.ui.theme.AccentTheme.entries.forEach { theme ->
            ThemeListRow(theme.palette, stringResource(theme.label), stringResource(R.string.e9_settings_theme_builtin_dark), theme.color, selected == theme.palette, false, { vm.selectTheme(theme.palette) }, {}, {})
        }
        installed.values.sortedWith(compareBy<ThemeSpec> { it.name.lowercase() }.thenBy { it.id }).forEach { theme ->
            key(theme.id) {
                val swatch = theme.preview["primary"] ?: theme.colors["primary"] ?: "#82D5C8"
                ThemeListRow(theme.id, theme.name, theme.author.ifBlank { importedLabel }, Color((swatch.substring(1).toLong(16) or 0xFF000000L).toInt()), selected == theme.id, true,
                    { vm.selectTheme(theme.id) }, { details = theme }, { deleting = theme })
            }
        }
        SettingsAction(stringResource(R.string.settings_theme_import), FlakIcons.files, modifier = Modifier.testTag("theme-import")) { picker.launch(arrayOf("*/*")) }
    }
    duplicate?.let { (uri, result) ->
        AlertDialog(
            onDismissRequest = { duplicate = null },
            title = { Text(stringResource(R.string.settings_theme_update_title)) },
            text = { Text(stringResource(R.string.settings_theme_update_body, result.existing.name, result.existing.version, result.candidate.version), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ duplicate = null; vm.importTheme(uri, replace = true) {} }) { Text(stringResource(R.string.settings_theme_replace)) } },
            dismissButton = { TextButton({ duplicate = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    details?.let { theme ->
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text(theme.name) },
            text = { Text("${theme.author.ifBlank { stringResource(R.string.settings_theme_author_unknown) }} · ${theme.version}\n${theme.description.ifBlank { stringResource(R.string.settings_theme_no_description) }}\nID: ${theme.id}\n${stringResource(R.string.e9_settings_theme_schema)} 1 · ${theme.capabilities.sorted().joinToString()}", Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ details = null; vm.selectTheme(theme.id) }) { Text(stringResource(R.string.settings_theme_apply)) } },
            dismissButton = { TextButton({ details = null }) { Text(stringResource(R.string.settings_theme_close)) } },
        )
    }
    deleting?.let { theme ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.settings_theme_delete_title)) },
            text = { Text(theme.name, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ deleting = null; vm.deleteTheme(theme.id) }) { Text(stringResource(R.string.settings_theme_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

@Composable
private fun ThemeListRow(id: String, name: String, subtitle: String, swatch: Color, selected: Boolean, imported: Boolean, apply: () -> Unit, details: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val divided = dev.flak.ai.ui.theme.LocalThemeLayout.current.dividedRows
    // A SettingsKit row: same frame, swatch in the leading slot, check and menu at the end.
    Row(
        Modifier.fillMaxWidth()
            .let { if (divided) it else it.padding(horizontal = SettingsKit.RowOuter) }
            .clip(if (divided) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row))
            .clickable(onClick = apply).testTag("theme-row-$id").heightIn(min = SettingsKit.RowMinHeight)
            .padding(start = if (divided) SettingsKit.RowOuter + SettingsKit.RowInnerH else SettingsKit.RowInnerH, end = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(SettingsKit.IconSize).clip(RoundedCornerShape(6.dp)).background(swatch))
        Spacer(Modifier.width(SettingsKit.LeadingGap))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Outlined.Check, stringResource(R.string.model_picker_selected), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        if (imported) Box {
            IconButton({ menu = true }, Modifier.size(48.dp)) { Icon(themedIcon("more", Icons.Outlined.MoreVert), stringResource(R.string.model_actions)) }
            dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.settings_theme_apply), { menu = false; apply() })
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.settings_theme_details), { menu = false; details() })
                dev.flak.ai.ui.components.FlakMenuDivider()
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.settings_theme_delete), { menu = false; delete() }, destructive = true)
            }
        } else Spacer(Modifier.width(48.dp))
    }
}

@Composable
private fun ModelSlotRow(vm: SettingsViewModel, slot: ModelSlot, settings: Map<String, String>, pickModel: (ModelSlot) -> Unit) {
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val ref = settings[slot.key].orEmpty()
    val entry = catalog.find { it.ref == ref }
    // Name · provider, then the exact id: similar models differ only at the end of the id.
    val identity = entry?.let { dev.flak.ai.ui.models.ModelIdentity.of(it) }
    SettingsRow(
        stringResource(slot.labelRes()),
        identity?.let { "${it.title} · ${it.provider}" } ?: if (ref.isNotBlank()) stringResource(R.string.e9_settings_model_not_in_catalog, ref.substringAfter('|')) else stringResource(R.string.model_picker_none),
        extra = if (identity?.hasDisplayName == true) ({ dev.flak.ai.ui.models.ModelIdText(identity.id) }) else null,
    ) { pickModel(slot) }
}

private fun LazyListScope.models(settings: Map<String, String>, vm: SettingsViewModel, pickModel: (ModelSlot) -> Unit, onManual: () -> Unit) {
    // Order: Текст → Зображення → Відео → Дослідження → Embeddings. IMAGE is the global default
    // image generator: it is saved as a global preference and applied to new chats and characters
    // unless they set their own image model. A per-chat pick (chatVm.chooseImageModel) updates
    // only that chat's config and never overwrites the global value.
    item {
        SettingsGroup(stringResource(R.string.settings_group_default_models), footer = stringResource(R.string.e9_settings_embeddings_hint)) {
            ModelSlot.entries.filter { it != ModelSlot.EMBEDDING && it.enabled(settings) }.forEach { slot -> key(slot.name) { ModelSlotRow(vm, slot, settings, pickModel) } }
        }
    }
    item {
        SettingsGroup(stringResource(R.string.settings_group_catalog), footer = stringResource(R.string.e9_settings_manual_capabilities_hint)) {
            SettingsSwitch(stringResource(R.string.e9_settings_catalog_auto_refresh), stringResource(R.string.e9_settings_catalog_auto_refresh_hint), settings["catalogAutoRefresh"] != "false") { vm.setAutoRefresh(it) }
            SettingsAction(stringResource(R.string.e9_settings_add_model_manually), FlakIcons.add, onClick = onManual)
        }
    }
}

private fun LazyListScope.chat(settings: Map<String, String>, vm: SettingsViewModel) {
    item {
        SettingsGroup(stringResource(R.string.settings_group_replies)) {
            SettingsSwitch(stringResource(R.string.e9_settings_streaming), stringResource(R.string.e9_settings_streaming_hint), settings["streaming"] != "false") { vm.set("streaming", it.toString()) }
            SettingsSwitch(
                stringResource(R.string.e9_settings_cross_chat_memory),
                stringResource(R.string.e9_settings_cross_chat_memory_hint),
                settings["ordinaryChatMemory"] == "true",
            ) { vm.set("ordinaryChatMemory", it.toString()) }
        }
    }
    item {
        SettingsGroup(stringResource(R.string.e9_settings_context_strategy), footer = stringResource(R.string.e9_settings_context_hint)) {
            Column(Modifier.selectableGroup()) {
                listOf("FULL" to stringResource(R.string.e9_settings_context_full), "LAST_N_MESSAGES" to stringResource(R.string.e9_settings_context_last_n), "TOKEN_WINDOW" to stringResource(R.string.e9_settings_context_token_window), "SUMMARY_PLUS_RECENT" to stringResource(R.string.e9_settings_context_summary_recent)).forEach { (v, l) ->
                    SettingsRadio(l, selected = (settings["context"] ?: dev.flak.ai.domain.DEFAULT_CONTEXT_STRATEGY.name) == v) { vm.set("context", v) }
                }
            }
            SettingsField {
                SettingText(
                    stringResource(if ((settings["context"] ?: "") == "TOKEN_WINDOW") R.string.e9_settings_context_token_limit else R.string.e9_settings_context_message_count),
                    if ((settings["context"] ?: "") == "TOKEN_WINDOW") "contextTokenLimit" else "contextLimit",
                    settings,
                    vm,
                    if ((settings["context"] ?: "") == "TOKEN_WINDOW") dev.flak.ai.domain.DEFAULT_TOKEN_WINDOW.toString() else "40",
                    number = true,
                )
            }
        }
    }
    item { GenerationEditor(settings, vm) }
    item {
        SettingsGroup("Raw parameters", footer = stringResource(R.string.e9_settings_raw_params_hint)) {
            SettingsField { SettingText(stringResource(R.string.e9_settings_raw_params_label), "rawParams", settings, vm, "{}", json = true) }
        }
    }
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
    fun shown(p: String) = info == null || !known || info.supports(p)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(
            stringResource(R.string.e9_settings_generation_params),
            footer = if (info == null) stringResource(R.string.e9_settings_generation_pick_model)
                else if (known) stringResource(R.string.e9_settings_generation_known, info.name)
                else stringResource(R.string.e9_settings_generation_unknown, info.name),
        ) {
            if (shown("temperature")) SliderSetting("Temperature", options.temperature, 0f..2f) { v -> save { if (v == null) it.remove("temperature") else it.put("temperature", v) } }
            if (shown("top_p")) SliderSetting("Top P", options.topP, 0f..1f) { v -> save { if (v == null) it.remove("top_p") else it.put("top_p", v) } }
            if (shown("frequency_penalty")) SliderSetting("Frequency penalty", options.frequencyPenalty, -2f..2f) { v -> save { if (v == null) it.remove("frequency_penalty") else it.put("frequency_penalty", v) } }
            if (shown("presence_penalty")) SliderSetting("Presence penalty", options.presencePenalty, -2f..2f) { v -> save { if (v == null) it.remove("presence_penalty") else it.put("presence_penalty", v) } }
            SettingsField { NumberSetting(stringResource(R.string.e9_settings_max_tokens), options.maxTokens?.toString().orEmpty()) { v -> save { if (v == null) it.remove("max_tokens") else it.put("max_tokens", v) } } }
            if (shown("seed")) SettingsField { NumberSetting("Seed", options.seed?.toString().orEmpty()) { v -> save { if (v == null) it.remove("seed") else it.put("seed", v) } } }
            if (shown("stop")) SettingsField {
                var stop by remember(options.stop) { mutableStateOf(options.stop.joinToString("\n")) }
                OutlinedTextField(stop, { stop = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.e9_settings_stop_sequences)) }, minLines = 1, trailingIcon = {
                    if (stop != options.stop.joinToString("\n")) IconButton({ save { o -> val list = stop.lines().filter { l -> l.isNotEmpty() }; if (list.isEmpty()) o.remove("stop") else o.put("stop", JSONArray(list)) } }) { Icon(Icons.Outlined.Check, stringResource(R.string.settings_save)) }
                })
            }
            SettingsField { NumberSetting(stringResource(R.string.e9_settings_web_results), settings["webResults"] ?: "5") { v -> vm.set("webResults", (v ?: 5).toString()) } }
        }
        if (info?.reasoning?.supported == true)
            SettingsGroup(stringResource(R.string.e9_settings_reasoning_default)) {
                Column(Modifier.selectableGroup()) {
                    (listOf("") + (if (info.reasoning.mandatory) emptyList() else listOf("none")) + info.reasoning.efforts).distinct().forEach { e ->
                        SettingsRadio(dev.flak.ai.ui.chat.effortLabel(e.ifBlank { null }), selected = (settings["reasoning"] ?: "") == e) { vm.set("reasoning", e) }
                    }
                }
            }
    }
}

/** A parameter with a «default» switch and, when set, a slider: one SettingsKit row. */
@Composable
private fun SliderSetting(label: String, value: Double?, range: ClosedFloatingPointRange<Float>, onChange: (Double?) -> Unit) {
    var local by remember(value) { mutableStateOf(value?.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 4.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
            Text(local?.let { "%.2f".format(it) } ?: stringResource(R.string.e9_settings_default_value), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Switch(local != null, { on -> local = if (on) (range.start + range.endInclusive) / 2f else null; onChange(local?.toDouble()) }, Modifier.padding(start = 12.dp))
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

private fun LazyListScope.research(settings: Map<String, String>, vm: SettingsViewModel, pickModel: (ModelSlot) -> Unit, navigate: (String) -> Unit) {
    item { SettingsGroup { ModelSlotRow(vm, ModelSlot.RESEARCH, settings, pickModel) } }
    item {
        SettingsGroup(stringResource(R.string.settings_default)) {
            Column(Modifier.selectableGroup()) {
                listOf("QUICK" to stringResource(R.string.e9_settings_research_quick), "STANDARD" to stringResource(R.string.e9_settings_research_standard), "DEEP" to stringResource(R.string.e9_settings_research_deep)).forEach { (key, label) ->
                    SettingsRadio(label, selected = (settings["researchDepth"] ?: "STANDARD") == key) { vm.set("researchDepth", key) }
                }
            }
            SettingsSwitch(stringResource(R.string.e9_settings_research_auto_start), stringResource(R.string.e9_settings_research_auto_start_hint), settings["researchAutoStart"] == "true") { vm.set("researchAutoStart", it.toString()) }
            SettingsSwitch(stringResource(R.string.e9_settings_research_project_files), stringResource(R.string.e9_settings_research_project_files_hint), settings["researchProjectFiles"] != "false") { vm.set("researchProjectFiles", it.toString()) }
        }
    }
    item {
        // The engine, its key and the page reader live in «Веб-пошук»; Deep Research uses them as chats and agents do.
        val engine = dev.flak.ai.domain.web.WebService.search(settings["searchBackend"])
        SettingsGroup(stringResource(R.string.e9_settings_search_backend), footer = stringResource(R.string.e9_settings_native_search_hint)) {
            SettingsRow(engine.label, stringResource(R.string.web_open_settings), modifier = Modifier.testTag("research-web-engine")) { navigate("settings/web") }
        }
    }
    item {
        SettingsGroup(stringResource(R.string.e9_settings_research_params), footer = researchCostEstimate(settings, vm)) {
            SettingsField { SettingText(stringResource(R.string.e9_settings_research_max_steps), "researchSteps", settings, vm, number = true) }
            SettingsField { SettingText(stringResource(R.string.e9_settings_research_max_sources), "maxSources", settings, vm, number = true) }
            SettingsField { SettingText(stringResource(R.string.e9_settings_research_parallel), "researchParallelism", settings, vm, number = true) }
            SettingsField { SettingText(stringResource(R.string.e9_settings_research_budget), "researchBudget", settings, vm, number = true, hint = stringResource(R.string.e9_settings_research_budget_hint)) }
            SettingsField { SettingText(stringResource(R.string.e9_settings_research_timeout), "researchTimeout", settings, vm, number = true) }
        }
    }
}

@Composable
private fun researchCostEstimate(settings: Map<String, String>, vm: SettingsViewModel): String {
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val info = catalog.find { it.ref == (settings[ModelSlot.RESEARCH.key]?.takeIf { it.isNotBlank() } ?: settings[ModelSlot.TEXT.key]) }?.info
    // Without a budget nothing but the depth limits the research: no «maximum cost» is promised.
    val budget = settings["researchBudget"]?.toIntOrNull()?.takeIf { it > 0 } ?: return stringResource(R.string.e9_settings_research_no_limit)
    val price = info?.pricing?.let { p -> if (p.prompt != null && p.completion != null) (p.prompt * 0.8 + p.completion * 0.2) * budget else null }
    return if (price != null) stringResource(R.string.e9_settings_research_cost_estimate, "%.3f".format(price), budget, info?.name.orEmpty())
        else stringResource(R.string.e9_settings_research_cost_unavailable)
}

/**
 * Settings → «Веб-пошук»: the search engine (DuckDuckGo without a key; Tavily, Serper, Brave, Firecrawl, TinyFish,
 * Bright Data, NetNut, a Tavily-compatible endpoint with one), how pages are read (FlaK's own reader, Firecrawl,
 * Tabstack, TinyFish) and where chats search. Each service keeps its own secret, encrypted on the device.
 */
private fun LazyListScope.webSearch(settings: Map<String, String>, vm: SettingsViewModel) {
    val engine = dev.flak.ai.domain.web.WebService.search(settings["searchBackend"])
    val reader = dev.flak.ai.domain.web.WebService.reader(settings[dev.flak.ai.domain.web.WebService.READER_KEY])
    item {
        LaunchedEffect(Unit) { vm.refreshWebSecrets() }
        SettingsGroup(stringResource(R.string.web_engine_group), Modifier.testTag("web-engine"), footer = stringResource(R.string.web_engine_footer)) {
            Column(Modifier.selectableGroup()) {
                dev.flak.ai.domain.web.WebService.entries.filter { it.searches }.forEach { s ->
                    SettingsRadio(s.label, webAuthHint(s), selected = s == engine, modifier = Modifier.testTag("web-engine-${s.id}")) {
                        vm.set("searchBackend", s.id)
                        // Tavily, Brave and Serper kept their address in searchEndpoint before; Custom is only that address.
                        if (dev.flak.ai.domain.web.WebService.legacyKey(s) && s != dev.flak.ai.domain.web.WebService.CUSTOM) vm.set("searchEndpoint", s.endpoint)
                    }
                }
            }
        }
    }
    if (engine.auth != dev.flak.ai.domain.web.WebService.Auth.NONE) item { WebServiceCard(engine, settings, vm) }
    item {
        SettingsGroup(stringResource(R.string.web_reader_group), Modifier.testTag("web-reader"), footer = stringResource(R.string.web_reader_footer)) {
            Column(Modifier.selectableGroup()) {
                SettingsRadio(stringResource(R.string.web_reader_builtin), selected = reader == null, modifier = Modifier.testTag("web-reader-builtin")) {
                    vm.set(dev.flak.ai.domain.web.WebService.READER_KEY, "")
                }
                dev.flak.ai.domain.web.WebService.entries.filter { it.reads }.forEach { s ->
                    SettingsRadio(s.label, webAuthHint(s), selected = s == reader, modifier = Modifier.testTag("web-reader-${s.id}")) {
                        vm.set(dev.flak.ai.domain.web.WebService.READER_KEY, s.id)
                    }
                }
            }
        }
    }
    if (reader != null && reader != engine) item { WebServiceCard(reader, settings, vm) }
    item {
        val flak = settings[dev.flak.ai.domain.web.WebService.VIA_KEY] == dev.flak.ai.domain.web.WebService.VIA_FLAK
        SettingsGroup(stringResource(R.string.web_via_group), Modifier.testTag("web-via")) {
            Column(Modifier.selectableGroup()) {
                SettingsRadio(stringResource(R.string.web_via_provider), stringResource(R.string.web_via_provider_hint), selected = !flak, modifier = Modifier.testTag("web-via-provider")) {
                    vm.set(dev.flak.ai.domain.web.WebService.VIA_KEY, "")
                }
                SettingsRadio(stringResource(R.string.web_via_flak), stringResource(R.string.web_via_flak_hint, engine.label), selected = flak, modifier = Modifier.testTag("web-via-flak")) {
                    vm.set(dev.flak.ai.domain.web.WebService.VIA_KEY, dev.flak.ai.domain.web.WebService.VIA_FLAK)
                }
            }
        }
    }
}

@Composable
private fun webAuthHint(s: dev.flak.ai.domain.web.WebService): String = when {
    s.auth == dev.flak.ai.domain.web.WebService.Auth.NONE -> stringResource(R.string.web_no_key)
    s == dev.flak.ai.domain.web.WebService.TINYFISH -> stringResource(R.string.web_free_search_key)
    s.auth == dev.flak.ai.domain.web.WebService.Auth.KEY_AND_ZONE -> stringResource(R.string.web_needs_key_zone)
    s.auth == dev.flak.ai.domain.web.WebService.Auth.LOGIN -> stringResource(R.string.web_needs_login)
    s == dev.flak.ai.domain.web.WebService.CUSTOM -> stringResource(R.string.web_custom_hint)
    else -> stringResource(R.string.web_needs_key)
}

/** A service's secret (masked once saved), its extras, where to get a key and a connection check. */
@Composable
private fun WebServiceCard(service: dev.flak.ai.domain.web.WebService, settings: Map<String, String>, vm: SettingsViewModel) {
    val hints by vm.webSecretHints.collectAsStateWithLifecycle()
    val tests by vm.webTests.collectAsStateWithLifecycle()
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    var secret by remember(service) { mutableStateOf("") }
    val saved = hints[service].orEmpty()
    val login = service.auth == dev.flak.ai.domain.web.WebService.Auth.LOGIN
    SettingsGroup(service.label, Modifier.testTag("web-card-${service.id}"), footer = stringResource(R.string.e9_settings_keys_encrypted_hint)) {
        if (service == dev.flak.ai.domain.web.WebService.CUSTOM)
            SettingsField { SettingText(stringResource(R.string.web_custom_endpoint), "searchEndpoint", settings, vm, "https://api.tavily.com/search", hint = "POST {query, max_results} → {results:[{title,url,content}]}") }
        if (login) SettingsField { SettingText(stringResource(R.string.web_netnut_user), dev.flak.ai.domain.web.WebService.NETNUT_USER_KEY, settings, vm, "") }
        if (service.auth == dev.flak.ai.domain.web.WebService.Auth.KEY_AND_ZONE)
            SettingsField { SettingText(stringResource(R.string.web_zone_label), dev.flak.ai.domain.web.WebService.ZONE_KEY, settings, vm, dev.flak.ai.domain.web.WebService.DEFAULT_ZONE) }
        SettingsField {
            OutlinedTextField(
                secret, { secret = it }, Modifier.fillMaxWidth().testTag("web-secret-${service.id}"),
                label = { Text(when {
                    saved.isNotBlank() -> stringResource(if (login) R.string.web_password_saved else R.string.e9_settings_search_key_saved_label, saved)
                    login -> stringResource(R.string.web_netnut_password)
                    else -> stringResource(R.string.e9_settings_search_key_label)
                }) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                trailingIcon = {
                    Row {
                        if (secret.isNotBlank()) IconButton({ vm.saveWebSecret(service, secret); secret = "" }, Modifier.testTag("web-secret-save")) { Icon(Icons.Outlined.Check, stringResource(R.string.e9_settings_save_key)) }
                        else if (saved.isNotBlank()) IconButton({ vm.saveWebSecret(service, "") }) { Icon(Icons.Outlined.Delete, stringResource(R.string.e9_settings_delete_key)) }
                    }
                },
            )
        }
        if (service.keyUrl.isNotBlank()) SettingsAction(stringResource(R.string.web_get_key), icon = Icons.Outlined.OpenInNew) { runCatching { uri.openUri(service.keyUrl) } }
        val test = tests[service]
        SettingsAction(
            stringResource(if (test is SettingsViewModel.WebTest.Running) R.string.web_test_running else R.string.web_test),
            icon = Icons.Outlined.NetworkCheck,
            subtitle = when (test) {
                is SettingsViewModel.WebTest.Ok -> stringResource(R.string.web_test_ok)
                is SettingsViewModel.WebTest.Failed -> stringResource(R.string.web_test_failed, test.reason)
                else -> null
            },
            enabled = test !is SettingsViewModel.WebTest.Running,
            modifier = Modifier.testTag("web-test-${service.id}"),
        ) { vm.testWeb(service) }
    }
}

@Composable
private fun ProvidersList(vm: SettingsViewModel, edit: (ProviderEntity) -> Unit) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    if (providers.isEmpty()) {
        EmptyState(stringResource(R.string.e9_settings_no_providers), stringResource(R.string.e9_settings_no_providers_hint))
        SettingsFooter(stringResource(R.string.e9_settings_keys_encrypted_hint))
        return
    }
    SettingsGroup(stringResource(R.string.settings_group_providers), footer = stringResource(R.string.e9_settings_keys_encrypted_hint)) {
        providers.forEach { p ->
            val result = results[p.id]
            SettingsRow(
                p.name,
                p.baseUrl,
                extra = result?.let { r -> {
                    val ok = r.status == ConnectionStatus.Connected
                    Column(Modifier.padding(top = 4.dp)) {
                        Badge(
                            if (ok) stringResource(R.string.e9_settings_connected_models, r.models) else stringResource(r.status.labelRes()),
                            if (ok) BadgeTone.POSITIVE else BadgeTone.ERROR,
                        )
                        if (!ok && r.detail.isNotBlank()) Text(r.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    }
                } },
                trailing = {
                    if (p.id in testing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else TextButton({ vm.test(p) }) { Text(stringResource(R.string.settings_provider_test)) }
                },
            ) { edit(p) }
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
            OutlinedTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_provider_base_url)) }, singleLine = true, isError = !urlValid)
            OutlinedTextField(
                key,
                { key = it },
                Modifier.fillMaxWidth(),
                label = { Text(if (keyHint.isNotBlank()) stringResource(R.string.e9_settings_api_key_saved, keyHint) else stringResource(R.string.settings_provider_api_key)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
            )
            TextButton({ advanced = !advanced }) { Text(stringResource(if (advanced) R.string.e9_settings_hide_advanced else R.string.e9_settings_show_advanced)) }
            if (advanced) {
                Text(stringResource(R.string.e9_settings_api_compatibility), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(protocol == "OPENAI", { protocol = "OPENAI"; if (chat == "messages") chat = "chat/completions" }, { Text(stringResource(R.string.settings_provider_openai_compatible)) })
                    FilterChip(protocol == "ANTHROPIC", { protocol = "ANTHROPIC"; if (chat == "chat/completions") chat = "messages" }, { Text(stringResource(R.string.settings_provider_anthropic_messages)) })
                }
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_provider_models_endpoint)) }, singleLine = true)
                OutlinedTextField(chat, { chat = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_provider_chat_endpoint)) }, singleLine = true)
                OutlinedTextField(images, { images = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_provider_image_endpoint)) }, singleLine = true)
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
                // Z7-08 (audit 9.5.0): saved headers can be removed — an empty field kept them, and only «{}» cleared them, said nowhere.
                if (hasHeaders && headers == null)
                    TextButton({ headers = "{}" }, Modifier.testTag("provider-headers-clear")) { Text(stringResource(R.string.settings_headers_clear)) }
                else if (headers == "{}")
                    Text(stringResource(R.string.settings_headers_will_clear), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                            headers?.takeIf { it.isNotBlank() },  // «{}» from «Видалити заголовки» clears them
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
            listOf(
                stringResource(R.string.e9_settings_accepts_images) to vision,
                stringResource(R.string.e9_settings_generates_images) to image,
                stringResource(R.string.e9_settings_cap_tools) to tools,
                stringResource(R.string.e9_settings_cap_reasoning) to reasoning,
                stringResource(R.string.e9_settings_cap_embeddings) to embeddings,
            ).forEachIndexed { i, (label, value) ->
                fun setCap(v: Boolean) {
                    when (i) {
                        0 -> vision = v
                        1 -> image = v
                        2 -> tools = v
                        3 -> reasoning = v
                        else -> embeddings = v
                    }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .toggleable(
                            value = value,
                            role = Role.Checkbox,
                            onValueChange = ::setCap,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(value, null)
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
    val transferring by vm.transferring.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadStorage() }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(vm::backup) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::restore) }
    fun mb(bytes: Long) = "%.1f MB".format(bytes / 1024.0 / 1024.0)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(stringResource(R.string.settings_group_usage)) {
            stats?.let {
                SettingsValue(stringResource(R.string.settings_storage_database_label), stringResource(R.string.settings_storage_database_value, mb(it.database), it.messages))
                SettingsValue(stringResource(R.string.settings_storage_media_label), mb(it.media))
                SettingsValue(stringResource(R.string.settings_storage_cache_label), mb(it.cache))
            }
            SettingsAction(stringResource(R.string.e9_settings_clear_cache), FlakIcons.trash, onClick = vm::clearCache)
        }
        SettingsGroup(stringResource(R.string.settings_backup), footer = stringResource(R.string.e9_settings_backup_hint)) {
            SettingsAction(stringResource(R.string.e9_settings_export_backup), FlakIcons.upload, enabled = !transferring) {
                // A name of its own for every copy: Android's picker numbers a repeated name up to «(32)» and then fails to save, and
                // the export silently did nothing (Pixel 10, 2026-10-19: «FlaK-backup (1…32).zip» in Download).
                backup.launch("FlaK-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss", java.util.Locale.ROOT).format(java.util.Date()) + ".zip")
            }
            SettingsAction(stringResource(R.string.e9_settings_import_backup), FlakIcons.download, enabled = !transferring) { restore.launch(arrayOf("application/zip", "application/octet-stream")) }
            if (transferring) SettingsField { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("backup-progress")) }
        }
    }
}

private data class CleanupItem(val action: CleanupAction, @androidx.annotation.StringRes val titleRes: Int, val icon: ImageVector, val chatsOption: Boolean = false)

private val cleanupItems =
    listOf(
        CleanupItem(CleanupAction.CHATS, R.string.e9_settings_cleanup_chats, FlakIcons.chat),
        CleanupItem(CleanupAction.PROJECTS, R.string.e9_settings_cleanup_projects, FlakIcons.projects),
        CleanupItem(CleanupAction.AGENTS, R.string.e9_settings_cleanup_agents, FlakIcons.agents, chatsOption = true),
        CleanupItem(CleanupAction.CHARACTERS, R.string.e9_settings_cleanup_characters, FlakIcons.characters, chatsOption = true),
        CleanupItem(CleanupAction.MEMORY, R.string.e9_settings_cleanup_memory, FlakIcons.memory),
        CleanupItem(CleanupAction.WEB_LEARNING, R.string.e9_settings_cleanup_web_learning, FlakIcons.web),
        CleanupItem(CleanupAction.MEDIA, R.string.e9_settings_cleanup_media, FlakIcons.image),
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
        CleanupAction.MEDIA -> stringResource(R.string.e9_settings_cleanup_media_sub) + (n?.let { " · ${it.unusedMedia} · ${"%.1f MB".format(java.util.Locale.US, it.unusedMediaBytes / 1024.0 / 1024.0)}" } ?: "")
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
            // Whose memory goes, with how much of it (CLEAN-01): «Character 1 — 77».
            (stringResource(R.string.e9_settings_cleanup_memory_what) + n?.memoryOwners?.takeIf { it.isNotEmpty() }?.let { owners ->
                "\n\n" + stringResource(R.string.e9_settings_cleanup_memory_owners, owners.joinToString(", ") { (name, count) -> "$name — $count" })
            }.orEmpty()) to
                stringResource(R.string.e9_settings_cleanup_memory_kept)
        CleanupAction.WEB_LEARNING ->
            stringResource(R.string.e9_settings_cleanup_web_what, c(n?.webKnowledge)) to
                stringResource(R.string.e9_settings_cleanup_web_kept)
        CleanupAction.MEDIA ->
            // Her photos of deleted chats are named apart: once their files go, she no longer knows them as hers (PHOTO-OWN-01).
            (stringResource(
                R.string.e9_settings_cleanup_media_what,
                c(n?.unusedMedia),
                n?.unusedMediaBytes?.let { "%.1f MB".format(java.util.Locale.US, it / 1024.0 / 1024.0) } ?: all,
            ) + n?.unusedCharacterPhotos?.takeIf { it > 0 }?.let { "\n\n" + stringResource(R.string.e9_settings_cleanup_media_photos, it) }.orEmpty()) to
                stringResource(R.string.e9_settings_cleanup_media_kept)
    }
}

@Composable
private fun CleanupSection(vm: SettingsViewModel) {
    val busy by vm.cleaning.collectAsStateWithLifecycle()
    val counts by vm.cleanupCounts.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadCleanupCounts() }
    var pending by remember { mutableStateOf<CleanupItem?>(null) }
    Column {
        SettingsGroup(footer = stringResource(R.string.e9_settings_cleanup_hint)) {
            cleanupItems.forEach { item ->
                SettingsTileRow(stringResource(item.titleRes), cleanupSubtitle(item.action, counts), item.icon, sectionAccent("error"), enabled = !busy) { pending = item }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
    }
    pending?.let { item ->
        var withChats by remember(item) { mutableStateOf(true) }
        val (what, kept) = cleanupDetails(item.action, counts, withChats)
        AlertDialog(
            onDismissRequest = { pending = null },
            icon = { Icon(item.icon, null, tint = sectionAccent("error")) },
            title = { Text(stringResource(item.titleRes) + "?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(what)
                    Text(kept, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (item.chatsOption)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .toggleable(value = withChats, role = Role.Checkbox) { withChats = it },
                        ) {
                            Checkbox(withChats, null)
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
                ) { Text(stringResource(if (item.action == CleanupAction.MEMORY || item.action == CleanupAction.WEB_LEARNING || item.action == CleanupAction.MEDIA) R.string.settings_clear else R.string.settings_delete)) }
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
    fun bullet(text: String) = text.removePrefix("• ").substringAfter(": ")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(stringResource(R.string.settings_group_protection), footer = stringResource(R.string.e9_settings_privacy_no_backup)) {
            SettingsSwitch(
                stringResource(R.string.app_lock_setting),
                stringResource(if (hasDeviceLock) R.string.app_lock_setting_hint else R.string.app_lock_requires_device_lock),
                settings["appLockEnabled"] == "true",
            ) { enabled -> if (!enabled || hasDeviceLock) vm.set("appLockEnabled", enabled.toString()) }
        }
        SettingsGroup(stringResource(R.string.settings_group_data_flow), footer = stringResource(R.string.e9_settings_privacy_no_tracking) + " " + stringResource(R.string.e9_settings_privacy_no_moderation)) {
            SettingsFooter(stringResource(R.string.e9_settings_privacy_endpoints), Modifier.padding(bottom = 4.dp))
            providers.forEach { SettingsRow(it.name, it.baseUrl, chevron = false) }
            SettingsRow(stringResource(R.string.settings_privacy_search_label), bullet(stringResource(R.string.e9_settings_privacy_search_service, dev.flak.ai.domain.web.WebService.search(settings["searchBackend"]).let { s ->
                // SCR-19 (audit 9.5.0): the service the searches really go to — Tavily was named while DuckDuckGo was used.
                if (s == dev.flak.ai.domain.web.WebService.CUSTOM) settings["searchEndpoint"].orEmpty().ifBlank { s.label } else s.label })), chevron = false)
            SettingsRow(stringResource(R.string.settings_privacy_sources_label), bullet(stringResource(R.string.e9_settings_privacy_sources)), chevron = false)
        }
        MetadataGroup(settings) { k, v -> vm.set(k, v) }
    }
}

/** Settings → Конфіденційність → Метадані файлів (the user, 2026-10-26): [MetadataPolicy] and the latest cleanings of this process. */
@Composable
internal fun MetadataGroup(settings: Map<String, String>, set: (String, String) -> Unit) {
    val context = LocalContext.current
    val reports by dev.flak.ai.domain.privacy.MetadataSanitizer.reports.collectAsStateWithLifecycle()
    fun on(key: String) = settings[key] != "false"
    val auto = on(dev.flak.ai.domain.privacy.MetadataPolicy.AUTO)
    SettingsGroup(stringResource(R.string.meta_group), footer = stringResource(R.string.meta_footer)) {
        SettingsSwitch(stringResource(R.string.meta_auto), stringResource(R.string.meta_auto_hint), auto, modifier = Modifier.testTag("meta-auto")) { set(dev.flak.ai.domain.privacy.MetadataPolicy.AUTO, it.toString()) }
        SettingsSwitch(stringResource(R.string.meta_photos), stringResource(R.string.meta_photos_hint), on(dev.flak.ai.domain.privacy.MetadataPolicy.PHOTOS), enabled = auto) { set(dev.flak.ai.domain.privacy.MetadataPolicy.PHOTOS, it.toString()) }
        SettingsSwitch(stringResource(R.string.meta_videos), stringResource(R.string.meta_videos_hint), on(dev.flak.ai.domain.privacy.MetadataPolicy.VIDEOS), enabled = auto) { set(dev.flak.ai.domain.privacy.MetadataPolicy.VIDEOS, it.toString()) }
        SettingsSwitch(stringResource(R.string.meta_documents), stringResource(R.string.meta_documents_hint), on(dev.flak.ai.domain.privacy.MetadataPolicy.DOCUMENTS), enabled = auto) { set(dev.flak.ai.domain.privacy.MetadataPolicy.DOCUMENTS, it.toString()) }
        SettingsSwitch(stringResource(R.string.meta_exported), stringResource(R.string.meta_exported_hint), on(dev.flak.ai.domain.privacy.MetadataPolicy.EXPORTED), enabled = auto) { set(dev.flak.ai.domain.privacy.MetadataPolicy.EXPORTED, it.toString()) }
        SettingsSwitch(stringResource(R.string.meta_show_result), stringResource(R.string.meta_show_result_hint), settings[dev.flak.ai.domain.privacy.MetadataPolicy.SHOW_RESULT] == "true", enabled = auto) { set(dev.flak.ai.domain.privacy.MetadataPolicy.SHOW_RESULT, it.toString()) }
    }
    SettingsGroup(stringResource(R.string.meta_recent)) {
        if (reports.isEmpty()) SettingsRow(stringResource(R.string.meta_recent_none), "", chevron = false)
        reports.forEach { r ->
            SettingsRow(stringResource(R.string.meta_recent_row, r.name.ifBlank { r.format.label }, r.format.label), dev.flak.ai.ui.components.removedText(context, r), chevron = false)
        }
    }
}

@Composable
private fun DeveloperSection(vm: SettingsViewModel) {
    val inspections by vm.client.inspections.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<dev.flak.ai.network.Inspection?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DiagnosticsSection(vm, stringResource(R.string.about_diagnostics))
        // In every build: the prompt under a photo is the developer's tool, off for an ordinary user (stage 4).
        val values by vm.settings.collectAsStateWithLifecycle()
        val photoPrompt = dev.flak.ai.domain.proactive.ExperimentalFeature.PHOTO_PROMPT
        SettingsGroup {
            SettingsSwitch(stringResource(photoPrompt.titleRes), stringResource(photoPrompt.descriptionRes), photoPrompt.enabled(values),
                modifier = Modifier.testTag("dev-photo-prompt")) { on -> vm.set(photoPrompt.key, on.toString()) }
        }
        if (diagnosticsAllowed) {
            // In-memory switches only (both logs are already process-lifetime, capped, in-memory
            // state that a restart clears regardless) — a quick way to pause collection mid-session
            // without needing a different build.
            var diagnosticsOn by remember { mutableStateOf(dev.flak.ai.domain.background.JobLog.enabled) }
            var inspectorOn by remember { mutableStateOf(vm.client.inspecting) }
            SettingsGroup(stringResource(R.string.settings_group_logs)) {
                SettingsSwitch(stringResource(R.string.about_diagnostics), stringResource(R.string.e9_settings_job_log_hint), diagnosticsOn) {
                    diagnosticsOn = it
                    dev.flak.ai.domain.background.JobLog.enabled = it
                }
                SettingsSwitch(stringResource(R.string.e9_settings_network_inspector), stringResource(R.string.e9_settings_inspector_hint), inspectorOn) {
                    inspectorOn = it
                    vm.client.inspecting = it
                }
                var previewOn by remember { mutableStateOf(dev.flak.ai.domain.visual.PhotoPromptPreview.enabled) }
                SettingsSwitch(stringResource(R.string.dev_photo_prompt_preview), stringResource(R.string.dev_photo_prompt_preview_hint), previewOn) {
                    previewOn = it
                    dev.flak.ai.domain.visual.PhotoPromptPreview.enabled = it
                }
                SettingsAction(stringResource(R.string.e9_settings_export_log), FlakIcons.shareGlyph) {
                    scope.launch {
                        val text = devLogExport(vm, inspections)
                        dev.flak.ai.ui.components.shareText(context, text, "flak-log-${System.currentTimeMillis()}.md", scope = scope) { vm.notify(it) }
                    }
                }
            }
        }
        SettingsGroup(stringResource(R.string.settings_group_maintenance), footer = if (!diagnosticsAllowed) stringResource(R.string.e9_settings_inspector_unavailable) else null) {
            SettingsAction(stringResource(R.string.e9_settings_clear_log), FlakIcons.trash, onClick = vm.client::clearInspections)
            SettingsAction(stringResource(R.string.e9_settings_clear_cache), FlakIcons.trash, onClick = vm::clearCache)
            SettingsAction(stringResource(R.string.e9_settings_reset_catalogs), FlakIcons.refreshGlyph, onClick = vm::clearCatalogs)
        }
        if (diagnosticsAllowed && inspections.isEmpty()) SettingsFooter(stringResource(R.string.e9_settings_inspector_recent, 0))
        if (diagnosticsAllowed && inspections.isNotEmpty()) {
            val timeFormat = remember { java.text.DateFormat.getTimeInstance() }
            SettingsGroup("Network Inspector", footer = stringResource(R.string.e9_settings_inspector_recent, inspections.size)) {
                inspections.forEach { i ->
                    SettingsRow(
                        "${i.method} · ${i.provider}${if (i.model.isNotBlank()) " · ${i.model}" else ""}",
                        "${i.endpoint}\n${stringResource(R.string.e9_settings_ms_format, i.duration)} · ${timeFormat.format(java.util.Date(i.time))}",
                        trailing = { Badge(if (i.status == 0) "ERR" else i.status.toString(), if (i.status in 200..299) BadgeTone.POSITIVE else BadgeTone.ERROR) },
                    ) { open = i }
                }
            }
        }
    }
    open?.let { i ->
        val prettyRequest by produceState(i.request.take(4000), i.request) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { pretty(i.request) }
        }
        val prettyResponse by produceState(i.response.take(4000), i.response) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { pretty(i.response) }
        }
        dev.flak.ai.ui.components.FlakBottomSheet({ open = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${i.method} ${i.endpoint}", style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.e9_settings_inspection_status, i.status, i.duration, i.provider, i.model), style = MaterialTheme.typography.labelMedium)
                InspectionBreakdown(i)
                Text(stringResource(R.string.network_inspector_request_headers), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                SelectionContainer { Text(i.requestHeaders, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.network_inspector_request_body), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (i.requestTruncated) Text(stringResource(R.string.network_inspector_request_truncated), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                SelectionContainer { Text(prettyRequest, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.network_inspector_response_headers), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                SelectionContainer { Text(i.responseHeaders, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.network_inspector_response_body), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                SelectionContainer { Text(prettyResponse, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

// A character's request with long instructions is over 30 000 characters: the body was cut there and its turns never showed.
private fun pretty(text: String): String = runCatching { JSONObject(text).toString(2) }.getOrDefault(text).take(200_000)

/** What one request carried (System, Memory, Summary, Recent, Tools) and what the provider counted. */
@Composable
private fun InspectionBreakdown(i: dev.flak.ai.network.Inspection) {
    val b = remember(i) { dev.flak.ai.domain.RequestBreakdown.of(i.request, i.response) } ?: return
    val style = MaterialTheme.typography.bodySmall
    Text(stringResource(R.string.network_inspector_breakdown), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    Column(Modifier.testTag("inspection-breakdown")) {
        listOf(
            stringResource(R.string.network_inspector_system) to b.system,
            stringResource(R.string.network_inspector_memory) to b.memory,
            stringResource(R.string.network_inspector_summary) to b.summary,
            stringResource(R.string.network_inspector_recent, b.messages) to b.recent,
            stringResource(R.string.network_inspector_tools) to b.tools,
            stringResource(R.string.network_inspector_total) to b.total,
        ).forEach { (label, tokens) -> Text(androidx.compose.ui.res.pluralStringResource(R.plurals.network_inspector_tokens, tokens, label, tokens), style = style) }
        b.usage?.let { u ->
            Text(stringResource(R.string.network_inspector_usage, u.prompt, u.cached, u.reasoning, u.completion, u.total), style = style)
            u.cost?.let { Text(stringResource(R.string.network_inspector_cost, String.format(java.util.Locale.US, "%.6f", it)), style = style) }
        }
    }
}

/**
 * Timestamped lifecycle/network log for pasting into ChatGPT/Claude when reporting a bug: device
 * and connection diagnostics, the job lifecycle trail (id/state/provider/model transitions, never
 * content) and recent network requests (method/endpoint/status/duration, headers and bodies with
 * secrets already masked by ProviderClient — never raw here). Deliberately excludes message/file
 * content, matching what "Копіювати діагностику" already excludes.
 */
private suspend fun devLogExport(vm: SettingsViewModel, inspections: List<dev.flak.ai.network.Inspection>): String {
    val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).withZone(java.time.ZoneId.systemDefault())
    return buildString {
        appendLine("# FlaK log export — ${stamp.format(java.time.Instant.now())}")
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
                appendLine("- ${stamp.format(java.time.Instant.ofEpochMilli(i.time))} ${i.method} ${i.endpoint} · status=${i.status} · ${i.duration}ms · ${i.provider}${if (i.model.isNotBlank()) "/${i.model}" else ""}")
                dev.flak.ai.domain.RequestBreakdown.of(i.request, i.response)?.let { b ->
                    appendLine("  ≈tokens system=${b.system} memory=${b.memory} summary=${b.summary} recent=${b.recent} (${b.messages} msgs) tools=${b.tools} total=${b.total}" +
                        (b.usage?.let { u -> " · provider prompt=${u.prompt} cached=${u.cached} reasoning=${u.reasoning} completion=${u.completion} total=${u.total}" + (u.cost?.let { c -> " cost=$c" } ?: "") } ?: ""))
                }
            }
    }
}

/** A labelled single choice with a short description per option and an info button. */
@Composable
private fun ChoiceGroup(
    title: String,
    info: String?,
    options: List<Triple<String, String, String>>,
    selected: String,
    footer: String? = null,
    extra: @Composable ColumnScope.() -> Unit = {},
    onSelect: (String) -> Unit,
) {
    SettingsGroup(title, Modifier.testTag("choice-$title"), footer = footer, info = info) {
        Column(Modifier.selectableGroup()) {
            options.forEach { (key, label, hint) -> SettingsRadio(label, hint.ifBlank { null }, key == selected) { onSelect(key) } }
        }
        extra()
    }
}
