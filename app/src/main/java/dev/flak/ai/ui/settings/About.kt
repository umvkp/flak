@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import dev.flak.ai.R
import dev.flak.ai.domain.ReleaseNote
import dev.flak.ai.ui.components.FlakMark
import dev.flak.ai.ui.components.copyToClipboard

private val statusLabels = mapOf("DEV" to R.string.about_status_dev, "BETA" to R.string.about_status_beta, "RC" to R.string.about_status_rc, "STABLE" to R.string.about_status_stable)

/** Settings → Про FlaK: name, version and build from the build configuration, what's new. */
@Composable
fun AboutSection(vm: SettingsViewModel) {
    val context = LocalContext.current
    val build = vm.appInfo.build
    val current = remember { vm.appInfo.currentNotes }
    var allNotes by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                FlakMark(size = 52.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(build.appName, style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.about_version_format, build.version), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("about-version"))
                    if (build.status != "STABLE") Text(stringResource(statusLabels[build.status] ?: R.string.about_status_dev), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        OutlinedButton(
            {
                copyToClipboard(context, build.short, "FlaK version")
                vm.notify("Версію скопійовано: ${build.short}")
            },
        ) {
            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.about_copy_version))
        }
        UpdatesCard(vm)
        Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.about_whats_new_format, build.versionName), style = MaterialTheme.typography.titleMedium)
                if (current != null) ReleaseNoteBody(current) else Text(stringResource(R.string.about_no_release_notes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (vm.appInfo.notes.isNotEmpty()) TextButton({ allNotes = true }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.about_all_changes)) }
            }
        }
        Text(
            "Універсальний BYOK AI-клієнт. Незалежний застосунок; не пов’язаний з Google, OpenAI, Anthropic чи іншими провайдерами. Власної модерації немає: повідомлення в чаті передаються вибраній моделі як є, відмови й помилки провайдера показуються без підміни. Запити на зображення можна уточнювати («Зображення» → «Адаптація запиту»).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (allNotes) AllNotesSheet(vm.appInfo.notes) { allNotes = false }
}

