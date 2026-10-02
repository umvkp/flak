package dev.flak.ai

import dev.flak.ai.data.Message
import dev.flak.ai.data.SummaryRow
import dev.flak.ai.domain.context.IncrementalSummary
import dev.flak.ai.domain.context.summaryBatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IncrementalSummaryTest {
    @Test fun cursorAndTextRoundTripAsOneState() {
        assertEquals(IncrementalSummary("Old facts and a new decision", 107),
            IncrementalSummary.decode(IncrementalSummary("Old facts and a new decision", 107).encode()))
        assertNull(IncrementalSummary.decode(""))
        assertNull(IncrementalSummary.decode("{\"format\":2,\"cursor\":107}"))
        assertEquals(IncrementalSummary("Old facts", 107),
            IncrementalSummary.decode("{\"format\":3,\"text\":\"Old facts\",\"cursor\":107}"))
    }

    @Test fun provenanceAndVersionPersistAtomicallyWithSummaryCursor() {
        val state = IncrementalSummary("Confirmed decision", 42, 3, "message-b", "message-a", "message-b", 123456L, 9)
        assertEquals(state, IncrementalSummary.decode(state.encode()))
    }

    @Test fun batchNeverAdvancesPastOmittedTurn() {
        val rows = (1L..4L).map { SummaryRow(Message(conversationId = "chat", role = "user", text = "turn $it"), it) }
        val selected = summaryBatch(rows, { it.message.text }, maxChars = 12)
        assertEquals(listOf(1L, 2L), selected.map { it.first.seq })
        assertEquals(2L, selected.last().first.seq)
    }

    @Test fun oversizedFirstTurnIsIncludedWhole() {
        val row = SummaryRow(Message(conversationId = "chat", role = "user", text = "a".repeat(100)), 8)
        assertEquals(100, summaryBatch(listOf(row), { it.message.text }, maxChars = 10).single().second.length)
    }
}
