package dev.flak.ai

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
    @get:Rule val compose = createComposeRule()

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
