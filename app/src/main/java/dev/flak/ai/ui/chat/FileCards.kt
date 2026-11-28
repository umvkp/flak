package dev.flak.ai.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.ui.components.FlakDropdownMenu
import dev.flak.ai.ui.components.FlakMenuItem
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * FILE-01: the files a reply's tools made — each a card with its name (from the chat's title or the model's file name, never
 * a path or an id), type and size; a tap opens it in an app, «Зберегти як…» writes it where the user picks (the system's
 * document picker: no storage permission), «Поділитися» hands it to the system share sheet. A copy the user saved does not
 * depend on FlaK's own file.
 */
@Composable
internal fun GeneratedFiles(files: List<FileRef>) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        files.forEach { f -> key(f.path) { ActionableFileCard(f, tag = "generated-file") } }
    }
}

@Composable
internal fun ActionableFileCard(
    f: FileRef,
    tag: String,
    modifier: Modifier = Modifier,
    scope: kotlinx.coroutines.CoroutineScope = rememberCoroutineScope(),
) {
    val context = LocalContext.current
    val notices = dev.flak.ai.ui.components.LocalNotices.current
    val openWith = stringResource(R.string.chat_file_open_with)
    val unavailable = stringResource(R.string.lib_file_unavailable)
    val noApp = stringResource(R.string.chat_file_no_app)
    val exportInfo = remember(f.path, f.originalPath, f.name, f.mime) {
        val original = File(f.originalPath).takeIf { f.originalPath.isNotBlank() && it.isFile }
        val file = original ?: File(f.path)
        val mime = if (original != null) f.mime.ifBlank { "application/octet-stream" } else "text/plain"
        val name = if (original != null) f.name else f.name.substringBeforeLast('.') + ".txt"
        Triple(file, mime, name)
    }
    val (sourceFile, exportMime, exportName) = exportInfo
    val saved = stringResource(R.string.file_saved, exportName)
    val failed = stringResource(R.string.file_save_failed)
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(exportMime)) { uri ->
        // Cancelling the picker is no failure: nothing happens.
        if (uri != null) scope.launch {
            val ok = runCatching {
                val target = sourceFile.takeIf { it.isFile } ?: error("missing")
                val source = dev.flak.ai.domain.privacy.ExportGate.prepare(context, target, exportName, save = true)
                if (source == null) {
                    // Declined to save a file that could not be cleaned: the empty document the picker made goes.
                    withContext(Dispatchers.IO) { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) } }
                    return@launch
                }
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> source.inputStream().use { it.copyTo(out) } } }
            }.isSuccess
            val msg = if (ok) saved else failed
            if (notices != null) notices.post(msg, tone = if (ok) dev.flak.ai.data.Notices.Tone.SUCCESS else dev.flak.ai.data.Notices.Tone.ERROR)
            else android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val share = {
        scope.launch {
            runCatching {
                val shared = withContext(Dispatchers.IO) {
                    val source = sourceFile.takeIf { it.isFile } ?: error("missing")
                    // Under the name the user knows; the grant covers this copy only, never FlaK's media folder.
                    val safeName = dev.flak.ai.domain.files.FileNames.clean(File(exportName).name).ifBlank { "export" }
                    val dir = File(context.cacheDir, "exports/share/${dev.flak.ai.data.uid()}")
                    File(dir, safeName).apply {
                        require(canonicalFile.parentFile == dir.canonicalFile) { "Invalid share name" }
                        parentFile!!.mkdirs()
                        source.copyTo(this, overwrite = true)
                    }
                }
                dev.flak.ai.ui.components.shareFile(context, shared, exportMime)
            }.onFailure {
                if (notices != null) notices.error(unavailable)
                else android.widget.Toast.makeText(context, unavailable, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        Unit
    }
    var menu by remember { mutableStateOf(false) }
    Box {
        FileCard(f, modifier.testTag(tag), onOpen = { openAttachedFile(context, f, openWith, unavailable, noApp, scope = scope, notices = notices) }, onMenu = { menu = true })
        FlakDropdownMenu(menu, { menu = false }) {
            FlakMenuItem(stringResource(R.string.file_card_save), {
                menu = false
                runCatching { saveAs.launch(exportName) }.onFailure {
                    if (notices != null) notices.error(failed)
                    else android.widget.Toast.makeText(context, failed, android.widget.Toast.LENGTH_SHORT).show()
                }
            }, Icons.Outlined.SaveAlt)
            FlakMenuItem(stringResource(R.string.file_card_share), { menu = false; share() }, Icons.Outlined.Share)
        }
    }
}

/**
 * One file as ChatGPT draws it (the user, 2026-10-26: «бачиш бульбашку з файлом зараз зроби так само»): a pill with a thin
 * border, the format's icon, the name and a chevron; a tap opens the file, a long press or menu button opens its actions. Both themes take
 * the theme's own surface and outline; only the icon has the format's colour.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileCard(f: FileRef, modifier: Modifier = Modifier, onOpen: () -> Unit, onMenu: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(percent = 50)
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth().widthIn(max = 420.dp).clip(shape)
            .combinedClickable(onClickLabel = stringResource(R.string.file_card_open), onLongClick = onMenu, onClick = onOpen)) {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 18.dp, end = if (onMenu != null) 6.dp else 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            FileTypeIcon(f.iconType(), f.mime)
            Spacer(Modifier.width(14.dp))
            Text(f.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onMenu != null) {
                IconButton(onClick = onMenu, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("file-menu-button")) {
                    Icon(Icons.Outlined.MoreVert, stringResource(R.string.chat_message_actions), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** What the icon names: the file's own extension (any length), else the card's type. */
internal fun FileRef.iconType(): String? =
    name.substringAfterLast('.', "").takeIf { it.isNotBlank() && it.length <= 10 && it.all(Char::isLetterOrDigit) } ?: typeLabel()
