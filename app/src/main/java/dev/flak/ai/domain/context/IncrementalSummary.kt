package dev.flak.ai.domain.context

import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.SummaryRow
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/**
 * One preference value commits the summary, provenance, and last incorporated message together.
 *
 * The summary is an account in the order it was written (CTX-13): one part per batch of turns, told by the summary model,
 * and FlaK only adds the next part after the others. Before (format 4 and earlier) the model was asked to rewrite the whole
 * summary with every batch and its answer replaced it: DeepSeek told only the new turns, and Character 1's summary of 417
 * messages told the last 20 of them, the whole evening gone (backup 2026-10-21, the same in the backups of 17.10). [text]
 * is the parts joined; once it is longer than [ACCOUNT_CHARS], the oldest parts are condensed into one ([CONDENSE_KEEP]
 * newest stay as written).
 */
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
    /** The account's parts, oldest first; their join is [text]. A state of format 4 or earlier is one rewritten text. */
    val parts: List<String> = listOf(text).filter { it.isNotBlank() },
    /** The format it was stored in: [FORMAT], or the older one it was read from. */
    val format: Int = FORMAT,
) {
    /** The next part of the account added after the others. */
    fun plus(part: String) = (parts + part.trim()).let { copy(text = it.joinToString(PART_GAP), parts = it, format = FORMAT) }

    /** The parts before the [CONDENSE_KEEP] newest replaced by [condensed]. */
    fun condensed(condensed: String) = (listOf(condensed.trim()) + parts.takeLast(CONDENSE_KEEP)).let { copy(text = it.joinToString(PART_GAP), parts = it, format = FORMAT) }

    /**
     * What the summary model is given for reference with the next batch: the newest parts within [REFERENCE_CHARS], the newest
     * always. An account whose condensation keeps failing (refused, empty) never makes every later request longer.
     */
    fun reference(): String {
        var chars = 0
        return parts.asReversed().takeWhile { part -> (chars == 0 || chars + part.length <= REFERENCE_CHARS).also { chars += part.length } }
            .asReversed().joinToString(PART_GAP)
    }

    /** Long enough that its oldest parts are condensed, and there is an older part to condense. */
    val overBudget: Boolean get() = text.length > ACCOUNT_CHARS && parts.size > CONDENSE_KEEP

    fun encode(): String = JSONObject()
        .put("format", FORMAT)
        .put("parts", org.json.JSONArray(parts))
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
        const val FORMAT = 5

        /** Above this length the account's oldest parts are condensed (about 2 000 tokens of Ukrainian). */
        const val ACCOUNT_CHARS = 6_000

        /** At most this much of the account goes with a batch for reference (twice [ACCOUNT_CHARS]). */
        const val REFERENCE_CHARS = 2 * ACCOUNT_CHARS

        /** The newest parts a condensation leaves as they were written. */
        const val CONDENSE_KEEP = 2

        private const val PART_GAP = "\n\n"

        fun decode(raw: String?): IncrementalSummary? = runCatching {
            val json = JSONObject(raw.orEmpty())
            val format = json.optInt("format")
            if (format !in 3..FORMAT || !json.has("cursor")) null
            else {
                val range = json.optJSONObject("sourceRange")
                val parts = json.optJSONArray("parts")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }
                    ?: listOf(json.optString("text")).filter { it.isNotBlank() }
                IncrementalSummary(
                    text = parts.joinToString(PART_GAP),
                    cursor = json.getLong("cursor"),
                    summaryVersion = json.optInt("summaryVersion", 1),
                    summaryThroughMessageId = json.optString("summaryThroughMessageId"),
                    sourceStartMessageId = range?.optString("startMessageId").orEmpty(),
                    sourceEndMessageId = range?.optString("endMessageId").orEmpty(),
                    createdAt = json.optLong("createdAt"),
                    tokenEstimate = json.optInt("tokenEstimate"),
                    coveredCount = json.optInt("coveredCount", -1),
                    parts = parts,
                    format = format,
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
        // A character's or a room's summary written before the account (CTX-13) was rewritten by the model with every batch: it
        // told the last batch, the rest gone, with her lines quoted. It is told again from the chat's turns. A main, project or
        // agent chat keeps its text as the account's first part: told no scene, and a long work chat's rebuild would be paid for.
        if (state.format < IncrementalSummary.FORMAT && dao.conversation(conversationId)?.kind.let { it == ConversationType.CHARACTER || it == ConversationType.ROOM }) return null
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

/** A new time mark from this pause on, or on a new day (CTX-19). */
internal const val SUMMARY_TIME_MARK_MS = 3_600_000L

/**
 * CTX-19 (the user, 2026-11-09: «перевір … чи чітко персонаж бачить котра година і скільки пройшло часу з одної події до
 * іншої»): the summary model was told the turns without their times, so the account of Персонаж 1's chat (05–08.11) said what
 * happened and never when, and an event that left the verbatim history had no day. The batch's turns go with FlaK's time
 * marks: the first turn, a new day and a pause of an hour or more, «[Wednesday 5 November, 22:19]».
 */
internal fun timedTurns(batch: List<Pair<SummaryRow, String>>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val format = java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM, HH:mm", java.util.Locale.ENGLISH)
    var previous: java.time.ZonedDateTime? = null
    return batch.joinToString("\n\n") { (row, text) ->
        val at = java.time.Instant.ofEpochMilli(row.message.created).atZone(zone)
        val mark = previous.let { it == null || it.toLocalDate() != at.toLocalDate() || row.message.created - it.toInstant().toEpochMilli() >= SUMMARY_TIME_MARK_MS }
        previous = at
        if (mark) "[" + at.format(format) + "]\n" + text else text
    }
}
