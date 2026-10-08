package dev.flak.ai.domain.context

import dev.flak.ai.data.SummaryRow
import org.json.JSONObject

/** One preference value commits the summary, provenance, and last incorporated message together. */
data class IncrementalSummary(
    val text: String,
    val cursor: Long,
    val summaryVersion: Int = 1,
    val summaryThroughMessageId: String = "",
    val sourceStartMessageId: String = "",
    val sourceEndMessageId: String = "",
    val createdAt: Long = 0,
    val tokenEstimate: Int = 0,
    /**
     * How many eligible turns up to [cursor] the summary was built from, counted when they were
     * read; -1 for states written before it existed. Fewer such turns now means one it tells was
     * deleted (a single message, an edit, a clear), whenever that happened — even after a refresh
     * that was already running read it — so the summary is dropped and rebuilt from what is left.
     */
    val coveredCount: Int = -1,
) {
    fun encode(): String = JSONObject()
        .put("format", 4)
        .put("text", text)
        .put("cursor", cursor)
        .put("summaryVersion", summaryVersion)
        .put("summaryThroughMessageId", summaryThroughMessageId)
        .put("sourceRange", JSONObject()
            .put("startMessageId", sourceStartMessageId)
            .put("endMessageId", sourceEndMessageId))
        .put("createdAt", createdAt)
        .put("tokenEstimate", tokenEstimate)
        .put("coveredCount", coveredCount)
        .toString()

    companion object {
        fun decode(raw: String?): IncrementalSummary? = runCatching {
            val json = JSONObject(raw.orEmpty())
            if (json.optInt("format") !in 3..4 || !json.has("cursor")) null
            else {
                val range = json.optJSONObject("sourceRange")
                IncrementalSummary(
                    text = json.optString("text"),
                    cursor = json.getLong("cursor"),
                    summaryVersion = json.optInt("summaryVersion", 1),
                    summaryThroughMessageId = json.optString("summaryThroughMessageId"),
                    sourceStartMessageId = range?.optString("startMessageId").orEmpty(),
                    sourceEndMessageId = range?.optString("endMessageId").orEmpty(),
                    createdAt = json.optLong("createdAt"),
                    tokenEstimate = json.optInt("tokenEstimate"),
                    coveredCount = json.optInt("coveredCount", -1),
                )
            }
        }.getOrNull()
    }
}

/** Send bounded new source to the summarizer; never advance past a turn that was not included. */
internal fun summaryBatch(rows: List<SummaryRow>, render: (SummaryRow) -> String, maxChars: Int = 30_000): List<Pair<SummaryRow, String>> {
    val batch = mutableListOf<Pair<SummaryRow, String>>()
    var chars = 0
    for (row in rows) {
        val source = render(row)
        if (batch.isNotEmpty() && chars + source.length > maxChars) break
        batch += row to source
        chars += source.length
    }
    return batch
}