/** Settings → Діагностика: what a bug report needs, copied in one tap (never keys, prompts or files). */
@Composable
fun DiagnosticsSection(vm: SettingsViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<dev.flak.ai.domain.DiagnosticRow>>(emptyList()) }
    LaunchedEffect(Unit) {
        rows = vm.diagnostics.rows()
        // A fresh provider check; the connection row updates when it finishes.
        vm.diagnostics.refresh().join()
        rows = vm.diagnostics.rows()
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { r ->
                    Row(Modifier.testTag("diag-${r.key}")) {
                        Text(r.label, Modifier.width(136.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Text(r.value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Button({
            scope.launch {
                copyToClipboard(context, vm.diagnostics.text(), "FlaK diagnostics")
                vm.notify("Діагностику скопійовано (без ключів, запитів і вмісту файлів)")
            }
        }) {
            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.about_copy_diagnostics))
        }
        Text(stringResource(R.string.about_diagnostics_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Current / latest version, last check, source; download opens the link (Android asks to install). */
@Composable
private fun UpdatesCard(vm: SettingsViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<dev.flak.ai.domain.UpdateState?>(null) }
    var checking by remember { mutableStateOf(false) }
    var notes by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        state = vm.updates.state()
        source = state?.source.orEmpty()
        // Opening the screen may refresh a stale (older than a day) answer; never more often.
        if (state?.configured == true) state = vm.updates.checkIfDue()
    }
    val s = state ?: return
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.about_updates), style = MaterialTheme.typography.titleMedium)
            listOf(
                    "Поточна версія" to "${s.current} (${s.currentCode})",
                    "Остання доступна" to (s.latest?.versionName ?: if (s.configured) "—" else "джерело не налаштовано"),
                    "Остання перевірка" to (s.checkedAt.takeIf { it > 0 }?.let { java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) } ?: "ще не перевірялось"),
                )
                .forEach { (k, v) ->
                    Row {
                        Text(k, Modifier.width(136.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Text(v, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            if (s.available) {
                val latest = s.latest!!
                Text(stringResource(R.string.about_update_available_format, latest.versionName), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp).testTag("update-available"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (latest.notes.isNotBlank()) OutlinedButton({ notes = !notes }) { Text(stringResource(R.string.about_whats_new)) }
                    val link = latest.downloadUrl.ifBlank { latest.pageUrl }
                    if (link.isNotBlank())
                        Button({
                            // The browser downloads the APK; Android itself asks to confirm the installation.
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                .onFailure { vm.notify("Не вдалося відкрити посилання: $link") }
                        }) { Text(stringResource(R.string.about_download_update)) }
                }
                if (notes) SelectionContainer { Text(latest.notes, style = MaterialTheme.typography.bodySmall) }
            } else if (s.latest != null && s.error.isBlank()) Text(stringResource(R.string.about_up_to_date), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (s.error.isNotBlank()) Text(stringResource(R.string.about_update_check_failed_format, s.error), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            OutlinedTextField(
                source,
                { source = it },
                Modifier.fillMaxWidth().testTag("update-source"),
                label = { Text(stringResource(R.string.about_update_source)) },
                placeholder = { Text(stringResource(R.string.about_update_source_hint)) },
                singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (source.trim() != s.source)
                    TextButton({
                        scope.launch {
                            vm.updates.setSource(source)
                            state = vm.updates.state()
                        }
                    }) { Text("Зберегти") }
                TextButton(
                    {
                        scope.launch {
                            checking = true
                            if (source.trim() != s.source) vm.updates.setSource(source)
                            state = vm.updates.check()
                            checking = false
                        }
                    },
                    enabled = !checking && source.isNotBlank(),
                ) { Text(if (checking) "Перевіряю…" else "Перевірити зараз") }
            }
            if (!s.configured)
                Text(
                    "У FlaK немає власного сервера оновлень. Вкажіть, де публікуються збірки: репозиторій GitHub (owner/repo) або HTTPS-посилання на JSON-маніфест. Автоматично — не частіше разу на добу; нічого не встановлюється без вашого підтвердження.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    }
}

@Composable
fun ReleaseNoteBody(note: ReleaseNote) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        note.lines.forEach { line ->
            when {
                line.isBlank() -> Spacer(Modifier.height(2.dp))
                line.startsWith("## ") -> Text(line.removePrefix("## ").trim(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                line.startsWith("**") && line.endsWith("**") -> Text(line.removeSurrounding("**").trim(), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                line.startsWith("- ") ->
                    Row {
                        Text("•", Modifier.width(16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        Text(line.removePrefix("- ").trim(), style = MaterialTheme.typography.bodyMedium)
                    }
                else -> Text(line.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Shown once after an update: the notes of the version that is now installed. */
@Composable
fun WhatsNewDialog(note: ReleaseNote, version: String, onDismiss: () -> Unit, onAll: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.92f).fillMaxHeight(0.82f).testTag("whats-new"),
            shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.sheet),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 12.dp, bottom = 0.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.about_whats_new_title_format, version), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    // A close (×) button in the top-right: the dismiss bar at the bottom is easy to
                    // miss on tall releases, and the user can also tap the scrim to close.
                    IconButton(onDismiss, modifier = Modifier.testTag("whats-new-close")) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.about_close))
                    }
                }
                SelectionContainer(Modifier.weight(1f)) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
                        ReleaseNoteBody(note)
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onAll) { Text(stringResource(R.string.about_about_flak)) }
                    TextButton(onDismiss) { Text(stringResource(R.string.about_got_it)) }
                }
            }
        }
    }
}

@Composable
private fun AllNotesSheet(notes: List<ReleaseNote>, onDismiss: () -> Unit) {
    dev.flak.ai.ui.components.FlakBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.about_all_changes), style = MaterialTheme.typography.titleLarge)
            notes.forEach { note ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(note.title, style = MaterialTheme.typography.titleMedium)
                    SelectionContainer { ReleaseNoteBody(note) }
                }
            }
        }
    }
}
