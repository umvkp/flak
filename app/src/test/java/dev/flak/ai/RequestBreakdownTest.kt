package dev.flak.ai

import dev.flak.ai.domain.ProviderUsage
import dev.flak.ai.domain.RequestBreakdown
import dev.flak.ai.domain.estimateTokens
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Network Inspector tells what a request carried (Pixel 10, 4.2.0-rc.12: Character 2's ~30 000 characters were 22 000 of her own
 * instructions, ~4 000 of profile and ~2 000 of conversation) and what the provider counted (cached and reasoning tokens).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RequestBreakdownTest {
    private val instructions = "Ти — Character 2. ".repeat(2_200)

    private fun character2sRequest(): String {
        val stable = "## Character «Character 2» · custom instructions v1\n$instructions\n\n## Character profile\n" + "Тепла. ".repeat(500) + "\n\n## Media capability\nRight now you cannot send photos or videos."
        val perTurn = "## Current state\nmood: amorous\n\n## Relevant long-term memories\n- Олег у відрядженні.\n\n## Earlier conversation summary\nВони говорили про вечір."
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", stable))
            .put(JSONObject().put("role", "user").put("content", "Character 2сь"))
            .put(JSONObject().put("role", "assistant").put("content", "Мм, «Character 2сь»… так мене кличеш тільки ти))"))
            .put(JSONObject().put("role", "system").put("content", perTurn))
            .put(JSONObject().put("role", "user").put("content", "Хочу поцьомати тебе)"))
        return JSONObject().put("model", "~z-ai/glm-flash-latest").put("stream", true).put("messages", messages)
            .put("tools", JSONArray().put(JSONObject().put("type", "function").put("function", JSONObject().put("name", "calculator")))).toString()
    }

    /** The last SSE chunk of a GLM Flash reply on OpenRouter, as Network Inspector keeps it. */
    private val stream = """
        {"id":"gen-1","choices":[{"index":0,"delta":{"content":"Мм"}}]}
        {"id":"gen-1","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":10281,"completion_tokens":199,"total_tokens":10480,"cost":4.29981E-4,"completion_tokens_details":{"reasoning_tokens":127},"prompt_tokens_details":{"cached_tokens":9216}}}
        [DONE]
    """.trimIndent()

    @Test fun theRequestIsToldBySectionAndTheProvidersCountIsRead() {
        val b = RequestBreakdown.of(character2sRequest(), stream)!!
        assertTrue("instructions and profile are System: $b", b.system > estimateTokens(instructions))
        assertTrue("state and memories are Memory: $b", b.memory in 1..60)
        assertTrue("the summary is its own: $b", b.summary in 1..40)
        assertEquals(3, b.messages)
        assertTrue(b.recent in 1..60)
        assertTrue(b.tools > 0)
        assertEquals(b.system + b.memory + b.summary + b.recent + b.tools, b.total)
        assertEquals(ProviderUsage(10281, 9216, 127, 199, 10480, 4.29981E-4), b.usage)
    }

    @Test fun anthropicAndPlainBodiesToo() {
        val anthropic = JSONObject().put("model", "claude").put("system", "## Project instructions\nКоротко.\n\n## Relevant long-term memories\n- Факт.")
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "Привіт")))))
        val usage = """{"id":"msg","usage":{"input_tokens":120,"output_tokens":30,"cache_read_input_tokens":100}}"""
        val b = RequestBreakdown.of(anthropic.toString(), usage)!!
        assertTrue(b.system > 0 && b.memory > 0 && b.messages == 1)
        assertEquals(ProviderUsage(120, 100, 0, 30, 150, null), b.usage)
        assertNull("not a chat body", RequestBreakdown.of("""{"input":"text"}"""))
        assertNull("no usage sent", RequestBreakdown.of(character2sRequest(), "{}")!!.usage)
    }
}
