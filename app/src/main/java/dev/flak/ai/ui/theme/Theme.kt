package dev.flak.ai.ui.theme

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flak.ai.domain.theme.ThemeSpec
import dev.flak.ai.domain.theme.ThemeTextToken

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
        // Its pair: left to the Material default, the text on a tertiary container was off-palette.
        onTertiaryContainer = Color(0xFF001D32),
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
        onTertiaryContainer = Color(0xFFCCE5FF),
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
/**
 * The defining Mint trait: the outgoing-message bubble, dark green rather than neutral graphite.
 * `#032B23` — the user's own re-sampled hex from the reference screenshot (the first pass's
 * `#1E3D2C` read too olive/light and was corrected against this exact value, not re-guessed).
 */
private val BuiltinMint = ThemeSpec(
    id = "flak.mint", name = "Flak Mint", author = "FlaK", version = "1", description = "",
    themeMode = "dark", capabilities = setOf("colors"),
    colors = mapOf(
        "primary" to "#4FB393", "onPrimary" to "#06211A", "primaryContainer" to "#17352C", "onPrimaryContainer" to "#B6E7D4",
        "secondary" to "#A8B0AB", "onSecondary" to "#23261F", "secondaryContainer" to "#2B2F2C", "onSecondaryContainer" to "#D8DED9",
        "tertiary" to "#7FA69B", "onTertiary" to "#0C2420", "tertiaryContainer" to "#213C36", "onTertiaryContainer" to "#C0E4DA",
        "background" to "#0A0C0B", "onBackground" to "#ECEAE5", "surface" to "#0A0C0B", "onSurface" to "#ECEAE5",
        "surfaceVariant" to "#262924", "textSecondary" to "#9B9C97", "surfaceLowest" to "#060706",
        "surfaceLow" to "#121413", "surfaceContainer" to "#171918", "surfaceElevated" to "#1D201F", "surfaceHighest" to "#262928",
        "border" to "#55564F", "borderSubtle" to "#2B2D2B", "destructive" to "#FFB4AB", "errorContainer" to "#93000A",
        "onErrorContainer" to "#FFDAD6", "userMessage" to "#032B23", "assistantMessage" to "#171918",
    ), typography = emptyMap(), shapes = emptyMap(),
    metrics = emptyMap(), icons = emptyMap(), preview = emptyMap(),
)

/**
 * FlaK Graphite (rebuilt 2026-10-19 at the user's word: «візьми за основу тему мінт … графіт зроби як в додатку джеміні»).
 * Built exactly as [BuiltinMint] — colours only, FlaK's own layout, shapes, type and composer — because Mint is the theme
 * that works well; the old Graphite's own metrics (a one-row composer, no assistant bubble, divided rows, its own type
 * sizes) were where it broke. The colours are Gemini's dark palette, read from the Gemini app the user gave
 * (com.google.android.apps.bard 1.0.995038376, `aapt2 dump resources`): the page `assistant_gem_sys_color_surface`
 * #1B1C1D, raised surfaces `…surface_container` #282A2C, the accent `bard_button_tint_color` #A8C7FA, the green tertiary
 * #0F5223/#C4EED0, errors from its Material palette. The user's bubble is Gemini's query bubble one tone up, #37393B (#333537 stood out from the page by only 1.39:1, under
 * the filled bubble the user asked for on 2026-10-16), and the text
 * Gemini's #E3E3E3 on the page (Google Material 3 dark tones, which the app's surfaces follow).
 */
