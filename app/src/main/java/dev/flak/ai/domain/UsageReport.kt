package dev.flak.ai.domain

import dev.flak.ai.data.Usage
import org.json.JSONArray
import org.json.JSONObject

/**
 * One view of FlaK's recorded API usage (the `Usage` rows every request writes through [CallCost]),
 * shared by the Usage screen and the agents' `flak_usage` tool, so both count the same way.
 *
 * Cost is kept in two separate sums: [Totals.reportedCost] — what the provider itself reported for a
 * request (OpenRouter's `cost`) — and [Totals.estimatedCost] — FlaK's estimate from the catalog price
 * for a request whose provider reported none (uncached input, cached input at the listed cache-read
 * price when the catalog has one, and output tokens × listed price). They are never added into one
 * "confirmed" number.
 */
object UsageReport {
    enum class Group { PROVIDER, MODEL, PURPOSE, CHAT, CHARACTER }

    /** Per-token prices from the model catalog; null when the model is not in it or has no price. */
    data class Price(val prompt: Double?, val completion: Double?, val cacheRead: Double? = null) {
        companion object {
            /** From a catalog model's raw JSON (`pricing.prompt`, `completion`, `input_cache_read`, per token). */
            fun of(raw: String): Price? {
                val p = runCatching { JSONObject(raw).optJSONObject("pricing") }.getOrNull() ?: return null
                fun v(k: String) = p.optString(k).toDoubleOrNull()?.takeIf { it >= 0 }
                return Price(v("prompt"), v("completion"), v("input_cache_read")).takeIf { it.prompt != null || it.completion != null }
            }
        }
    }

    /** What a row's chat is: its title and, for a character chat, the character's name. */
    data class ChatLabel(val title: String, val character: String?)

    data class Totals(
        val requests: Int = 0,
        val input: Long = 0,
        val output: Long = 0,
        val cached: Long = 0,
        val reportedCost: Double = 0.0,
        val reportedRequests: Int = 0,
        val estimatedCost: Double = 0.0,
        val estimatedRequests: Int = 0,
        /** Requests with neither a reported cost nor a catalog price. */
        val unpricedRequests: Int = 0,
    ) {
        operator fun plus(o: Totals) = Totals(requests + o.requests, input + o.input, output + o.output, cached + o.cached,
            reportedCost + o.reportedCost, reportedRequests + o.reportedRequests, estimatedCost + o.estimatedCost,
            estimatedRequests + o.estimatedRequests, unpricedRequests + o.unpricedRequests)

        fun toJson() = JSONObject().put("requests", requests).put("input_tokens", input).put("output_tokens", output).put("cached_tokens", cached)
            .put("reported_cost_usd", round(reportedCost)).put("requests_with_reported_cost", reportedRequests)
            .put("estimated_cost_usd", round(estimatedCost)).put("requests_with_estimated_cost", estimatedRequests)
            .put("requests_without_price", unpricedRequests)
    }

    fun totals(row: Usage, price: Price?): Totals = totals(runCatching { JSONObject(row.raw) }.getOrDefault(JSONObject()), price)

    /** One usage record's numbers: the provider's reported cost, else FlaK's estimate from [price]; Usage and an agent's budget read it. */
    fun totals(o: JSONObject, price: Price?): Totals {
        val requests = UsageMath.requests(o)
        val input = o.optLong("prompt_tokens", o.optLong("input_tokens"))
        val output = o.optLong("completion_tokens", o.optLong("output_tokens"))
        val base = Totals(requests, input, output, UsageMath.cached(o))
        if (o.has("cost") && !o.optDouble("cost").isNaN()) return base.copy(reportedCost = o.optDouble("cost"), reportedRequests = requests)
        if (price != null && (price.prompt != null || price.completion != null) && (input > 0 || output > 0)) {
            val cached = base.cached.coerceIn(0, input)
            val cost = (input - cached) * (price.prompt ?: 0.0) + cached * (price.cacheRead ?: price.prompt ?: 0.0) + output * (price.completion ?: 0.0)
            return base.copy(estimatedCost = cost, estimatedRequests = requests)
        }
        return base.copy(unpricedRequests = requests)
    }

