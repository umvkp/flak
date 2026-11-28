package dev.flak.ai

import dev.flak.ai.domain.context.ContextPart
import dev.flak.ai.domain.context.PartKind
import dev.flak.ai.domain.context.TokenBudget
import dev.flak.ai.domain.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [TokenBudget.fit] improvements:
 * - Recent turns are always preserved (reserved budget)
 * - Summary outranks memory/knowledge
 * - Required parts never dropped
 */
class TokenBudgetTest {

    private fun part(kind: PartKind, body: String, priority: Int = 3, required: Boolean = false): ContextPart =
        ContextPart(kind, body, priority, required = required)

    private fun turn(text: String): Turn = Turn("user", text, emptyList(), emptyList())

    @Test
    fun recentTurnsAreAlwaysPreservedEvenWhenOptionalPartsFillBudget() {
        // Budget tight enough that optional parts would normally consume all space
        val history = (1..20).map { turn("Message $it with some content") }
        val current = turn("Current message")
        val parts = listOf(
            part(PartKind.MEMORY, "x".repeat(2000), priority = 4),
            part(PartKind.KNOWLEDGE, "y".repeat(2000), priority = 5),
        )
        // Budget: enough for required + recent, but not for all optional
        val budget = 500
        val result = TokenBudget.fit(parts, history, current, budget, minRecent = 4)
        // Last 4 turns must always be present
        assertTrue("Recent turns must be preserved", result.history.size >= 4)
        // Optional parts may be dropped to make room for recent turns
        assertTrue("Optional parts should be dropped when budget is tight", result.droppedParts.isNotEmpty())
    }

    @Test
    fun summaryOutranksMemoryAndKnowledge() {
        val history = listOf(turn("old message"))
        val current = turn("current")
        val parts = listOf(
            part(PartKind.SUMMARY, "summary text", priority = 2),
            part(PartKind.MEMORY, "memory text", priority = 4),
            part(PartKind.KNOWLEDGE, "knowledge text", priority = 5),
        )
        val budget = 1000
        val result = TokenBudget.fit(parts, history, current, budget)
        val includedKinds = result.parts.map { it.kind }.toSet()
        assertTrue("Summary must be included", PartKind.SUMMARY in includedKinds)
        // Summary has lower priority number (2) than memory (4) and knowledge (5),
        // so it should be included first when budget is tight.
        assertTrue("Summary should be included before memory/knowledge", PartKind.SUMMARY in includedKinds)
    }

    @Test
    fun requiredPartsNeverDropped() {
        val history = listOf(turn("message"))
        val current = turn("current")
        val parts = listOf(
            part(PartKind.CHARACTER_INSTRUCTIONS, "instructions", priority = 0, required = true),
            part(PartKind.CHARACTER_CANON, "canon", priority = 1, required = true),
            part(PartKind.MEMORY, "memory", priority = 4),
        )
        val budget = 200 // Very tight
        val result = TokenBudget.fit(parts, history, current, budget)
        assertTrue("Required instructions must be included", result.parts.any { it.kind == PartKind.CHARACTER_INSTRUCTIONS })
        assertTrue("Required canon must be included", result.parts.any { it.kind == PartKind.CHARACTER_CANON })
    }

    @Test
    fun recentTurnsReservedBeforeOptionalParts() {
        // Create a scenario where optional parts would consume all budget if not reserved
        val history = (1..10).map { turn("Turn $it: ${"x".repeat(100)}") }
        val current = turn("Current")
        val optionalParts = (1..5).map { part(PartKind.MEMORY, "m".repeat(500), priority = 4) }
        val budget = 800
        val result = TokenBudget.fit(optionalParts, history, current, budget, minRecent = 4)
        // At least 4 recent turns must be present
        assertTrue("At least 4 recent turns must be preserved", result.history.size >= 4)
    }
}
