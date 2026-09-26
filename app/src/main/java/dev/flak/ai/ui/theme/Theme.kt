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

/**
 * FlaK Mint — a second, optional dark palette (near-black background, graphite surfaces, a
 * restrained mint/turquoise accent) sampled from screenshots the user supplied of a reference
 * chat UI. It exists alongside [DarkColors]/[LightColors], which stay exactly as they were; a
 * user picks either from Settings → Вигляд, and the choice is just another `Preferences` value.
 * Colors here are a best-effort visual read of the reference screenshots (this build has no way
 * to pixel-sample an attached image), not values reinterpreted from a text description — see
 * `docs/TASKS.md` for the exact caveat to give the user before treating this as pixel-final.
 */
private val MintDarkColors =
    darkColorScheme(
        primary = Color(0xFF4FB393),
        onPrimary = Color(0xFF06211A),
        primaryContainer = Color(0xFF17352C),
        onPrimaryContainer = Color(0xFFB6E7D4),
        secondary = Color(0xFFA8B0AB),
        onSecondary = Color(0xFF23261F),
        secondaryContainer = Color(0xFF2B2F2C),
        onSecondaryContainer = Color(0xFFD8DED9),
        tertiary = Color(0xFF7FA69B),
        onTertiary = Color(0xFF0C2420),
        tertiaryContainer = Color(0xFF213C36),
        onTertiaryContainer = Color(0xFFC0E4DA),
        background = Color(0xFF0A0C0B),
        onBackground = Color(0xFFECEAE5),
        surface = Color(0xFF0A0C0B),
        onSurface = Color(0xFFECEAE5),
        surfaceVariant = Color(0xFF262924),
        onSurfaceVariant = Color(0xFF9B9C97),
        surfaceContainerLowest = Color(0xFF060706),
        surfaceContainerLow = Color(0xFF121413),
        surfaceContainer = Color(0xFF171918),
        surfaceContainerHigh = Color(0xFF1D201F),
        surfaceContainerHighest = Color(0xFF262928),
        outline = Color(0xFF55564F),
        outlineVariant = Color(0xFF2B2D2B),
        error = Color(0xFFFFB4AB),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
    )

/**
 * The defining Mint trait: the outgoing-message bubble, dark green rather than neutral graphite.
 * `#032B23` — the user's own re-sampled hex from the reference screenshot (the first pass's
 * `#1E3D2C` read too olive/light and was corrected against this exact value, not re-guessed).
 */
private val MintUserBubble = Color(0xFF032B23)
private val MintUserBubbleContent = Color(0xFFE9EDE9)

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
fun FlakTheme(mode: String = "System", dynamic: Boolean = false, palette: String = "Default", content: @Composable () -> Unit) {
    val dark =
        when (mode) {
            "Light" -> false
            "Dark" -> true
            else -> isSystemInDarkTheme()
        }
    val context = LocalContext.current
    val useDynamic = dynamic && Build.VERSION.SDK_INT >= 31
    val useMint = palette == "Mint" && dark && !useDynamic
    val colors =
        if (useDynamic) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (useMint) MintDarkColors
        else if (dark) DarkColors else LightColors
    val bubble = if (useMint) ChatBubbleColors(MintUserBubble, MintUserBubbleContent) else ChatBubbleColors(colors.surfaceContainerHigh, colors.onSurface)
    CompositionLocalProvider(LocalMotion provides Motion(rememberReducedMotion()), LocalDarkTheme provides dark, LocalUserBubbleColors provides bubble) {
        MaterialTheme(colorScheme = colors, typography = FlakTypography, shapes = FlakShapes, content = content)
    }
}

val codeTextStyle = TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
