package dev.flak.ai

import dev.flak.ai.data.Message
import dev.flak.ai.data.SummaryRow
import dev.flak.ai.domain.context.IncrementalSummary
import dev.flak.ai.domain.context.summaryBatch
import dev.flak.ai.domain.context.timedTurns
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
        // A state of an older format keeps its number: a character's is told again as an account (CTX-13).
        assertEquals(IncrementalSummary("Old facts", 107, format = 3),
            IncrementalSummary.decode("{\"format\":3,\"text\":\"Old facts\",\"cursor\":107}"))
    }

    /** CTX-13: the account is stored as its parts, oldest first; the text is their join. */
    @Test fun theAccountRoundTripsAsItsParts() {
        val account = IncrementalSummary("", 9).plus("Вечір: вони зустрілися.").plus("Ніч: домовилися про суботу.")
        assertEquals(listOf("Вечір: вони зустрілися.", "Ніч: домовилися про суботу."), account.parts)
        assertEquals("Вечір: вони зустрілися.\n\nНіч: домовилися про суботу.", account.text)
        assertEquals(account, IncrementalSummary.decode(account.encode()))
        val condensed = account.plus("Ранок.").condensed("Вечір і ніч коротко.")
        assertEquals(listOf("Вечір і ніч коротко.", "Ніч: домовилися про суботу.", "Ранок."), condensed.parts)
    }

    /** A batch is sent the newest parts within REFERENCE_CHARS, the newest always: a failing condensation never grows every request. */
    @Test fun aBatchIsGivenTheNewestPartsForReference() {
        val account = IncrementalSummary("", 9).plus("a".repeat(7_000)).plus("b".repeat(5_000)).plus("c".repeat(4_000))
        assertEquals("b".repeat(5_000) + "\n\n" + "c".repeat(4_000), account.reference())
        assertEquals("the newest part is given whole", "d".repeat(20_000), account.plus("d".repeat(20_000)).reference())
        assertEquals("", IncrementalSummary("", 9).reference())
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

    /** CTX-19: Персонаж 1's account (05–08.11) told what happened and never when — the summary model never saw a turn's time. */
    @Test fun theSummaryModelIsToldWhenTheTurnsWereWritten() {
        val zone = java.time.ZoneId.of("Europe/London")
        fun at(day: Int, h: Int, m: Int) = java.time.ZonedDateTime.of(2026, 11, day, h, m, 0, 0, zone).toInstant().toEpochMilli()
        val turns = listOf(at(5, 22, 19) to "User: Люблю", at(5, 22, 48) to "Персонаж 1: і я", at(6, 15, 39) to "User: Ти на роботі?",
            at(6, 15, 41) to "Персонаж 1: так", at(6, 19, 19) to "Персонаж 1: вільна").mapIndexed { i, (t, text) ->
            SummaryRow(Message(conversationId = "chat", role = "user", text = text, created = t), i + 1L) to text }
        assertEquals("[Thursday 5 November, 22:19]\nUser: Люблю\n\nПерсонаж 1: і я\n\n[Friday 6 November, 15:39]\nUser: Ти на роботі?\n\nПерсонаж 1: так\n\n" +
            "[Friday 6 November, 19:19]\nПерсонаж 1: вільна", timedTurns(turns, zone))
    }
}
