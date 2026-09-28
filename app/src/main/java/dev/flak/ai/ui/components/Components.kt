@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.uid
import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.OfficeDocumentParser
import dev.flak.ai.domain.readBounded
import dev.flak.ai.ui.theme.Brand
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.uiPalette
import dev.flak.ai.ui.theme.UiRadius
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** FlaK mark: a static rounded glyph; loading feedback belongs to its own content surface. */
@Composable
fun FlakMark(modifier: Modifier = Modifier, size: Dp = 28.dp) {
    val ink = MaterialTheme.colorScheme.surface
    Canvas(modifier.size(size).semantics { contentDescription = "FlaK" }) {
        val s = this.size.minDimension
        drawCircle(Brush.sweepGradient(Brand.gradient + Brand.gradient.first()), radius = s / 2f)
        drawCircle(ink, radius = s / 2f - s * 0.09f)
        val body = s * 0.62f
        val topLeft = Offset((s - body) / 2f, (s - body) / 2f + s * 0.02f)
        drawRoundRect(
            Brush.linearGradient(listOf(Brand.Cyan, Brand.Emerald), topLeft, topLeft + Offset(body, body)),
            topLeft,
            Size(body, body),
            androidx.compose.ui.geometry.CornerRadius(body * 0.42f),
        )
        val eye = Size(body * 0.14f, body * 0.26f)
        listOf(0.33f, 0.58f).forEach { x ->
            drawRoundRect(
                ink,
                Offset(topLeft.x + body * x, topLeft.y + body * 0.34f),
                eye,
                androidx.compose.ui.geometry.CornerRadius(eye.width),
            )
        }
    }
}

/** Status text with a moving highlight, used for "Thinking…" and connection states. */
@Composable
fun ShimmerText(text: String, style: TextStyle = MaterialTheme.typography.bodyMedium, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val base = MaterialTheme.colorScheme.onSurfaceVariant
    val highlight = MaterialTheme.colorScheme.primary
    val x =
        if (motion.reduced) 0.5f
        else rememberInfiniteTransition(label = "shimmer").animateFloat(-0.3f, 1.3f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "x").value
    Text(
        text,
        modifier,
        style =
            style.copy(
                brush =
                    Brush.horizontalGradient(
                        0f to base,
                        (x - 0.15f).coerceIn(0f, 1f) to base,
                        x.coerceIn(0f, 1f) to highlight,
                        (x + 0.15f).coerceIn(0f, 1f) to base,
                        1f to base,
                    )
            ),
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun Badge(text: String, color: Color = MaterialTheme.colorScheme.secondaryContainer, content: Color = MaterialTheme.colorScheme.onSecondaryContainer) {
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).background(color).padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = content, maxLines = 1)
    }
}

@Composable
fun ColorDot(color: Color, size: Dp = 10.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

@Composable
fun ScreenTopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}, subtitle: String? = null, onSubtitleClick: (() -> Unit)? = null, subtitleClickLabel: String? = null) {
    TopAppBar(
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // One line in a fixed-height bar: cut with an ellipsis (never silently clipped); when
                // the screen offers it, a tap shows the full value.
                if (subtitle != null)
                    Text(
                        subtitle,
                        if (onSubtitleClick != null) Modifier.clickable(onClickLabel = subtitleClickLabel, onClick = onSubtitleClick).testTag("screen-subtitle") else Modifier.testTag("screen-subtitle"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
        },
        navigationIcon = {
            if (onBack != null) {
                Surface(onClick = onBack, shape = CircleShape, color = uiPalette.surfaceSecondary, modifier = Modifier.padding(start = 8.dp).size(48.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(UiGlyphs.back, "Назад", Modifier.size(23.dp)) }
                }
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
    )
}

/** One sheet surface, handle and scrim across navigation, settings and chat. */
@Composable
fun FlakBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = UiRadius.sheet,
        containerColor = uiPalette.backgroundSecondary,
        scrimColor = Color.Black.copy(alpha = 0.62f),
        dragHandle = { BottomSheetDefaults.DragHandle(color = uiPalette.iconSecondary) },
        content = content,
    )
}

@Composable
fun EditTextDialog(title: String, initial: String = "", label: String = "", singleLine: Boolean = true, dismiss: () -> Unit, save: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value,
                { value = it },
                label = if (label.isNotBlank()) ({ Text(label) }) else null,
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 3,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton({ save(value.trim()) }, enabled = value.isNotBlank()) { Text("Зберегти") } },
        dismissButton = { TextButton(dismiss) { Text("Скасувати") } },
    )
}

/**
 * "Import from a file" for any instructions/prompt text field the user otherwise types by hand
 * (Character/Agent/Project/chat instructions): picks TXT/MD/PDF/DOCX/XLSX/PPTX, extracts text with
 * the same safe extractor already used for character reference files, then always opens an
 * editable preview — titled with the file name — before anything is written, so an import can
 * never be silently confused with ordinary knowledge attachment (a separate reference row; this
 * only ever fills the one text field the caller owns). Returns a function that opens the picker;
 * wire it to a button.
 */