private val BuiltinGraphite = ThemeSpec(
    // Shown as «FlaK G» (the user, 2026-10-19: «де тема джеміні? … назви її flak g»); the id and the stored palette key stay
    // «Graphite», so a chosen theme is kept.
    id = "flak.graphite", name = "Flak G", author = "FlaK", version = "2", description = "",
    themeMode = "dark", capabilities = setOf("colors"),
    colors = mapOf(
        "primary" to "#A8C7FA", "onPrimary" to "#062E6F", "primaryContainer" to "#0842A0", "onPrimaryContainer" to "#D3E3FD",
        "secondary" to "#C4C7C5", "onSecondary" to "#2D312F", "secondaryContainer" to "#333537", "onSecondaryContainer" to "#E3E3E3",
        "tertiary" to "#6DD58C", "onTertiary" to "#0A3818", "tertiaryContainer" to "#0F5223", "onTertiaryContainer" to "#C4EED0",
        "background" to "#1B1C1D", "onBackground" to "#E3E3E3", "surface" to "#1B1C1D", "onSurface" to "#E3E3E3",
        "surfaceVariant" to "#282A2C", "textSecondary" to "#C4C7C5", "surfaceLowest" to "#131314",
        "surfaceLow" to "#1E1F20", "surfaceContainer" to "#282A2C", "surfaceElevated" to "#333537", "surfaceHighest" to "#37393B",
        "border" to "#8E918F", "borderSubtle" to "#444746", "destructive" to "#F2B8B5", "errorContainer" to "#8C1D18",
        "onErrorContainer" to "#F9DEDC", "userMessage" to "#37393B", "assistantMessage" to "#282A2C",
        "selected" to "#A8C7FA", "generationAccent" to "#A8C7FA",
    ), typography = emptyMap(), shapes = emptyMap(),
    metrics = emptyMap(), icons = emptyMap(), preview = emptyMap(),
)

/**
 * How a theme lays out the chat and the settings. FlaK's palettes keep the assistant's bubble and labelled cards; FlaK
 * Graphite writes the reply on the page at the chat's side margin and divides settings rows by hairlines.
 */
@Immutable
data class ThemeLayout(
    val assistantBubble: Boolean = true,
    /** The chat column's side margin; with no assistant bubble this is where the reply's text starts. */
    val chatSideInset: androidx.compose.ui.unit.Dp = 16.dp,
    val dividedRows: Boolean = false,
    val mutedGroupTitles: Boolean = false,
    /** The composer as one capsule row (attach, field, tools, voice, send) instead of a field above a row of buttons. */
    val singleRowComposer: Boolean = false,
)

val LocalThemeLayout = staticCompositionLocalOf { ThemeLayout() }

/** Background + content color for the user's chat bubble; a theme owns both so contrast is never guessed per call site. */
@Immutable
data class ChatBubbleColors(val background: Color, val content: Color)

val LocalUserBubbleColors = staticCompositionLocalOf { ChatBubbleColors(Color.Unspecified, Color.Unspecified) }
val LocalAssistantBubbleColors = staticCompositionLocalOf { ChatBubbleColors(Color.Unspecified, Color.Unspecified) }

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
data class Motion(val reduced: Boolean, val preset: String = "standard") {
    private val still get() = reduced || preset == "none"
    private fun safeDuration(value: Int) = (value * if (preset == "calm") 1.15f else 1f).toInt().coerceIn(0, 1000)
    fun <T> spring(stiffness: Float = Spring.StiffnessMediumLow, damping: Float = Spring.DampingRatioNoBouncy): FiniteAnimationSpec<T> =
        if (still) snap() else androidx.compose.animation.core.spring(dampingRatio = damping, stiffness = if (preset == "calm") stiffness * 0.85f else stiffness)

    fun <T> quick(duration: Int = 180): FiniteAnimationSpec<T> =
        if (still) snap() else tween(safeDuration(duration), easing = FastOutSlowInEasing)

    fun <T> emphasized(duration: Int = 300): FiniteAnimationSpec<T> =
        if (still) snap() else tween(safeDuration(duration), easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))
}

val LocalMotion = staticCompositionLocalOf { Motion(false) }
val LocalDarkTheme = staticCompositionLocalOf { false }

