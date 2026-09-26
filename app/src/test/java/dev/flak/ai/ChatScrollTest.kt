package dev.flak.ai

import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.shouldForceFollow
import org.junit.Assert.*
import org.junit.Test

/**
 * dev.20 section 42 P0 device fail: the chat viewport jumped to the bottom while the user was
 * deliberately scrolled up rereading earlier history, because ANY growth of the message list forced
 * `follow = true` regardless of what was actually appended or where the user currently was. Root
 * cause isolated to one line in ChatScreen.kt's `MessageList`; [shouldForceFollow] is the extracted,
 * pure decision it now makes, tested here without needing a full Compose/LazyColumn harness.
 */
class ChatScrollTest {
    private fun user(text: String = "hi") = ChatItem.User(Message(conversationId = "c", role = "user", text = text))

    private fun assistant(text: String = "ok") = ChatItem.Assistant(Message(conversationId = "c", role = "assistant", text = text), emptyList(), true)

    private fun tool() = ChatItem.Tool(Message(conversationId = "c", role = "tool", text = "tool"))

    @Test
    fun aNewUserMessageAlwaysForcesFollowingToTheEnd() {
        assertTrue("the user's own new message is the one unambiguous 'take me to the bottom' signal", shouldForceFollow(user()))
    }

    @Test
    fun aNewAssistantReplyNeverForcesFollowingOnItsOwn() {
        assertFalse("a background reply must never steal the reading position on its own", shouldForceFollow(assistant()))
    }

    @Test
    fun aNewToolCardNeverForcesFollowingOnItsOwn() {
        assertFalse("a background tool card (e.g. an autonomous action from an OLDER turn) must never steal the reading position", shouldForceFollow(tool()))
    }

    @Test
    fun anEmptyListNeverForcesFollowing() {
        assertFalse(shouldForceFollow(null))
    }
}
