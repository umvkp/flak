package dev.flak.ai.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * What one provider request carried, read from its body as Network Inspector keeps it, and what the provider counted.
 * The parts are FlaK's own sections (`## title`, [dev.flak.ai.domain.context.ContextAssembler.render]): instructions,
 * profile and capabilities are System; memories, positions, state, open topics and reference data are Memory; the earlier
 * conversation summary is Summary; the turns themselves are Recent. Sizes are estimates ([estimateTokens]); the provider's
 * own numbers (cached and reasoning tokens, cost) come from its usage object when it sent one.
 */
data class RequestBreakdown(
    val system: Int,
    val memory: Int,
    val summary: Int,
    val recent: Int,
    val tools: Int,
    val messages: Int,
    val usage: ProviderUsage?,
) {
    val total get() = system + memory + summary + recent + tools

    companion object {
        /** Section titles that are memory or state of the conversation's owner, not its standing instructions. */
        private val memoryTitles = listOf(
            "relevant long-term memories", "project memory", "open topics", "current state", "knowledge learned",
            "project file excerpts", "user-established", "relevant character sections", "character reference files",
            "successful image", "active image edit", "pending photo proposal", "confirmed scene correction", "resolved successful image",
        )
        private val header = Regex("(?m)^## (.+)$")

        fun of(request: String, response: String = ""): RequestBreakdown? {
            val body = runCatching { JSONObject(request) }.getOrNull() ?: return null
            val messages = body.optJSONArray("messages") ?: return null
            var system = 0
            var memory = 0
            var summary = 0
            var recent = 0
            var count = 0
            fun sections(text: String) {
                val marks = header.findAll(text).toList()
                system += estimateTokens(text.substring(0, marks.firstOrNull()?.range?.first ?: text.length))
                marks.forEachIndexed { i, m ->
                    val part = estimateTokens(text.substring(m.range.first, marks.getOrNull(i + 1)?.range?.first ?: text.length))
                    val title = m.groupValues[1].lowercase()
                    when {
                        title.startsWith("earlier conversation summary") -> summary += part
                        memoryTitles.any { title.startsWith(it) || title.contains(it) } -> memory += part
                        else -> system += part
                    }
                }
            }
            when (val s = body.opt("system")) {
                is String -> sections(s)
                is JSONArray -> sections(textOf(s))
            }
            for (i in 0 until messages.length()) {
                val m = messages.optJSONObject(i) ?: continue
                val text = when (val c = m.opt("content")) { is String -> c; is JSONArray -> textOf(c); else -> "" } +
                    (m.optJSONArray("tool_calls")?.toString().orEmpty())
                if (m.optString("role") == "system") sections(text) else { recent += estimateTokens(text); count++ }
            }
            val tools = body.optJSONArray("tools")?.let { estimateTokens(it.toString()) } ?: 0
            return RequestBreakdown(system, memory, summary, recent, tools, count, ProviderUsage.of(response))
        }

        private fun textOf(parts: JSONArray) = (0 until parts.length()).joinToString("\n") { parts.optJSONObject(it)?.optString("text").orEmpty() }
    }
}

/** The provider's own count for one request (OpenAI, OpenRouter or Anthropic usage), from a JSON body or an SSE stream. */
data class ProviderUsage(val prompt: Int, val cached: Int, val reasoning: Int, val completion: Int, val total: Int, val cost: Double?) {
    companion object {
        fun of(response: String): ProviderUsage? {
            val candidates = (listOf(response) + response.lineSequence().map { it.removePrefix("data:").trim() }).asReversed()
            for (raw in candidates) {
                if (!raw.startsWith("{")) continue
                val o = runCatching { JSONObject(raw) }.getOrNull() ?: continue
                val u = o.optJSONObject("usage") ?: (o.optJSONObject("message")?.optJSONObject("usage")) ?: continue
                val prompt = u.optInt("prompt_tokens", u.optInt("input_tokens"))
                val completion = u.optInt("completion_tokens", u.optInt("output_tokens"))
                val cached = u.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens") ?: u.optInt("cache_read_input_tokens")
                val reasoning = u.optJSONObject("completion_tokens_details")?.optInt("reasoning_tokens") ?: 0
                val cost = if (u.has("cost") && !u.isNull("cost")) u.optDouble("cost").takeIf { !it.isNaN() } else null
                return ProviderUsage(prompt, cached, reasoning, completion, u.optInt("total_tokens", prompt + completion), cost)
            }
            return null
        }
    }
}
