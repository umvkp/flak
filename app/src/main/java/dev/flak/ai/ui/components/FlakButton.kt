@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.Tokens

/**
 * The four canonical button variants. They share height/typography/loading-state so any "Save",
 * "Cancel", "Apply" in the app looks and behaves the same way. Use [loading] for any action that
 * hits the network; use [enabled] for the state-disabled case (e.g. empty form).
 */
@Composable
fun FlakPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = Tokens.Sizes.touchMin),
        enabled = enabled && !loading,
        shape = RoundedCornerShape(Tokens.Radius.xl),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(Tokens.Sizes.iconSm),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
            Spacer(Modifier.width(Tokens.Spacing.sm))
        } else if (leadingIcon != null) {
            Icon(leadingIcon, null, Modifier.size(Tokens.Sizes.iconSm))
            Spacer(Modifier.width(Tokens.Spacing.sm))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun FlakSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = Tokens.Sizes.touchMin),
        enabled = enabled && !loading,
        shape = RoundedCornerShape(Tokens.Radius.xl),
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(Tokens.Sizes.iconSm), strokeWidth = 2.dp)
            Spacer(Modifier.width(Tokens.Spacing.sm))
        } else if (leadingIcon != null) {
            Icon(leadingIcon, null, Modifier.size(Tokens.Sizes.iconSm))
            Spacer(Modifier.width(Tokens.Spacing.sm))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun FlakTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = Tokens.Sizes.touchMin),
        enabled = enabled && !loading,
        shape = RoundedCornerShape(Tokens.Radius.xl),
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(Tokens.Sizes.iconSm), strokeWidth = 2.dp)
            Spacer(Modifier.width(Tokens.Spacing.sm))
        } else if (leadingIcon != null) {
            Icon(leadingIcon, null, Modifier.size(Tokens.Sizes.iconSm))
            Spacer(Modifier.width(Tokens.Spacing.sm))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun FlakTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    destructive: Boolean = false,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = Tokens.Sizes.touchMin),
        enabled = enabled,
        colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, null, Modifier.size(Tokens.Sizes.iconSm))
            Spacer(Modifier.width(Tokens.Spacing.sm))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A "destructive" filled button (uses errorContainer) — e.g. "Disconnect account". */
@Composable
fun FlakDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = Icons.Outlined.ErrorOutline,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = Tokens.Sizes.touchMin),
        enabled = enabled && !loading,
        shape = RoundedCornerShape(Tokens.Radius.xl),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(Tokens.Sizes.iconSm), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(Tokens.Spacing.sm))
        } else if (leadingIcon != null) {
            Icon(leadingIcon, null, Modifier.size(Tokens.Sizes.iconSm))
            Spacer(Modifier.width(Tokens.Spacing.sm))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
