package dev.flak.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import dev.flak.ai.ui.theme.Tokens
import dev.flak.ai.data.Notices
import dev.flak.ai.ui.theme.LocalThemeSemanticColors
import dev.flak.ai.ui.theme.ThemeSemanticColors
import dev.flak.ai.R

/** Entry point shared by chat, settings and media without a second toast implementation. */
val LocalNotices = staticCompositionLocalOf<Notices?> { null }

data class NoticePalette(val container: Color, val title: Color, val secondary: Color,
    val icon: Color, val action: Color, val disabledAction: Color, val border: Color)

private fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

/** All notice text/accent colors are resolved against the same neutral themed surface. */
fun noticePalette(colors: ColorScheme, semantic: ThemeSemanticColors, tone: Notices.Tone): NoticePalette {
    val container = colors.surfaceContainerHigh
    // A colour short of 4.5:1 is drawn lighter (or darker) toward the text colour, so it keeps its hue: Blue's #3E6AF5 is 3.6:1
    // on the notice and turned plain white before.
    fun readable(preferred: Color): Color {
        if (contrast(preferred, container) >= 4.5f) return preferred
        val text = if (contrast(colors.onSurface, container) >= 4.5f) colors.onSurface
            else if (contrast(Color.Black, container) > contrast(Color.White, container)) Color.Black else Color.White
        return (1..9).map { androidx.compose.ui.graphics.lerp(preferred, text, it / 10f) }
            .firstOrNull { contrast(it, container) >= 4.5f } ?: text
    }
    val accent = when (tone) {
        Notices.Tone.INFO -> colors.primary
        Notices.Tone.SUCCESS -> semantic.success
        Notices.Tone.WARNING -> semantic.warning
        Notices.Tone.ERROR -> colors.error
    }
    val foreground = readable(colors.onSurface)
    val secondary = readable(colors.onSurfaceVariant)
    val readableAccent = readable(accent)
    return NoticePalette(container, foreground, secondary, readableAccent, readableAccent, secondary,
        readableAccent.copy(alpha = 0.55f))
}

/** The only transient notice presentation. Details never crowd the two-line summary. */
@Composable
fun FlakNotice(
    notice: Notices.Notice,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = noticePalette(MaterialTheme.colorScheme, LocalThemeSemanticColors.current, notice.tone)
    val badgeIcon = when {
        notice.icon == Notices.Icon.IMAGE -> Icons.Outlined.Image
        notice.tone == Notices.Tone.SUCCESS -> Icons.Filled.CheckCircle
        notice.tone == Notices.Tone.WARNING -> Icons.Outlined.WarningAmber
        notice.tone == Notices.Tone.ERROR -> Icons.Outlined.ErrorOutline
        else -> Icons.Outlined.Info
    }
    var showDetails by remember(notice.id) { mutableStateOf(false) }
    Surface(
        modifier = modifier.clip(RoundedCornerShape(Tokens.Radius.xl)),
        color = palette.container,
        contentColor = palette.title,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
    ) {
        // One dense row for every notice: icon · text · inline actions · close. «Деталі» used to take a
        // second row of 40dp text buttons under the text, and a one-line «Connected · 602 моделей» stood
        // as tall as a card (Pixel 10, 2026-10-11). The text also opens the details.
        Row(Modifier.padding(start = 10.dp, end = 4.dp).heightIn(min = 40.dp).testTag("flak-notice"), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(palette.icon.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(badgeIcon, null, Modifier.size(14.dp), tint = palette.icon)
            }
            Text(notice.text,
                Modifier.padding(start = 8.dp, top = 6.dp, bottom = 6.dp).weight(1f)
                    .then(if (notice.details.isNotBlank()) Modifier.clickable { showDetails = true } else Modifier),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = palette.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (notice.details.isNotBlank()) NoticeAction(stringResource(R.string.chat_details), palette.action) { showDetails = true }
            if (notice.actionLabel != null && onAction != null) NoticeAction(notice.actionLabel, palette.action, onAction)
            if (onDismiss != null) IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Close, stringResource(R.string.image_close), Modifier.size(14.dp), tint = palette.secondary)
            }
        }
    }
    if (showDetails) AlertDialog(onDismissRequest = { showDetails = false }, title = { Text(notice.text) },
        text = { Text(notice.details, Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
            color = MaterialTheme.colorScheme.onSurface) },
        confirmButton = { TextButton(onClick = { showDetails = false }) { Text(stringResource(R.string.chat_close)) } })
}

/** An inline text action of a notice, in the row with its text. */
@Composable
private fun NoticeAction(label: String, color: Color, onClick: () -> Unit) =
    Text(label,
        Modifier.clip(RoundedCornerShape(Tokens.Radius.sm)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
