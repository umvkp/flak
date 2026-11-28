package dev.flak.ai.network

import org.json.JSONArray
import org.json.JSONObject

/**
 * VEN-01 (the user, 2026-11-14: «Venice має бути окремим провайдером у наявній архітектурі … не хардкодь актуальний список моделей»):
 * the one reader of a Venice model. `GET /models` without a type lists text models only, and with no name, context, price or
 * capability FlaK knows how to read; `GET /models?type=all` lists every model with its `model_spec` (docs.venice.ai, OpenAPI
 * 20261113). Each object becomes the model JSON [dev.flak.ai.domain.ModelInfo.parse] already reads (OpenRouter's shape: modalities,
 * `supported_parameters`, per-token prices, context), plus a `venice` block with what only Venice says (privacy, traits, uncensored,
 * beta, deprecation, constraints) for the picker's marks.
 *
 * - Only what FlaK can run is offered: text (chat), image (`image/generate`), inpaint (`image/multi-edit`) and embeddings. Speech,
 *   transcription, music, video, upscale and decision models are left out, as when `/models` listed text only: a chat or image slot
 *   never offers them.
 * - An offline model, or one past its `deprecation.removesAt`, is never offered.
 * - Unknown fields are ignored (not carried into the entry); nothing is hard-coded about which models exist.
 */
object VeniceCatalog {
    const val BLOCK = "venice"

    /** What this reader writes into [BLOCK]; an entry with an older one is read again ([isStale]). 2: `resolutionPrices` (IMG-134). 3: `optimizerThinking` (VEN-08). 4: video models + policy certainty. */
    const val FORMAT = 4

    /** The `type`s FlaK runs, with the API each is served through. */
    private val RUNNABLE = mapOf("text" to "chat", "image" to "images", "inpaint" to "images", "video" to "videos", "embedding" to "embeddings")

    /** Every runnable model of a `?type=all` (or per-type) listing, in Venice's order. */
    fun entries(data: JSONArray, now: Long = System.currentTimeMillis(), mostUncensored: Set<String> = emptySet()): List<JSONObject> =
        (0 until data.length()).mapNotNull { data.optJSONObject(it) }.mapNotNull { entry(it, now) }.onEach { e ->
            // VEN-02: the model Venice names its `most_uncensored` (GET /models/traits) is marked so on the entry itself.
            if (e.optString("id") in mostUncensored) e.optJSONObject(BLOCK)?.put("uncensoredBy", "most_uncensored")
        }

    /** The model ids a `GET /models/traits` answer names as `most_uncensored`. */
    fun mostUncensored(traits: JSONObject?): Set<String> =
        setOfNotNull(traits?.optJSONObject("data")?.optString("most_uncensored")?.takeIf { it.isNotBlank() })

