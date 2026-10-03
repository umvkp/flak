@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.LocalThemeShapes
import dev.flak.ai.ui.theme.Tokens

/**
 * One grouped "card" of related settings/rows. Replaces the long single lists that were the default
 * before v1 RC1. Optional header (label, optional action) + a list of [SectionRow] entries. The
 * whole card sits on `surfaceContainer`, so individual rows don't need to carry their own
 * background — only separators and pressed feedback.
 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(LocalThemeShapes.current.card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.padding(vertical = Tokens.Spacing.xs), content = content)
    }
}

/** A single row inside a [SectionCard]. */
@Composable
fun SectionRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    showDivider: Boolean = true,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val motion = LocalMotion.current
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    val row = @Composable {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Tokens.Sizes.touchMin)
                .let { if (onClick != null && enabled) it.clickable(onClick = onClick) else it }
                .padding(horizontal = Tokens.Spacing.lg, vertical = Tokens.Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(Tokens.Radius.md))
                        .background(
                            if (destructive) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, Modifier.size(Tokens.Sizes.iconSm), tint = contentColor)
                }
                Spacer(Modifier.width(Tokens.Spacing.lg))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (subtitle == null) FontWeight.Normal else FontWeight.Medium),
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(Tokens.Spacing.md))
                trailing()
            } else if (onClick != null && enabled) {
                Spacer(Modifier.width(Tokens.Spacing.md))
                Icon(
                    Icons.Outlined.ChevronRight,
                    null,
                    Modifier.size(Tokens.Sizes.iconSm),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        row()
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = if (icon != null) 36.dp + Tokens.Spacing.lg * 2 else Tokens.Spacing.lg),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

/** A "button row" variant with no leading icon, but a colored background — for *Do this* rows. */
@Composable
fun SectionActionRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    SectionRow(
        icon = icon,
        title = title,
        onClick = onClick,
        enabled = enabled,
        destructive = destructive,
    )
}
