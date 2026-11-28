package dev.flak.ai

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.chat.ChatSurfaceTokens
import dev.flak.ai.ui.chat.LocalComposeProse
import dev.flak.ai.ui.chat.Markdown
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI-41 (the user on 9.0.0-alpha.1, Pixel 10: «при гортанні шрифт трошки розширюється», «шрифт рухається в сторони при
 * взаємодії»): a reply's words stay on the lines they were shown on. A block that streamed broke its lines greedily, and only the
 * block's own composition remembered it had streamed: the list disposes a reply scrolled off the screen, and when it came back it
 * was laid out again by the paragraph strategy — its words moved to other lines in front of the user. One strategy for every
 * block, streamed or from history, on both paths (Compose text and the Markwon view).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReplyLineBreaksUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A paragraph whose lines differ between the greedy and the paragraph strategy at [WIDTH] (checked in the test). */
    private val paragraph = "London розташований на обох берегах Дніпра, і його історія налічує понад півтори тисячі років. " +
        "Тут збереглися Софійський собор, Києво-Печерська лавра, Золоті ворота та численні будинки дев'ятнадцятого століття, " +
        "а на схилах над річкою тягнуться парки, звідки видно Поділ, Оболонь і лівобережні масиви аж до самого обрію."

    private var streaming by mutableStateOf(true)
    private var shown by mutableStateOf(true)

    private fun show(composeText: Boolean, streamed: Boolean, strategies: MutableMap<LineBreak, List<String>>? = null) {
        streaming = streamed
        shown = true
        compose.setContent {
            FlakTheme(mode = "Dark") {
                Surface {
                    CompositionLocalProvider(LocalComposeProse provides composeText) {
                        if (strategies != null) {
                            val measurer = rememberTextMeasurer()
                            val style = ChatSurfaceTokens.proseStyle()
                            val width = with(androidx.compose.ui.platform.LocalDensity.current) { WIDTH.roundToPx() }
                            listOf(LineBreak.Simple, LineBreak.Paragraph).forEach { strategy ->
                                strategies[strategy] = measurer.measure(AnnotatedString(paragraph), style.copy(lineBreak = strategy),
                                    constraints = Constraints(maxWidth = width)).lines()
                            }
                        }
                        Box(Modifier.width(WIDTH)) {
                            if (shown) Markdown(paragraph, streaming = streaming, smooth = true)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun TextLayoutResult.lines(): List<String> {
        val text = layoutInput.text.text
        return (0 until lineCount).map { text.substring(getLineStart(it), getLineEnd(it)).trim() }
    }

    /** The reply's lines as drawn, by whichever path drew them. */
    private fun drawnLines(composeText: Boolean): List<String> = if (composeText) {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)).fetchSemanticsNodes().flatMap { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            results.firstOrNull()?.lines().orEmpty()
        }
    } else buildList {
        fun walk(view: View) {
            if (view is android.widget.TextView && view.isShown && view.text.isNotEmpty()) {
                val layout = view.layout ?: return
                val text = view.text.toString()
                for (i in 0 until layout.lineCount) add(text.substring(layout.getLineStart(i), layout.getLineEnd(i)).trim())
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(compose.activity.window.decorView)
    }

    /** Streamed, settled, scrolled off the screen and back (composed again, as a reply from the history): the same lines each time. */
    private fun aReplyKeepsItsLines(composeText: Boolean) {
        val strategies = mutableMapOf<LineBreak, List<String>>()
        show(composeText, streamed = true, strategies)
        assertNotEquals("the paragraph tells the two strategies apart at this width", strategies[LineBreak.Simple], strategies[LineBreak.Paragraph])
        val whileStreaming = drawnLines(composeText)
        assertTrue("drawn: $whileStreaming", whileStreaming.size > 3)

        streaming = false
        compose.waitForIdle()
        assertEquals("the reply settled", whileStreaming, drawnLines(composeText))

        // The list disposes a reply scrolled off the screen and composes it again when it comes back: a block that is not streaming,
        // as a reply from the history is.
        shown = false
        compose.waitForIdle()
        shown = true
        compose.waitForIdle()
        assertEquals("the reply scrolled back", whileStreaming, drawnLines(composeText))
    }

    @Test fun aReplyKeepsItsLinesOnCompose() = aReplyKeepsItsLines(composeText = true)

    @Test fun aReplyKeepsItsLinesOnTheMarkwonView() = aReplyKeepsItsLines(composeText = false)

    private companion object {
        val WIDTH = 350.dp
    }
}
