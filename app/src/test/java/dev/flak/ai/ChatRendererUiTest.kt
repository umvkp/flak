package dev.flak.ai

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import dev.flak.ai.domain.theme.BuiltinThemes
import dev.flak.ai.ui.chat.ChatSurfaceTokens
import dev.flak.ai.ui.chat.LocalReplyBubble
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.Markdown
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The chat document as composed: fenced code has one header with the language and a copy button
 * that copies the raw code; a table (also one with `|-|-|` delimiters) is one horizontal viewport;
 * a streamed partial fence becomes one code block without a second card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatRendererUiTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun clipboard() = ApplicationProvider.getApplicationContext<android.content.Context>()
        .getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()

    @Test fun codeHeaderNamesTheLanguageAndCopyCopiesTheRawCodeOfAListItemFence() {
        compose.setContent {
            FlakTheme(mode = "Light", palette = "Default") {
                Column(Modifier.width(380.dp)) {
                    Markdown("1. Встановіть:\n   ```bash\n   npm install \\\n     --save flak   \n\n   ```\n2. Готово.")
                }
            }
        }
        compose.waitForIdle()
        assertEquals("one code surface", 1, compose.onAllNodesWithTag("code-block").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("bash").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Копіювати код").performClick()
        // Trailing spaces and the intentional final blank line stay; the list's indentation does not.
        assertEquals("npm install \\\n  --save flak   \n", clipboard())
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithContentDescription("Скопійовано").fetchSemanticsNodes().size)
    }

    @Test fun aCodeBlockWithoutALanguageIsLabelledCode() {
        compose.setContent { FlakTheme(mode = "Dark", palette = "Default") { Markdown("```\nraw\n```") } }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithText("code").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Копіювати код").performClick()
        assertEquals("raw", clipboard())
    }

    @Test fun aWideTableWithShortDelimitersIsOneHorizontalViewport() {
        compose.setContent {
            FlakTheme(mode = "Light", palette = "Default") {
                Column(Modifier.width(360.dp)) {
                    Markdown("Перед.\n\n| Модель | Провайдер | Можливості | Контекст | Примітки |\n|:-|-|:-:|-:|-|\n| Alpha | OpenRouter | Генерація й аналіз зображень | Дуже великий контекст | Підтримка Markdown |\n\nПісля.")
                }
            }
        }
        compose.waitForIdle()
        val viewports = compose.onAllNodesWithTag("markdown-table-viewport", useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("one table viewport", 1, viewports.size)
        assertTrue("it scrolls horizontally", viewports.single().config[SemanticsProperties.HorizontalScrollAxisRange].maxValue() > 0f)
    }

    // MD-11 (Mark, 2026-10-26): a source column's «…20:01 UTC» ran into the date column's «12.10». Every column has a rule
    // that runs the table's whole height between it and the next one.
    @Test fun columnsOfATableHaveARuleBetweenThem() {
        compose.setContent {
            FlakTheme(mode = "Dark", palette = "Default") {
                Column(Modifier.width(411.dp)) {
                    Markdown("| Твердження | Джерело | Дата |\n|---|---|---|\n| Загроза з Брянська | знімок, 20:01 UTC | 12.10 |\n| Влучання | там же | 13.10 |")
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/screens/markdown_table_rules.png")
        val bounds = compose.onNodeWithTag("markdown-table", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val root = compose.activity.window.decorView
        val shot = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnIdle { root.draw(android.graphics.Canvas(shot)) }
        val left = bounds.left.toInt() + 1; val top = bounds.top.toInt() + 1
        val width = bounds.width.toInt() - 2; val height = bounds.height.toInt() - 2
        fun at(x: Int, y: Int) = shot.getPixel(left + x, top + y)
        // A row's background is its commonest colour; a rule is a column of pixels that differs from it on every row.
        val backgrounds = (0 until height).map { y -> (0 until width).groupingBy { at(it, y) }.eachCount().maxBy { it.value }.key }
        val rules = (0 until width).filter { x -> (0 until height).all { y -> at(x, y) != backgrounds[y] } }
        val separate = rules.fold(mutableListOf<Int>()) { runs, x -> if (runs.isEmpty() || x - runs.last() > 2) runs += x else runs[runs.lastIndex] = x; runs }
        assertEquals("a rule between each pair of the three columns: $rules", 2, separate.size)
    }

    /**
     * MD-12 (the user, 2026-10-27, of Mark's prompt in a code block: «погане візуальне розділення»): on the page of the main,
     * project and agent chats a code block was the page's own tone (#070707 on black, white on #F7FBF9) and had no edge. In every
     * built-in theme it now stands apart from the page around it, measured by pixels.
     */
    @Test fun aCodeBlockOnThePageStandsApartFromItInEveryTheme() {
        val themes = listOf("Light" to BuiltinThemes.DEFAULT, "Dark" to BuiltinThemes.DEFAULT, "Light" to BuiltinThemes.ANTIGRAVITY, "Dark" to BuiltinThemes.ANTIGRAVITY) +
            listOf(BuiltinThemes.MINT, BuiltinThemes.BLUE, BuiltinThemes.ORANGE, BuiltinThemes.PURPLE, BuiltinThemes.SEA_GREEN).map { "Dark" to it }
        var theme by mutableStateOf(themes.first())
        compose.setContent {
            FlakTheme(mode = theme.first, palette = theme.second) {
                CompositionLocalProvider(LocalReplyBubble provides false) {
                    Box(Modifier.fillMaxSize().background(ChatSurfaceTokens.page()).padding(16.dp)) {
                        Markdown("```markdown\n# FLAK DESKTOP\n<role>\nТи — архітектор.\n</role>\n```")
                    }
                }
            }
        }
        themes.forEach { next ->
            compose.runOnIdle { theme = next }
            compose.waitForIdle()
            val bounds = compose.onNodeWithTag("code-block", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val root = compose.activity.window.decorView
            val shot = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            compose.runOnIdle { root.draw(android.graphics.Canvas(shot)) }
            val page = shot.getPixel(bounds.left.toInt() - 8, bounds.center.y.toInt())
            // The header's middle has no text: the block's own tone.
            val block = shot.getPixel(bounds.center.x.toInt(), bounds.top.toInt() + 6)
            val ratio = contrast(page, block)
            assertTrue("${next.second} ${next.first}: page #%06X, code #%06X, contrast %.2f".format(page and 0xFFFFFF, block and 0xFFFFFF, ratio), ratio >= 1.15)
        }
    }

    private fun contrast(a: Int, b: Int): Double {
        fun channel(c: Int) = (c / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        fun luminance(c: Int) = 0.2126 * channel(c shr 16 and 0xFF) + 0.7152 * channel(c shr 8 and 0xFF) + 0.0722 * channel(c and 0xFF)
        val (high, low) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (high + 0.05) / (low + 0.05)
    }

    @Test fun aStreamedFenceBecomesOneCodeBlockAndStaysOneWhenClosed() {
        var text by mutableStateOf("Ось код:\n\n``")
        var streaming by mutableStateOf(true)
        compose.setContent { FlakTheme(mode = "Light", palette = "Default") { Markdown(text, streaming = streaming) } }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag("code-block").fetchSemanticsNodes().size)
        listOf("Ось код:\n\n```kotlin", "Ось код:\n\n```kotlin\nval x", "Ось код:\n\n```kotlin\nval x = 1\n``").forEach { step ->
            compose.runOnIdle { text = step }
            compose.waitForIdle()
            assertEquals(step, 1, compose.onAllNodesWithTag("code-block").fetchSemanticsNodes().size)
        }
        compose.runOnIdle { text = "Ось код:\n\n```kotlin\nval x = 1\n```\n\nГотово."; streaming = false }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag("code-block").fetchSemanticsNodes().size)
        compose.onNodeWithTag("code-block").assertExistsCompat()
        compose.onNodeWithContentDescription("Копіювати код").performClick()
        assertEquals("val x = 1", clipboard())
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsCompat() = fetchSemanticsNode()
}
