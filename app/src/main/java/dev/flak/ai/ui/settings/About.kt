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
import dev.flak.ai.ui.components.SettingsAction
import dev.flak.ai.ui.components.SettingsField
import dev.flak.ai.ui.components.SettingsGroup
import dev.flak.ai.ui.components.SettingsKit
import dev.flak.ai.ui.components.SettingsValue
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import dev.flak.ai.domain.ReleaseNote
import dev.flak.ai.ui.components.FlakAppIcon
import dev.flak.ai.ui.components.copyToClipboard

private val statusLabels = mapOf("DEV" to R.string.about_status_dev, "BETA" to R.string.about_status_beta, "RC" to R.string.about_status_rc, "STABLE" to R.string.about_status_stable)

/** Settings → Про FlaK: name, version and build from the build configuration, what's new. */
@Composable
fun AboutSection(vm: SettingsViewModel) {
    val context = LocalContext.current
    val build = vm.appInfo.build
    val current = remember { vm.appInfo.currentNotes }
    var allNotes by remember { mutableStateOf(false) }
    val versionCopied = stringResource(R.string.e9_settings_version_copied, build.short)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        SettingsGroup {
            Row(Modifier.padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                FlakAppIcon(size = 44.dp)
                Spacer(Modifier.width(SettingsKit.LeadingGap))
                Column(Modifier.weight(1f)) {
                    Text(build.appName, style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.about_version_format, build.version), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("about-version"))
                    if (build.status != "STABLE") Text(stringResource(statusLabels[build.status] ?: R.string.about_status_dev), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            SettingsAction(stringResource(R.string.about_copy_version), dev.flak.ai.ui.components.FlakIcons.copyGlyph) {
                copyToClipboard(context, build.short, "FlaK version")
                vm.notify(versionCopied)
            }
        }
        UpdatesCard(vm)
        SettingsGroup(stringResource(R.string.about_whats_new_format, build.versionName), footer = stringResource(R.string.e9_settings_about_disclaimer)) {
            Box(Modifier.padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 8.dp)) {
                if (current != null) ReleaseNoteBody(current) else Text(stringResource(R.string.about_no_release_notes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (vm.appInfo.notes.isNotEmpty()) SettingsAction(stringResource(R.string.about_all_changes), dev.flak.ai.ui.components.FlakIcons.history) { allNotes = true }
        }
    }
    if (allNotes) AllNotesSheet(vm.appInfo.notes) { allNotes = false }
}

/** Settings → Діагностика: what a bug report needs, copied in one tap (never keys, prompts or files). */
@Composable
fun DiagnosticsSection(vm: SettingsViewModel, title: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<dev.flak.ai.domain.DiagnosticRow>>(emptyList()) }
    LaunchedEffect(Unit) {
        rows = vm.diagnostics.rows()
        // A fresh provider check; the connection row updates when it finishes.
        vm.diagnostics.refresh().join()
        rows = vm.diagnostics.rows()
    }
    val diagnosticsCopied = stringResource(R.string.e9_settings_diagnostics_copied)
    SettingsGroup(title, footer = stringResource(R.string.about_diagnostics_hint)) {
        rows.forEach { r -> SettingsValue(r.label, r.value, Modifier.testTag("diag-${r.key}")) }
        SettingsAction(stringResource(R.string.about_copy_diagnostics), dev.flak.ai.ui.components.FlakIcons.copyGlyph) {
            scope.launch {
                copyToClipboard(context, vm.diagnostics.text(), "FlaK diagnostics")
                vm.notify(diagnosticsCopied)
            }
        }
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
    val inner = Modifier.padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 4.dp)
    SettingsGroup(stringResource(R.string.about_updates), footer = if (!s.configured) stringResource(R.string.e9_settings_update_source_help) else null) {
        listOf(
                stringResource(R.string.e9_settings_update_current) to "${s.current} (${s.currentCode})",
                stringResource(R.string.e9_settings_update_latest) to (s.latest?.versionName ?: if (s.configured) "—" else stringResource(R.string.e9_settings_update_source_not_set)),
                stringResource(R.string.e9_settings_update_last_check) to (s.checkedAt.takeIf { it > 0 }?.let { java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) } ?: stringResource(R.string.e9_settings_update_never_checked)),
            )
            .forEach { (k, v) -> SettingsValue(k, v) }
        if (s.available) {
            val latest = s.latest!!
            Text(stringResource(R.string.about_update_available_format, latest.versionName), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = inner.testTag("update-available"))
            if (latest.notes.isNotBlank()) SettingsAction(stringResource(R.string.about_whats_new), dev.flak.ai.ui.components.FlakIcons.about) { notes = !notes }
            if (notes) SelectionContainer(inner) { Text(latest.notes, style = MaterialTheme.typography.bodySmall) }
            val link = latest.downloadUrl.ifBlank { latest.pageUrl }
            val openFailed = stringResource(R.string.e9_settings_open_link_failed, link)
            if (link.isNotBlank())
                SettingsAction(stringResource(R.string.about_download_update), dev.flak.ai.ui.components.FlakIcons.download) {
                    // The browser downloads the APK; Android itself asks to confirm the installation.
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { vm.notify(openFailed) }
                }
        } else if (s.latest != null && s.error.isBlank()) Text(stringResource(R.string.about_up_to_date), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = inner)
        if (s.error.isNotBlank()) Text(stringResource(R.string.about_update_check_failed_format, s.error), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = inner)
        SettingsField {
            OutlinedTextField(
                source,
                { source = it },
                Modifier.fillMaxWidth().testTag("update-source"),
                label = { Text(stringResource(R.string.about_update_source)) },
                placeholder = { Text(stringResource(R.string.about_update_source_hint)) },
                singleLine = true,
            )
        }
        if (source.trim() != s.source)
            SettingsAction(stringResource(R.string.about_save), dev.flak.ai.ui.components.FlakIcons.check) {
                scope.launch {
                    vm.updates.setSource(source)
                    state = vm.updates.state()
                }
            }
        SettingsAction(stringResource(if (checking) R.string.e9_settings_update_checking else R.string.e9_settings_update_check_now), dev.flak.ai.ui.components.FlakIcons.refreshGlyph, enabled = !checking && source.isNotBlank()) {
            scope.launch {
                checking = true
                if (source.trim() != s.source) vm.updates.setSource(source)
                state = vm.updates.check()
                checking = false
            }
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