@Immutable
data class ThemeShapes(val card: androidx.compose.ui.unit.Dp = 24.dp, val button: androidx.compose.ui.unit.Dp = 24.dp, val input: androidx.compose.ui.unit.Dp = 28.dp, val sheet: androidx.compose.ui.unit.Dp = 28.dp, val messageBubble: androidx.compose.ui.unit.Dp = 24.dp, val chip: androidx.compose.ui.unit.Dp = 12.dp, val row: androidx.compose.ui.unit.Dp = 18.dp, val media: androidx.compose.ui.unit.Dp = 18.dp, val notice: androidx.compose.ui.unit.Dp = 22.dp, val compact: androidx.compose.ui.unit.Dp = 16.dp, val thumbnail: androidx.compose.ui.unit.Dp = 14.dp, val panel: androidx.compose.ui.unit.Dp = 20.dp, val micro: androidx.compose.ui.unit.Dp = 8.dp)

@Immutable
data class ThemeMetrics(val cardPadding: androidx.compose.ui.unit.Dp = 12.dp, val sectionSpacing: androidx.compose.ui.unit.Dp = 8.dp, val messagePadding: androidx.compose.ui.unit.Dp = 12.dp, val rowHeight: androidx.compose.ui.unit.Dp = 48.dp, val iconSize: androidx.compose.ui.unit.Dp = 22.dp, val elevation: androidx.compose.ui.unit.Dp = 3.dp)

@Immutable
data class ThemeSemanticColors(val success: Color = Color(0xFF2E9E5B), val warning: Color = Color(0xFFB57A16))

@Immutable
data class ThemeVisualColors(
    val mediaBackground: Color = Color.Black,
    val mediaChrome: Color = Color.Black.copy(alpha = 0.55f),
    val mediaText: Color = Color.White,
    val generationBackground: Color = DarkColors.surfaceContainerLowest,
    val generationAccent: Color = DarkColors.primary,
    val noticeBackground: Color = Color(0xFF303134),
    val noticeText: Color = Color.White,
    val selected: Color = Color(0xFF82D5C8),
    val disabled: Color = Color(0xFF899391),
)

val LocalThemeShapes = staticCompositionLocalOf { ThemeShapes() }
val LocalThemeMetrics = staticCompositionLocalOf { ThemeMetrics() }
val LocalThemeSemanticColors = staticCompositionLocalOf { ThemeSemanticColors() }
val LocalThemeVisualColors = staticCompositionLocalOf { ThemeVisualColors() }
val LocalThemeIconNames = staticCompositionLocalOf<Map<String, String>> { emptyMap() }
val LocalThemeCodeText = staticCompositionLocalOf<ThemeTextToken?> { null }
/** Built-in dark chat palettes use the measured reference geometry/colors; imported themes keep their own colors. */
val LocalReferenceChatPalette = staticCompositionLocalOf { false }

/** The «Очистити»/Clear icon: always this bright red, in every theme and state, disabled too (the user, 2026-10-16). */
val ClearIconColor = Color(0xFFFF3B30)

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) == 0f
    }
}

/**
 * The app's own night mode in Android (12+): the splash screen and the launcher-drawn start of FlaK use it, so a FlaK
 * set to Light on a dark phone no longer starts black (the splash is white with the black mark, values/colors.xml).
 * Light, Dark and the dark palettes force it; «System» follows the phone. Set only when it changes (the value is kept
 * across starts); MainActivity handles uiMode itself, so the change never recreates the screen.
 */
internal object AppNightMode {
    private var applied: Int? = null

    fun apply(context: android.content.Context, dark: Boolean?) {
        if (Build.VERSION.SDK_INT < 31) return
        val mode = when (dark) {
            true -> android.app.UiModeManager.MODE_NIGHT_YES
            false -> android.app.UiModeManager.MODE_NIGHT_NO
            null -> android.app.UiModeManager.MODE_NIGHT_AUTO
        }
        if (applied == mode) return
        val kept = context.getSharedPreferences("flak_night_mode", android.content.Context.MODE_PRIVATE)
        if (kept.getInt("mode", -1) != mode)
            runCatching { context.getSystemService(android.app.UiModeManager::class.java).setApplicationNightMode(mode) }
                .onSuccess { kept.edit().putInt("mode", mode).apply() }
                .onFailure { return }
        applied = mode
    }
}

