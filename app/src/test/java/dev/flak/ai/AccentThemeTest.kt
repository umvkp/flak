package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.flak.ai.domain.theme.BuiltinThemes
import dev.flak.ai.ui.settings.sectionTileColors
import dev.flak.ai.ui.theme.AccentTheme
import dev.flak.ai.ui.theme.ChatBubbleColors
import dev.flak.ai.ui.theme.ClearIconColor
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.ui.theme.LocalReferenceChatPalette
import dev.flak.ai.ui.theme.LocalUserBubbleColors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The accent themes Blue, Orange, Purple and Sea Green (the user, 2026-10-25: «зроби таку акцентну тему. не міняй анімації чи щось
 * таке. е просто кольоровий акцент», «за зразок візьми … мінт або дефолт», «додай ще тему Оранжевий і Пурпурний i Sea green»):
 * Mint with its accent as the primary and the accent's deep shade as the user's bubble; the settings tiles are one colour in every
 * theme, «Очищення» the bright Clear red.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class AccentThemeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class Seen(var primary: Color = Color.Unspecified, var background: Color = Color.Unspecified, var bubble: ChatBubbleColors? = null,
        var reference: Boolean = false, var tiles: Map<String, Color> = emptyMap(), var activity: Color = Color.Unspecified,
        var notice: dev.flak.ai.ui.components.NoticePalette? = null)

    private val params = androidx.compose.runtime.mutableStateOf(BuiltinThemes.DEFAULT to "Dark")
    private val s = Seen()
    private var started = false

    /** One composition (a test rule sets its content once); each look changes what the theme is given. */
    private fun seen(palette: String, mode: String = "Dark"): Seen {
        params.value = palette to mode
        if (!started) {
            started = true
            compose.setContent {
                val (p, m) = params.value
                FlakTheme(mode = m, palette = p) {
                    s.primary = MaterialTheme.colorScheme.primary; s.background = MaterialTheme.colorScheme.background
                    s.bubble = LocalUserBubbleColors.current; s.reference = LocalReferenceChatPalette.current
                    s.tiles = sectionTileColors(); s.activity = dev.flak.ai.ui.theme.LocalThemeVisualColors.current.activity
                    s.notice = dev.flak.ai.ui.components.noticePalette(MaterialTheme.colorScheme,
                        dev.flak.ai.ui.theme.LocalThemeSemanticColors.current, dev.flak.ai.data.Notices.Tone.SUCCESS)
                }
            }
        }
        compose.waitForIdle()
        return Seen(s.primary, s.background, s.bubble, s.reference, s.tiles, s.activity, s.notice)
    }

    private fun hex(c: String) = Color((c.substring(1).toLong(16) or 0xFF000000L).toInt())

    @Test fun eachAccentThemeIsItsAccentAndItsDeepShadeTheUsersBubble() {
        AccentTheme.entries.forEach { theme ->
            val s = seen(theme.palette)
            assertEquals(theme.name, hex(theme.accent), s.primary)
            assertEquals(theme.name, hex(theme.bubble), s.bubble!!.background)
            assertEquals(theme.name, Color.White, s.bubble!!.content)
            assertTrue("${theme.name} is drawn as the reference chat, as Mint", s.reference)
        }
        assertEquals("Sea Green is #00A9B5, apart from Mint's #4FB393", hex("#00A9B5"), seen(BuiltinThemes.SEA_GREEN).primary)
    }

    /** Mint and the accent themes are dark palettes: the light mode does not make them light (the user: «перевір як виглядатимуть на світлій темі»). */
    @Test fun theAccentThemesStayDarkInTheLightMode() {
        val mint = seen(BuiltinThemes.MINT, "Dark")
        AccentTheme.entries.forEach { theme ->
            val light = seen(theme.palette, "Light")
            assertEquals(theme.name, mint.background, light.background)
            assertEquals(theme.name, hex(theme.accent), light.primary)
        }
    }

    /** What is drawn on Sea Green's light accent is its dark shade, readable (≥ 4.5:1), as on Mint; white was 2.9:1. */
    @Test fun seaGreensSendArrowIsReadable() {
        fun lum(c: Color) = 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
        val accent = hex(AccentTheme.SEA_GREEN.accent); val on = hex(AccentTheme.SEA_GREEN.onAccent)
        val ratio = (maxOf(lum(accent), lum(on)) + 0.05) / (minOf(lum(accent), lum(on)) + 0.05)
        assertTrue("Sea Green's arrow on its accent: $ratio", ratio >= 4.5)
    }

    private fun lin(v: Float): Double = if (v <= 0.03928f) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)

    /** The waiting mark («Міркую…») is the chosen theme's colour; Default keeps FlaK's teal (its primary is grey). */
    @Test fun theWaitingMarkIsTheThemesColour() {
        AccentTheme.entries.forEach { assertEquals(it.name, hex(it.accent), seen(it.palette).activity) }
        assertEquals(hex("#4FB393"), seen(BuiltinThemes.MINT).activity)
        assertEquals(dev.flak.ai.ui.theme.Brand.Teal, seen(BuiltinThemes.DEFAULT).activity)
    }

    /**
     * «Зображення збережено · Відкрити» is the theme's colour (the user: «повідомлення кольорами мінт хоча стоїть синя»): the accent, or
     * the accent drawn lighter where it is short of 4.5:1 on the notice (Blue, Purple), never Mint's green.
     */
    @Test fun aDoneNoticeIsTheThemesColour() {
        fun contrast(a: Color, b: Color) = (maxOf(a.luminance(), b.luminance()) + 0.05f) / (minOf(a.luminance(), b.luminance()) + 0.05f)
        fun hue(c: Color): Float { val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c.toArgb(), hsv); return hsv[0] }
        AccentTheme.entries.forEach { theme ->
            val n = seen(theme.palette).notice!!
            assertEquals(theme.name, n.icon, n.action)
            assertTrue("${theme.name}: ${contrast(n.action, n.container)}", contrast(n.action, n.container) >= 4.5f)
            assertEquals("${theme.name}'s notice keeps its hue", hue(hex(theme.accent)), hue(n.action), 12f)
        }
        assertEquals(hex("#FF7A59"), seen(BuiltinThemes.ORANGE).notice!!.action)
    }

    @Test fun onlyTheAccentDiffersFromMint() {
        val mint = seen(BuiltinThemes.MINT)
        AccentTheme.entries.forEach { theme ->
            val s = seen(theme.palette)
            assertEquals(mint.background, s.background)
            assertNotEquals(mint.primary, s.primary)
        }
    }

    @Test fun theAccentThemesAreBuiltIn() {
        AccentTheme.entries.forEach { assertTrue(it.palette, BuiltinThemes.isBuiltin(it.palette)) }
        assertEquals(listOf("Blue", "Orange", "Purple", "SeaGreen"), AccentTheme.entries.map { it.palette })
    }

    /** The user's bubble moved into the theme from the chat's own override: Default's dark chat keeps its green, light its graphite. */
    @Test fun defaultsBubbleIsUnchanged() {
        val dark = seen(BuiltinThemes.DEFAULT)
        assertEquals(Color(0xFF032B23), dark.bubble!!.background)
        assertEquals(Color.White, dark.bubble!!.content)
        assertTrue(dark.reference)
        val light = seen(BuiltinThemes.DEFAULT, mode = "Light")
        assertFalse(light.reference)
        assertNotEquals(Color(0xFF032B23), light.bubble!!.background)
        assertEquals(Color(0xFF032B23), seen(BuiltinThemes.MINT).bubble!!.background)
    }

    @Test fun theSettingsTilesAreOneColourAndCleanupIsTheClearRed() {
        (listOf(BuiltinThemes.DEFAULT to "Light", BuiltinThemes.DEFAULT to "Dark", BuiltinThemes.ANTIGRAVITY to "Light", BuiltinThemes.ANTIGRAVITY to "Dark", BuiltinThemes.ANTIGRAVITY_GREEN to "Light", BuiltinThemes.ANTIGRAVITY_GREEN to "Dark", BuiltinThemes.MINT to "Dark") + AccentTheme.entries.map { it.palette to "Dark" }).forEach { (palette, mode) ->
            val s = seen(palette, mode)
            assertEquals("$palette $mode: «Очищення» is the Clear red", ClearIconColor, s.tiles.getValue("cleanup"))
            s.tiles.filterKeys { it != "cleanup" }.forEach { (id, c) -> assertEquals("$palette $mode: «$id» is the accent", s.primary, c) }
        }
    }

    @Test fun antigravityThemeSupportsLightAndDarkWithReadableContrastAndOrbitColors() {
        assertTrue(BuiltinThemes.isBuiltin(BuiltinThemes.ANTIGRAVITY))
        val dark = seen(BuiltinThemes.ANTIGRAVITY, "Dark")
        val light = seen(BuiltinThemes.ANTIGRAVITY, "Light")
        assertNotEquals(dark.background, light.background)
        assertNotEquals(dark.primary, light.primary)
        assertFalse(dark.reference)
        assertFalse(light.reference)
        assertEquals(hex("#101010"), dark.background)
        assertEquals(hex("#222224"), dark.bubble!!.background)
        assertEquals(hex("#2B93EB"), dark.activity)
        assertEquals(hex("#0070C9"), light.activity)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(dark.primary, dark.background) >= 4.5f)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(light.primary, light.background) >= 4.5f)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(dark.bubble!!.content, dark.bubble!!.background) >= 4.5f)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(light.bubble!!.content, light.bubble!!.background) >= 4.5f)
    }

    @Test fun antigravityGreenThemeSupportsLightAndDarkWithEmeraldAccentAndReadableContrast() {
        assertTrue(BuiltinThemes.isBuiltin(BuiltinThemes.ANTIGRAVITY_GREEN))
        val dark = seen(BuiltinThemes.ANTIGRAVITY_GREEN, "Dark")
        val light = seen(BuiltinThemes.ANTIGRAVITY_GREEN, "Light")
        assertNotEquals(dark.background, light.background)
        assertNotEquals(dark.primary, light.primary)
        assertFalse(dark.reference)
        assertFalse(light.reference)
        assertEquals(hex("#101010"), dark.background)
        assertEquals(hex("#F8F8FA"), light.background)
        assertEquals(hex("#10B981"), dark.primary)
        assertEquals(hex("#047857"), light.primary)
        assertEquals(hex("#222224"), dark.bubble!!.background)
        assertEquals(hex("#34D399"), dark.activity)
        assertEquals(hex("#047857"), light.activity)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(dark.primary, dark.background) >= 4.5f)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(light.primary, light.background) >= 4.5f)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(dark.bubble!!.content, dark.bubble!!.background) >= 4.5f)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(light.bubble!!.content, light.bubble!!.background) >= 4.5f)
        assertTrue(dark.notice!!.container.luminance() >= 0f && dev.flak.ai.ui.theme.contrastRatio(dark.notice!!.action, dark.notice!!.container) >= 4.5f)
        assertTrue(dev.flak.ai.ui.theme.contrastRatio(light.notice!!.action, light.notice!!.container) >= 4.5f)
    }
}
