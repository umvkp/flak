package dev.flak.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.outlined.Check

/**
 * FlaK menu design system: every popup/dropdown menu, bottom-sheet list and action row uses these
 * tokens and components, so the same function looks and behaves the same everywhere.
 *
 * - One container: rounded 16dp popup / 28dp sheet, surfaceContainer tones, no tonal tint.
 * - One row: 48dp minimum height (sheet rows 56dp with a subtitle), 16dp side padding, 20dp icon.
 * - Hierarchy: optional section label, then rows; destructive rows last, after a divider, in error.
 * - The current choice is visible: a check (dropdown) or a tinted row (sheet).
 */
object FlakMenuTokens {
    val popupShape = RoundedCornerShape(16.dp)
    val rowShape = RoundedCornerShape(14.dp)
    /** A compact row (the user, 2026-10-18: «зроби це меню більш компактним»); Material's own row is never lower than 48 dp. */
    val itemMinHeight = 34.dp
    val sheetRowMinHeight = 56.dp
    val horizontal = 12.dp
    val iconSize = 20.dp
    val iconBox = 36.dp
    val popupMinWidth = 180.dp
}

/** A dropdown/popup menu with the shared container. Drop-in for Material's DropdownMenu. */
@Composable
fun FlakDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.widthIn(min = FlakMenuTokens.popupMinWidth),
        offset = offset,
        shape = FlakMenuTokens.popupShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        content = content,
    )
}

/**
 * One dropdown row. [destructive] rows use the error colour (place them last, after
 * [FlakMenuDivider]); [selected] shows a trailing check for the current choice.
 */
@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun FlakMenuItem(
    text: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    destructive: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = FlakMenuTokens.itemMinHeight)
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = FlakMenuTokens.horizontal, vertical = 4.dp)
            .alpha(if (enabled) 1f else 0.38f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let {
            Icon(it, null, Modifier.size(FlakMenuTokens.iconSize), tint = if (destructive) color else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f, fill = false)) {
            // The letters stay their size (the user, 2026-10-18: «а величину літер верни»); only the paddings are smaller.
            Text(text, style = MaterialTheme.typography.bodyLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
            if (!supporting.isNullOrBlank()) Text(supporting, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) {
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Outlined.Check, null, Modifier.size(FlakMenuTokens.iconSize), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Separates groups; always before destructive rows. */
@Composable
fun FlakMenuDivider() = HorizontalDivider(Modifier.padding(vertical = 0.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

/** Small group label inside a sheet or menu. */
@Composable
fun FlakMenuSectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp))

/** Title of a bottom sheet: one size and inset everywhere. */
@Composable
fun FlakSheetTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp))

/**
 * One row of a bottom-sheet list (tools, actions, choices): icon in a soft circle, title,
 * optional subtitle, trailing slot. No card border; the current choice is a tinted row.
 */
@Composable
fun FlakSheetRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    selected: Boolean = false,
    destructive: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val background = if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f) else Color.Transparent
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(FlakMenuTokens.rowShape)
            .background(background)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics { this.selected = selected }
            .heightIn(min = FlakMenuTokens.sheetRowMinHeight)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(Modifier.size(FlakMenuTokens.iconBox).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                CompositionLocalProviderContent(if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, leading)
            }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
private fun CompositionLocalProviderContent(color: Color, content: @Composable () -> Unit) =
    androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides color, content = content)