@Composable
fun rememberInstructionFileImporter(onImported: (text: String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<Pair<String, String>?>(null) } // fileName to extracted text
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                try {
                    val (name, text) =
                        withContext(Dispatchers.IO) {
                            val displayName =
                                context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                    if (i >= 0 && c.moveToFirst()) c.getString(i) else null
                                } ?: uri.lastPathSegment.orEmpty().ifBlank { "файл" }
                            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_ATTACHMENT_FILE_BYTES) } ?: error("Не вдалося прочитати файл")
                            displayName to OfficeDocumentParser(context).parse(displayName, bytes)
                        }
                    if (text.isBlank()) errorMessage = "Файл «$name» порожній"
                    else preview = name to text
                } catch (e: Exception) {
                    errorMessage = "Не вдалося прочитати файл: ${e.message}"
                }
            }
        }
    preview?.let { (name, text) ->
        EditTextDialog(title = "Імпортовано з «$name»", initial = text, label = "Перевірте й відредагуйте перед збереженням", singleLine = false, dismiss = { preview = null }) {
            onImported(it)
            preview = null
        }
    }
    errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text("Не вдалося імпортувати") },
            text = { Text(message) },
            confirmButton = { TextButton({ errorMessage = null }) { Text("OK") } },
        )
    }
    return {
        launcher.launch(arrayOf("text/plain", "text/markdown", "application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation"))
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String = "Видалити", dismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton({
                onConfirm()
                dismiss()
            }) {
                Text(confirm, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(dismiss) { Text("Скасувати") } },
    )
}

@Composable
fun EmptyState(title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        FlakMark(size = 48.dp)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

fun copyToClipboard(context: Context, text: String, label: String = "FlaK") {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
}

/** Copies the stored image URI rather than its private filesystem path. */
fun copyImageFile(context: Context, value: String) {
    val file = File(value.substringAfter('|'))
    if (!file.isFile) return
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .setPrimaryClip(ClipData.newUri(context.contentResolver, "FlaK image", uri))
}

/** Shares text as a file (Markdown/JSON) through the system sheet. */
fun shareText(context: Context, text: String, fileName: String? = null, onError: (String) -> Unit = {}) {
    kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
        try {
            val isJson = runCatching { org.json.JSONObject(text) }.isSuccess
            val name = fileName ?: "${uid()}.${if (isJson) "json" else "md"}"
            val file = File(context.cacheDir, "exports/$name").apply {
                parentFile!!.mkdirs()
                writeText(text)
            }
            shareFile(context, file, if (isJson) "application/json" else "text/markdown")
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { onError(e.message ?: "Export failed") }
        }
    }
}

/** Real format of stored image bytes (providers sometimes label WebP/JPEG as PNG). */
fun sniffImageMime(file: File, declared: String? = null): String {
    val head = ByteArray(12)
    val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
    return when {
        n >= 8 && head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte() && head[2] == 'N'.code.toByte() -> "image/png"
        n >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte() -> "image/jpeg"
        n >= 12 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        n >= 6 && String(head, 0, 3, Charsets.US_ASCII) == "GIF" -> "image/gif"
        else -> declared?.takeIf { it.startsWith("image/") } ?: "image/png"
    }
}

fun extensionFor(mime: String) =
    when (mime) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/svg+xml" -> "svg"
        else -> "png"
    }

/**
 * Writes the ORIGINAL image bytes (never a preview, never re-encoded) into Pictures/FlaK through
 * MediaStore: pending insert → copy → finalize. Returns the content URI only after the item is
 * finalized; on any failure the partial entry is removed and the exception propagates.
 */
suspend fun saveImageToGallery(context: Context, file: File, declaredMime: String? = null): android.net.Uri =
    withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0) { "Файл зображення відсутній або порожній" }
        val mime = sniffImageMime(file, declaredMime)
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss"))
        val values =
            android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "FlaK_${stamp}.${extensionFor(mime)}")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/FlaK")
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
            }
        val resolver = context.contentResolver
        val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore недоступний")
        try {
            val written = (resolver.openOutputStream(uri) ?: error("Не вдалося відкрити файл у галереї")).use { out -> file.inputStream().use { it.copyTo(out) } }
            require(written == file.length()) { "Записано не повністю" }
            values.clear()
            values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
            require(resolver.update(uri, values, null, null) == 1) { "MediaStore не завершив запис" }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        uri
    }

/** Shares a stored image ("mime|path") with the system sheet. */
fun shareImageFile(context: Context, value: String) {
    val file = File(value.substringAfter('|'))
    if (!file.isFile) return
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    context.startActivity(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType(sniffImageMime(file, value.substringBefore('|'))).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Поділитися")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

suspend fun shareFile(context: Context, file: File, mime: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    withContext(Dispatchers.Main) {
        context.startActivity(
            Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "Поділитися",
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

fun shareMessage(context: Context, text: String) {
    context.startActivity(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Поділитися").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

fun formatTokens(n: Int): String =
    when {
        n >= 1_000_000 -> "${"%.1f".format(n / 1_000_000.0).removeSuffix(".0")}M"
        n >= 1000 -> "${n / 1000}K"
        else -> n.toString()
    }

fun formatPrice(perToken: Double?): String? =
    perToken?.let {
        val m = it * 1_000_000
        when {
            m == 0.0 -> "0"
            m < 0.01 -> "%.4f".format(m)
            m < 1 -> "%.3f".format(m).trimEnd('0').trimEnd('.')
            else -> "%.2f".format(m).trimEnd('0').trimEnd('.')
        }
    }

/**
 * Standard sentence-mode text entry (auto-capitalize after ".", autocorrect) for ordinary
 * free-form chat/prompt text fields — [androidx.compose.foundation.text.KeyboardOptions]'s own
 * default has `capitalization = None`, which makes the IME behave unlike every other text app.
 */
val ChatTextKeyboardOptions =
    androidx.compose.foundation.text.KeyboardOptions(
        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
        autoCorrectEnabled = true,
    )

/**
 * One consistent way to end text entry: clears focus and hides the soft keyboard. Used after
 * Save/Apply, on IME Done, on navigation and when tapping outside a field.
 */
@androidx.compose.runtime.Composable
fun rememberDismissKeyboard(): () -> Unit {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    return androidx.compose.runtime.remember(focus, keyboard) {
        {
            focus.clearFocus(force = true)
            keyboard?.hide()
        }
    }
}
