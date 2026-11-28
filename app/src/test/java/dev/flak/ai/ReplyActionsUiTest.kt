package dev.flak.ai

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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

/** Bounded, direct row test: the network can finish before the reveal has shown its last lines. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReplyActionsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun setup() { smoothParseDispatcher = Dispatchers.Unconfined }
    @After fun teardown() { smoothParseDispatcher = Dispatchers.Default }

    private fun frame() { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle() }
    private fun displayed(): String = buildString {
        fun walk(view: View) {
            if (view is TextView && view.isShown) append(view.text)
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(compose.activity.window.decorView)
    }

    @Test fun actionsWaitForTheLastRevealedLineAndThenStayInPlace() {
        var message by mutableStateOf(Message(id = "reply", conversationId = "test", role = "assistant", text = "Початок. ", status = "Streaming", created = 1))
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalSmoothStreaming provides true) {
                    AssistantMessage(ChatItem.Assistant(message, emptyList(), true), true, {}, {}, {}, {}, {})
                }
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(3) { frame() }
        val ending = "Кінець перевірки."
        message = message.copy(text = message.text + "Рядки надходять швидше, ніж з'являються на екрані. ".repeat(12) + ending, status = "Completed")
        var waitingFrames = 0
        repeat(25) {
            frame()
            if (!displayed().contains(ending)) {
                waitingFrames++
                compose.onNodeWithContentDescription("Копіювати відповідь").assertIsNotEnabled()
            }
        }
        assertTrue("the test actually observes the reveal backlog", waitingFrames > 0)
        repeat(15) { frame() }
        assertTrue(displayed().contains(ending))
        compose.onNodeWithContentDescription("Копіювати відповідь").assertIsEnabled()
        val y = compose.onNodeWithContentDescription("Копіювати відповідь").fetchSemanticsNode().positionInRoot.y
        repeat(12) { frame(); assertEquals(y, compose.onNodeWithContentDescription("Копіювати відповідь").fetchSemanticsNode().positionInRoot.y, 0.5f) }
        compose.onRoot().captureRoboImage("build/screens/reply_actions_settled.png")
    }

    // FILE-09 (Mark, 2026-10-26): the XLSX was made mid-run and its card was pushed down by every line streamed above it.
    @Test fun aFileMadeMidRunAppearsUnderTheReplyOnlyOnceItsTextIsAllShown() {
        val file = java.io.File(compose.activity.filesDir, "media/artifact-1.xlsx").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(16)) }
        val meta = """{"files":[{"id":"1","name":"london.xlsx","mime":"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet","size":16,"path":"${file.absolutePath}","generated":true}]}"""
        var message by mutableStateOf(Message(id = "reply", conversationId = "test", role = "assistant", text = "Звіт. ", status = "Streaming", created = 1, meta = meta))
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalSmoothStreaming provides true) {
                    AssistantMessage(ChatItem.Assistant(message, emptyList(), true), true, {}, {}, {}, {}, {})
                }
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(3) { frame() }
        compose.onNodeWithTag("generated-file").assertDoesNotExist()
        val ending = "Кінець звіту."
        message = message.copy(text = message.text + "Ще рядок звіту, що з'являється після файлу. ".repeat(12), status = "Streaming")
        repeat(10) { frame(); compose.onNodeWithTag("generated-file").assertDoesNotExist() }
        message = message.copy(text = message.text + ending, status = "Completed")
        repeat(40) {
            frame()
            if (!displayed().contains(ending)) compose.onNodeWithTag("generated-file").assertDoesNotExist()
        }
        assertTrue(displayed().contains(ending))
        compose.onNodeWithTag("generated-file").assertExists()
        val y = compose.onNodeWithTag("generated-file").fetchSemanticsNode().positionInRoot.y
        repeat(12) { frame(); assertEquals(y, compose.onNodeWithTag("generated-file").fetchSemanticsNode().positionInRoot.y, 0.5f) }
    }

    @Test fun aFinishedReplyFromTheHistoryShowsItsFileAtOnce() {
        val meta = """{"files":[{"id":"1","name":"notes.md","mime":"text/markdown","size":4,"path":"/nowhere/notes.md","generated":true}]}"""
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalSmoothStreaming provides true) {
                    AssistantMessage(ChatItem.Assistant(Message(id = "old", conversationId = "test", role = "assistant", text = "Готово.", status = "Completed", created = 1, meta = meta), emptyList(), true), true, {}, {}, {}, {}, {})
                }
            }
        }
        compose.onNodeWithTag("generated-file").assertExists()
    }
}
