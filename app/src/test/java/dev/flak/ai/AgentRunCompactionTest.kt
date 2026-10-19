package dev.flak.ai

import dev.flak.ai.domain.AGENT_RUN_MAX_CHARS
import dev.flak.ai.domain.COMPACTED_MARK
import dev.flak.ai.domain.agentRunBudgetChars
import dev.flak.ai.domain.compactToolResults
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Block C of docs/AGENT_AUDIT_2026-10-19.md: a long agent run's oldest tool results shrink once the run passes its budget. */
class AgentRunCompactionTest {
    private val page = "Сторінка джерела. ".repeat(600) // ~10 800 characters

    private fun openAi(steps: Int) = JSONArray().apply {
        put(JSONObject().put("role", "system").put("content", "agent"))
        put(JSONObject().put("role", "user").put("content", "Розслідуй"))
        repeat(steps) { i ->
            put(JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(JSONObject().put("id", "c$i"))))
            put(JSONObject().put("role", "tool").put("tool_call_id", "c$i").put("content", "$i:$page"))
        }
    }

    private fun anthropic(steps: Int) = JSONArray().apply {
        put(JSONObject().put("role", "user").put("content", "Розслідуй"))
        repeat(steps) { i ->
            put(JSONObject().put("role", "assistant").put("content", JSONArray().put(JSONObject().put("type", "tool_use").put("id", "c$i"))))
            put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "tool_result").put("tool_use_id", "c$i").put("content", "$i:$page"))))
        }
    }

    private fun toolTexts(m: JSONArray) = (0 until m.length()).map { m.getJSONObject(it) }.filter { it.optString("role") == "tool" }.map { it.getString("content") }

    @Test fun withinTheBudgetNothingChanges() {
        val m = openAi(3)
        val before = m.toString()
        assertEquals(0, compactToolResults(m, budgetChars = 200_000))
        assertEquals(before, m.toString())
    }

    @Test fun theOldestShrinkFirstAndTheLatestStayWhole() {
        val m = openAi(20)
        val shortened = compactToolResults(m, keepRecent = 4, budgetChars = 100_000)
        assertTrue("some were shortened: $shortened", shortened > 0)
        assertTrue("the request is within the budget: ${m.toString().length}", m.toString().length <= 100_000)
        val texts = toolTexts(m)
        assertTrue("the oldest is shortened", texts.first().contains(COMPACTED_MARK))
        assertTrue("it keeps its start", texts.first().startsWith("0:Сторінка джерела."))
        texts.takeLast(4).forEach { assertFalse("the latest four stay whole", it.contains(COMPACTED_MARK)) }
        // The calls and their ids are untouched: every tool result still answers its call.
        assertEquals(20, (0 until m.length()).count { m.getJSONObject(it).has("tool_call_id") })
    }

    @Test fun anthropicToolResultsShrinkTheSameWay() {
        val m = anthropic(20)
        assertTrue(compactToolResults(m, keepRecent = 4, budgetChars = 100_000) > 0)
        assertTrue(m.toString().length <= 100_000)
        val first = m.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", first.getString("type"))
        assertTrue(first.getString("content").contains(COMPACTED_MARK))
    }

    @Test fun aShortenedResultIsNeverShortenedAgain() {
        val m = openAi(20)
        compactToolResults(m, keepRecent = 4, budgetChars = 100_000)
        val once = m.toString()
        compactToolResults(m, keepRecent = 4, budgetChars = 10)
        assertEquals("only the ones not shortened before change", toolTexts(JSONArray(once)).take(5).count { it.contains(COMPACTED_MARK) }.coerceAtLeast(1),
            toolTexts(m).take(5).count { it.contains(COMPACTED_MARK) }.coerceAtLeast(1))
        toolTexts(m).forEach { assertTrue("one note at most", it.split(COMPACTED_MARK).size <= 2) }
    }

    @Test fun theBudgetFollowsTheModelWindowUpToACap() {
        assertEquals(48_000, agentRunBudgetChars(32_000))
        assertEquals(24_000, agentRunBudgetChars(4_000))
        assertEquals(AGENT_RUN_MAX_CHARS, agentRunBudgetChars(1_000_000))
    }
}
