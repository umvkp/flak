package dev.flak.ai.domain

import dev.flak.ai.data.Usage
import org.json.JSONArray
import org.json.JSONObject

/**
 * One view of FlaK's recorded API usage (the `Usage` rows every request writes through [CallCost]),
 * shared by the Usage screen, turn sheets, budgets, and the agents' `flak_usage` tool.
 *
 * Cost is strictly separated into three buckets — never adding missing costs as `$0`:
 * 1) [Totals.reportedCost] — actual provider-reported cost (`cost`, `total_cost`, OpenRouter BYOK
 *    `cost_details.upstream_inference_cost`, xAI `cost_in_usd_ticks`);
 * 2) [Totals.estimatedCost] — FlaK's catalog-price estimate (token / cache / image / request, or an
 *    upfront Venice quote/catalog price marked `flak_cost_source = "estimated"`);
 * 3) [Totals.unpricedRequests] — requests with neither a reported cost nor a catalog price.
 */
object UsageReport {
    enum class Group { PROVIDER, MODEL, PURPOSE, CHAT, CHARACTER }

    /** Per-unit prices from the model catalog; null when the model is not in it or has no price. */
    data class Price(
        val prompt: Double?,
        val completion: Double?,
        val cacheRead: Double? = null,
        val cacheWrite: Double? = null,
        val image: Double? = null,
        val request: Double? = null,
    ) {
        companion object {
            /** From a catalog model's raw JSON (`pricing.prompt`, `completion`, `input_cache_read`, `input_cache_write`, `image`, `request`). */
            fun of(raw: String): Price? {
                val p = runCatching { JSONObject(raw).optJSONObject("pricing") }.getOrNull() ?: return null
                fun v(k: String) = if (p.has(k) && !p.isNull(k)) p.optString(k).toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } else null
                return Price(
                    prompt = v("prompt"),
                    completion = v("completion"),
                    cacheRead = v("input_cache_read"),
                    cacheWrite = v("input_cache_write"),
                    image = v("image"),
                    request = v("request"),
                ).takeIf { it.prompt != null || it.completion != null || it.image != null || it.request != null }
            }
        }
    }

    /** Matches (provider name, model id) first, then falls back by model id if the provider was renamed or deleted. */
    class PriceLookup(private val byProviderAndModel: Map<Pair<String, String>, Price>) {
        private val byModel: Map<String, Price> by lazy {
            val m = LinkedHashMap<String, Price>()
            byProviderAndModel.forEach { (k, v) -> m.putIfAbsent(k.second, v) }
            m
        }
        private val bySuffix: Map<String, Price?> by lazy {
            val grouped = byProviderAndModel.entries.groupBy { it.key.second.substringAfterLast('/') }
            grouped.mapValues { (_, list) -> list.map { it.value }.distinct().singleOrNull() }
        }

        fun resolve(row: Usage): Price? =
            byProviderAndModel[row.provider to row.model]
                ?: byModel[row.model]
                ?: bySuffix[row.model.substringAfterLast('/')]
    }

    /** Single-pass parsed representation of one [Usage.raw] JSON payload. */
    data class ParsedUsage(
        val requests: Int,
        val input: Long,
        val uncachedInput: Long,
        val output: Long,
        val cached: Long,
        val cacheWrite: Long,
        val reasoning: Long,
        val reportedCost: Double?,
        val estimatedCostExplicit: Double?,
        val costSource: String,
        val generationId: String,
        val status: String,
        val turnId: String?,
        val rootTurnId: String?,
    )

    private fun finiteNonNeg(o: JSONObject, key: String): Double? =
        if (o.has(key) && !o.isNull(key)) o.optDouble(key).takeIf { it.isFinite() && it >= 0.0 } else null

    /** Extracts a provider-billed USD amount when explicitly reported (null when absent, null JSON, NaN, or FlaK-estimated). */
    fun reportedCost(o: JSONObject): Double? {
        if (o.optString(UsageMath.COST_SOURCE) == UsageMath.SOURCE_ESTIMATED) return null
        val direct = finiteNonNeg(o, "cost") ?: finiteNonNeg(o, "total_cost")
        val upstream = o.optJSONObject("cost_details")?.let { finiteNonNeg(it, "upstream_inference_cost") }?.takeIf { it > 0.0 }
        val ticks = if (o.has("cost_in_usd_ticks") && !o.isNull("cost_in_usd_ticks")) {
            o.optLong("cost_in_usd_ticks", -1L).takeIf { it >= 0L }?.let { it / 10_000_000_000.0 }
        } else null
        // NET-10 (audit 9.5.0): with the user's own key (BYOK) OpenRouter's «cost» is only its fee; the provider's own charge is
        // «upstream_inference_cost», paid on top. Only with that mark are they added, never doubling an ordinary request.
        if (o.optBoolean("is_byok") && direct != null && upstream != null) return direct + upstream
        return (if (upstream != null && (direct == null || direct == 0.0)) upstream else direct) ?: upstream ?: ticks
    }

    fun parse(row: Usage): ParsedUsage = parse(runCatching { JSONObject(row.raw) }.getOrDefault(JSONObject()))

    fun parse(o: JSONObject): ParsedUsage {
        val requests = UsageMath.requests(o)
        val cached = UsageMath.cached(o)
        val cacheWrite = UsageMath.cacheWrite(o)
        val anthropicCacheNative = !o.has("prompt_tokens") && o.has("input_tokens") &&
            (o.has("cache_read_input_tokens") || o.has("cache_creation_input_tokens"))
        val rawIn = o.optLong("prompt_tokens", o.optLong("input_tokens", 0L)).coerceAtLeast(0L)
        val input: Long
        val uncachedInput: Long
        if (anthropicCacheNative) {
            uncachedInput = rawIn
            input = rawIn + cached + cacheWrite
        } else {
            input = rawIn
            val cappedRead = cached.coerceIn(0L, input)
            val cappedWrite = cacheWrite.coerceIn(0L, (input - cappedRead).coerceAtLeast(0L))
            uncachedInput = (input - cappedRead - cappedWrite).coerceAtLeast(0L)
        }
        val output = o.optLong("completion_tokens", o.optLong("output_tokens", 0L)).coerceAtLeast(0L)
        val reasoning = o.optJSONObject("completion_tokens_details")?.optLong("reasoning_tokens", 0L)?.coerceAtLeast(0L) ?: 0L
        val source = o.optString(UsageMath.COST_SOURCE)
        val reported = if (source == UsageMath.SOURCE_ESTIMATED) null else reportedCost(o)
        val explicitEstimated = if (source == UsageMath.SOURCE_ESTIMATED) (finiteNonNeg(o, "cost") ?: finiteNonNeg(o, "total_cost")) else null
        return ParsedUsage(
            requests = requests,
            input = input,
            uncachedInput = uncachedInput,
            output = output,
            cached = cached,
            cacheWrite = cacheWrite,
            reasoning = reasoning,
            reportedCost = reported,
            estimatedCostExplicit = explicitEstimated,
            costSource = when {
                reported != null -> UsageMath.SOURCE_REPORTED
                explicitEstimated != null -> UsageMath.SOURCE_ESTIMATED
                else -> ""
            },
            generationId = o.optString(UsageMath.GENERATION_ID).ifBlank { o.optString("id") },
            status = o.optString(UsageMath.STATUS),
            turnId = o.optString(UsageMath.TURN).ifBlank { null },
            rootTurnId = o.optString(UsageMath.ROOT_TURN).ifBlank { null },
        )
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

    fun totals(row: Usage, price: Price?): Totals = totals(parse(row), price)

    fun totals(o: JSONObject, price: Price?): Totals = totals(parse(o), price)

    /** One usage record's numbers: the provider's reported cost, else FlaK's estimate from [price]; Usage and an agent's budget read it. */
    fun totals(p: ParsedUsage, price: Price?): Totals {
        val base = Totals(p.requests, p.input, p.output, p.cached)
        if (p.reportedCost != null) return base.copy(reportedCost = p.reportedCost, reportedRequests = p.requests)
        if (p.estimatedCostExplicit != null) return base.copy(estimatedCost = p.estimatedCostExplicit, estimatedRequests = p.requests)
        if (price != null) {
            if ((price.prompt != null || price.completion != null) && (p.input > 0 || p.output > 0)) {
                val readCost = p.cached * (price.cacheRead ?: price.prompt ?: 0.0)
                val writeCost = p.cacheWrite * (price.cacheWrite ?: price.prompt ?: 0.0)
                val cost = p.uncachedInput * (price.prompt ?: 0.0) + readCost + writeCost + p.output * (price.completion ?: 0.0)
                return base.copy(estimatedCost = cost, estimatedRequests = p.requests)
            }
            val flat = price.image ?: price.request
            if (flat != null) return base.copy(estimatedCost = flat * p.requests, estimatedRequests = p.requests)
        }
        return base.copy(unpricedRequests = p.requests)
    }

    /** Names for rows without a matching chat; the Usage screen passes localized strings. */
    data class Labels(
        val deletedChat: String = "deleted chat",
        val untitledChat: String = "untitled chat",
        val noCharacter: String = "no character",
        val researchScope: String = "Deep Research",
        val imageStudioScope: String = "Image Studio",
        val studyScope: String = "Studying sources",
        val embeddingScope: String = "Embeddings",
        val ttsScope: String = "Speech",
        val proactiveScope: String = "Proactive",
    )

    /**
     * A chat's usage outlives the chat (deleting a chat keeps its cost history). Non-chat operations
     * (Deep Research, Image Studio, Source Studying, Embeddings, Speech preview) are named by their
     * operation scope rather than labelled «deleted chat».
     */
    fun key(row: Usage, group: Group, chats: Map<String, ChatLabel>, labels: Labels = Labels()): String = when (group) {
        Group.PROVIDER -> row.provider
        Group.MODEL -> row.model
        Group.PURPOSE -> row.kind
        Group.CHAT -> when {
            row.kind == CallCost.STUDY && row.conversationId.isBlank() -> labels.studyScope
            row.conversationId in chats -> chats.getValue(row.conversationId).title.ifBlank { labels.untitledChat }
            row.kind == "research" -> labels.researchScope
            row.kind == "image" -> labels.imageStudioScope
            row.kind == CallCost.STUDY -> labels.studyScope
            row.kind == CallCost.EMBEDDING -> labels.embeddingScope
            row.kind == CallCost.TTS -> labels.ttsScope
            row.kind == CallCost.PROACTIVE -> labels.proactiveScope
            else -> labels.deletedChat
        }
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
    fun messageOf(row: Usage): String? = parse(row).let { it.rootTurnId ?: it.turnId }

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
