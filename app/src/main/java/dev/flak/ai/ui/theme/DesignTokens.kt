package dev.flak.ai.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Single source of truth for the spacing, radius, touch and elevation vocabulary.
 *
 * Replaces scattered `8.dp / 12.dp / 16.dp / 24.dp` literals across screens. The chat surface
 * (ChatSurfaceTokens) keeps its own smaller set, because message geometry is intentionally tighter
 * than the document/spacing vocabulary; both sets reference these primitives for their base unit.
 *
 * Why `Spacing.unit` = 4dp: Material 3 spacing primitives, every other value is a small integer
 * multiple of it (4/8/12/16/20/24/32/48/64), and the layout system is dense enough that 4dp
 * increments cover every realistic gap.
 */
@Immutable
data class Spacing(
    val unit: Dp = 4.dp,
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 20.dp,
    val xxl: Dp = 24.dp,
    val section: Dp = 32.dp,
    val block: Dp = 48.dp,
    val screen: Dp = 64.dp,
)

/**
 * FLAK's rounded-corner vocabulary. Most surfaces cluster at `lg=20dp` / `xl=24dp`; small chips
 * and code-block corners step down to `md=16dp`; chat bubbles sit at `xl=24dp`. Pill-shaped rows
 * (search, action chips) collapse to `pill=999dp` so the same component works regardless of width.
 */
@Immutable
data class Radius(
    val xs: Dp = 8.dp,
    val sm: Dp = 12.dp,
    val md: Dp = 16.dp,
    val lg: Dp = 20.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 28.dp,
    val xxxl: Dp = 32.dp,
    val pill: Dp = 999.dp,
)

/** Material accessibility minimum (48dp) and the document icon size scale. */
@Immutable
data class Sizes(
    val touchMin: Dp = 48.dp,
    val touchComfortable: Dp = 56.dp,
    val iconXs: Dp = 14.dp,
    val iconSm: Dp = 18.dp,
    val iconMd: Dp = 22.dp,
    val iconLg: Dp = 28.dp,
    val iconXl: Dp = 36.dp,
    val avatarSm: Dp = 32.dp,
    val avatarMd: Dp = 40.dp,
    val avatarLg: Dp = 56.dp,
    val thumbnailSm: Dp = 48.dp,
    val thumbnailMd: Dp = 72.dp,
    val thumbnailLg: Dp = 96.dp,
)

@Immutable
data class Elevation(
    val none: Dp = 0.dp,
    val xs: Dp = 1.dp,
    val sm: Dp = 3.dp,
    val md: Dp = 6.dp,
    val lg: Dp = 12.dp,
)

/** Container of the four primitive vocabularies. Provided by [LocalDesignTokens]. */
@Immutable
data class DesignTokens(
    val spacing: Spacing = Spacing(),
    val radius: Radius = Radius(),
    val sizes: Sizes = Sizes(),
    val elevation: Elevation = Elevation(),
)

val LocalDesignTokens = staticCompositionLocalOf { DesignTokens() }

/** Common derived shortcuts. Inline so call-sites read like "spacing.lg" rather than "tokens…". */
object Tokens {
    val Spacing: Spacing = Spacing()
    val Radius: Radius = Radius()
    val Sizes: Sizes = Sizes()
    val Elevation: Elevation = Elevation()
}

/** Pulls the active design tokens from the composition. The 99% of call-sites can use the
 *  `Tokens` object directly because the values are stable; the [LocalDesignTokens] is provided
 *  only to allow future per-screen overrides (e.g. a compact mode for accessibility settings). */
object Dp {
    val x1: Dp = 4.dp
    val x2: Dp = 8.dp
    val x3: Dp = 12.dp
    val x4: Dp = 16.dp
    val x5: Dp = 20.dp
    val x6: Dp = 24.dp
    val x8: Dp = 32.dp
    val x12: Dp = 48.dp
}
