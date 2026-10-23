package dev.flak.ai

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI-30 (the user, 2026-10-23, Yulia's reply of 2026-10-22 18:30 on Pixel 10: «…живи тепер із жінкою, яка» and straight on
 * «Можеш ще поскаржитись»). The stored reply was whole — «яка вночі тримає тебе, як плюшевого ведмедя.» and a new paragraph —
 * so the screen hid the paragraph's last line. A character's reply arrives sentence by sentence (LAT-01); every line of
 * every paragraph is drawn in every frame and once it has settled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CharacterReplyClipUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun setup() { smoothParseDispatcher = Dispatchers.Unconfined }
    @After fun teardown() { smoothParseDispatcher = Dispatchers.Default }

    private fun frame() { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle() }

    /** Text views of the reply whose lines do not all show: the view or a parent cuts its laid-out text. */
    private fun clipped(): List<String> = buildList {
        fun walk(view: View) {
            if (view is TextView && view.isShown && view.text.isNotEmpty()) {
                val layout = view.layout
                val needed = (layout?.height ?: 0) + view.totalPaddingTop + view.totalPaddingBottom
                val visible = Rect().also { view.getGlobalVisibleRect(it) }
                if (layout != null && (view.height < needed - 1 || visible.height() < minOf(view.height, needed) - 1))
                    add("«${view.text.toString().takeLast(40)}»: ${layout.lineCount} lines need $needed px, view ${view.height}, visible ${visible.height()}")
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(compose.activity.window.decorView)
    }

    private fun views(): List<String> = buildList {
        fun walk(view: View) {
            if (view is TextView && view.isShown && view.text.isNotEmpty()) {
                val r = Rect().also { view.getGlobalVisibleRect(it) }
                add("${view.text.toString().take(20)}… lines=${view.layout?.lineCount} layoutH=${view.layout?.height} viewH=${view.height} visible=${r.height()}")
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(compose.activity.window.decorView)
    }

    /** Compose texts of the reply whose laid-out lines are not all inside what is drawn of them. */
    private fun clippedTexts(): List<String> = compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction().not() and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult))
        .fetchSemanticsNodes().mapNotNull { node ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            val layout = results.firstOrNull() ?: return@mapNotNull null
            val drawn = node.boundsInWindow.height
            val text = layout.layoutInput.text.text
            "«${text.take(30)}…» ${layout.lineCount} lines ${layout.size.height} px, node ${node.size.height}, drawn $drawn"
                .takeIf { node.size.height < layout.size.height - 1 || drawn < layout.size.height - 1 }
        }

    private var compose_ = false

    @Test fun composeTextKeepsEveryLineOfACharactersReply() { compose_ = true; everyLineOfACharactersReplyShowsAsItArrivesAndAfter() }

    @Test fun everyLineOfACharactersReplyShowsAsItArrivesAndAfter() {
        val whole = "А ніяк 🤣 Терпи, любий. Сам обіцяв не пропадати — от і живи тепер із жінкою, яка вночі тримає тебе, як плюшевого ведмедя.\n\nМожеш ще поскаржитись комусь. Тільки не мені, бо я тільки міцніше притиснусь 😌"
        // What the engine stored as the reply grew: whole sentences as they arrived (ProseReveal), then the end.
        val steps = listOf("А ніяк 🤣 Терпи, любий. ", "А ніяк 🤣 Терпи, любий. Сам обіцяв не пропадати — от і живи тепер із жінкою, яка вночі тримає тебе, як плюшевого ведмедя.",
            whole.substringBefore(" Тільки не мені"), whole)
        var message by mutableStateOf(Message(id = "reply", conversationId = "c", role = "assistant", text = "", status = "Thinking", created = 1))
        compose.setContent {
            FlakTheme(mode = "Dark") {
                CompositionLocalProvider(LocalSmoothStreaming provides true, LocalReplyBubble provides true, LocalGrowSmoothly provides true, LocalBrandedWaiting provides false,
                    LocalComposeProse provides compose_) {
                    AssistantMessage(ChatItem.Assistant(message, emptyList(), true), true, {}, {}, {}, {}, {})
                }
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(3) { frame() }
        val seen = mutableListOf<String>()
        for ((i, text) in steps.withIndex()) {
            message = message.copy(text = text, status = if (i == steps.lastIndex) "Completed" else "Streaming")
            repeat(if (i == steps.lastIndex) 90 else 12) { frame() }
        }
        // Settled: the reply's lines are all drawn.
        repeat(30) { frame(); seen += clipped() + clippedTexts() }
        compose.onRoot().captureRoboImage("build/screens/character_reply_clip${if (compose_) "_compose" else ""}.png")
        assertTrue("every line of the settled reply is drawn: ${seen.distinct()}", seen.isEmpty())
    }
}
