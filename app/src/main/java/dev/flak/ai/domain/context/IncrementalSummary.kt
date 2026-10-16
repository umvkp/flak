package dev.flak.ai.domain.context

import dev.flak.ai.data.SummaryRow
import kotlinx.coroutines.flow.first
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

/**
 * The one reader of a chat's stored summary (CTX-01). Every request path gets the same summary and the same cursor from
 * here: the answer ([dev.flak.ai.domain.ChatEngine], which also refreshes it), the character's own proactive look and the
 * request preview, through [ContextAssembler]. Before, only the answer path read it, privately: the other two assembled a
 * long character chat with no summary, so the older conversation was gone from them.
 */
@javax.inject.Singleton
class ConversationSummaries @javax.inject.Inject constructor(
    private val dao: dev.flak.ai.data.LumaDao,
    private val prefs: dev.flak.ai.data.Preferences,
) {
    /** The stored summary of [conversationId] while it still tells this chat's history; null when there is none or it no longer holds. */
    suspend fun valid(conversationId: String): IncrementalSummary? {
        val state = IncrementalSummary.decode(prefs.values.first()[key(conversationId)]) ?: return null
        // A summary whose last covered message was deleted (edit, retry, delete) describes a history that no longer exists;
        // it is rebuilt from the surviving turns instead. One that ends before the last `/clear` is gone too: a compaction
        // that was running when the user cleared wrote it afterwards, and the cleared conversation came back as the summary.
        if (state.summaryThroughMessageId.isNotBlank() &&
            (dao.message(state.summaryThroughMessageId) == null || !dao.deliveredAfterContextReset(conversationId, state.summaryThroughMessageId))) return null
        if (lostCoveredTurn(conversationId, state) || markedOutOfRoleSince(conversationId, state)) return null
        return state
    }

    /** The summary's text and the last message it covers; a legacy summary without a cursor has an empty id. */
    suspend fun current(conversationId: String): Pair<String, String> {
        valid(conversationId)?.let { return it.text to it.summaryThroughMessageId }
        val stored = prefs.values.first()
        val legacy = if (stored[key(conversationId)] == null) stored["summary.$conversationId"].orEmpty() else ""
        return legacy to ""
    }

    /** A turn the summary was built from no longer exists (deleted, edited away or cleared). */
    suspend fun lostCoveredTurn(conversationId: String, state: IncrementalSummary): Boolean =
        state.coveredCount >= 0 && dao.summaryCoveredCount(conversationId, state.cursor) < state.coveredCount

    /**
     * A reply the summary covered was marked out of role after the summary was written: the summary read it as the
     * character's words (a refusal kept as «her limit»). It is rebuilt; the marked reply then reads as the placeholder.
     */
    private suspend fun markedOutOfRoleSince(conversationId: String, state: IncrementalSummary): Boolean {
        val through = dao.message(state.summaryThroughMessageId) ?: return false
        // Only replies whose meta carries the mark: every turn used to read and parse up to 5000 rows.
        return dao.repliesWithMeta(conversationId, through.created, dev.flak.ai.domain.OUT_OF_ROLE_AT).any { m ->
            runCatching { JSONObject(m.meta).optLong(dev.flak.ai.domain.OUT_OF_ROLE_AT) }.getOrDefault(0L) > state.createdAt
        }
    }

    companion object {
        fun key(conversationId: String) = "summaryState.$conversationId"
    }
}
