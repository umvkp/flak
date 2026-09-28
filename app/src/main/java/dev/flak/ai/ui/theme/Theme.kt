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

/** FlaK's mark remains its identity; ordinary controls use the neutral UI palette below. */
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
        primary = Color(0xFF303030),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE3E3E3),
        onPrimaryContainer = Color(0xFF202020),
        secondary = Color(0xFF555555),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE8E8E8),
        onSecondaryContainer = Color(0xFF202020),
        tertiary = Color(0xFF555555),
        tertiaryContainer = Color(0xFFE5E5E5),
        background = Color(0xFFF8F8F8),
        onBackground = Color(0xFF1D1D1D),
        surface = Color(0xFFF8F8F8),
        onSurface = Color(0xFF1D1D1D),
        surfaceVariant = Color(0xFFE8E8E8),
        onSurfaceVariant = Color(0xFF626262),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF3F3F3),
        surfaceContainer = Color(0xFFEDEDED),
        surfaceContainerHigh = Color(0xFFE5E5E5),
        surfaceContainerHighest = Color(0xFFDCDCDC),
        outline = Color(0xFF777777),
        outlineVariant = Color(0xFFCACACA),
        error = Color(0xFFBA1A1A),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
    )

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFFF4F4F4),
        onPrimary = Color(0xFF202020),
        primaryContainer = Color(0xFF404040),
        onPrimaryContainer = Color(0xFFF4F4F4),
        secondary = Color(0xFFC9C9C9),
        onSecondary = Color(0xFF202020),
        secondaryContainer = Color(0xFF343434),
        onSecondaryContainer = Color(0xFFE9E9E9),
        tertiary = Color(0xFFD5D5D5),
        tertiaryContainer = Color(0xFF383838),
        background = Color(0xFF0B0B0B),
        onBackground = Color(0xFFF5F5F5),
        surface = Color(0xFF0B0B0B),
        onSurface = Color(0xFFF5F5F5),
        surfaceVariant = Color(0xFF343434),
        onSurfaceVariant = Color(0xFFBABABA),
        surfaceContainerLowest = Color(0xFF050505),
        surfaceContainerLow = Color(0xFF1D1D1D),
        surfaceContainer = Color(0xFF252525),
        surfaceContainerHigh = Color(0xFF303030),
        surfaceContainerHighest = Color(0xFF3D3D3D),
        outline = Color(0xFF666666),
        outlineVariant = Color(0xFF3B3B3B),
        error = Color(0xFFFFB4AB),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
    )

/** Background + content color for the user's chat bubble; a theme owns both so contrast is never guessed per call site. */
@Immutable
data class ChatBubbleColors(val background: Color, val content: Color)

val LocalUserBubbleColors = staticCompositionLocalOf { ChatBubbleColors(Color.Unspecified, Color.Unspecified) }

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
fun FlakTheme(mode: String = "System", dynamic: Boolean = false, @Suppress("UNUSED_PARAMETER") palette: String = "Default", content: @Composable () -> Unit) {
    val dark =
        when (mode) {
            "Light" -> false
            "Dark" -> true
            else -> isSystemInDarkTheme()
        }
    val context = LocalContext.current
    val useDynamic = dynamic && Build.VERSION.SDK_INT >= 31
    val colors =
        if (useDynamic) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) DarkColors else LightColors
    val bubble = ChatBubbleColors(colors.surfaceContainerHigh, colors.onSurface)
    CompositionLocalProvider(LocalMotion provides Motion(rememberReducedMotion()), LocalDarkTheme provides dark, LocalUserBubbleColors provides bubble) {
        MaterialTheme(colorScheme = colors, typography = FlakTypography, shapes = FlakShapes, content = content)
    }
}

val codeTextStyle = TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
