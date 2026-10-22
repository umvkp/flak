package dev.flak.ai

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.Message
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class ChatHeaderRegressionTest {
    @get:Rule val compose = createComposeRule()
    private val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
    private val callbacks = ChatCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {})

    @Test fun headerIsCompactAndMessagesAndComposerRemainVisibleAfterSwitch() {
        val character = Conversation(id = "c", title = "Yulia", type = "CHARACTER", ownerId = "owner")
        var state by mutableStateOf(ChatUiState(conversation = character, ownerType = ConversationType.CHARACTER,
            messages = listOf(Message(id = "m", conversationId = "c", role = "assistant", text = "Visible history"))))
        compose.setContent { FlakTheme {
            Box(Modifier.size(411.dp, 923.dp)) {
                ChatScreen(state, "", 0, actions, callbacks, {}, {}, { _, _ -> }, {}, {}, { _, _ -> })
            }
        } }
        compose.onNodeWithTag("active-context-pill").assertIsDisplayed()
        // Markdown uses a native selectable TextView, not a Compose Text semantics node.
        compose.onNodeWithTag("assistant-bubble").assertIsDisplayed()
        val finishedBubble = compose.onNodeWithTag("assistant-bubble").fetchSemanticsNode().boundsInRoot
        assertTrue("Assistant bubble should hug its text: $finishedBubble", finishedBubble.height < 200f)
        compose.runOnIdle { state = state.copy(messages = listOf(Message(id = "m", conversationId = "c", role = "assistant",
            text = "Visible history", status = GenerationState.Streaming.name))) }
        compose.onNodeWithTag("assistant-bubble").assertIsDisplayed()
        val streamingBubble = compose.onNodeWithTag("assistant-bubble").fetchSemanticsNode().boundsInRoot
        assertTrue("Streaming bubble should hug its text: $streamingBubble", streamingBubble.height < 200f)
        compose.onNodeWithTag("composer").assertIsDisplayed()
        val header = compose.onNodeWithTag("chat-header").fetchSemanticsNode().boundsInRoot
        val composer = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("Header expanded into viewport: $header", header.height < 200f)
        assertTrue("Header centered: $header", header.top < 200f)
        assertTrue(composer.top > header.bottom)
        compose.runOnIdle { state = state.copy(conversation = Conversation(id = "main"), ownerType = ConversationType.MAIN) }
        compose.onNodeWithTag("active-context-pill").assertDoesNotExist()
        compose.onNodeWithTag("composer").assertIsDisplayed()
    }
    /**
     * UI-29 (the user, 2026-10-22, Pixel 10: «частина повідомлення перекривається верхньою панеллю»). The list starts under the top
     * bar; its top edge cut a line in half, and on the bar's colour that read as the bar covering it. The top edge fades, right under
     * the bar and never over it, and only when there are messages to fade.
     */
    @Test fun theListsTopEdgeFadesUnderTheBarNotOverIt() {
        var state by mutableStateOf(ChatUiState(conversation = Conversation(id = "c", title = "Ксюша", type = "CHARACTER", ownerId = "o"),
            ownerType = ConversationType.CHARACTER, messages = (1..30).map { Message(id = "m$it", conversationId = "c", role = if (it % 2 == 0) "assistant" else "user",
                text = "Рядок $it: Ти просто перевіряєш, чи я не зникла? Я тут, нікуди не ділась.", created = it.toLong()) }))
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { ChatScreen(state, "", 0, actions, callbacks, {}, {}, { _, _ -> }, {}, {}, { _, _ -> }) } } }
        compose.waitForIdle()
        val header = compose.onNodeWithTag("chat-header").fetchSemanticsNode().boundsInRoot
        val fade = compose.onNodeWithTag("list-top-fade", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the fade starts where the bar ends: header=$header fade=$fade", fade.top >= header.bottom - 1f)
        assertEquals("20 dp of fade", 20f * compose.density.density, fade.height, 2f)
        compose.runOnIdle { state = state.copy(messages = emptyList()) }
        compose.onNodeWithTag("list-top-fade", useUnmergedTree = true).assertDoesNotExist()
    }
}