/**
 * The phone's own light/dark mode. The process's configuration can carry the app's night mode FlaK set for its splash
 * ([AppNightMode]): Android applies a change of it to the next start of the process, never to the running one (Pixel 10,
 * 8.0.0: Light, a restart, then System on a dark phone stayed light until the next restart; dumpsys showed the activity's
 * configuration unchanged since its start). The system's configuration is the phone's; the activity's is read only so a
 * change of the phone's mode recomposes this.
 */
@Composable
@ReadOnlyComposable
private fun phoneIsDark(): Boolean {
    val activity = androidx.compose.ui.platform.LocalConfiguration.current
    val system = android.content.res.Resources.getSystem().configuration ?: activity
    return (system.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
}

@Composable
fun FlakTheme(mode: String = "System", dynamic: Boolean = false, palette: String = "Default", imported: ThemeSpec? = null, content: @Composable () -> Unit) {
    val systemDark =
        when (mode) {
            "Light" -> false
            "Dark" -> true
            else -> phoneIsDark()
        }
    val active = imported?.takeIf { it.id == palette } ?: when (palette) {
        dev.flak.ai.domain.theme.BuiltinThemes.MINT -> BuiltinMint
        dev.flak.ai.domain.theme.BuiltinThemes.GRAPHITE -> BuiltinGraphite
        else -> null
    }
    val dark = when (active?.themeMode) { "dark" -> true; "light" -> false; else -> systemDark }
    // What Android draws before FlaK (the splash screen) follows the app's own mode: the theme FlaK forces, or the phone's.
    val forcedDark = when (active?.themeMode) { "dark" -> true; "light" -> false; else -> when (mode) { "Light" -> false; "Dark" -> true; else -> null } }
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(forcedDark) { AppNightMode.apply(appContext, forcedDark) }
    // MainActivity's edge-to-edge bar style follows the system night mode. FlaK's own theme can
    // differ (light FlaK on a dark phone), which left white status-bar icons on a white screen, so
    // the bar icon colour follows the theme actually drawn.
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) SideEffect {
        var context = view.context
        while (context is android.content.ContextWrapper && context !is android.app.Activity) context = context.baseContext
        (context as? android.app.Activity)?.window?.let { window ->
            androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val context = LocalContext.current
    val useDynamic = active == null && dynamic && Build.VERSION.SDK_INT >= 31
    val baseColors =
        if (useDynamic) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) DarkColors else LightColors
    val colors = active?.let { importedColors(baseColors, it) } ?: baseColors
    val bubble = when {
        active?.colors?.containsKey("userMessage") == true -> active.colors.getValue("userMessage").asThemeColor().let { ChatBubbleColors(it, readableOn(it)) }
        else -> ChatBubbleColors(colors.surfaceContainerHigh, colors.onSurface)
    }
    // Built-in palettes keep the assistant bubble on surfaceContainerHigh, as it has always been drawn.
    val assistantBubble = (active?.colors?.get("assistantMessage")?.asThemeColor() ?: colors.surfaceContainerHigh)
        .let { ChatBubbleColors(it, readableOn(it)) }
    val typography = active?.let(::importedTypography) ?: FlakTypography
    val semanticShapes = active?.let { spec -> ThemeShapes(
        card = spec.shapes["card"]?.dp ?: 24.dp, button = spec.shapes["button"]?.dp ?: 24.dp,
        input = spec.shapes["input"]?.dp ?: 28.dp, sheet = spec.shapes["sheet"]?.dp ?: 28.dp,
        messageBubble = spec.shapes["messageBubble"]?.dp ?: 24.dp, chip = spec.shapes["chip"]?.dp ?: 12.dp,
        row = spec.shapes["row"]?.dp ?: 18.dp, media = spec.shapes["media"]?.dp ?: 18.dp,
        notice = spec.shapes["notice"]?.dp ?: 22.dp,
        compact = spec.shapes["compact"]?.dp ?: 16.dp,
        thumbnail = spec.shapes["thumbnail"]?.dp ?: 14.dp,
        panel = spec.shapes["panel"]?.dp ?: 20.dp,
        micro = spec.shapes["micro"]?.dp ?: 8.dp,
    ) } ?: ThemeShapes()
    val shapes = if (active == null) FlakShapes else FlakShapes.copy(
        small = RoundedCornerShape(semanticShapes.chip), medium = RoundedCornerShape(semanticShapes.card),
        large = RoundedCornerShape(semanticShapes.button), extraLarge = RoundedCornerShape(semanticShapes.sheet),
    )
    val metrics = ThemeMetrics(
        active?.metrics?.get("cardPaddingDp")?.dp ?: 12.dp,
        active?.metrics?.get("sectionSpacingDp")?.dp ?: 8.dp,
        active?.metrics?.get("messagePaddingDp")?.dp ?: 12.dp,
        active?.metrics?.get("rowHeightDp")?.dp ?: 48.dp,
        active?.metrics?.get("iconSizeDp")?.dp ?: 22.dp,
        active?.metrics?.get("elevationDp")?.dp ?: 3.dp,
    )
    val layout = ThemeLayout(
        assistantBubble = (active?.metrics?.get("assistantBubble") ?: 1f) >= 0.5f,
        chatSideInset = active?.metrics?.get("chatSideInsetDp")?.dp ?: 16.dp,
        dividedRows = (active?.metrics?.get("dividedRows") ?: 0f) >= 0.5f,
        mutedGroupTitles = (active?.metrics?.get("mutedGroupTitles") ?: 0f) >= 0.5f,
        singleRowComposer = (active?.metrics?.get("singleRowComposer") ?: 0f) >= 0.5f,
    )
    val semanticColors = ThemeSemanticColors(active?.colors?.get("success")?.asThemeColor() ?: ThemeSemanticColors().success, active?.colors?.get("warning")?.asThemeColor() ?: ThemeSemanticColors().warning)
    fun visual(name: String, fallback: Color) = active?.colors?.get(name)?.asThemeColor() ?: fallback
    val visuals = ThemeVisualColors(
        mediaBackground = visual("mediaBackground", if (active == null) Color.Black else colors.surfaceContainerLowest),
        mediaChrome = visual("mediaChrome", if (active == null) Color.Black.copy(alpha = 0.55f) else colors.surfaceContainerHigh),
        mediaText = visual("mediaText", if (active == null) Color.White else colors.onSurface),
        generationBackground = visual("generationBackground", colors.surfaceContainerLowest),
        generationAccent = visual("generationAccent", colors.primary),
        noticeBackground = visual("noticeBackground", if (active == null) Color(0xFF303134) else colors.surfaceContainerHigh),
        noticeText = visual("noticeText", if (active == null) Color.White else colors.onSurface),
        selected = visual("selected", colors.primary), disabled = visual("disabled", colors.onSurfaceVariant),
    )
    CompositionLocalProvider(
        LocalMotion provides Motion(rememberReducedMotion() || active?.motionPreset == "none", active?.motionPreset ?: "standard"),
        LocalDarkTheme provides dark, LocalUserBubbleColors provides bubble, LocalAssistantBubbleColors provides assistantBubble,
        LocalThemeShapes provides semanticShapes, LocalThemeMetrics provides metrics, LocalThemeLayout provides layout,
        LocalThemeSemanticColors provides semanticColors, LocalThemeIconNames provides (active?.icons ?: emptyMap()),
        LocalThemeVisualColors provides visuals,
        LocalThemeCodeText provides active?.typography?.get("code"),
        LocalReferenceChatPalette provides (dark && !useDynamic && (active == null || active.id == "flak.mint")),
        LocalDesignTokens provides DesignTokens(),
    ) {
        MaterialTheme(colorScheme = colors, typography = typography, shapes = shapes, content = content)
    }
}

private fun String.asThemeColor(): Color = Color((substring(1).toLong(16) or 0xFF000000L).toInt())
private fun readableOn(background: Color): Color = if (background.luminance() > 0.179f) Color.Black else Color.White

/** WCAG contrast ratio of two opaque colours (1..21). */
fun contrastRatio(a: Color, b: Color): Float {
    val (hi, lo) = a.luminance().let { la -> b.luminance().let { lb -> if (la >= lb) la to lb else lb to la } }
    return (hi + 0.05f) / (lo + 0.05f)
}

/** Text that stays readable on [background]: the theme's own pair [preferred] while it reads (4.5:1), else black or white. */
fun readableContent(preferred: Color, background: Color): Color =
    if (contrastRatio(preferred, background) >= MIN_TEXT_CONTRAST) preferred else readableOn(background)

const val MIN_TEXT_CONTRAST = 4.5f

internal fun importedColors(base: ColorScheme, theme: ThemeSpec): ColorScheme {
    fun get(name: String, fallback: Color) = theme.colors[name]?.asThemeColor() ?: fallback
    // A pack that sets a container but not its text colour: the base scheme's text belongs to the base's container
    // (light text of a dark base on the pack's light container was unreadable), so the text follows the pack's container.
    fun on(name: String, container: String, fallback: Color) =
        get(name, theme.colors[container]?.asThemeColor()?.let(::readableOn) ?: fallback)
    val primary = get("primary", base.primary)
    val secondary = get("secondary", base.secondary)
    val surface = get("surface", base.surface)
    val background = get("background", base.background)
    val elevated = get("surfaceElevated", base.surfaceContainerHigh)
    val error = get("destructive", base.error)
    return base.copy(
        background = background, onBackground = get("onBackground", get("textPrimary", base.onBackground)),
        surface = surface, onSurface = get("onSurface", get("textPrimary", base.onSurface)),
        surfaceVariant = get("surfaceVariant", base.surfaceVariant),
        surfaceContainerLowest = get("surfaceLowest", get("background", base.surfaceContainerLowest)),
        surfaceContainerLow = get("surfaceLow", get("assistantMessage", base.surfaceContainerLow)),
        surfaceContainer = get("surfaceContainer", get("surfaceVariant", base.surfaceContainer)),
        surfaceContainerHigh = elevated, surfaceContainerHighest = get("surfaceHighest", elevated),
        primary = primary, onPrimary = get("onPrimary", readableOn(primary)),
        primaryContainer = get("primaryContainer", base.primaryContainer), onPrimaryContainer = on("onPrimaryContainer", "primaryContainer", base.onPrimaryContainer),
        secondary = secondary, onSecondary = get("onSecondary", readableOn(secondary)),
        secondaryContainer = get("secondaryContainer", base.secondaryContainer), onSecondaryContainer = on("onSecondaryContainer", "secondaryContainer", base.onSecondaryContainer),
        tertiary = get("tertiary", base.tertiary),
        onTertiary = get("onTertiary", base.onTertiary), tertiaryContainer = get("tertiaryContainer", base.tertiaryContainer),
        onTertiaryContainer = on("onTertiaryContainer", "tertiaryContainer", base.onTertiaryContainer),
        outline = get("border", base.outline), outlineVariant = get("borderSubtle", base.outlineVariant),
        onSurfaceVariant = get("textSecondary", base.onSurfaceVariant),
        error = error, onError = get("onError", if (error == base.error) base.onError else readableOn(error)), errorContainer = get("errorContainer", base.errorContainer),
        onErrorContainer = on("onErrorContainer", "errorContainer", base.onErrorContainer),
    )
}

private fun importedTypography(theme: ThemeSpec): Typography {
    fun style(role: String, base: TextStyle): TextStyle = theme.typography[role]?.let {
        base.copy(fontSize = it.sizeSp.sp, lineHeight = it.lineHeightSp.sp, fontWeight = FontWeight(it.weight))
    } ?: base
    return FlakTypography.copy(
        bodyLarge = style("body", FlakTypography.bodyLarge), bodySmall = style("bodySmall", FlakTypography.bodySmall),
        labelLarge = style("label", FlakTypography.labelLarge), titleLarge = style("title", FlakTypography.titleLarge),
        headlineMedium = style("headline", FlakTypography.headlineMedium),
    )
}

val codeTextStyle = TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
