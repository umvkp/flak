package dev.flak.ai.ui.settings

import dev.flak.ai.ui.components.listTextInset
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

/** Checkbox list of device-action groups; used for main chat, each agent and each character. */
@Composable
fun ActionGroupsEditor(selected: Set<ActionGroup>, registry: AndroidToolRegistry?, onChange: (Set<ActionGroup>) -> Unit) {
    Column {
        ActionGroup.entries.forEach { g ->
            val actions = ActionCatalog.all.filter { it.group == g }
            val supported = registry?.let { r -> actions.count { r.supported(it) } } ?: actions.size
            ListItem(
                headlineContent = { Text(g.label) },
                supportingContent = {
                    Text(
                        actions.joinToString { it.name } + if (supported == 0) " · " + stringResource(R.string.e9_settings_action_unsupported) else if (supported < actions.size) " · " + stringResource(R.string.e9_settings_action_partial) else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                trailingContent = { Checkbox(g in selected, { on -> onChange(if (on) selected + g else selected - g) }, enabled = supported > 0) },
                modifier = Modifier.clickable(enabled = supported > 0) { onChange(if (g in selected) selected - g else selected + g) },
            )
        }
    }
}

internal fun LazyListScope.deviceActions(settings: Map<String, String>, vm: SettingsViewModel) {
    item {
        ListItem(
            headlineContent = { Text(stringResource(R.string.e9_settings_device_actions)) },
            supportingContent = { Text(stringResource(R.string.e9_settings_device_actions_hint)) },
            trailingContent = { Switch(settings["androidActions"] != "false", { vm.set("androidActions", it.toString()) }) },
        )
    }
    item {
        dev.flak.ai.ui.components.SectionLabel(stringResource(R.string.e9_settings_confirmation))
        Row(Modifier.listTextInset().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val mode = settings["androidConfirm"] ?: "always"
            FilterChip(mode == "always", { vm.set("androidConfirm", "always") }, { Text(stringResource(R.string.e9_settings_confirm_always)) })
            FilterChip(mode == "sensitive", { vm.set("androidConfirm", "sensitive") }, { Text(stringResource(R.string.e9_settings_confirm_sensitive)) })
        }
        Text(
            stringResource(R.string.e9_settings_system_permissions_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.listTextInset(),
        )
    }
    item { dev.flak.ai.ui.components.SectionLabel(stringResource(R.string.e9_settings_actions_main_chats)) }
    item {
        val selected = settings["androidTools"]?.let { ActionGroup.parse(it.split(',')) } ?: ActionGroup.MAIN_DEFAULT
        ActionGroupsEditor(selected, vm.deviceTools) { vm.set("androidTools", it.joinToString(",") { g -> g.name }) }
    }
    item {
        Text(
            stringResource(R.string.e9_settings_actions_owner_lists_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.listTextInset().padding(vertical = 16.dp),
        )
    }
}
