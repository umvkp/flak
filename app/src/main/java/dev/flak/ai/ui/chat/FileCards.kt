package dev.flak.ai.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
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
        files.forEach { f -> key(f.path) { GeneratedFileCard(f) } }
    }
}

@Composable
private fun GeneratedFileCard(f: FileRef) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openWith = stringResource(R.string.chat_file_open_with)
    val unavailable = stringResource(R.string.lib_file_unavailable)
    val noApp = stringResource(R.string.chat_file_no_app)
    val saved = stringResource(R.string.file_saved, f.name)
    val failed = stringResource(R.string.file_save_failed)
    val mime = f.mime.ifBlank { "application/octet-stream" }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        // Cancelling the picker is no failure: nothing happens.
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val source = File(f.path)
                    require(source.isFile)
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> source.inputStream().use { it.copyTo(out) } }
                }.isSuccess
            }
            android.widget.Toast.makeText(context, if (ok) saved else failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail)
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.testTag("generated-file").widthIn(max = 340.dp).clip(shape)
            .clickable(onClickLabel = stringResource(R.string.file_card_open)) { openAttachedFile(context, f, openWith, unavailable, noApp) }) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val type = f.typeLabel()
            Icon(when (type) { "PDF" -> Icons.Outlined.PictureAsPdf; "XLSX", "CSV", "TSV" -> Icons.Outlined.TableChart; else -> Icons.Outlined.Description },
                null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                f.displayLabel().takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            IconButton({ runCatching { saveAs.launch(f.name) }.onFailure { android.widget.Toast.makeText(context, failed, android.widget.Toast.LENGTH_SHORT).show() } }) {
                Icon(Icons.Outlined.SaveAlt, stringResource(R.string.file_card_save))
            }
            IconButton({
                scope.launch {
                    runCatching {
                        val shared = withContext(Dispatchers.IO) {
                            val source = File(f.path)
                            require(source.isFile)
                            // Under the name the user knows; the grant covers this copy only, never FlaK's media folder.
                            File(context.cacheDir, "exports/share/${dev.flak.ai.data.uid()}/${f.name}").apply { parentFile!!.mkdirs(); source.copyTo(this, overwrite = true) }
                        }
                        dev.flak.ai.ui.components.shareFile(context, shared, mime)
                    }.onFailure { android.widget.Toast.makeText(context, unavailable, android.widget.Toast.LENGTH_SHORT).show() }
                }
            }) { Icon(Icons.Outlined.Share, stringResource(R.string.file_card_share)) }
        }
    }
}
