@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.components

import dev.flak.ai.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.LocalThemeSemanticColors
import dev.flak.ai.ui.theme.Tokens

/** Standard full-area loading view. Used wherever a screen has no skeleton. */
@Composable
fun LoadingState(
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(Tokens.Spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(Tokens.Sizes.iconLg).semantics { contentDescription = label ?: "" },
            strokeWidth = 2.5.dp,
        )
        if (!label.isNullOrBlank()) {
            Spacer(Modifier.height(Tokens.Spacing.md))
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Empty-state surface. Mirrors [EmptyState] in Components.kt but uses the unified spacing/radius
 * tokens, adds an optional [action] (e.g. "Connect" button), and centralizes the icon→title→body
 * shape so every "no data yet" view in the app reads the same.
 */
@Composable
fun EmptyStateView(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.Inbox,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(Tokens.Spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(Tokens.Sizes.avatarLg)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(Tokens.Sizes.iconLg), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(Tokens.Spacing.lg))
        Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), textAlign = TextAlign.Center)
        Spacer(Modifier.height(Tokens.Spacing.xs))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = Tokens.Spacing.lg),
        )
        if (action != null) {
            Spacer(Modifier.height(Tokens.Spacing.lg))
            action()
        }
    }
}

/** Inline error surface with an optional [onRetry]. */
@Composable
fun ErrorState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = stringResource(R.string.chat_retry),
) {
    EmptyStateView(
        title = title,
        body = body,
        icon = Icons.Outlined.ErrorOutline,
        modifier = modifier,
        action = if (onRetry == null) null else {
            {
                FilledTonalButton(onClick = onRetry) {
                    Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(retryLabel)
                }
            }
        },
    )
}

/** Offline state with no retry — the device itself has no usable network. */
@Composable
fun OfflineState(modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    ErrorState(
        title = stringResource(R.string.common_offline_title),
        body = stringResource(R.string.common_offline_body),
        onRetry = onRetry,
        retryLabel = stringResource(R.string.chat_retry),
        modifier = modifier,
    )
}

/** Status pill used in lists, cards and the connectors list. */
@Composable
fun StatusPill(
    text: String,
    state: StatusState,
    modifier: Modifier = Modifier,
) {
    val (bg, fg) = when (state) {
        StatusState.Connected -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        StatusState.Connecting -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        StatusState.Error -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        StatusState.Disconnected -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
        StatusState.Warning -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    }
    val icon = when (state) {
        StatusState.Connected -> Icons.Filled.CheckCircle
        StatusState.Connecting -> null
        StatusState.Error -> Icons.Outlined.ErrorOutline
        StatusState.Disconnected -> Icons.Outlined.CloudOff
        StatusState.Warning -> Icons.Outlined.ErrorOutline
    }
    Row(
        modifier
            .clip(RoundedCornerShape(Tokens.Radius.pill))
            .background(bg)
            .padding(horizontal = Tokens.Spacing.md, vertical = Tokens.Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(Tokens.Sizes.iconXs), tint = fg)
            Spacer(Modifier.width(Tokens.Spacing.xs))
        } else {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(LocalThemeSemanticColors.current.warning),
            )
            Spacer(Modifier.width(Tokens.Spacing.xs))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

enum class StatusState { Connected, Connecting, Error, Disconnected, Warning }

/** Inline list loading indicator — used by lists that already have a header / list header. */
@Composable
fun InlineSpinner(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier = modifier.size(Tokens.Sizes.iconMd), strokeWidth = 2.dp)
}

/** Inline dot progress for streaming ("…") */
@Composable
fun StreamingDots(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val reduced = dev.flak.ai.ui.theme.LocalMotion.current.reduced
    val infinite = if (reduced) null else rememberInfiniteTransition(label = "streaming-dots")
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) { i ->
            val scale = if (infinite != null) {
                infinite.animateFloat(
                    initialValue = 0.6f,
                    targetValue = 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(600, delayMillis = i * 120, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "dot-$i",
                ).value
            } else 0.85f
            Box(
                Modifier
                    // Scale only the drawing. A changing measured width moved the status text.
                    .size(6.dp)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}