    /** Names for rows without one; the Usage screen passes its localized strings. */
    data class Labels(val deletedChat: String = "deleted chat", val untitledChat: String = "untitled chat", val noCharacter: String = "no character")

    /**
     * A chat's usage outlives the chat (deleting a chat keeps its cost history), so a row's chat may be
     * gone: it is named «deleted chat», never shown as its raw id (Pixel 10, rc.13).
     */
    fun key(row: Usage, group: Group, chats: Map<String, ChatLabel>, labels: Labels = Labels()): String = when (group) {
        Group.PROVIDER -> row.provider
        Group.MODEL -> row.model
        Group.PURPOSE -> row.kind
        Group.CHAT -> chats[row.conversationId]?.let { it.title.ifBlank { labels.untitledChat } } ?: labels.deletedChat
        Group.CHARACTER -> chats[row.conversationId]?.character ?: labels.noCharacter
    }

    fun group(rows: List<Usage>, group: Group, chats: Map<String, ChatLabel>, price: (Usage) -> Price?, labels: Labels = Labels()): List<Pair<String, Totals>> =
        rows.groupBy { key(it, group, chats, labels) }
            .mapValues { (_, r) -> r.fold(Totals()) { acc, u -> acc + totals(u, price(u)) } }
            .toList()
            .sortedByDescending { it.second.input + it.second.output }

    fun total(rows: List<Usage>, price: (Usage) -> Price?) = rows.fold(Totals()) { acc, u -> acc + totals(u, price(u)) }

    /** Purpose label of a delegated agent run's rows when they are shown under the reply that delegated them. */
    const val DELEGATION = "delegation"

    /**
     * The user-visible message a row was paid for: the outermost reply of a delegated agent run, else
     * the reply it is stamped with (its own steps, helpers, background work, pictures). Null for rows
     * that belong to no message (research, file indexing, rows recorded before turns were stamped).
     */
    fun messageOf(row: Usage): String? = runCatching { JSONObject(row.raw) }.getOrNull()?.let { o ->
        o.optString(UsageMath.ROOT_TURN).ifBlank { o.optString(UsageMath.TURN) }.ifBlank { null }
    }

    /** Usage of the messages in [rows]: how many messages, and their summed [Totals] (divide for an average). */
    data class PerMessage(val messages: Int, val total: Totals) {
        fun average(v: Long) = if (messages == 0) 0.0 else v.toDouble() / messages
        fun average(v: Int) = average(v.toLong())
        fun average(v: Double) = if (messages == 0) 0.0 else v / messages
    }

    fun perMessage(rows: List<Usage>, price: (Usage) -> Price?): PerMessage {
        val stamped = rows.mapNotNull { r -> messageOf(r)?.let { it to r } }
        return PerMessage(stamped.map { it.first }.distinct().size, total(stamped.map { it.second }, price))
    }

    /** The agents' tool result: totals plus one breakdown, numbers only (never message text). */
    fun json(rows: List<Usage>, group: Group, chats: Map<String, ChatLabel>, scope: String, days: Int, price: (Usage) -> Price?): JSONObject =
        JSONObject()
            .put("source", "FlaK's own usage records on this device (every model request FlaK made, as reported by the provider)")
            .put("scope", scope)
            .put("period_days", if (days <= 0) "all" else days)
            .put("total", total(rows, price).toJson())
            .put("per_message", perMessage(rows, price).let { m -> m.total.toJson().put("messages", m.messages)
                .put("note", "sums over every request made for a message the user saw: the reply's steps, its helper and background requests, its pictures and the agent runs it delegated; divide by messages for the average") })
            .put("group_by", group.name.lowercase())
            .put("groups", JSONArray(group(rows, group, chats, price).take(MAX_GROUPS).map { (k, t) -> t.toJson().put("key", k) }))
            .put("note", "reported_cost_usd is what the provider billed per request; estimated_cost_usd is FlaK's catalog-price estimate for requests without a reported cost. Provider-side account data (balance, invoices, other apps) is not in these records.")

    private fun round(v: Double) = Math.round(v * 1_000_000.0) / 1_000_000.0

    private const val MAX_GROUPS = 30
}
