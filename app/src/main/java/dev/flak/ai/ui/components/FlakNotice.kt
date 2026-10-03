package dev.flak.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.Tokens
import dev.flak.ai.data.Notices
import dev.flak.ai.R

/**
 * The single visual format for every transient user-facing notice in FLAK: connection status,
 * copy/regenerate confirmations, image-saved confirmations, "no provider selected" and so on.
 * Replaces both the previous Material 3 Snackbar (light-grey M3 default) and the legacy
 * `transient` Surface so every notice now reads as one accent:
 *
 *   - rounded 16dp pill, full surfaceContainer (matches chat top controls / Active Context pill)
 *   - FLAK-accent left badge: primary tint for info/success, error for failures
 *   - optional action button on the right
 *   - dismiss "×" only when an action is present (info-only notices auto-dismiss)
 *
 * The badge icon comes from [Notices.Icon] for the few branded cases (image saved). A plain
 * information message uses the primary accent dot; failures can pass `accent = NoticeTone.Error`
 * if the caller ever needs it.
 */
@Composable
fun FlakNotice(
    notice: Notices.Notice,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val (badgeColor, badgeIcon) = when (notice.icon) {
        Notices.Icon.IMAGE -> MaterialTheme.colorScheme.primary to Icons.Outlined.Image
        null -> MaterialTheme.colorScheme.primary to Icons.Outlined.Info
    }
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    val text = MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(Tokens.Radius.xl))
            .background(container),
        color = container,
        contentColor = text,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
    ) {
        Row(
            Modifier.padding(start = Tokens.Spacing.md, end = Tokens.Spacing.sm, top = Tokens.Spacing.sm, bottom = Tokens.Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Coloured accent badge — same shape across all notices, so users learn the cue.
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(badgeColor.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(badgeIcon, null, Modifier.size(Tokens.Sizes.iconSm), tint = badgeColor)
            }
            Text(
                notice.text,
                Modifier.padding(start = Tokens.Spacing.md).weight(1f, fill = true),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (notice.actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) {
                    Text(notice.actionLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (notice.action != null || notice.details.isNotBlank()) {
                IconButton(onClick = { onDismiss?.invoke() }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.image_close), modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
