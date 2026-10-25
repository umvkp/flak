package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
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
        var reference: Boolean = false, var tiles: Map<String, Color> = emptyMap())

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
                    s.tiles = sectionTileColors()
                }
            }
        }
        compose.waitForIdle()
        return Seen(s.primary, s.background, s.bubble, s.reference, s.tiles)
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
        assertEquals("Sea Green is the user's #20B2AA", hex("#20B2AA"), seen(BuiltinThemes.SEA_GREEN).primary)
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
        (listOf(BuiltinThemes.DEFAULT to "Light", BuiltinThemes.DEFAULT to "Dark", BuiltinThemes.MINT to "Dark") + AccentTheme.entries.map { it.palette to "Dark" }).forEach { (palette, mode) ->
            val s = seen(palette, mode)
            assertEquals("$palette $mode: «Очищення» is the Clear red", ClearIconColor, s.tiles.getValue("cleanup"))
            s.tiles.filterKeys { it != "cleanup" }.forEach { (id, c) -> assertEquals("$palette $mode: «$id» is the accent", s.primary, c) }
        }
    }
}
