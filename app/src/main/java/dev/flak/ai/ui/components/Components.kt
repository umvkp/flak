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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.uid
import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.OfficeDocumentParser
import dev.flak.ai.domain.readBounded
import dev.flak.ai.ui.theme.ClearIconColor
import dev.flak.ai.ui.theme.Tokens
import dev.flak.ai.ui.theme.themedIcon
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Width to height of FlaK's mark and of its wordmark (tools/brand.py). */
const val FLAK_MARK_RATIO = 457f / 931f
const val FLAK_WORDMARK_RATIO = 278.4f / 48f

/**
 * FlaK's rune mark (tools/brand.py, the user's approved identity of 2026-10-23), [size] tall, in [color]: by default the
 * text colour of the theme it stands in, so black on a light theme, white on a dark one, and never lost on the surface.
 * [decorative] next to the wordmark or the app's name, which already say it (TalkBack would read «FlaK» twice).
 */
@Composable
fun FlakMark(modifier: Modifier = Modifier, size: Dp = 28.dp, color: Color = MaterialTheme.colorScheme.onSurface, decorative: Boolean = false) {
    androidx.compose.foundation.Image(
        androidx.compose.ui.res.painterResource(R.drawable.ic_flak_mark), if (decorative) null else stringResource(R.string.components_flak),
        modifier.height(size).aspectRatio(FLAK_MARK_RATIO), colorFilter = ColorFilter.tint(color),
    )
}

/** The FLAK wordmark, [height] being its cap height, in the theme's text colour like [FlakMark]. */
@Composable
fun FlakWordmark(modifier: Modifier = Modifier, height: Dp = 12.dp, color: Color = MaterialTheme.colorScheme.onSurface) {
    androidx.compose.foundation.Image(
        androidx.compose.ui.res.painterResource(R.drawable.ic_flak_wordmark), stringResource(R.string.app_name),
        modifier.height(height).aspectRatio(FLAK_WORDMARK_RATIO), colorFilter = ColorFilter.tint(color),
    )
}

/**
 * The app icon as a tile, as the launcher shows it: black with the white mark on a dark theme, white with the black mark
 * on a light one, its edge drawn so a tile of the surface's own tone still stands apart.
 */
@Composable
fun FlakAppIcon(modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val dark = dev.flak.ai.ui.theme.LocalDarkTheme.current
    val shape = RoundedCornerShape(size * 0.22f)
    Box(
        modifier.size(size).clip(shape).background(if (dark) Color(0xFF0A0A0A) else Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        contentAlignment = Alignment.Center,
    ) {
        // The mark fills the tile as the adaptive icon's 59 of 72 visible dp, a hair right of centre like the icon.
        FlakMark(Modifier.offset(x = size / 72), size = size * 0.82f, color = if (dark) Color.White else Color(0xFF0A0A0A), decorative = true)
    }
}

/** Quiet, fixed status text. It never flashes or changes the width of its row. */
@Composable
fun ShimmerText(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium) {
    Text(text, modifier, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Where text and compact controls (chips, buttons, radio buttons, sliders) start in a list-style
 * screen: the same 16dp as a ListItem's text. Full-width surfaces (cards, text fields, segmented
 * rows) keep the list edge; their own padding puts their text on this line too, so every row,
 * label, hint and control of a screen shares one left edge.
 */
val ListTextInset = 16.dp

fun Modifier.listTextInset(): Modifier = padding(horizontal = ListTextInset)

/** The one on/off row of list-style screens: title, optional description, switch at the end. */
@Composable
fun FlakSwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    androidx.compose.material3.ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { androidx.compose.material3.Switch(checked, null, enabled = enabled) },
        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    )
}

/** The one group label of list-style screens. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = ListTextInset, end = ListTextInset, top = 20.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * What a badge says, as one pair of the theme: its background and its text never come apart. A badge took
 * its background from the caller and kept the secondary text colour, so a tertiary or primary badge drew
 * one pair's text on another pair's container (light text on a light container in some themes).
 */
enum class BadgeTone { NEUTRAL, ACCENT, POSITIVE, ERROR, MUTED }

/** Background and text of [tone] in the current theme; the text is kept readable on it ([readableContent]). */
@Composable
fun BadgeTone.colors(): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    val (background, text) = when (this) {
        BadgeTone.NEUTRAL -> scheme.secondaryContainer to scheme.onSecondaryContainer
        BadgeTone.ACCENT -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        BadgeTone.POSITIVE -> scheme.primaryContainer to scheme.onPrimaryContainer
        BadgeTone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
        BadgeTone.MUTED -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
    return background to dev.flak.ai.ui.theme.readableContent(text, background)
}

/** One line of a badge's height: every badge of a row has the same height, emoji and stars included. */
val BadgeHeight = 22.dp

