package dev.flak.ai

import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.context.ContextPart
import dev.flak.ai.domain.context.DocumentExcerpt
import dev.flak.ai.domain.context.PartKind
import dev.flak.ai.domain.context.TokenBudget
import dev.flak.ai.domain.context.retrievalQuery
import org.junit.Assert.*
import org.junit.Test

/** Unit coverage for the follow-up retrieval query and budget-aware fitting (post-RC12). */
class ContextFittingTest {
    private val earlier = listOf(
        Turn("user", "Розкажи про мою сестру Олену"),
        Turn("assistant", "Вона лікарка <runtime>[service note]</runtime>"),
    )

    @Test
    fun shortAndReferentialFollowUpsCarryThePreviousTopic() {
        listOf("а чому?", "ще", "зроби так само", "а потім?", "давай", "and then?", "Розкажи більше про це").forEach { q ->
            val query = retrievalQuery(q, earlier)
            assertTrue("$q → $query", query.startsWith(q) && query.contains("сестру Олену") && query.contains("Вона лікарка"))
            assertFalse("service blocks are not retrieval input", query.contains("service note"))
        }
    }

    @Test
    fun aSelfContainedRequestIsRetrievedForAsIs() {
        assertEquals("Порадь хороший фільм на сьогоднішній вечір", retrievalQuery("Порадь хороший фільм на сьогоднішній вечір", earlier))
    }

    @Test
    fun theRetrievalQueryIsBounded() {
        val long = listOf(Turn("user", "x".repeat(5_000)), Turn("assistant", "y".repeat(5_000)))
        assertTrue(retrievalQuery("а чому?", long).length <= "а чому?".length + 2 + 800)
    }

    @Test
    fun anExcerptKeepsTheOpeningAndTheMatchingPassageInOrder() {
        val text = "TITLE: Supply contract\n\n" + (1..200).joinToString("\n\n") { "Filler paragraph number $it about nothing." } +
            "\n\nThe late delivery penalty is five percent.\n\n" + (1..200).joinToString("\n\n") { "More filler $it." }
        val excerpt = DocumentExcerpt.select(text, "late delivery penalty", 1_000)
        assertTrue(excerpt.length <= 1_000)
        assertTrue(excerpt.contains("TITLE: Supply contract"))
        assertTrue(excerpt.contains("The late delivery penalty is five percent."))
        assertTrue(excerpt.indexOf("TITLE") < excerpt.indexOf("penalty is five"))
        assertEquals("a file that fits is unchanged", "short", DocumentExcerpt.select("short", "q", 1_000))
    }

    @Test
    fun theCurrentRequestIsNeverCutAndEarlierTurnsNeverOverflow() {
        val required = listOf(ContextPart(PartKind.CHARACTER_INSTRUCTIONS, "rules", 0, required = true))
        val history = (1..6).map { Turn(if (it % 2 == 1) "user" else "assistant", "turn $it " + "w ".repeat(900)) }
        val current = Turn("user", "Q " + "long request ".repeat(300))
        val result = TokenBudget.fit(required, history, current, budget = 2_000)
        assertEquals(current.text, result.current.text)
        assertTrue(result.history.isEmpty() || result.tokens <= 2_000)
        assertTrue("turns are dropped from the oldest end", result.history.all { it.text.startsWith("turn 6") || it.text.startsWith("turn 5") })
    }

    @Test
    fun anOversizedEarlierAttachmentLeavesRoomForTheSummary() {
        val summary = ContextPart(PartKind.SUMMARY, "SUMMARY " + "s ".repeat(300), 2)
        val doc = "Intro\n\n" + (1..1_500).joinToString("\n\n") { "Paragraph $it." }
        val history = listOf(Turn("user", "See file", documents = listOf("f.txt" to doc)), Turn("assistant", "Read."))
        val result = TokenBudget.fit(listOf(summary), history, Turn("user", "Next?"), budget = 2_500)
        assertTrue(result.parts.any { it.kind == PartKind.SUMMARY })
        assertEquals(1, result.shortenedAttachments)
        assertTrue(result.tokens <= 2_500)
    }
}
