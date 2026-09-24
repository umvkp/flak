package dev.flak.ai.ui.theme

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** FlaK brand: glowing teal/emerald on deep ink, taken from the launcher art. */
object Brand {
    val Teal = Color(0xFF2DD4BF)
    val Emerald = Color(0xFF34D399)
    val Cyan = Color(0xFF22D3EE)
    val Mint = Color(0xFF6EE7B7)
    val Ink = Color(0xFF020D0E)
    val Deep = Color(0xFF0B1A1C)

    val gradient = listOf(Cyan, Teal, Emerald)

    fun textBrush(dark: Boolean) =
        Brush.linearGradient(if (dark) listOf(Color(0xFF67E8F9), Teal, Mint) else listOf(Color(0xFF0891B2), Color(0xFF0D9488), Color(0xFF059669)))
}

private val LightColors =
    lightColorScheme(
        primary = Color(0xFF006A60),
        onPrimary = Color.White,
        primaryContainer = Color(0xFF9EF2E4),
        onPrimaryContainer = Color(0xFF00201C),
        secondary = Color(0xFF4A635F),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFCCE8E2),
        onSecondaryContainer = Color(0xFF05201C),
        tertiary = Color(0xFF45617A),
        tertiaryContainer = Color(0xFFCCE5FF),
        background = Color(0xFFF7FBF9),
        onBackground = Color(0xFF171D1C),
        surface = Color(0xFFF7FBF9),
        onSurface = Color(0xFF171D1C),
        surfaceVariant = Color(0xFFDAE5E1),
        onSurfaceVariant = Color(0xFF3F4947),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF1F5F3),
        surfaceContainer = Color(0xFFEBF0EE),
        surfaceContainerHigh = Color(0xFFE5EAE8),
        surfaceContainerHighest = Color(0xFFDFE4E2),
        outline = Color(0xFF6F7977),
        outlineVariant = Color(0xFFBEC9C6),
        error = Color(0xFFBA1A1A),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
    )

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFF82D5C8),
        onPrimary = Color(0xFF003731),
        primaryContainer = Color(0xFF005048),
        onPrimaryContainer = Color(0xFF9EF2E4),
        secondary = Color(0xFFB1CCC6),
        onSecondary = Color(0xFF1C3531),
        secondaryContainer = Color(0xFF334B47),
        onSecondaryContainer = Color(0xFFCCE8E2),
        tertiary = Color(0xFFADCAE6),
        tertiaryContainer = Color(0xFF2D4961),
        background = Color(0xFF0E1514),
        onBackground = Color(0xFFDEE4E1),
        surface = Color(0xFF0E1514),
        onSurface = Color(0xFFDEE4E1),
        surfaceVariant = Color(0xFF3F4947),
        onSurfaceVariant = Color(0xFFBEC9C6),
        surfaceContainerLowest = Color(0xFF090F0F),
        surfaceContainerLow = Color(0xFF171D1C),
        surfaceContainer = Color(0xFF1B2120),
        surfaceContainerHigh = Color(0xFF252B2A),
        surfaceContainerHighest = Color(0xFF303635),
        outline = Color(0xFF899391),
        outlineVariant = Color(0xFF3F4947),
        error = Color(0xFFFFB4AB),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
    )

private val base = Typography()

val FlakTypography =
    Typography(
        displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Normal, letterSpacing = (-0.5).sp),
        displayMedium = base.displayMedium.copy(fontWeight = FontWeight.Normal, letterSpacing = (-0.5).sp),
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Normal, letterSpacing = (-0.25).sp),
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Normal),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Normal),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Normal),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Normal, fontSize = 22.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Medium),
        bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 26.sp, letterSpacing = 0.15.sp),
        bodyMedium = base.bodyMedium.copy(lineHeight = 22.sp),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.Medium),
    )

val FlakShapes =
    Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(18.dp),
        large = RoundedCornerShape(24.dp),
        extraLarge = RoundedCornerShape(32.dp),
    )

/** Motion honours the system animator scale (Settings → Accessibility → Remove animations). */
@Immutable
data class Motion(val reduced: Boolean) {
    fun <T> spring(stiffness: Float = Spring.StiffnessMediumLow, damping: Float = Spring.DampingRatioNoBouncy): FiniteAnimationSpec<T> =
        if (reduced) snap() else androidx.compose.animation.core.spring(dampingRatio = damping, stiffness = stiffness)

    fun <T> quick(duration: Int = 180): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(duration, easing = FastOutSlowInEasing)

    fun <T> emphasized(duration: Int = 300): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(duration, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))
}

val LocalMotion = staticCompositionLocalOf { Motion(false) }
val LocalDarkTheme = staticCompositionLocalOf { false }

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) == 0f
    }
}

@Composable
fun FlakTheme(mode: String = "System", dynamic: Boolean = false, content: @Composable () -> Unit) {
    val dark =
        when (mode) {
            "Light" -> false
            "Dark" -> true
            else -> isSystemInDarkTheme()
        }
    val context = LocalContext.current
    val colors =
        if (dynamic && Build.VERSION.SDK_INT >= 31) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) DarkColors else LightColors
    CompositionLocalProvider(LocalMotion provides Motion(rememberReducedMotion()), LocalDarkTheme provides dark) {
        MaterialTheme(colorScheme = colors, typography = FlakTypography, shapes = FlakShapes, content = content)
    }
}

val codeTextStyle = TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
