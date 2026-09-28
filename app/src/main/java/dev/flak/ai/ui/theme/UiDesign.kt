package dev.flak.ai.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/** Shared visual and interaction measurements for FlaK surfaces. */
object UiSpace {
    val s4 = 4.dp
    val s8 = 8.dp
    val s12 = 12.dp
    val s16 = 16.dp
    val s20 = 20.dp
    val s24 = 24.dp
    val s32 = 32.dp
    val minTouch = 48.dp
}

object UiRadius {
    val small = RoundedCornerShape(8.dp)
    val medium = RoundedCornerShape(14.dp)
    val large = RoundedCornerShape(22.dp)
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val dialog = RoundedCornerShape(28.dp)
    val pill = RoundedCornerShape(50)
}

object UiTiming {
    const val fast = 150
    const val normal = 260
    const val slow = 420
    val standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val emphasized = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
}

class UiPalette internal constructor(
    val backgroundPrimary: Color,
    val backgroundSecondary: Color,
    val surfacePrimary: Color,
    val surfaceSecondary: Color,
    val surfaceElevated: Color,
    val surfaceSelected: Color,
    val surfacePressed: Color,
    val divider: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val tertiaryText: Color,
    val iconPrimary: Color,
    val iconSecondary: Color,
    val controlTrack: Color,
    val controlThumb: Color,
    val disabledSurface: Color,
    val disabledContent: Color,
    val errorSurface: Color,
    val errorContent: Color,
)

val uiPalette: UiPalette
    @Composable get() {
        val c = MaterialTheme.colorScheme
        return remember(c) { UiPalette(
            backgroundPrimary = c.background,
            backgroundSecondary = c.surfaceContainerLow,
            surfacePrimary = c.surfaceContainer,
            surfaceSecondary = c.surfaceContainerHigh,
            surfaceElevated = c.surfaceContainerHighest,
            surfaceSelected = c.surfaceContainerHighest,
            surfacePressed = c.onSurface.copy(alpha = 0.14f),
            divider = c.outlineVariant,
            primaryText = c.onSurface,
            secondaryText = c.onSurfaceVariant,
            tertiaryText = c.onSurfaceVariant.copy(alpha = 0.72f),
            iconPrimary = c.onSurface,
            iconSecondary = c.onSurfaceVariant,
            controlTrack = c.surfaceContainerHighest,
            controlThumb = c.onSurface,
            disabledSurface = c.surfaceContainerLow,
            disabledContent = c.onSurface.copy(alpha = 0.38f),
            errorSurface = c.errorContainer,
            errorContent = c.onErrorContainer,
        ) }
    }

class UiType internal constructor(
    val screenTitle: TextStyle,
    val sectionTitle: TextStyle,
    val rowTitle: TextStyle,
    val rowSubtitle: TextStyle,
    val body: TextStyle,
    val caption: TextStyle,
    val button: TextStyle,
)

val uiType: UiType
    @Composable get() {
        val t = MaterialTheme.typography
        return remember(t) { UiType(t.titleLarge, t.titleMedium, t.bodyLarge, t.bodyMedium, t.bodyLarge, t.labelMedium, t.labelLarge) }
    }