    /** One model as FlaK reads it; null when FlaK cannot run it or Venice no longer serves it. */
    fun entry(o: JSONObject, now: Long = System.currentTimeMillis()): JSONObject? {
        val type = o.optString("type").ifBlank { "text" }
        val api = RUNNABLE[type] ?: return null
        val spec = o.optJSONObject("model_spec") ?: JSONObject()
        if (spec.optBoolean("offline")) return null
        if (removed(spec, now)) return null
        val out = when (type) {
            "image", "inpaint" -> VeniceImages.catalogEntry(o)
            "video" -> VeniceVideos.catalogEntry(o, spec)
            "embedding" -> base(o, spec).put("_api", api)
                .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("embeddings")))
                .apply { spec.optInt("maxInputTokens").takeIf { it > 0 }?.let { put("context_length", it) } }
            else -> text(o, spec)
        }
        prices(type, spec)?.let { out.put("pricing", it) }
        return out.put(BLOCK, block(type, spec))
    }

    private fun base(o: JSONObject, spec: JSONObject) = JSONObject()
        .put("id", o.optString("id"))
        .put("name", spec.optString("name").ifBlank { o.optString("id") })
        .put("description", spec.optString("description"))

    private fun text(o: JSONObject, spec: JSONObject): JSONObject {
        val caps = spec.optJSONObject("capabilities") ?: JSONObject()
        val input = JSONArray().put("text").apply {
            if (caps.optBoolean("supportsVision")) put("image")
            if (caps.optBoolean("supportsVideoInput")) put("video")
            if (caps.optBoolean("supportsAudioInput")) put("audio")
        }
        val params = JSONArray().put("temperature").put("top_p").put("max_tokens").put("stop").put("seed")
            .put("frequency_penalty").put("presence_penalty")
        if (caps.optBoolean("supportsFunctionCalling")) params.put("tools").put("tool_choice")
        if (caps.optBoolean("supportsResponseSchema")) params.put("response_format").put("structured_outputs")
        if (caps.optBoolean("supportsLogProbs")) params.put("logprobs")
        val reasoning = caps.optBoolean("supportsReasoning")
        val efforts = caps.optJSONArray("reasoningEffortOptions")?.takeIf { caps.optBoolean("supportsReasoningEffort") && it.length() > 0 }
        if (reasoning) params.put("reasoning").put("include_reasoning")
        if (efforts != null) params.put("reasoning_effort")
        val context = o.optInt("context_length").takeIf { it > 0 } ?: spec.optInt("availableContextTokens")
        return base(o, spec).put("_api", "chat")
            .put("architecture", JSONObject().put("input_modalities", input).put("output_modalities", JSONArray().put("text")))
            .put("supported_parameters", params)
            .apply {
                if (context > 0) put("context_length", context)
                spec.optInt("maxCompletionTokens").takeIf { it > 0 }?.let { put("top_provider", JSONObject().put("max_completion_tokens", it)) }
                if (reasoning) put("reasoning", JSONObject().apply {
                    // Venice names the efforts it takes, «none» among them when thinking can be switched off.
                    efforts?.let { e -> put("supported_efforts", JSONArray((0 until e.length()).map { e.optString(it) }.filter { it.isNotBlank() && it != "none" })) }
                    caps.optString("defaultReasoningEffort").takeIf { it.isNotBlank() }?.let { put("default_effort", it) }
                    // Effort levels without «none»: thinking cannot be switched off by effort, so FlaK never asks for «none».
                    put("mandatory", efforts != null && (0 until efforts.length()).none { efforts.optString(it) == "none" })
                })
            }
    }

    /** Venice prices in USD per million tokens (text, embeddings) or per picture; FlaK reads per-token and per-image strings. */
    private fun prices(type: String, spec: JSONObject): JSONObject? {
        val p = spec.optJSONObject("pricing") ?: return null
        fun usd(o: JSONObject?) = o?.optDouble("usd")?.takeIf { !it.isNaN() && it >= 0 }
        fun perToken(v: Double?) = v?.let { java.math.BigDecimal(it).divide(java.math.BigDecimal(1_000_000)).stripTrailingZeros().toPlainString() }
        return when (type) {
            "text", "embedding" -> JSONObject().apply {
                perToken(usd(p.optJSONObject("input")))?.let { put("prompt", it) }
                perToken(usd(p.optJSONObject("output")))?.let { put("completion", it) }
                perToken(usd(p.optJSONObject("cache_input")))?.let { put("input_cache_read", it) }
            }
            "video" -> {
                fun lowest(o: JSONObject?): Double? = o?.keys()?.asSequence()?.mapNotNull { k ->
                    o.optJSONObject(k)?.let { v -> usd(v) ?: lowest(v) } }?.minOrNull()
                val one = usd(p.optJSONObject("video"))
                    ?: usd(p.optJSONObject("generation"))
                    ?: usd(p.optJSONObject("request"))
                    ?: usd(p.optJSONObject("per_second"))
                    ?: lowest(p.optJSONObject("durations"))
                    ?: lowest(p.optJSONObject("resolutions"))
                    ?: lowest(p)
                one?.let { JSONObject().put("request", java.math.BigDecimal(it).stripTrailingZeros().toPlainString()) }
            }
            else -> {
                // The cheapest published way to make one picture: a flat price, else the lowest resolution or quality tier.
                fun lowest(o: JSONObject?): Double? = o?.keys()?.asSequence()?.mapNotNull { k ->
                    o.optJSONObject(k)?.let { v -> usd(v) ?: lowest(v) } }?.minOrNull()
                val one = usd(p.optJSONObject("generation")) ?: usd(p.optJSONObject("inpaint")) ?: lowest(p.optJSONObject("resolutions")) ?: lowest(p.optJSONObject("quality"))
                one?.let { JSONObject().put("image", java.math.BigDecimal(it).stripTrailingZeros().toPlainString()) }
            }
        }?.takeIf { it.length() > 0 }
    }

    private fun block(type: String, spec: JSONObject): JSONObject {
        val caps = spec.optJSONObject("capabilities") ?: JSONObject()
        val traits = spec.optJSONArray("traits") ?: JSONArray()
        val hasUncensoredFlag = spec.has("uncensored") && !spec.isNull("uncensored")
        val hasUncensoredTrait = (0 until traits.length()).any { traits.optString(it).lowercase() in setOf("uncensored", "most_uncensored") }
        return JSONObject().put("type", type).put("format", FORMAT)
            .put("privacy", spec.optString("privacy"))
            .put("traits", traits)
            .put("uncensored", spec.optBoolean("uncensored") || hasUncensoredTrait)
            .put("uncensored_known", hasUncensoredFlag || hasUncensoredTrait)
            .apply {
                if (spec.has("moderated") && !spec.isNull("moderated")) put("moderated", spec.optBoolean("moderated"))
                spec.optString("moderation").takeIf { it.isNotBlank() }?.let { put("moderation", it) }
            }
            .put("beta", spec.optBoolean("beta") || spec.optBoolean("betaModel"))
            .put("code", caps.optBoolean("optimizedForCode"))
            .put("e2ee", caps.optBoolean("supportsE2EE"))
            .put("tee", caps.optBoolean("supportsTeeAttestation"))
            .put("webSearch", caps.optBoolean("supportsWebSearch") || spec.optBoolean("supportsWebSearch"))
            // VEN-08: the model rewrites a prompt with its own thinking step unless asked not to (`disable_prompt_optimization_thinking`).
            .put("optimizerThinking", spec.optBoolean("supportsOptimizePromptThinking") || caps.optBoolean("supportsOptimizePromptThinking"))
            .apply {
                // IMG-134: what one picture costs at each resolution, so the photo can be asked at its largest size that costs no more.
                spec.optJSONObject("pricing")?.optJSONObject("resolutions")?.let { r ->
                    val prices = JSONObject()
                    r.keys().forEach { k -> r.optJSONObject(k)?.optDouble("usd")?.takeIf { !it.isNaN() }?.let { prices.put(k, it) } }
                    if (prices.length() > 0) put("resolutionPrices", prices)
                }
                spec.optJSONObject("deprecation")?.let { put("deprecation", it) }
                spec.optJSONArray("model_sets")?.let { put("sets", it) }
            }
    }

    private fun removed(spec: JSONObject, now: Long): Boolean {
        val at = spec.optJSONObject("deprecation")?.optString("removesAt").orEmpty().ifBlank { return false }
        val time = runCatching { java.time.Instant.parse(at).toEpochMilli() }.getOrNull() ?: return false
        return time <= now
    }

    /**
     * VEN-04: Venice's own chat fields. Venice adds a system prompt of its own to every request unless told not to
     * (`include_venice_system_prompt`, default true): FlaK's request is the user's and FlaK's alone, so it is switched off. When the user
     * chose no reasoning for a model that can think without it, Venice is told to skip thinking (`disable_thinking`), since its effort
     * list has no «none» FlaK could send. A `venice_parameters` field the user set in raw parameters is kept as they set it.
     */
    fun chatParameters(body: JSONObject, request: dev.flak.ai.domain.ChatRequest) {
        val venice = body.optJSONObject("venice_parameters") ?: JSONObject()
        if (!venice.has("include_venice_system_prompt")) venice.put("include_venice_system_prompt", false)
        val info = request.info
        if (request.options.reasoningEffort == "none" && info != null && info.reasoning.supported && !info.reasoning.mandatory && !venice.has("disable_thinking"))
            venice.put("disable_thinking", true)
        body.put("venice_parameters", venice)
    }

    /**
     * Whether a stored model entry is older than this reader (VEN-01, Pixel 10 8.6.15 on 2026-11-14: 222 Venice models kept the 8.6.12
     * shape after the update, so no «Uncensored» mark and no constraints until the next daily refresh): Venice's own object stored as
     * it came (`model_spec` at the top, the text listing of before) or an image entry without the [BLOCK] this reader writes.
     */
    fun isStale(raw: JSONObject): Boolean =
        raw.has("model_spec") || (raw.has(VeniceImages.TYPE_KEY) && !raw.has(BLOCK)) ||
            raw.optJSONObject(BLOCK)?.let { it.optInt("format") < FORMAT } == true
}
