package dev.flak.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import dev.flak.ai.ui.components.FlakIcons
import dev.flak.ai.ui.components.SettingsAction
import dev.flak.ai.ui.theme.ClearIconColor
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.ui.theme.LocalUserBubbleColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The user's theme report of 2026-10-16: FlaK Graphite's blue, its user bubble, and the Clear icon in every theme. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeColorFixesTest {
    @get:Rule val compose = createComposeRule()

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }
    /** The node's pixels, drawn from the window (captureToImage waits for a redraw Robolectric never reports). */
    private fun pixelsOf(tag: String): IntArray {
        val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        val root = (compose as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity.window.decorView
        val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(bitmap))
        val x = bounds.left.toInt().coerceAtLeast(0); val y = bounds.top.toInt().coerceAtLeast(0)
        val w = bounds.width.toInt().coerceAtMost(bitmap.width - x); val h = bounds.height.toInt().coerceAtMost(bitmap.height - y)
        return IntArray(w * h).also { bitmap.getPixels(it, 0, w, x, y, w, h) }
    }
    private fun hsv(c: Color) = FloatArray(3).also { android.graphics.Color.colorToHSV(c.toArgb(), it) }

    private class Graphite(val primary: Color, val onPrimary: Color, val container: Color, val onContainer: Color, val surface: Color, val bubble: Color, val onBubble: Color)

    private fun graphite(): Graphite {
        var g: Graphite? = null
        compose.setContent {
            FlakTheme(mode = "Dark", palette = "Graphite") {
                val c = MaterialTheme.colorScheme
                val b = LocalUserBubbleColors.current
                g = Graphite(c.primary, c.onPrimary, c.primaryContainer, c.onPrimaryContainer, c.surface, b.background, b.content)
            }
        }
        compose.waitForIdle()
        return g!!
    }

    /**
     * «Сині кольори занадто яскраві» (2026-10-16): far less saturated than the old #1A88FF. Since 2026-10-19 Graphite is Gemini's
     * (the user: «графіт тему зроби як в додатку джеміні»): its soft pastel blue #A8C7FA is light rather than dark, so only the
     * saturation is held. Text on and with it stays readable.
     */
    @Test fun graphitesBlueIsMutedAndItsTextStaysReadable() {
        val g = graphite()
        val old = hsv(Color(0xFF1A88FF))
        val now = hsv(g.primary)
        assertTrue("saturation ${now[1]} well under ${old[1]}", now[1] <= old[1] - 0.5f)
        assertEquals("Gemini's accent", Color(0xFFA8C7FA), g.primary)
        for (bg in listOf(g.surface, Color(0xFF1F1F1F), Color(0xFF292929)))
            assertTrue("the accent reads on $bg: ${contrast(g.primary, bg)}", contrast(g.primary, bg) >= 4.5f)
        assertTrue("text on the accent: ${contrast(g.onPrimary, g.primary)}", contrast(g.onPrimary, g.primary) >= 4.5f)
        assertTrue("text on its container: ${contrast(g.onContainer, g.container)}", contrast(g.onContainer, g.container) >= 4.5f)
    }

    /** «Бульбашка користувача без заливки»: a fill that stands out from the page, like Mint's, with readable text. */
    @Test fun graphitesUserBubbleIsFilled() {
        val g = graphite()
        assertTrue("the bubble stands out from the page: ${contrast(g.bubble, g.surface)}", contrast(g.bubble, g.surface) >= 1.4f)
        assertTrue("its text reads: ${contrast(g.onBubble, g.bubble)}", contrast(g.onBubble, g.bubble) >= 7f)
    }

    /** The Clear icon is bright red in every theme and state, the disabled one too. */
    @Test fun theClearIconIsBrightRedInEveryThemeEvenDisabled() {
        var palette by androidx.compose.runtime.mutableStateOf("Default")
        var mode by androidx.compose.runtime.mutableStateOf("Light")
        var enabled by androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            FlakTheme(mode = mode, palette = palette) {
                Box(Modifier.testTag("clear")) { SettingsAction("Очистити", FlakIcons.close, enabled = enabled, iconTint = ClearIconColor) {} }
            }
        }
        for (p in listOf("Default", "Mint", "Graphite")) for (m in listOf("Light", "Dark")) for (e in listOf(true, false)) {
            palette = p; mode = m; enabled = e
            compose.waitForIdle()
            val pixels = pixelsOf("clear")
            val red = pixels.count { p -> val c = Color(p); c.red > 0.9f && c.green in 0.15f..0.32f && c.blue in 0.1f..0.28f }
            assertTrue("$palette/$mode/enabled=$enabled: the icon is bright red ($red px)", red >= 12)
        }
    }
}
