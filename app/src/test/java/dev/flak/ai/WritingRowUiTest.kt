package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.LocalBrandedWaiting
import dev.flak.ai.ui.chat.LocalSmoothStreaming
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI-26 (the user, 2026-10-21, a screenshot of the main chat with «Пише… · Міркую…»: «це головний чат прибери тут "пише"
 * лиши тільки міркую і в агентах так само»): the main, project and agent chats say only what the model is doing; a character
 * chat — a person writing — keeps «Пише…».
 * UI-63 (the user, 2026-11-02: «прибери слово міркую тільки в персонажах. лиши тільки пише», «через відправку чогось там на мить
 * виникає слово перед міркую»): a character chat says only «Пише…» in every phase, so no word changes under it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WritingRowUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun writingRow(branded: Boolean, status: String = "Thinking", diagnostics: String = ""): String {
        val message = Message(id = "reply", conversationId = "test", role = "assistant", text = "", status = status,
            diagnostics = diagnostics, created = System.currentTimeMillis())
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalSmoothStreaming provides true, LocalBrandedWaiting provides branded) {
                    AssistantMessage(ChatItem.Assistant(message, emptyList(), true), true, {}, {}, {}, {}, {})
                }
            }
        }
        compose.waitForIdle()
        return compose.onAllNodes(hasAnyAncestor(hasTestTag("assistant-writing")), useUnmergedTree = true).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { t -> t.text } }.joinToString(" ")
    }

    @Test fun theMainAndAgentChatsSayOnlyWhatTheModelIsDoing() {
        assertEquals("Міркую…", writingRow(branded = true))
        compose.onRoot().captureRoboImage("build/screens/writing_row_main.png")
    }

    @Test fun aCharacterChatSaysOnlyWriting() {
        assertEquals("Пише…", writingRow(branded = false))
    }

    @Test fun aCharacterChatSaysWritingWhileItConnects() {
        assertEquals("Пише…", writingRow(branded = false, status = "Connecting", diagnostics = "Надсилаю запит…"))
    }

    @Test fun aCharacterChatSaysWritingWhileItUsesTools() {
        assertEquals("Пише…", writingRow(branded = false, status = "ToolCall"))
    }

    @Test fun theMainChatStillSaysItsPhase() {
        assertEquals("Надсилаю запит…", writingRow(branded = true, status = "Connecting", diagnostics = "Надсилаю запит…"))
    }
}
