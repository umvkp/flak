@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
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
    val locale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
    val checkedLabel = remember(s.checkedAt, locale) {
        s.checkedAt.takeIf { it > 0 }?.let {
            java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", locale)
                .withZone(java.time.ZoneId.systemDefault())
                .format(java.time.Instant.ofEpochMilli(it))
        }
    }
    val inner = Modifier.padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 4.dp)
    SettingsGroup(stringResource(R.string.about_updates), footer = if (!s.configured) stringResource(R.string.e9_settings_update_source_help) else null) {
        listOf(
                stringResource(R.string.e9_settings_update_current) to "${s.current} (${s.currentCode})",
                stringResource(R.string.e9_settings_update_latest) to (s.latest?.versionName ?: if (s.configured) "—" else stringResource(R.string.e9_settings_update_source_not_set)),
                stringResource(R.string.e9_settings_update_last_check) to (checkedLabel ?: stringResource(R.string.e9_settings_update_never_checked)),
            )
            .forEach { (k, v) -> SettingsValue(k, v) }
        if (s.available) {
            val latest = s.latest!!
            Text(stringResource(R.string.about_update_available_format, latest.versionName), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = inner.testTag("update-available"))
            if (latest.notes.isNotBlank()) SettingsAction(stringResource(R.string.about_whats_new), dev.flak.ai.ui.components.FlakIcons.about) { notes = !notes }
            if (notes) SelectionContainer(inner) { Text(latest.notes, style = MaterialTheme.typography.bodySmall) }
            val link = latest.downloadUrl.ifBlank { latest.pageUrl }.trim()
            val openFailed = stringResource(R.string.e9_settings_open_link_failed, link)
            if (link.startsWith("https://"))
                SettingsAction(stringResource(R.string.about_download_update), dev.flak.ai.ui.components.FlakIcons.download) {
                    // The browser downloads the APK; Android itself asks to confirm the installation.
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, link.toUri()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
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
    val lines = note.rawLines.ifEmpty { note.lines }
    val baseStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 21.sp)
    val subStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val sectionStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
    val quoteBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
    val cardBg = MaterialTheme.colorScheme.surfaceContainerLow
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val subTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        lines.forEach { rawLine ->
            val trimmed = rawLine.trimStart()
            val indent = rawLine.length - trimmed.length
            val bulletContent = when {
                trimmed.startsWith("- ") -> trimmed.removePrefix("- ").trim()
                trimmed.startsWith("* ") -> trimmed.removePrefix("* ").trim()
                else -> null
            }
            when {
                trimmed.isBlank() -> Spacer(Modifier.height(2.dp))
                trimmed.startsWith("> ") -> {
                    val quoteText = trimmed.removePrefix("> ").trim()
                    Surface(
                        color = quoteBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(3.dp).height(18.dp).background(primary, CircleShape))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = formatNoteInline(quoteText, onSurface),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium, lineHeight = 20.sp),
                                color = onSurface,
                            )
                        }
                    }
                }
                trimmed.startsWith("## ") || trimmed.startsWith("### ") -> {
                    val heading = trimmed.removePrefix("### ").removePrefix("## ").trim()
                    Text(
                        text = formatNoteInline(heading, primary),
                        style = sectionStyle,
                        color = primary,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                    )
                }
                trimmed.startsWith("**") && trimmed.endsWith("**") -> {
                    Text(
                        text = trimmed.removeSurrounding("**").trim(),
                        style = sectionStyle,
                        color = primary,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                    )
                }
                bulletContent != null && indent >= 2 -> {
                    val extraStart = if (indent >= 4) 22.dp else 14.dp
                    Row(Modifier.fillMaxWidth().padding(start = extraStart, end = 6.dp), verticalAlignment = Alignment.Top) {
                        Box(
                            Modifier
                                .padding(top = 8.dp, end = 9.dp)
                                .size(5.dp)
                                .background(primary.copy(alpha = 0.72f), CircleShape),
                        )
                        Text(
                            text = formatNoteInline(bulletContent, onSurface),
                            style = subStyle,
                            color = subTextColor,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                bulletContent != null -> {
                    val isSectionLead = bulletContent.endsWith(":") && bulletContent.contains("**")
                    Surface(
                        color = if (isSectionLead) Color.Transparent else cardBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(
                                horizontal = if (isSectionLead) 2.dp else 12.dp,
                                vertical = if (isSectionLead) 4.dp else 10.dp,
                            ),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(
                                Modifier
                                    .padding(top = 8.dp, end = 10.dp)
                                    .size(if (isSectionLead) 7.dp else 6.dp)
                                    .background(primary, CircleShape),
                            )
                            Text(
                                text = formatNoteInline(bulletContent, onSurface),
                                style = if (isSectionLead) sectionStyle else baseStyle,
                                color = if (isSectionLead) primary else subTextColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                else -> {
                    Text(
                        text = formatNoteInline(trimmed, onSurface),
                        style = baseStyle,
                        color = subTextColor,
                    )
                }
            }
        }
    }
}

private fun formatNoteInline(text: String, accentColor: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val close = text.indexOf("**", i + 2)
                if (close > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = accentColor))
                    appendNoteInlinePlainCode(text.substring(i + 2, close), accentColor)
                    pop()
                    i = close + 2
                } else {
                    append("**")
                    i += 2
                }
            }
            text[i] == '`' -> {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Medium, color = accentColor))
                    append(text.substring(i + 1, close))
                    pop()
                    i = close + 1
                } else {
                    append('`')
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

private fun AnnotatedString.Builder.appendNoteInlinePlainCode(segment: String, accentColor: Color) {
    var i = 0
    while (i < segment.length) {
        if (segment[i] == '`') {
            val close = segment.indexOf('`', i + 1)
            if (close > i + 1) {
                pushStyle(SpanStyle(fontWeight = FontWeight.Medium, color = accentColor))
                append(segment.substring(i + 1, close))
                pop()
                i = close + 1
                continue
            }
        }
        append(segment[i])
        i++
    }
}

/** Shown once after an update: the notes of the version that is now installed, then those of the versions skipped, folded (ARC-03). */
@Composable
fun WhatsNewDialog(notes: List<ReleaseNote>, version: String, onDismiss: () -> Unit, onAll: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.92f).heightIn(min = 240.dp, max = 660.dp).testTag("whats-new"),
            shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.sheet),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlakAppIcon(size = 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.about_whats_new_title_format, version),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                    )
                    IconButton(onDismiss, modifier = Modifier.testTag("whats-new-close")) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.about_close))
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                SelectionContainer(Modifier.weight(1f, fill = false)) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ReleaseNoteBody(notes.first())
                        notes.drop(1).forEach { earlier ->
                            var open by remember(earlier.title) { mutableStateOf(false) }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    TextButton(
                                        onClick = { open = !open },
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(earlier.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
                                        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                                    }
                                    if (open) {
                                        Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                                            ReleaseNoteBody(earlier)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onAll) { Text(stringResource(R.string.about_about_flak), style = MaterialTheme.typography.labelLarge) }
                    FilledTonalButton(onDismiss) { Text(stringResource(R.string.about_got_it), style = MaterialTheme.typography.labelLarge) }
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
