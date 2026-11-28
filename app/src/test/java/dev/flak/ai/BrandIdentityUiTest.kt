package dev.flak.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.components.FlakAppIcon
import dev.flak.ai.ui.components.FlakMark
import dev.flak.ai.ui.components.FlakWordmark
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * BRAND-01 (the user, 2026-10-23: the new identity — the rune mark, the FLAK wordmark, black and white). The logos in the
 * app take the colour of the theme's text, so they are black on a light theme and white on a dark one and never merge
 * with their surface; the app-icon tile turns over with the theme; the launcher icon keeps its mark inside the
 * adaptive icon's safe zone, has a themed (monochrome) layer, and is white in the light mode and black in the dark one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrandIdentityUiTest {
    @get:Rule val compose = createComposeRule()

    private val res = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
    private val shots = File("build/brand-screens").apply { mkdirs() }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /** The node's pixels, drawn from the window (captureToImage waits for a redraw Robolectric never reports), kept as [shot]. */
    private fun shotOf(tag: String, shot: String): android.graphics.Bitmap {
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        val root = (compose as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity.window.decorView
        val whole = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(whole))
        val x = bounds.left.toInt().coerceAtLeast(0); val y = bounds.top.toInt().coerceAtLeast(0)
        val bitmap = android.graphics.Bitmap.createBitmap(whole, x, y, bounds.width.toInt().coerceAtMost(whole.width - x), bounds.height.toInt().coerceAtMost(whole.height - y))
        File(shots, "$shot.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        return bitmap
    }

    /** The colours of the pixels under [tag] and the one most unlike [background] (the logo's ink). */
    private fun inkOf(tag: String, background: Color, shot: String): Color {
        val bitmap = shotOf(tag, shot)
        var ink = background
        for (y in 0 until bitmap.height step 2) for (x in 0 until bitmap.width step 2) {
            val c = Color(bitmap.getPixel(x, y))
            if (contrast(c, background) > contrast(ink, background)) ink = c
        }
        return ink
    }

    @Test
    fun theMarkAndTheWordmarkTakeTheThemesTextColour() {
        var theme by androidx.compose.runtime.mutableStateOf("Light")
        var surface = Color.Unspecified
        compose.setContent {
            FlakTheme(mode = theme, palette = "Default") {
                surface = MaterialTheme.colorScheme.surface
                Row(Modifier.testTag("logo").background(MaterialTheme.colorScheme.surface).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    FlakMark(size = 96.dp)
                    Spacer(Modifier.width(24.dp))
                    FlakWordmark(height = 28.dp)
                }
            }
        }
        for (mode in listOf("Light", "Dark")) {
            theme = mode
            compose.waitForIdle()
            val ink = inkOf("logo", surface, "logo-${mode.lowercase()}")
            assertTrue("$mode: the logo stands out of its surface (contrast ${contrast(ink, surface)})", contrast(ink, surface) >= 7f)
            if (mode == "Light") assertTrue("black on a light theme: $ink", ink.luminance() < 0.1f)
            else assertTrue("white on a dark theme: $ink", ink.luminance() > 0.7f)
        }
    }

    @Test
    fun theAppIconTileTurnsOverWithTheTheme() {
        var theme by androidx.compose.runtime.mutableStateOf("Light")
        compose.setContent {
            FlakTheme(mode = theme, palette = "Default") {
                Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    FlakAppIcon(Modifier.testTag("tile"), size = 96.dp)
                    Spacer(Modifier.width(16.dp))
                    Text("FlaK", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
        for ((mode, tileWhite) in listOf("Light" to true, "Dark" to false)) {
            theme = mode
            compose.waitForIdle()
            val bitmap = shotOf("tile", "tile-${mode.lowercase()}")
            // The tile's own colour: a point inside its rounded edge, left of the mark; the mark: the stem's middle.
            val tile = Color(bitmap.getPixel(bitmap.width / 8, bitmap.height / 2))
            val stem = (0 until bitmap.width).map { Color(bitmap.getPixel(it, bitmap.height * 3 / 4)) }.maxBy { contrast(it, tile) }
            assertEquals("$mode tile", tileWhite, tile.luminance() > 0.5f)
            assertTrue("$mode: the mark is the other colour (contrast ${contrast(stem, tile)})", contrast(stem, tile) >= 7f)
        }
    }

    /**
     * BRAND-01 / AppNightMode (Pixel 10, 8.0.0, 2026-10-23): FlaK set to Light, restarted, then set to System on a dark phone stayed
     * light until the next restart. Android applies the app's own night mode (UiModeManager.setApplicationNightMode, kept for the
     * splash) to the next start of the process, not to the running one: its configuration said «not night» for the rest of its
     * life (dumpsys: mCurrentConfig unchanged, s.1). «System» is the phone's mode, whatever the process's configuration carries.
     */
    @Test
    @Config(qualifiers = "uk-w411dp-h891dp-night-xxhdpi")
    fun systemThemeFollowsThePhoneWhateverTheProcessConfigurationCarries() {
        // The phone is dark: said here, not left to the qualifier. Robolectric's system Resources outlive a test in the full
        // run, and a light one left by an earlier class made this test fail by order alone (8.2.12 full run, alone 4/4).
        val system = android.content.res.Resources.getSystem()
        val before = android.content.res.Configuration(system.configuration)
        val night = android.content.res.Configuration(before).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        @Suppress("DEPRECATION") system.updateConfiguration(night, system.displayMetrics)
        try { assertSystemFollowsThePhone() } finally {
            @Suppress("DEPRECATION") system.updateConfiguration(before, system.displayMetrics)
        }
    }

    private fun assertSystemFollowsThePhone() {
        var dark: Boolean? = null
        compose.setContent {
            val stale = android.content.res.Configuration(androidx.compose.ui.platform.LocalConfiguration.current).apply {
                uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_NO
            }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalConfiguration provides stale) {
                FlakTheme(mode = "System", palette = "Default") { dark = dev.flak.ai.ui.theme.LocalDarkTheme.current }
            }
        }
        compose.waitForIdle()
        assertEquals("the phone is dark, so is FlaK in «System»", true, dark)
    }

    @Test
    fun theLauncherIconKeepsItsMarkInTheSafeZoneWithAThemedLayer() {
        val adaptive = File(res, "mipmap-anydpi-v26/ic_launcher.xml").readText()
        assertTrue("Android 13 themed icon", "<monochrome android:drawable=\"@drawable/ic_launcher_monochrome\"" in adaptive)
        assertEquals(adaptive, File(res, "mipmap-anydpi-v26/ic_launcher_round.xml").readText())
        for (layer in listOf("ic_launcher_foreground", "ic_launcher_monochrome")) {
            val xml = File(res, "drawable/$layer.xml").readText()
            assertTrue("$layer is a 108 dp vector, not a bitmap", "android:viewportWidth=\"108\"" in xml)
            val numbers = Regex("""pathData="([^"]+)"""").find(xml)!!.groupValues[1].let { d -> Regex("""(-?[\d.]+),(-?[\d.]+)""").findAll(d).map { it.groupValues[1].toFloat() to it.groupValues[2].toFloat() }.toList() }
            assertTrue(numbers.size > 10)
            val farthest = numbers.maxOf { (x, y) -> kotlin.math.hypot(x - 54f, y - 54f) }
            assertTrue("$layer: every point within the 33 dp safe circle, farthest $farthest", farthest <= 33f)
        }
        assertTrue("the foreground draws no tile of its own (the launcher's mask is the shape)", File(res, "drawable/ic_launcher_foreground.xml").readText().split("<path").size == 2)
        // White with the black mark in the light mode, black with the white mark in the dark one; the splash the same.
        fun colors(dir: String) = Regex("""<color name="([^"]+)">([^<]+)</color>""").findAll(File(res, "$dir/colors.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        val day = colors("values")
        val night = colors("values-night")
        fun hex(v: String, all: Map<String, String>): String = if (v.startsWith("@color/")) hex(all.getValue(v.removePrefix("@color/")), all) else v
        for (name in listOf("ic_launcher_background", "ic_launcher_mark", "splash_background", "splash_mark"))
            assertNotEquals(name, hex(day.getValue(name), day), hex(night.getValue(name), day + night))
        assertEquals("#FFFFFFFF", hex(day.getValue("ic_launcher_background"), day))
        assertEquals("#FF0A0A0A", hex(night.getValue("ic_launcher_background"), day + night))
        assertTrue("the status bar's icon is a white silhouette", "android:fillColor=\"#FFFFFFFF\"" in File(res, "drawable/ic_notification.xml").readText())
        assertTrue("the splash shows the mark", "@drawable/ic_splash" in File(res, "values/styles.xml").readText())
    }
}
