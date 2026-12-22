package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.LocalBrandedWaiting
import dev.flak.ai.ui.chat.LocalReplyBubble
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-28 (the user, 2026-10-22, Pixel 10, Character 1: «на першому скріні міркування вийшло за бульбашку»). Over «М? 🙃 Тут я, зай. Що
 * сталось?» the label «DeepSeek V4.1 Flash · міркування секунду» was wider than the bubble: it filled the row. In a character chat
 * a person writes (UI-26): the label says the model, never how long it reasoned, and is never wider than its bubble. The main chat
 * keeps the reasoning time on its full-width line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class ReplyLabelUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val reply = Message(id = "r1", conversationId = "c", role = "assistant", text = "М? 🙃\n\nТут я, зай. Що сталось?", status = "Completed",
        model = "deepseek/deepseek-v4.1-flash", created = 1, meta = JSONObject().put("thoughtMs", 1200).toString())

    private fun show(characterChat: Boolean, message: Message = reply) = compose.setContent {
        FlakTheme {
            CompositionLocalProvider(LocalBrandedWaiting provides !characterChat, LocalReplyBubble provides characterChat) {
                AssistantMessage(ChatItem.Assistant(message, emptyList(), true), false, {}, {}, {}, {}, {})
            }
        }
    }

    @Test fun evenLegacyThreeParagraphRepliesStayInOneBubble() {
        show(true, reply.copy(text = "Я тут.\n\nЗавершую роботу.\n\nА ти?", meta = """{"shortMessages":true}"""))
        compose.waitForIdle()
        compose.onNodeWithTag("assistant-bubble").assertExists()
        compose.onNodeWithTag("short-reply-0").assertDoesNotExist()
    }

    @Test fun aCharacterChatsLabelStaysWithinItsBubbleWithoutTheReasoningTime() {
        show(characterChat = true)
        compose.waitForIdle()
        val label = compose.onNodeWithTag("assistant-model").fetchSemanticsNode()
        val bubble = compose.onNodeWithTag("assistant-bubble").fetchSemanticsNode()
        assertTrue("label ${label.size.width} px within bubble ${bubble.size.width} px", label.size.width <= bubble.size.width)
        val text = label.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
        assertFalse("a person writes here: $text", text.contains("міркування"))
        assertTrue(text, text.contains("deepseek-v4.1-flash") || text.contains("DeepSeek"))
    }

    /** UI-28 changed by the user (2026-10-30: «міркування секунду оці слова» прибери): the main chat's label is the model's name too. */
    @Test fun theMainChatsLabelNamesTheModelOnly() {
        show(characterChat = false)
        compose.waitForIdle()
        val text = compose.onNodeWithTag("assistant-model").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
        assertFalse(text, text.contains("міркування"))
        assertTrue(text, text.contains("deepseek-v4.1-flash") || text.contains("DeepSeek"))
    }
}
