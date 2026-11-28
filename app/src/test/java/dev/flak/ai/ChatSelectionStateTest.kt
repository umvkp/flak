package dev.flak.ai

import dev.flak.ai.ui.chat.ChatSelectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatSelectionStateTest {
    @Test fun selectionSurvivesViewRecyclingAndBelongsToOneMessageBlock() {
        val state = ChatSelectionState()
        state.capture("reply-a:0", 12, 31)
        assertEquals(12 until 31, state.range("reply-a:0", 100))
        assertNull(state.range("reply-b:0", 100))
        assertNull(state.range("reply-a:0", 20))
        state.activate("reply-b:0")
        state.capture("reply-b:0", 2, 5)
        assertNull(state.range("reply-a:0", 100))
        assertEquals(2 until 5, state.range("reply-b:0", 100))
    }
}
