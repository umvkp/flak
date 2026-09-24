package dev.flak.ai.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
                        actions.joinToString { it.name } + if (supported == 0) " · не підтримується цим пристроєм" else if (supported < actions.size) " · частково підтримується" else "",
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
            headlineContent = { Text("Дії на пристрої") },
            supportingContent = { Text("Моделі можуть ставити будильники, відкривати карти, камеру тощо — лише через структуровані виклики інструментів. Успіх показується тільки за реальним результатом Android.") },
            trailingContent = { Switch(settings["androidActions"] != "false", { vm.set("androidActions", it.toString()) }) },
        )
    }
    item {
        Text("Підтвердження", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val mode = settings["androidConfirm"] ?: "always"
            FilterChip(mode == "always", { vm.set("androidConfirm", "always") }, { Text("Завжди підтверджувати") })
            FilterChip(mode == "sensitive", { vm.set("androidConfirm", "sensitive") }, { Text("Лише чутливі") })
        }
        Text(
            "Системні дозволи й згода Android (наприклад, на запис екрана) запитуються окремо й не обходяться.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
    item { Text("Доступні у звичайних чатах і проєктах", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 16.dp, top = 16.dp)) }
    item {
        val selected = settings["androidTools"]?.let { ActionGroup.parse(it.split(',')) } ?: ActionGroup.MAIN_DEFAULT
        ActionGroupsEditor(selected, vm.deviceTools) { vm.set("androidTools", it.joinToString(",") { g -> g.name }) }
    }
    item {
        Text(
            "Агенти й персонажі мають власні списки (типово порожні) — у їхніх налаштуваннях.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}