@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun Badge(text: String, tone: BadgeTone = BadgeTone.NEUTRAL, modifier: Modifier = Modifier) {
    val (background, content) = tone.colors()
    Box(
        modifier.heightIn(min = BadgeHeight).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.micro))
            .background(background).padding(horizontal = dev.flak.ai.ui.theme.Tokens.Spacing.sm, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Badges that wrap onto the next line instead of running off the edge (a scrolled row hid the last ones). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BadgeRow(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(dev.flak.ai.ui.theme.Tokens.Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(dev.flak.ai.ui.theme.Tokens.Spacing.xs), content = content)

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
        navigationIcon = { if (onBack != null) IconButton(onBack) { Icon(themedIcon("back", Icons.AutoMirrored.Filled.ArrowBack), stringResource(R.string.common_back)) } },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
    )
}

/** Keeps the current sheet API with the historical Material 3 FlaK appearance. */
@Composable
fun FlakBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    // Every sheet opens to its content's height at once (capped by the screen): half-open sheets hid
    // their lower part, «Новий персонаж» its last template and «Створити» (Pixel 10, 2026-10-11), and
    // about half the sheets already skipped the partial state. One behaviour for all.
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    sheetGesturesEnabled: Boolean = true,
    properties: ModalBottomSheetProperties = ModalBottomSheetDefaults.properties,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Material pre-consumes the top content inset using the animated sheet offset. If that
    // inset also changes the measured content height, height -> expanded anchor -> offset ->
    // inset forms a feedback loop (especially a capped scroll viewport / IME resize).
    // Apply the top safe area once, outside that offset-dependent content measurement.
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        sheetState = sheetState,
        sheetGesturesEnabled = sheetGesturesEnabled,
        properties = properties,
        // One sheet surface app-wide (see FlakMenus.kt): the same container tone, no tonal tint.
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        contentWindowInsets = { WindowInsets.systemBars.only(WindowInsetsSides.Bottom) },
    ) {
        // The sheet is the settings card tone itself: its groups sit one tone higher so their cards show.
        androidx.compose.runtime.CompositionLocalProvider(LocalSettingsCardColor provides MaterialTheme.colorScheme.surfaceContainerHigh) { content() }
    }
}

@Composable
fun EditTextDialog(title: String, initial: String = "", label: String = "", singleLine: Boolean = true, note: String = "", dismiss: () -> Unit, save: (String) -> Unit) {
    // CVM-12: the text typed so far survives a rotation.
    var value by androidx.compose.runtime.saveable.rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value,
                    { value = it },
                    label = if (label.isNotBlank()) ({ Text(label) }) else null,
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (note.isNotBlank()) Text(note, Modifier.padding(top = 8.dp).testTag("edit-dialog-note"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ save(value.trim()) }, enabled = value.isNotBlank()) { Text(stringResource(R.string.common_save)) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.common_cancel)) } },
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
                                } ?: uri.lastPathSegment.orEmpty().ifBlank { AppLanguageSettings.text(context, R.string.common_file_fallback_name) }
                            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_ATTACHMENT_FILE_BYTES) } ?: error(AppLanguageSettings.text(context, R.string.common_file_read_failed))
                            displayName to OfficeDocumentParser(context).parse(displayName, bytes)
                        }
                    if (text.isBlank()) errorMessage = AppLanguageSettings.text(context, R.string.common_file_empty, name)
                    else preview = name to text
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errorMessage = AppLanguageSettings.text(context, R.string.common_file_read_failed_reason, e.message.orEmpty())
                }
            }
        }
    preview?.let { (name, text) ->
        // Preview title: "Імпортовано з «<file>»" (R.string.common_imported_from) — the source file name is always shown.
        EditTextDialog(title = stringResource(R.string.common_imported_from, name), initial = text, label = stringResource(R.string.common_review_before_save), singleLine = false, dismiss = { preview = null }) {
            onImported(it)
            preview = null
        }
    }
    errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text(stringResource(R.string.common_import_failed)) },
            text = { Text(message) },
            confirmButton = { TextButton({ errorMessage = null }) { Text(stringResource(R.string.common_ok)) } },
        )
    }
    return {
        launcher.launch(arrayOf("text/plain", "text/markdown", "application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation"))
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String = stringResource(R.string.common_delete), dismiss: () -> Unit, onConfirm: () -> Unit) {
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
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
fun EmptyState(title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(Tokens.Spacing.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
        FlakMark(size = 48.dp, color = MaterialTheme.colorScheme.onSurfaceVariant, decorative = true)
        Spacer(Modifier.height(Tokens.Spacing.lg))
        Text(
            title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(Tokens.Spacing.xs))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.padding(horizontal = Tokens.Spacing.lg),
        )
        if (action != null) {
            Spacer(Modifier.height(Tokens.Spacing.lg))
            action()
        }
    }
}

/** Shared accessible search field (pill shape, >= 48dp touch height, optional submit action & test tag). */
@Composable
fun FlakSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    clearContentDescription: String = stringResource(R.string.search_clear),
    fieldTestTag: String? = null,
    onSubmit: (() -> Unit)? = null,
) {
    val fieldModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = Tokens.Sizes.touchMin)
        .let { if (fieldTestTag != null) it.testTag(fieldTestTag) else it }
    Box(modifier) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = fieldModifier,
            placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(themedIcon("search", Icons.Outlined.Search), null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton({ onQueryChange("") }, Modifier.sizeIn(minWidth = Tokens.Sizes.touchMin, minHeight = Tokens.Sizes.touchMin)) {
                        Icon(Icons.Outlined.Close, clearContentDescription, tint = ClearIconColor)
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Search else ImeAction.Done),
            keyboardActions = if (onSubmit != null) KeyboardActions(onSearch = { onSubmit() }) else KeyboardActions.Default,
        )
    }
}

