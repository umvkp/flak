package dev.flak.ai.domain

import org.json.JSONObject

/**
 * Where a text reply's time went, read from what the turn already records (`meta.timings`, `meta.usage`): FlaK's own work before
 * the request (the decision, the context), the provider's wait before it answered, the model's thinking before its first word,
 * and the writing itself with its speed. The user, 2026-10-20: «персонажі іноді довго формують навіть звичайні текстові
 * відповіді» — the Character 1 chat of that night spent 0.1–0.3 s in FlaK and 2–13 s at the provider (Morph wrote 6 tokens/s at
 * 03:24, 60–280 a few minutes later), which nothing on screen told. Null when the turn has no timeline of a text reply.
 */
data class ReplyTiming(
    /** FlaK's own work from the tap to the request leaving the phone. */
    val flakMs: Long,
    /** The provider before its first byte (queueing, routing, prompt reading). */
    val providerWaitMs: Long,
    /** From the provider's first byte to the first word of the reply: the model's reasoning, if any. */
    val thinkingMs: Long,
    /** From the first word to the last. */
    val writingMs: Long,
    /**
     * From the first word to the moment the reply was first on screen: about nothing when it streams, the whole writing and
     * FlaK's checks when a character's prose waited for them (LAT-01). Null for a reply recorded before FlaK measured it.
     */
    val shownAfterMs: Long? = null,
    /** Words written, without the reasoning tokens; 0 when the provider reported no usage. */
    val outputTokens: Int,
    val reasoningTokens: Int,
) {
    val totalMs get() = flakMs + providerWaitMs + thinkingMs + writingMs

    /** Tokens of the reply per second of writing; null when either is unknown or too short to mean anything. */
    val tokensPerSecond: Double? get() = if (outputTokens > 0 && writingMs >= 200) outputTokens * 1000.0 / writingMs else null

    companion object {
        fun of(meta: JSONObject?): ReplyTiming? {
            val t = meta?.optJSONObject("timings") ?: return null
            val firstText = t.optLong("first_text_token", -1)
            val finished = t.optLong("stream_finished", -1)
            // The last word, apart from FlaK's checks after it; a reply recorded before 2026-10-20 has only the turn's end.
            val lastWord = t.optLong("stream_end", -1).takeIf { it >= firstText } ?: finished
            val shown = t.optLong("first_shown", -1)
            val sent = t.optLong("request_sent", t.optLong("request_started", -1))
            val headers = t.optLong("headers_received", -1)
            if (firstText < 0 || finished < 0 || sent < 0 || headers < 0) return null
            val usage = meta.optJSONObject("usage")
            val reasoning = usage?.optJSONObject("completion_tokens_details")?.optInt("reasoning_tokens") ?: 0
            // Z2-05: Anthropic names its output «output_tokens».
            val completion = usage?.let { u -> u.optInt("completion_tokens").takeIf { it > 0 } ?: u.optInt("output_tokens") } ?: 0
            return ReplyTiming(
                flakMs = sent.coerceAtLeast(0),
                providerWaitMs = (headers - sent).coerceAtLeast(0),
                thinkingMs = (firstText - headers).coerceAtLeast(0),
                writingMs = (lastWord - firstText).coerceAtLeast(0),
                shownAfterMs = if (shown < 0) null else (shown - firstText).coerceAtLeast(0),
                outputTokens = (completion - reasoning).coerceAtLeast(0),
                reasoningTokens = reasoning.coerceAtLeast(0),
            )
        }
    }
}
