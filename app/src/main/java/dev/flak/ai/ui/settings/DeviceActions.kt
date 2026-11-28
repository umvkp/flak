package dev.flak.ai.ui.settings

import dev.flak.ai.ui.components.labelRes
import dev.flak.ai.ui.components.SettingsCheck
import dev.flak.ai.ui.components.SettingsGroup
import dev.flak.ai.ui.components.SettingsRadio
import dev.flak.ai.ui.components.SettingsSwitch
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.domain.android.ActionCatalog
import dev.flak.ai.domain.android.ActionGroup
import dev.flak.ai.domain.android.AndroidToolRegistry

/** Checkbox rows of device-action groups (SettingsKit); used for main chat, each agent and each character. */
@Composable
fun ActionGroupsEditor(selected: Set<ActionGroup>, registry: AndroidToolRegistry?, onChange: (Set<ActionGroup>) -> Unit) {
    Column {
        ActionGroup.entries.forEach { g ->
            val actions = ActionCatalog.all.filter { it.group == g }
            val supported = registry?.let { r -> actions.count { r.supported(it) } } ?: actions.size
            SettingsCheck(
                stringResource(g.labelRes()),
                actions.joinToString { it.name } + if (supported == 0) " · " + stringResource(R.string.e9_settings_action_unsupported) else if (supported < actions.size) " · " + stringResource(R.string.e9_settings_action_partial) else "",
                g in selected,
                enabled = supported > 0,
            ) { on -> onChange(if (on) selected + g else selected - g) }
        }
    }
}

internal fun LazyListScope.deviceActions(settings: Map<String, String>, vm: SettingsViewModel) {
    item {
        SettingsGroup {
            SettingsSwitch(stringResource(R.string.e9_settings_device_actions), stringResource(R.string.e9_settings_device_actions_hint), settings["androidActions"] != "false") { vm.set("androidActions", it.toString()) }
        }
    }
    item {
        val mode = settings["androidConfirm"] ?: "always"
        SettingsGroup(stringResource(R.string.e9_settings_confirmation), footer = stringResource(R.string.e9_settings_system_permissions_hint)) {
            Column(Modifier.selectableGroup()) {
                SettingsRadio(stringResource(R.string.e9_settings_confirm_always), selected = mode == "always") { vm.set("androidConfirm", "always") }
                SettingsRadio(stringResource(R.string.e9_settings_confirm_sensitive), selected = mode == "sensitive") { vm.set("androidConfirm", "sensitive") }
            }
        }
    }
    item {
        val selected = settings["androidTools"]?.let { ActionGroup.parse(it.split(',')) } ?: ActionGroup.MAIN_DEFAULT
        SettingsGroup(stringResource(R.string.e9_settings_actions_main_chats), footer = stringResource(R.string.e9_settings_actions_owner_lists_hint)) {
            ActionGroupsEditor(selected, vm.deviceTools) { vm.set("androidTools", it.joinToString(",") { g -> g.name }) }
        }
    }
}