fun copyToClipboard(context: Context, text: String, label: String) {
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

private val sharedShareIoScope by lazy { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO) }
private val sharedShareMainScope by lazy { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate) }

/** Shares text as a file (Markdown/JSON) through the system sheet. */
fun shareText(context: Context, text: String, fileName: String? = null, scope: kotlinx.coroutines.CoroutineScope = sharedShareIoScope, onError: (String) -> Unit = {}) {
    scope.launch(Dispatchers.IO) {
        try {
            val isJson = runCatching { org.json.JSONObject(text) }.isSuccess
            val fallbackName = "${uid()}.${if (isJson) "json" else "md"}"
            val rawName = fileName ?: fallbackName
            val safeName = dev.flak.ai.domain.files.FileNames.clean(File(rawName).name).ifBlank { fallbackName }
            val dir = File(context.cacheDir, "exports")
            val file = File(dir, safeName).apply {
                require(canonicalFile.parentFile == dir.canonicalFile) { "Invalid export name" }
                parentFile!!.mkdirs()
                writeText(text)
            }
            shareFile(context, file, if (isJson) "application/json" else "text/markdown")
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { onError(e.message ?: AppLanguageSettings.text(context, R.string.common_export_failed)) }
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
 * Writes the image's bytes (never a preview, never re-encoded) into Pictures/FlaK through MediaStore: pending insert → copy →
 * finalize. Returns the content URI only after the item is finalized; on any failure the partial entry is removed and the exception
 * propagates. The copy passes [ExportGate] first (the user, 2026-11-11: «метадані мають чиститися і при отриманні і збереженні
 * фото»): its pixels as they are, its metadata gone; one that cannot be cleaned is saved only on the user's word ([ExportDeclined]).
 */
suspend fun saveImageToGallery(context: Context, original: File, declaredMime: String? = null): android.net.Uri {
    require(original.isFile && original.length() > 0) { AppLanguageSettings.text(context, R.string.common_image_file_missing) }
    val file = dev.flak.ai.domain.privacy.ExportGate.prepare(context, original, save = true) ?: throw dev.flak.ai.domain.privacy.ExportDeclined()
    return try { withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0) { AppLanguageSettings.text(context, R.string.common_image_file_missing) }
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
        val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error(AppLanguageSettings.text(context, R.string.common_mediastore_unavailable))
        try {
            val written = (resolver.openOutputStream(uri) ?: error(AppLanguageSettings.text(context, R.string.common_gallery_open_failed))).use { out -> file.inputStream().use { it.copyTo(out) } }
            require(written == file.length()) { AppLanguageSettings.text(context, R.string.common_write_incomplete) }
            values.clear()
            values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
            require(resolver.update(uri, values, null, null) == 1) { AppLanguageSettings.text(context, R.string.common_mediastore_incomplete) }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        uri
    } } finally { if (file != original) runCatching { file.parentFile?.deleteRecursively() } }
}

/** Shares a stored image ("mime|path") with the system sheet, through [shareFile]'s metadata gate. */
fun shareImageFile(context: Context, value: String, scope: kotlinx.coroutines.CoroutineScope = sharedShareMainScope) {
    val file = File(value.substringAfter('|'))
    scope.launch {
        val ready = withContext(Dispatchers.IO) {
            if (!file.isFile) null else file to sniffImageMime(file, value.substringBefore('|'))
        } ?: return@launch
        runCatching { shareFile(context, ready.first, ready.second) }
    }
}

/**
 * Every file FlaK hands to the share sheet goes through [dev.flak.ai.domain.privacy.ExportGate]: a cleaned copy when
 * «Очищати експортовані файли» is on, nothing when the user declined to share a file that could not be cleaned.
 */
suspend fun shareFile(context: Context, original: File, mime: String) {
    val file = dev.flak.ai.domain.privacy.ExportGate.prepare(context, original) ?: return
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    withContext(Dispatchers.Main) {
        context.startActivity(
            Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    AppLanguageSettings.text(context, R.string.common_share),
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** Plays a local video in the system player, the same way the chat's full-screen video button does. */
fun openVideo(context: Context, file: File, mime: String = "video/mp4"): Boolean {
    return runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifBlank { "video/mp4" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
}

fun shareMessage(context: Context, text: String) {
    context.startActivity(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), AppLanguageSettings.text(context, R.string.common_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

fun formatTokens(n: Int): String = formatTokens(n.toLong())

fun formatTokens(n: Long): String =
    when {
        n >= 1_000_000L -> "${"%.1f".format(n / 1_000_000.0).removeSuffix(".0")}M"
        n >= 1_000L -> "${n / 1_000L}K"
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
