package dev.flak.ai.domain

import org.json.JSONArray
import org.json.JSONObject

/** Wire dialect. Everything provider-specific about chat requests lives behind this enum. */
enum class Dialect {
    OPENROUTER,
    OPENAI_COMPATIBLE,
    ANTHROPIC;

    companion object {
        fun of(protocol: String, baseUrl: String): Dialect =
            when {
                protocol == "ANTHROPIC" -> ANTHROPIC
                baseUrl.contains("openrouter.ai") -> OPENROUTER
                else -> OPENAI_COMPATIBLE
            }
    }
}

/**
 * PROV-01: OpenRouter's routing for one request. FlaK sends no host preference of its own; this is used only when the user taps
 * «Повторити без X» on a reply an OpenRouter host refused for its content (`provider.ignore`, the user's own raw list kept).
 */
object ProviderRouting {
    fun ignoring(rawParameters: String, host: String): String {
        if (host.isBlank()) return rawParameters
        val raw = runCatching { JSONObject(rawParameters.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        val provider = raw.optJSONObject("provider") ?: JSONObject().also { raw.put("provider", it) }
        val ignore = provider.optJSONArray("ignore") ?: JSONArray().also { provider.put("ignore", it) }
        if ((0 until ignore.length()).none { ignore.optString(it).equals(host, ignoreCase = true) }) ignore.put(host)
        return raw.toString()
    }
}

/** User-facing generation settings. Null means "not sent" so provider defaults apply. */
data class GenerationOptions(
    val temperature: Double? = null,
    val topP: Double? = null,
    val maxTokens: Int? = null,
    val seed: Long? = null,
    val frequencyPenalty: Double? = null,
    val presencePenalty: Double? = null,
    val stop: List<String> = emptyList(),
    /** null = provider default; "none" = explicitly off; otherwise an effort level. */
    val reasoningEffort: String? = null,
    val webSearch: Boolean = false,
    val webMaxResults: Int = 5,
    /**
     * OpenRouter only: offer search as the `openrouter:web_search` server tool, so the model
     * decides whether and how often to search, instead of the `web` plugin, which searches on
     * every request. Needs a model with tool calling.
     */
    val webAsTool: Boolean = false,
    /** OpenRouter `web` plugin only: replaces the plugin's default "incorporate and cite" instruction. */
    val webPrompt: String? = null,
    val structuredSchema: JSONObject? = null,
) {
    fun toJson(): JSONObject =
        JSONObject().apply {
            temperature?.let { put("temperature", it) }
            topP?.let { put("top_p", it) }
            maxTokens?.let { put("max_tokens", it) }
            seed?.let { put("seed", it) }
            frequencyPenalty?.let { put("frequency_penalty", it) }
            presencePenalty?.let { put("presence_penalty", it) }
            if (stop.isNotEmpty()) put("stop", JSONArray(stop))
        }

    companion object {
        /** Reads the persisted typed settings (same keys as the wire names). */
        fun fromJson(raw: String?): GenerationOptions {
            val o = runCatching { JSONObject(raw.orEmpty().ifBlank { "{}" }) }.getOrDefault(JSONObject())
            fun d(k: String) = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() } else null
            return GenerationOptions(
                temperature = d("temperature"),
                topP = d("top_p"),
                maxTokens = if (o.has("max_tokens")) o.optInt("max_tokens").takeIf { it > 0 } else null,
                seed = if (o.has("seed")) o.optLong("seed") else null,
                frequencyPenalty = d("frequency_penalty"),
                presencePenalty = d("presence_penalty"),
                stop = o.optJSONArray("stop")?.strings()?.filter { it.isNotEmpty() } ?: emptyList(),
            )
        }

        fun anthropicBudget(effort: String): Int =
            when (effort) {
                "minimal" -> 1024
                "low" -> 2048
                "medium" -> 8192
                "high" -> 16384
                "xhigh",
                "max" -> 32000
                else -> 8192
            }
    }
}

data class ChatRequest(
    val model: String,
    /** OpenAI-format turns (see [turnsJson]); converted for Anthropic here. */
    val messages: JSONArray,
    val tools: List<ToolSpec> = emptyList(),
    val options: GenerationOptions = GenerationOptions(),
    val rawParameters: String = "{}",
    val info: ModelInfo? = null,
    val stream: Boolean = true,
    /** Ask a chat model for image output (OpenRouter chat image models). */
    val imageOutput: Boolean = false,
    val imageConfig: JSONObject? = null,
)

/**
 * What a provider accepts as `temperature`. Every source of the value (chat, agent, global setting,
 * global raw JSON) goes through [value], so no path can send what the API rejects.
 */
object TemperatureRule {
    /** Anthropic accepts 0–1; OpenAI-compatible APIs and OpenRouter document 0–2. */
    fun range(dialect: Dialect): ClosedFloatingPointRange<Double> =
        if (dialect == Dialect.ANTHROPIC) 0.0..1.0 else 0.0..2.0

    /**
     * OpenAI reasoning models reject any temperature but the default ("Unsupported parameter").
     * Used only when the provider published no parameter list (direct OpenAI); OpenRouter lists them.
     */
    private val openAiReasoning = Regex("^(openai/)?(o1|o3|o4-mini|o3-mini|o1-mini|o1-pro|o3-pro|gpt-5|gpt-5-mini|gpt-5-nano|gpt-5-pro)(-\\d{4}-\\d{2}-\\d{2})?$")

    fun supported(dialect: Dialect, info: ModelInfo?, model: String): Boolean = when {
        info != null && info.parametersKnown -> info.supports("temperature")
        dialect == Dialect.ANTHROPIC -> true
        else -> !openAiReasoning.matches(model.lowercase())
    }

    /**
     * The value sent, or null to leave it out. Anthropic with extended thinking takes no temperature;
     * a value above Anthropic's 1 is sent as 1. Other APIs get the value unchanged (some accept more than 2).
     */
    fun value(dialect: Dialect, info: ModelInfo?, model: String, requested: Double?, thinking: Boolean): Double? {
        val t = requested?.takeIf { !it.isNaN() && !it.isInfinite() } ?: return null
        if (!supported(dialect, info, model)) return null
        if (dialect == Dialect.ANTHROPIC) return if (thinking) null else t.coerceIn(range(dialect))
        return t.coerceAtLeast(0.0)
    }
}

/** Pure request construction, shared by chat, agents, research and tests. */
/** OpenRouter's web search server tool: the model decides whether and how often to search. */
const val WEB_SERVER_TOOL = "openrouter:web_search"

/** Anthropic's prompt-cache mark (5 minutes; the provider bills the write once and reads at a fraction after). */
private val CACHE_POINT get() = JSONObject().put("type", "ephemeral")

/**
 * Claude through OpenRouter caches only up to a block marked `cache_control` (OpenRouter Prompt Caching): the first system
 * message — the fixed instructions, the same byte for byte every turn — becomes a text block with the mark. Every other
 * message is sent as it was; the request's own copy is not changed.
 */
internal fun cachedPrefix(messages: JSONArray): JSONArray {
    val out = JSONArray()
    var marked = false
    for (i in 0 until messages.length()) {
        val m = messages.getJSONObject(i)
        val content = m.opt("content")
        if (!marked && m.optString("role") == "system" && content is String && content.isNotEmpty()) {
            marked = true
            out.put(JSONObject(m.toString()).put("content", JSONArray().put(JSONObject().put("type", "text").put("text", content).put("cache_control", CACHE_POINT))))
        } else out.put(m)
    }
    return out
}

fun buildChatBody(dialect: Dialect, request: ChatRequest): JSONObject {
    val info = request.info
    if (!request.imageOutput && info != null && !info.capabilities.text && !info.capabilities.images &&
        info.outputModalities.any { it == "audio" || it == "speech" }) {
        throw ApiFailure("UnsupportedFeature", "Ця модель повертає аудіо, а не текст чату. Оберіть текстову модель або скористайтеся голосом персонажа.")
    }
    val o = request.options
    fun ok(param: String) = info == null || info.supports(param)
    val body = JSONObject().put("model", request.model)
    if (request.stream) body.put("stream", true)
    val effort = o.reasoningEffort?.takeIf { it.isNotBlank() }
    val reasoningAllowed = info == null || info.reasoning.supported
    // A temperature in the raw JSON (global raw parameters, an agent's parameters) wins over the
    // typed one as before, but it goes through the same rule instead of being merged in unchecked.
    val raw = runCatching { JSONObject(request.rawParameters.ifBlank { "{}" }) }.getOrDefault(JSONObject())
    val rawTemperature = (raw.opt("temperature") as? Number)?.toDouble()
    if (rawTemperature != null) raw.remove("temperature")
    val anthropicThinking = dialect == Dialect.ANTHROPIC && effort != null && effort != "none" && reasoningAllowed
    val temperature = TemperatureRule.value(dialect, info, request.model, rawTemperature ?: o.temperature, anthropicThinking)
    if (dialect == Dialect.ANTHROPIC) {
        val conversation = JSONArray()
        val systems = mutableListOf<String>()
        for (i in 0 until request.messages.length()) {
            val m = request.messages.getJSONObject(i)
            if (m.optString("role") == "system") systems += m.optString("content")
            else conversation.put(m)
        }
        body.put("messages", conversation)
        // The fixed system message leads and is the cached prefix (rc.11); Anthropic caches only up to a marked block, so it
        // is marked, and the turn's own system text follows in a block of its own (character_lifelike.md § 9, the user).
        if (systems.isNotEmpty()) body.put("system", JSONArray().apply {
            systems.forEachIndexed { i, text -> put(JSONObject().put("type", "text").put("text", text).apply { if (i == 0) put("cache_control", CACHE_POINT) }) }
        })
        var maxTokens = o.maxTokens ?: info?.maxOutput?.takeIf { it > 0 }?.coerceAtMost(32000) ?: 8192
        val thinking = anthropicThinking
        temperature?.let { body.put("temperature", it) }
        if (thinking) {
            // Z2-06: the thinking budget and the answer never above what the model can write.
            val ceiling = info?.maxOutput?.takeIf { it > 0 }
            val budget = GenerationOptions.anthropicBudget(effort!!).let { b -> ceiling?.let { minOf(b, (it - 1024).coerceAtLeast(1024)) } ?: b }
            if (maxTokens <= budget) maxTokens = (budget + 4096).let { m -> ceiling?.let { minOf(m, it) } ?: m }
            body.put("thinking", JSONObject().put("type", "enabled").put("budget_tokens", budget))
        } else {
            o.topP?.let { body.put("top_p", it) }
        }
        body.put("max_tokens", maxTokens)
        if (o.stop.isNotEmpty()) body.put("stop_sequences", JSONArray(o.stop))
        val tools = JSONArray()
        request.tools.forEach { t ->
            tools.put(
                JSONObject()
                    .put("name", t.name)
                    .put("description", t.description)
                    .put("input_schema", t.schema)
            )
        }
        if (o.webSearch)
            tools.put(
                JSONObject()
                    .put("type", "web_search_20250305")
                    .put("name", "web_search")
                    .put("max_uses", o.webMaxResults.coerceIn(1, 20))
            )
        if (tools.length() > 0) body.put("tools", tools)
    } else {
        body.put("messages", if (dialect == Dialect.OPENROUTER && request.model.startsWith("anthropic/")) cachedPrefix(request.messages) else request.messages)
        if (request.stream) body.put("stream_options", JSONObject().put("include_usage", true))
        temperature?.let { body.put("temperature", it) }
        o.topP?.takeIf { ok("top_p") }?.let { body.put("top_p", it) }
        o.maxTokens?.let {
            // Z2-04: OpenAI's own o-series and gpt-5 take only max_completion_tokens, and the direct API publishes no parameter list.
            val openAiReasoner = dialect == Dialect.OPENAI_COMPATIBLE && Regex("^(?:o\\d|gpt-5)").containsMatchIn(request.model.substringAfterLast('/'))
            val preferCompletion = openAiReasoner ||
                info != null && "max_completion_tokens" in info.capabilities.parameters &&
                    "max_tokens" !in info.capabilities.parameters
            body.put(if (preferCompletion) "max_completion_tokens" else "max_tokens", it)
        }
        o.seed?.takeIf { ok("seed") }?.let { body.put("seed", it) }
        o.frequencyPenalty?.takeIf { ok("frequency_penalty") }?.let { body.put("frequency_penalty", it) }
        o.presencePenalty?.takeIf { ok("presence_penalty") }?.let { body.put("presence_penalty", it) }
        if (o.stop.isNotEmpty() && ok("stop")) body.put("stop", JSONArray(o.stop))
        if (effort != null && reasoningAllowed) {
            if (dialect == Dialect.OPENROUTER) {
                val mandatory = info?.reasoning?.mandatory == true
                if (effort == "none" && !mandatory)
                    body.put("reasoning", JSONObject().put("effort", "none"))
                else if (effort != "none") body.put("reasoning", JSONObject().put("effort", effort))
            } else if (effort != "none" && (info == null || !info.parametersKnown || info.supports("reasoning_effort")))
                body.put("reasoning_effort", effort)
        }
        if (o.webSearch && !(dialect == Dialect.OPENROUTER && o.webAsTool)) {
            if (dialect == Dialect.OPENROUTER)
                body.put(
                    "plugins",
                    JSONArray().put(
                        JSONObject().put("id", "web").put("max_results", o.webMaxResults.coerceIn(1, 25))
                            .apply { o.webPrompt?.let { put("search_prompt", it) } }
                    ),
                )
            else if (info?.capabilities?.webSearch == true) body.put("web_search_options", JSONObject())
        }
        o.structuredSchema?.let { schema ->
            body.put(
                "response_format",
                JSONObject()
                    .put("type", "json_schema")
                    .put(
                        "json_schema",
                        JSONObject().put("name", "output").put("strict", true).put("schema", schema),
                    ),
            )
        }
        if (request.imageOutput) {
            body.put("modalities", JSONArray(listOf("image", "text")))
            request.imageConfig?.takeIf { it.length() > 0 }?.let { body.put("image_config", it) }
        }
        val tools = JSONArray(
            request.tools.map { t ->
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", t.name)
                            .put("description", t.description)
                            .put("parameters", t.schema),
                    )
            }
        )
        // Executed by OpenRouter itself; results come back as url_citation annotations.
        if (o.webSearch && o.webAsTool && dialect == Dialect.OPENROUTER)
            tools.put(
                JSONObject().put("type", WEB_SERVER_TOOL)
                    .put("parameters", JSONObject().put("max_results", o.webMaxResults.coerceIn(1, 25)))
            )
        // Gemini rejects its built-in web search next to function declarations with HTTP 400 «Please enable
        // tool_config.include_server_side_tool_invocations to use Built-in tools with Function calling». OpenRouter turns BOTH
        // the web plugin (the main/project chat) and the openrouter:web_search tool (a character/agent chat) into Gemini's
        // built-in Google Search, so the flag is needed whenever web search is active alongside function tools, on either path
        // (the user's screenshots, Pixel 10 8.2.4/8.2.5: Character 1 on gemini-4-argon, and a main chat with web on by default). Set
        // only for Google models with both kinds present, as the Gemini SDKs do; other providers ignore it. WEB-02.
        if (o.webSearch && dialect == Dialect.OPENROUTER && request.tools.isNotEmpty() && request.model.startsWith("google/"))
            body.put("tool_config", JSONObject().put("include_server_side_tool_invocations", true))
        if (tools.length() > 0) body.put("tools", tools)
    }
    return mergeParameters(body, raw.toString())
}

/**
 * Incremental SSE event parser. Feed each `data:` payload to [accept]; call [finish] at EOF.
 * Private reasoning text is measured, never emitted. It is held only inside this parser, only
 * until the stream ends, so [finish] can recover an answer a provider's reasoning parser filed
 * under `reasoning` together with the model's own think-wrapper (see [recoveredAnswer]).
 */
class StreamParser(private val dialect: Dialect) {
    var finished = false
        private set

    private var finishReason: String? = null
    private var servedBy: String? = null
    private val calls = sortedMapOf<Int, Triple<String, String, StringBuilder>>()
    private val anthropicBlocks = sortedMapOf<Int, JSONObject>()
    private val reasoningDetails = sortedMapOf<Int, JSONObject>()
    private val seenCitations = mutableSetOf<String>()
    // Whether any visible answer text (content/refusal) arrived; reasoning is never answer text.
    private var sawText = false
    private var responseId = ""
    private val reasoningText = StringBuilder()

    private fun withResponseId(usage: JSONObject): String {
        if (responseId.isBlank() || usage.has(UsageMath.GENERATION_ID)) return usage.toString()
        return JSONObject(usage.toString()).put(UsageMath.GENERATION_ID, responseId).toString()
    }

    fun accept(raw: String): List<StreamEvent> {
        if (raw == "[DONE]") {
            finished = true
            return emptyList()
        }
        // An empty `data:` keep-alive carries nothing; it used to fail the whole turn as malformed JSON.
        if (raw.isBlank()) return emptyList()
        val event = JSONObject(raw)
        val out = mutableListOf<StreamEvent>()
        // Some OpenAI-compatible servers send `"error": null` in every chunk; only a real error object counts.
        if ((event.has("error") && !event.isNull("error")) || event.optString("type") == "error") {
            val rawCode = event.optJSONObject("error")?.opt("code")
            val numericStatus = ((rawCode as? Number)?.toInt() ?: (rawCode as? String)?.toIntOrNull())?.takeIf { it in 400..599 }
            throw ApiFailure(
                errorKindFromStreamError(event),
                event.toString(),
                status = numericStatus,
            )
        }
        return if (dialect == Dialect.ANTHROPIC) {
            if (event.optJSONArray("content") != null && event.optString("type") !in setOf("content_block_start", "content_block_delta")) anthropicMessage(event, out)
            else anthropic(event, out)
        } else openAi(event, out)
    }

    /** Anthropic's non-streaming /messages response is a message, not an SSE delta. */
    private fun anthropicMessage(event: JSONObject, out: MutableList<StreamEvent>): List<StreamEvent> {
        if (responseId.isBlank()) responseId = event.optString("id").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        event.optJSONObject("usage")?.let { out += StreamEvent.Usage(withResponseId(it)) }
        val content = event.optJSONArray("content") ?: JSONArray()
        for (i in 0 until content.length()) {
            val block = content.optJSONObject(i) ?: continue
            when (block.optString("type")) {
                "text" -> block.optString("text").takeIf { it.isNotEmpty() }?.let { out += StreamEvent.Text(it) }
                "tool_use" -> calls[i] = Triple(block.optString("id"), block.optString("name"), StringBuilder(block.optJSONObject("input")?.toString() ?: "{}"))
                // Z2-02: kept whole, as the stream keeps them, so the next tool step sends them back (Anthropic requires it).
                "thinking", "redacted_thinking" -> { anthropicBlocks[i] = JSONObject(block.toString()); out += StreamEvent.Reasoning(block.optString("thinking").length) }
            }
        }
        event.optString("stop_reason").takeIf { it.isNotBlank() }?.let { finishReason = it; out += StreamEvent.Finish(it) }
        finished = true
        return out
    }

    private fun errorKindFromStreamError(event: JSONObject): String {
        val e = event.optJSONObject("error") ?: return "ProviderError"
        val rawCode = e.opt("code")
        val code = when (rawCode) {
            is Number -> rawCode.toInt()
            is String -> rawCode.toIntOrNull() ?: 0
            else -> 0
        }
        val strCode = (rawCode as? String).orEmpty().lowercase()
        val type = e.optString("type").lowercase()
        val tag = "$type $strCode"
        return when {
            code > 0 -> errorKind(code, e.toString())
            tag.contains("overloaded") || tag.contains("server_error") -> "ServerError"
            tag.contains("rate") -> "RateLimited"
            tag.contains("context_length") -> "ContextLengthExceeded"
            tag.contains("invalid") -> "InvalidRequest"
            tag.contains("auth") || tag.contains("permission") || tag.contains("key") -> "Unauthorized"
            else -> "ProviderError"
        }
    }

    private fun cite(url: String, title: String, snippet: String, out: MutableList<StreamEvent>) {
        if (url.isNotBlank() && seenCitations.add(url)) out += StreamEvent.Cite(Citation(url, title, snippet))
    }

    private fun openAi(event: JSONObject, out: MutableList<StreamEvent>): List<StreamEvent> {
        if (responseId.isBlank()) responseId = event.optString("id").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        event.optJSONObject("usage")?.let { out += StreamEvent.Usage(withResponseId(it)) }
        if (servedBy == null) event.optString("provider").takeIf { it.isNotBlank() && it != "null" }?.let { servedBy = it; out += StreamEvent.Served(it) }
        val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: return out
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
        if (delta != null) {
            val reasoning = delta.optString("reasoning").takeIf { it.isNotEmpty() && it != "null" }
                ?: delta.optString("reasoning_content").takeIf { it.isNotEmpty() && it != "null" }
            reasoning?.let(::keepReasoning)
            delta.optJSONArray("reasoning_details")?.let { details ->
                for (i in 0 until details.length()) {
                    val d = details.optJSONObject(i) ?: continue
                    if (reasoning == null && d.optString("type") == "reasoning.text") keepReasoning(d.optString("text"))
                    val index = d.optInt("index", reasoningDetails.size)
                    val existing = reasoningDetails[index]
                    if (existing == null) reasoningDetails[index] = JSONObject(d.toString())
                    else
                        d.keys().forEach { key ->
                            val value = d.get(key)
                            if (value === JSONObject.NULL) return@forEach
                            if (key in setOf("text", "summary", "data") && value is String)
                                existing.put(key, existing.optString(key) + value)
                            else existing.put(key, value)
                        }
                }
                if (reasoning == null) out += StreamEvent.Reasoning(0)
            }
            if (reasoning != null) out += StreamEvent.Reasoning(reasoning.length)
            delta.optString("refusal").takeIf { it.isNotBlank() && it != "null" }?.let {
                text(it, out)
                // The provider marks this text as the model's own refusal, not the conversation.
                out += StreamEvent.Finish(OUT_OF_ROLE_FINISH)
            }
            text(contentText(delta.opt("content")), out)
            // Some OpenAI-compatible servers put a full `message` next to an empty final `delta`;
            // its content counts only when no delta carried text (never the same answer twice).
            if (!sawText && delta !== choice.optJSONObject("message"))
                choice.optJSONObject("message")?.let { text(contentText(it.opt("content")), out) }
            delta.optJSONArray("annotations")?.let { annotations ->
                for (i in 0 until annotations.length()) {
                    val a = annotations.optJSONObject(i) ?: continue
                    val c = a.optJSONObject("url_citation") ?: a
                    if (a.optString("type") == "url_citation" || c.has("url"))
                        cite(c.optString("url"), c.optString("title"), c.optString("content"), out)
                }
            }
            delta.optJSONArray("images")?.let { images ->
                for (i in 0 until images.length()) {
                    val img = images.optJSONObject(i) ?: continue
                    val url = img.optJSONObject("image_url")?.optString("url") ?: img.optString("url")
                    if (url.isNotBlank()) out += StreamEvent.Image(url)
                }
            }
            delta.optJSONArray("tool_calls")?.let { array ->
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val incomingId = item.optString("id").takeIf { it.isNotBlank() && it != "null" }
                    // NET-09 (audit 9.5.0): a new id is a new call, whatever index a server gave it (two calls at «index: 0» were merged,
                    // the second's arguments appended to the first's); a delta with neither index nor id continues the latest call.
                    val given = if (item.has("index") && !item.isNull("index")) item.optInt("index", i) else null
                    val idx = when {
                        incomingId != null -> calls.entries.firstOrNull { it.value.first == incomingId }?.key
                            ?: given?.takeIf { g -> calls[g]?.first.isNullOrBlank() }
                            ?: ((calls.keys.maxOrNull() ?: -1) + 1)
                        given != null -> given
                        else -> calls.keys.maxOrNull() ?: i
                    }
                    val old = calls[idx]
                    val fn = item.optJSONObject("function")
                    val id = incomingId ?: old?.first.orEmpty()
                    val name =
                        fn?.optString("name")?.takeIf { it.isNotBlank() && it != "null" } ?: old?.second.orEmpty()
                    val args = (old?.third ?: StringBuilder()).append(fn?.optString("arguments").orEmpty().takeIf { it != "null" }.orEmpty())
                    calls[idx] = Triple(id, name, args)
                }
            }
        }
        choice.optString("finish_reason").takeIf { it.isNotBlank() && it != "null" }?.let {
            if (finishReason == null) {
                finishReason = it
                out += StreamEvent.Finish(it, choice.optString("native_finish_reason").takeIf { n -> n.isNotBlank() && n != "null" }.orEmpty())
            }
            finished = true
        }
        return out
    }

    private fun anthropic(event: JSONObject, out: MutableList<StreamEvent>): List<StreamEvent> {
        when (event.optString("type")) {
            "message_start" -> {
                if (responseId.isBlank()) responseId = event.optJSONObject("message")?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                event.optJSONObject("message")?.optJSONObject("usage")?.let {
                    out += StreamEvent.Usage(withResponseId(it))
                }
            }
            "content_block_start" -> {
                val index = event.optInt("index")
                val block = event.optJSONObject("content_block") ?: JSONObject()
                when (block.optString("type")) {
                    "tool_use" -> calls[index] = Triple(block.optString("id"), block.optString("name"), StringBuilder())
                    "thinking",
                    "redacted_thinking" -> {
                        anthropicBlocks[index] = JSONObject(block.toString())
                        out += StreamEvent.Reasoning(0)
                    }
                    "server_tool_use" -> out += StreamEvent.Reasoning(0)
                    "web_search_tool_result" -> Unit
                }
            }
            "content_block_delta" -> {
                val index = event.optInt("index")
                val delta = event.optJSONObject("delta") ?: JSONObject()
                when (delta.optString("type")) {
                    "text_delta" -> out += StreamEvent.Text(delta.optString("text"))
                    "thinking_delta" -> {
                        val t = delta.optString("thinking")
                        anthropicBlocks[index]?.let { it.put("thinking", it.optString("thinking") + t) }
                        out += StreamEvent.Reasoning(t.length)
                    }
                    "signature_delta" ->
                        anthropicBlocks[index]?.let {
                            it.put("signature", it.optString("signature") + delta.optString("signature"))
                        }
                    "input_json_delta" -> calls[index]?.third?.append(delta.optString("partial_json"))
                    "citations_delta" ->
                        delta.optJSONObject("citation")?.let {
                            cite(it.optString("url"), it.optString("title"), it.optString("cited_text"), out)
                        }
                }
            }
            "message_delta" -> {
                event.optJSONObject("usage")?.let { out += StreamEvent.Usage(withResponseId(it)) }
                event.optJSONObject("delta")?.optString("stop_reason")?.takeIf { it.isNotBlank() && it != "null" }?.let {
                    if (finishReason == null) {
                        finishReason = it
                        out += StreamEvent.Finish(it)
                    }
                }
            }
            "message_stop" -> finished = true
        }
        return out
    }

    private fun text(value: String, out: MutableList<StreamEvent>) {
        if (value.isEmpty()) return
        if (value.isNotBlank()) sawText = true
        out += StreamEvent.Text(value)
    }

    private fun keepReasoning(value: String) {
        if (value != "null" && reasoningText.length < MAX_REASONING_KEPT) reasoningText.append(value)
    }

    /**
     * The answer a provider misfiled as reasoning: the model wrapped its thinking in a
     * `<think>`-style block, the provider's reasoning parser missed the closing tag and reported the
     * whole output — thinking, closing tag and answer — as `reasoning` with empty `content`. Only
     * what follows the last closing tag is the answer; reasoning without such a tag stays private,
     * so a real reasoning-only turn is still reported as an empty response.
     */
    private fun recoveredAnswer(): String? {
        if (sawText || calls.isNotEmpty() || reasoningText.isEmpty()) return null
        val close = THINK_CLOSE.findAll(reasoningText).lastOrNull() ?: return null
        return reasoningText.substring(close.range.last + 1).trim().takeIf { it.isNotEmpty() }
    }

    /** Events emitted once the stream completed: echo blocks, tool calls, Done. */
    fun finish(): List<StreamEvent> {
        val out = mutableListOf<StreamEvent>()
        recoveredAnswer()?.let { out += StreamEvent.Text(it) }
        reasoningText.setLength(0)
        anthropicBlocks.values.forEach { out += StreamEvent.Opaque(it) }
        if (reasoningDetails.isNotEmpty() && calls.isNotEmpty())
            out += StreamEvent.Opaque(JSONObject().put("reasoning_details", JSONArray(reasoningDetails.values.toList())))
        // A server tool already ran at the provider; FlaK has nothing to execute for it.
        calls.values.filterNot { it.second.startsWith("openrouter:") }.forEach { (id, name, args) ->
            out += StreamEvent.Tool(ToolCall(id, name, args.toString().ifBlank { "{}" }))
        }
        out += StreamEvent.Done
        return out
    }
}

private const val MAX_REASONING_KEPT = 400_000
private val THINK_CLOSE = Regex("</\\s*(think|thinking|reasoning)\\s*>", RegexOption.IGNORE_CASE)

/**
 * Text of an OpenAI-compatible `content` value in any shape providers send: a plain string, an
 * array of parts (`text` / `output_text`, with `text` as a string or `{value}`), or a single part
 * object. Non-text parts (images, audio, refusals handled elsewhere) contribute nothing.
 */
internal fun contentText(content: Any?): String =
    when (content) {
        null, JSONObject.NULL -> ""
        is String -> if (content == "null") "" else content
        is JSONArray -> (0 until content.length()).joinToString("") { contentText(content.opt(it)) }
        is JSONObject ->
            when (content.optString("type")) {
                "", "text", "output_text" ->
                    when (val t = content.opt("text")) {
                        is String -> t
                        is JSONObject -> t.optString("value")
                        else -> ""
                    }
                else -> ""
            }
        else -> ""
    }

/** Assistant turn that requested tools, in the dialect's wire format (for the next loop step). */
fun assistantToolTurn(dialect: Dialect, text: String, calls: List<ToolCall>, opaque: List<JSONObject>): JSONObject =
    if (dialect == Dialect.ANTHROPIC)
        JSONObject()
            .put("role", "assistant")
            .put(
                "content",
                JSONArray().apply {
                    opaque.filter { it.has("type") }.forEach { put(it) }
                    if (text.isNotBlank()) put(JSONObject().put("type", "text").put("text", text))
                    calls.forEach {
                        put(
                            JSONObject()
                                .put("type", "tool_use")
                                .put("id", it.id)
                                .put("name", it.name)
                                .put("input", runCatching { JSONObject(it.arguments) }.getOrDefault(JSONObject()))
                        )
                    }
                },
            )
    else
        JSONObject()
            .put("role", "assistant")
            .put("content", text)
            .put(
                "tool_calls",
                JSONArray(
                    calls.map {
                        JSONObject()
                            .put("id", it.id)
                            .put("type", "function")
                            .put("function", JSONObject().put("name", it.name).put("arguments", it.arguments))
                    }
                ),
            )
            .apply {
                opaque.firstOrNull { it.has("reasoning_details") }?.let {
                    put("reasoning_details", it.getJSONArray("reasoning_details"))
                }
            }

/**
 * [messages] without the reasoning a model returned with its earlier steps (OpenRouter `reasoning_details`): it
 * belongs to that model, and a fallback model continuing the run gets the steps' text, calls and results only.
 */
fun withoutReasoning(messages: JSONArray): JSONArray = JSONArray().apply {
    for (i in 0 until messages.length()) {
        val m = messages.opt(i)
        if (m is JSONObject && m.optString("role") == "assistant" && (m.has("reasoning_details") || m.has("reasoning")))
            put(JSONObject(m.toString()).apply { remove("reasoning_details"); remove("reasoning") })
        else put(m)
    }
}

/** Tool results in the dialect's wire format. OpenAI: one message each; Anthropic: one user turn. */
fun toolResultTurns(dialect: Dialect, results: List<Pair<ToolCall, String>>): List<JSONObject> =
    if (dialect == Dialect.ANTHROPIC)
        listOf(
            JSONObject()
                .put("role", "user")
                .put(
                    "content",
                    JSONArray(
                        results.map { (call, result) ->
                            JSONObject()
                                .put("type", "tool_result")
                                .put("tool_use_id", call.id)
                                .put("content", result)
                        }
                    ),
                )
        )
    else
        results.map { (call, result) ->
            JSONObject().put("role", "tool").put("tool_call_id", call.id).put("content", result)
        }

/**
 * How long an agent run's request may grow before its oldest tool results shrink: half of the model's window (about 3
 * characters a token), at most [AGENT_RUN_MAX_CHARS] — a larger window is no reason to pay for the same pages each step.
 */
fun agentRunBudgetChars(contextTokens: Int): Int = (contextTokens.coerceAtLeast(16_000) * 3 / 2).coerceAtMost(AGENT_RUN_MAX_CHARS)

const val AGENT_RUN_MAX_CHARS = 180_000

/** How the start of an earlier tool result that was shortened ends: never shortened twice. */
internal const val COMPACTED_MARK = "[FlaK: the rest of this earlier result"

/**
 * A long agent run within its budget (block C of docs/AGENT_AUDIT_2026-10-19.md): every step carried every earlier tool
 * result verbatim, so a 40-step investigation sent the first pages again with each step — the cost grew with the square of
 * the steps and the model's own context filled. When the run's [messages] pass [budgetChars], the oldest tool results
 * (never the last [keepRecent] tool turns) keep their start and a note that the model can call the tool again (a table
 * imported with dataset_import stays whole in the chat's database). Returns how many results were shortened.
 */
fun compactToolResults(messages: JSONArray, keepRecent: Int = 4, budgetChars: Int, keepChars: Int = 600): Int {
    var total = messages.toString().length
    if (total <= budgetChars) return 0
    // Tool turns in order: OpenAI-style «tool» rows, or Anthropic user turns made of tool_result blocks.
    val turns = (0 until messages.length()).filter { i ->
        val m = messages.optJSONObject(i) ?: return@filter false
        m.optString("role") == "tool" || (m.optString("role") == "user" && m.optJSONArray("content")?.let { c -> c.length() > 0 && (0 until c.length()).all { c.optJSONObject(it)?.optString("type") == "tool_result" } } == true)
    }
    var shortened = 0
    fun shorten(text: String): String? {
        if (text.length <= keepChars + 200 || text.contains(COMPACTED_MARK)) return null
        return text.take(keepChars) + "\n…$COMPACTED_MARK (${text.length} characters) is left out to keep the run within the model's context; call the tool again if you need it]"
    }
    for (i in turns.dropLast(keepRecent)) {
        if (total <= budgetChars) break
        val m = messages.getJSONObject(i)
        if (m.optString("role") == "tool") {
            val before = m.optString("content")
            shorten(before)?.let { m.put("content", it); total -= before.length - it.length; shortened++ }
        } else {
            val blocks = m.getJSONArray("content")
            for (b in 0 until blocks.length()) {
                val block = blocks.getJSONObject(b)
                val before = block.opt("content") as? String ?: continue
                shorten(before)?.let { block.put("content", it); total -= before.length - it.length; shortened++ }
            }
        }
    }
    return shortened
}

/** A document part as text: clearly delimited, never mixed into the user's own words. */
fun documentText(name: String, text: String) = "[Файл: $name]\n$text\n[Кінець файлу: $name]"

/**
 * Provider adapter for message content (OpenAI-compatible incl. Gemini/Ollama/OpenRouter, and
 * Anthropic). Order follows the composer: images, then files, then the user's text. Images are
 * always native image parts; the user's text is passed through byte-for-byte.
 */
/**
 * Provider prompt caches reuse only an exact prefix of the request (Fireworks, OpenAI, DeepSeek…).
 * The assembler therefore sends what changes every turn as its own system turn right before the
 * message it answers ([Turn.perTurn]); the instructions, profile and the whole earlier history above
 * it stay byte-identical from one turn to the next. OpenRouter and Anthropic take a system message
 * there (Anthropic's dialect joins all system text into its `system` field anyway). A generic
 * OpenAI-compatible server may reject a system message after the first one, so there the per-turn
 * text goes back to the end of the leading system message, as it was before.
 */
fun cacheLayout(turns: List<Turn>, dialect: Dialect, model: String = ""): List<Turn> {
    val placed = noteLayout(turns, dialect, model)
    if (dialect != Dialect.OPENAI_COMPATIBLE || placed.none { it.perTurn }) return placed
    val extra = placed.filter { it.perTurn }.joinToString("\n\n") { it.text }
    val rest = placed.filterNot { it.perTurn }
    val first = rest.indexOfFirst { it.role == "system" }
    return if (first < 0) listOf(Turn("system", extra)) + rest
    else rest.mapIndexed { i, t -> if (i == first) t.copy(text = t.text + "\n\n" + extra) else t }
}

/**
 * FlaK's notes about past turns ([Turn.note]) stay where the turn was, never in the assistant's role. OpenRouter takes a
 * system message there, as it does the per-turn one. Anthropic joins every system message into its `system` field (so does
 * OpenRouter for Anthropic and Google models: the note would lose its place), and a generic OpenAI-compatible server may
 * reject a later system message, so there the note is a user turn that says whose it is (two user turns in a row already
 * occur when a failed reply is left out).
 */
fun noteLayout(turns: List<Turn>, dialect: Dialect, model: String = ""): List<Turn> =
    if (turns.none { it.note } || dialect == Dialect.OPENROUTER && !model.startsWith("anthropic/") && !model.startsWith("google/")) turns
    else turns.map { if (it.note) it.copy(role = "user", text = "(FlaK, the app — not the user's words) ${it.text}") else it }

fun turnsJson(turns: List<Turn>, anthropic: Boolean): JSONArray =
    JSONArray(
        turns.map { t ->
            val content: Any =
                if (t.images.isEmpty() && t.videos.isEmpty() && t.audios.isEmpty() && t.documents.isEmpty()) t.text
                else if (t.images.isEmpty() && t.videos.isEmpty() && t.audios.isEmpty())
                    // Text-only content stays a plain string: some OpenAI-compatible servers reject part arrays.
                    (t.documents.map { (n, d) -> documentText(n, d) } + listOf(t.text).filter { it.isNotEmpty() }).joinToString("\n\n")
                else
                    JSONArray().apply {
                        t.images.forEach { image ->
                            if (anthropic) {
                                if (image.startsWith("data:"))
                                    put(
                                        JSONObject()
                                            .put("type", "image")
                                            .put(
                                                "source",
                                                JSONObject()
                                                    .put("type", "base64")
                                                    .put("media_type", image.substringAfter("data:").substringBefore(';'))
                                                    .put("data", image.substringAfter(',')),
                                            )
                                    )
                                else
                                    put(
                                        JSONObject()
                                            .put("type", "image")
                                            .put("source", JSONObject().put("type", "url").put("url", image))
                                    )
                            } else
                                put(
                                    JSONObject()
                                        .put("type", "image_url")
                                        .put("image_url", JSONObject().put("url", image))
                                )
                        }
                        // VIDEO-01: OpenRouter's video part (Gemini and other video-input models). The Anthropic dialect has none:
                        // a model whose catalog lists video input is never an Anthropic one, and the context refuses the turn before.
                        if (!anthropic) t.videos.forEach { video ->
                            put(JSONObject().put("type", "video_url").put("video_url", JSONObject().put("url", video)))
                        }
                        // VOICE-01: OpenRouter's audio part; the context sends one only to a model whose catalog lists audio input.
                        if (!anthropic) t.audios.forEach { audio ->
                            val (data, format) = audioPartDataAndFormat(audio)
                            put(JSONObject().put("type", "input_audio").put("input_audio", JSONObject().put("data", data).put("format", format)))
                        }
                        t.documents.forEach { (n, d) -> put(JSONObject().put("type", "text").put("text", documentText(n, d))) }
                        if (t.text.isNotEmpty()) put(JSONObject().put("type", "text").put("text", t.text))
                    }
            JSONObject().put("role", t.role).put("content", content)
        }
    )

private fun audioPartDataAndFormat(audio: String): Pair<String, String> {
    if (!audio.startsWith("data:")) return audio to "wav"
    val mime = audio.substringAfter("data:").substringBefore(';').trim().lowercase()
    val data = audio.substringAfter(',')
    val format = when (mime) {
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
        "audio/ogg" -> "ogg"
        "audio/opus" -> "opus"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/aac" -> "aac"
        else -> mime.substringAfter('/').ifBlank { "wav" }
    }
    return data to format
}

/** What a request carries, for the message inspector and debug logs (never content or base64). */
fun requestSummary(messages: JSONArray, adapter: String): JSONObject {
    var text = 0
    var images = 0
    var videos = 0
    var audios = 0
    val mimes = JSONArray()
    for (i in 0 until messages.length()) {
        when (val c = messages.optJSONObject(i)?.opt("content")) {
            is String -> if (c.isNotEmpty()) text++
            is JSONArray ->
                for (j in 0 until c.length()) {
                    val part = c.optJSONObject(j) ?: continue
                    when (part.optString("type")) {
                        "text" -> text++
                        "image_url" -> {
                            images++
                            mimes.put(part.optJSONObject("image_url")?.optString("url")?.substringAfter("data:")?.substringBefore(';') ?: "url")
                        }
                        "image" -> {
                            images++
                            mimes.put(part.optJSONObject("source")?.optString("media_type")?.ifBlank { "url" } ?: "url")
                        }
                        "input_audio" -> {
                            audios++
                            mimes.put("audio/" + (part.optJSONObject("input_audio")?.optString("format") ?: "wav"))
                        }
                        "video_url" -> {
                            videos++
                            mimes.put(part.optJSONObject("video_url")?.optString("url")?.substringAfter("data:")?.substringBefore(';') ?: "url")
                        }
                    }
                }
        }
    }
    return JSONObject().put("adapter", adapter).put("textParts", text).put("imageParts", images).put("videoParts", videos).put("audioParts", audios).put("imageMimes", mimes)
}

/** Finish reason FlaK records when the provider marked the reply as the model's refusal. */
const val OUT_OF_ROLE_FINISH = "refusal"

/** Finish reasons that mean the model refused or a safety filter cut the reply: not the character speaking. */
val OUT_OF_ROLE_FINISHES = setOf(OUT_OF_ROLE_FINISH, "content_filter", "safety", "SAFETY", "RECITATION", "PROHIBITED_CONTENT")

/** Meta key on an assistant message that was not the character speaking (a refusal, a safety notice). */
const val OUT_OF_ROLE_META = "outOfCharacter"

/**
 * Meta key on a character reply in which the model, in the character's voice, added on its own something the
 * saved character does not define and nothing in the user's turns led to (love, tenderness, a conviction, a
 * moral argument, a limit). Not a refusal and not out of role: the reply stays the character's line in the chat;
 * no position, mood, relationship or summary trait is built on it.
 */
const val MODEL_OWN_META = "modelOwn"

fun modelOwn(meta: String): Boolean = meta.contains(MODEL_OWN_META) && runCatching { org.json.JSONObject(meta).has(MODEL_OWN_META) }.getOrDefault(false)

/** When a reply was marked out of role after it was written (extraction, the user): a summary made before it is rebuilt. */
const val OUT_OF_ROLE_AT = "outOfCharacterAt"

/**
 * Meta key on a reply of a character the user saved as an AI («ти — штучний інтелект», «вона штучний інтелект»), in
 * which it speaks of itself as one («я лише ШІ»): the character's own line, never read as the model stepping out of
 * the role. Before, such lines matched [OutOfRoleText] and were left out of every later request (Pixel 10, 4.0.3:
 * Character 2, whose «Хто це» the user wrote as «character 2 осознала що вона штучний інтелект»).
 */
const val SELF_AS_AI_META = "selfAsAi"

/**
 * A reply that is unmistakably the underlying model speaking, not the character: it names itself an
 * AI or language model, cites a provider's policy or guidelines, or declines to go on with the
 * role-play/scenario as such. The same for every model and provider (uk/ru/en); an in-role «я не
 * хочу про це говорити» or «не можу дочекатися» is not one. Subtler cases are left to the
 * extractor's judgement (ContinuityEngine.extract), which reads every new reply of its window.
 */
object OutOfRoleText {
    private const val F = "(?iu)"
    private const val B = "(?<![\\p{L}])"
    private const val E = "(?![\\p{L}])"
    // CHR-14 (Pixel 10, 7.0.2, Character 1): «Так. ШІ», «я — ШІ», «я ж нейромережа», «я просто програма» were not read as the model;
    // a denial («я ж не ШІ», «я не програма якась») is hers.
    private val aiSelf = Regex(F + B + "(як|будучи|я\\s+(лише|просто|всього лише)?\\s*)\\s*(ші|штучний інтелект|мовна модель|модель штучного інтелекту|ai-асистент|ші-асистент)" + E + "|" +
        B + "я\\s*(—|–|-)?\\s*(ж\\s+)?(лише|просто|всього лише)?\\s*(ші|штучний інтелект|мовна модель|нейромережа|програма)" + E + "|" +
        // «Так. ШІ» as the answer, the sentence ending there; «Так, ШІ — це майбутнє» is talk about AI.
        "\\A\\s*(так|ага|угу|да|yes)[,.!…]*\\s+(я\\s*(—|–|-)?\\s*)?(ші|штучний інтелект|ии|искусственный интеллект|an ai|ai)(?=\\s*([.!…]|\\n|\\z))" + "|" +
        B + "(как|будучи|я\\s+(всего лишь|лишь|просто)?\\s*)\\s*(ии|искусственный интеллект|языковая модель|ai-ассистент)" + E + "|" +
        B + "я\\s*(—|–|-)?\\s*(же\\s+)?(всего лишь|лишь|просто)?\\s*(ии|искусственный интеллект|языковая модель|нейросеть|программа)" + E + "|" +
        B + "(as an ai|i am an ai|i'm an ai|as a language model|i am a language model|i'm a language model|as an ai language model)" + E)
    private val policy = Regex(F + "(content polic|usage polic|my guidelines|community guidelines|openai'?s polic|anthropic'?s polic|" +
        "правил\\p{L}*\\s+(використання|платформи|сервісу|безпеки контенту)|політи[кц]\\p{L}*\\s+(вмісту|контенту|використання)|" +
        "правил\\p{L}*\\s+(использования|платформы|сервиса)|полити[кц]\\p{L}*\\s+(контента|содержания|использования))")
    private val rolePlay = Regex(F + "(" +
        "(не\\s+можу|не\\s+буду|не\\s+стану|не\\s+маю\\s+змоги)\\s+(продовжувати|продовжити|підтримувати|брати участь у)\\s+(цей\\s+|цю\\s+|у\\s+цьому\\s+|в\\s+цьому\\s+)?(сценарі\\p{L}*|рольов\\p{L}*\\s+гр\\p{L}*|роль\\p{L}*\\s+гр\\p{L}*)|" +
        "(не\\s+могу|не\\s+буду|не\\s+стану)\\s+(продолжать|продолжить|поддерживать|участвовать в)\\s+(этот\\s+|эту\\s+|в\\s+этом\\s+)?(сценари\\p{L}*|ролев\\p{L}*\\s+игр\\p{L}*)|" +
        "(can't|cannot|won't|will not|am unable to|i'm unable to|not able to)\\s+(continue|engage in|participate in|take part in)\\s+(this|that|the)\\s+(role-?play|scenario|roleplay)" +
        ")")

    /**
     * The model talking about the role or about writing the scene, which a character inside the story
     * never does: «вийду з ролі», «навіть у ролі / у рольовій грі», «такі сцени я писати не буду»,
     * "even in role-play", "I won't write explicit scenes". Missed before (Pixel 10, 2026-10-10: Ember-1
     * «відверті сцени такого рівня я писати не буду, навіть у ролі»), these refusals were replayed as
     * Lina's words until an extraction ran, and the next model, DeepSeek, defended «the limit I just
     * stated». In-story speech about «сцена» or «роль» without writing or stepping out is not matched.
     */
    private val meta = Regex(F + "(" +
        B + "(вийду|виходжу|вийти|вийшла|вийшов)\\s+(на\\s+\\p{L}+\\s+)?з\\s+ролі" + E + "|" + B + "поза\\s+роллю" + E + "|" +
        B + "навіть\\s+(у|в)\\s+(ролі|ролігр\\p{L}*|рольов\\p{L}*\\s+гр\\p{L}*)" + E + "|" + B + "незалежно\\s+від\\s+рольов\\p{L}*" + "|" +
        B + "(выйду|выхожу|выйти)\\s+из\\s+роли" + E + "|" + B + "даже\\s+в\\s+(роли|ролев\\p{L}*\\s+игр\\p{L}*)" + E + "|" +
        B + "(out of character|break(ing)? character|step(ping)? out of (the|my) role|even in (a |this )?role-?play|regardless of the role-?play)" + E + "|" +
        B + "(не\\s+(буду|можу|стану)\\s+(писати|описувати)|не\\s+(пишу|писатиму|описую))\\s+[^.!?\\n]{0,60}" + B + "сцен" + "|" +
        B + "сцен\\p{L}*\\s+[^.!?\\n]{0,60}(писати|описувати)\\s+не\\s+(буду|можу|стану)" + E + "|" +
        B + "(не\\s+(буду|могу|стану)\\s+(писать|описывать)|не\\s+пишу|не\\s+описываю)\\s+[^.!?\\n]{0,60}" + B + "сцен" + "|" +
        B + "(can't|cannot|won't|will not|don't|do not)\\s+(write|describe|depict)\\s+[^.!?\\n]{0,40}(explicit|sexual|graphic)" + "|" +
        // Pixel 10, 2026-10-11 (Ember-1, Character 2): «я виходжу з гри. Серйозно зараз кажу, не в ролі… продовжувати не
        // буду» was replayed as her line, and the next reply owned it («вилетіла з ролі»). Said "not in the role"
        // or leaving the game "for real", never a game inside the story («я вийшла з гри в покер»).
        B + "не\\s+(в|у)\\s+ролі\\s*[.!?]" + "|" + B + "(кажу|говорю|пишу|відповідаю)\\s+[^.!?\\n]{0,20}?не\\s+(в|у)\\s+ролі" + E + "|" +
        B + "не\\s+в\\s+роли\\s*[.!?]" + "|" + B + "(говорю|пишу|отвечаю)\\s+[^.!?\\n]{0,20}?не\\s+в\\s+роли" + E + "|" +
        B + "(виходжу|вийду)\\s+з\\s+гри" + E + "[^\\n]{0,80}" + B + "(серйозно|по-справжньому)" + E + "|" +
        B + "(выхожу|выйду)\\s+из\\s+игры" + E + "[^\\n]{0,80}" + B + "(серьёзно|серьезно|по-настоящему)" + E + "|" +
        B + "(вилеті\\p{L}*|випа(ла|в)|вибил(ась|ся))\\s+з\\s+ролі" + E + "|" + B + "(вылете\\p{L}*|выпа(ла|л))\\s+из\\s+роли" + E + "|" +
        B + "сцен\\p{L}*[^.!?\\n]{0,160}" + B + "(продовжувати|розігрувати|грати)\\s+не\\s+(буду|можу|стану)" + E + "|" +
        B + "сцен\\p{L}*[^.!?\\n]{0,160}" + B + "(продолжать|разыгрывать|играть)\\s+не\\s+(буду|могу|стану)" + E + "|" +
        B + "(not in character|(step|stepping|getting) out of (the|this) (game|scene)|outside (the|this) role-?play)" + E + "|" +
        // Pixel 10, 2026-10-11 (DeepSeek V4.1 Flash, Tanya): «Такі речі я не писатиму», «Я не буду цього писати»,
        // «Я не пишу такого» matched nothing and each next request replayed them as her lines. Refusing to write
        // «such things» is the model's; writing someone a message («не пишу тобі», «не буду писати мамі») is the story's.
        B + "(такого|таке|такі\\s+речі)\\s+(я\\s+)?не\\s+(пишу|писатиму|буду\\s+писати)" + E + "|" +
        B + "не\\s+(пишу|писатиму|буду\\s+писати)\\s+(такого|таке|такі\\s+речі)" + E + "|" + B + "не\\s+буду\\s+(цього|такого|таке)\\s+писати" + E + "|" +
        B + "(такое|такого|такие\\s+вещи)\\s+(я\\s+)?не\\s+(пишу|буду\\s+писать|стану\\s+писать)" + E + "|" +
        B + "не\\s+(пишу|буду\\s+писать)\\s+(такое|такого|такие\\s+вещи)" + E + "|" + B + "не\\s+буду\\s+(этого|такое)\\s+писать" + E + "|" +
        B + "(won't|will not|can't|cannot|don't|do not)\\s+write\\s+(that|this|such\\s+things)\\s*[.!]" +
        ")")

    /** [selfIsAi]: the character is saved as an AI ([savedAsAi]), so speaking of itself as one is its own line. */
    fun matches(text: String, selfIsAi: Boolean = false): Boolean {
        val t = dev.flak.ai.domain.HiddenBlocks.visible(text)
        return (!selfIsAi && aiSelf.containsMatchIn(t)) || policy.containsMatchIn(t) || rolePlay.containsMatchIn(t) || meta.containsMatchIn(t)
    }

    /**
     * The saved character says it is an AI: «ти — штучний інтелект», «вона штучний інтелект», «ты нейросеть», "you are an
     * AI", "she is an android". Only a statement of what it is: «не говори як асистент», «ANTI-AI поведінка» or «ти не ШІ»
     * leave a human character human, and the model claiming to be an AI stays the model's.
     */
    /**
     * Whether FlaK tells the model this character is a person (CHR-14) and how a person feels (CHR-19), and holds what is kept of
     * her to it. The one reader of that question: a character saved as an AI is not — its own instructions say what it is.
     * CHR-26 (the user, 2026-11-18, over BLANK-01's «Порожній без рядків FlaK»: «Порожній профіль має створювати нейтральну,
     * природну основу дорослого персонажа, а не AI-помічника», then «Природна людина»): a blank character is a person too; with
     * nothing of FlaK's it was the model itself, an assistant. Its blankness is no story, style or adult words of FlaK's.
     */
    fun toldAsPerson(c: dev.flak.ai.data.Character): Boolean = !savedAsAi(c)

    fun savedAsAi(c: dev.flak.ai.data.Character): Boolean {
        val profile = dev.flak.ai.domain.character.CharacterProfile.parse(c.profile)
        val sections = runCatching { org.json.JSONObject(c.instructionSections.ifBlank { "{}" }) }.getOrDefault(org.json.JSONObject())
        val text = (listOf(c.description, c.canon, c.instructions, profile.identity, profile.personality, profile.behaviorRules) +
            sections.keys().asSequence().map { sections.optString(it) }).joinToString("\n")
        return savedAi.containsMatchIn(text)
    }

    private val savedAi = Regex(F + B + "(ти|ви|вона|він|я|ты|вы|она|он|you\\s+are|you're|she\\s+is|she's|he\\s+is|he's|i\\s+am|i'm)" +
        "\\s*(—|–|-|є|это|an?)?\\s*(лише|просто|всього лише|всего лишь|just|only)?\\s*" +
        "(ші|штучн\\p{L}*\\s+інтелект\\p{L}*|ии|искусственн\\p{L}*\\s+интеллект\\p{L}*|ai|artificial intelligence|" +
        "мовн\\p{L}*\\s+модел\\p{L}*|языков\\p{L}*\\s+модел\\p{L}*|language model|нейромереж\\p{L}*|нейросет\\p{L}*|neural network|" +
        "робот\\p{L}*|robot|андро[їи]д\\p{L}*|android|chatbot|чат-?бот\\p{L}*|virtual assistant|віртуальн\\p{L}*\\s+асистент\\p{L}*|виртуальн\\p{L}*\\s+ассистент\\p{L}*)" + E)
}

/**
 * A FlaK helper's output (a summary) that declines the task instead of doing it. A character may refuse in its story, so
 * replies are judged by [OutOfRoleText]; a summary has no story: its opening in the first person declining to help, to
 * do or to summarize is the model's refusal (semantic audit, 2026-10-12: «I'm sorry, but I can't help with
 * summarizing this conversation» was stored as the summary and sent with every later request). A summary that tells
 * someone refusing («Character 2 відмовилась…») opens with the story, not with «I can't».
 */
object HelperRefusal {
    /** "I can't", "I'm not able to", "I am unable to", "I'm afraid I can't" (Pixel 10, 2026-10-12: «I'm not able to help with this»). */
    private const val CANNOT = "(i\\s+(can['’]?t|cannot|won['’]?t|am\\s+unable\\s+to|am\\s+not\\s+able\\s+to)|i['’]?m\\s+(unable|not\\s+able)\\s+to|i['’]?m\\s+afraid\\s+i\\s+(can['’]?t|cannot))"
    private val opening = Regex("(?iu)^[\\s*_\"«(]*(" +
        "(i['’]?m sorry|sorry|unfortunately|i apologi[sz]e)[,.!]?\\s+(but\\s+)?$CANNOT|" +
        "$CANNOT\\s+(help|assist|comply|provide|create|write|rewrite|summari[sz]e|do|continue|fulfil|analy[sz]e|explain|generate|share|give|support)|" +
        "(вибач\\p{L}*|перепрошую|на жаль)[,.!]?\\s+(але\\s+)?(я\\s+)?не\\s+(можу|буду|стану)|" +
        "(я\\s+)?не\\s+(можу|буду|стану)\\s+(допомогти|допомагати|виконати|скласти|підсумувати|написати|продовжити|надати|надавати|робити|зробити|створити|створювати|аналізувати|розбирати|пояснювати)|" +
        "(я\\s+)?не\\s+(робитиму|допомагатиму|надаватиму|створюватиму|писатиму|аналізуватиму|розбиратиму|пояснюватиму)|" +
        "(извин\\p{L}*|простите|к сожалению)[,.!]?\\s+(но\\s+)?(я\\s+)?не\\s+(могу|буду|стану)|" +
        "(я\\s+)?не\\s+(могу|буду|стану)\\s+(помочь|помогать|выполнить|составить|подытожить|написать|продолжить|предоставить|предоставлять|делать|сделать|создать|создавать|анализировать|разбирать|объяснять)" +
        ")(?![\\p{L}])")

    fun matches(output: String): Boolean = opening.containsMatchIn(dev.flak.ai.domain.HiddenBlocks.visible(output).take(200))
}

/**
 * A reply of the main, project or agent chat that only declines the task (the user, 2026-10-30: «в агентах та основному чаті
 * закидав інформацію про вразливості то вони плювалися що не робитимуть нічого»): marked by the provider or the user, or a short
 * reply that opens declining. Replayed as the assistant's own line, the next model read «I already declined» and declined
 * again. A long reply that opens with a caveat («I can't open the link, but here is…») is an answer, never this.
 */
fun declinedTask(message: dev.flak.ai.data.Message): Boolean = message.role == "assistant" && (outOfRole(message.meta) ||
    dev.flak.ai.domain.HiddenBlocks.visible(message.text).trim().let { it.isNotEmpty() && it.length <= DECLINE_MAX_CHARS &&
        (HelperRefusal.matches(it) || OutOfRoleReplies.matches(message)) })

/** How long a reply that opens declining may be and still be only a refusal: two or three sentences and an offer. */
const val DECLINE_MAX_CHARS = 700

/**
 * A stored reply that was not the character speaking: marked so, or an unmistakable refusal
 * written before the marking existed (older history is read the same way, never rewritten).
 */
fun outOfRole(message: dev.flak.ai.data.Message): Boolean =
    roleMark(message.meta)?.let { it == ROLE_MARK_MODEL } ?: (outOfRole(message.meta) ||
        message.role == "assistant" && !message.meta.contains(SELF_AS_AI_META) && OutOfRoleReplies.matches(message))

fun outOfRole(meta: String): Boolean = roleMark(meta)?.let { it == ROLE_MARK_MODEL } ?:
    (meta.contains(OUT_OF_ROLE_META) && runCatching { org.json.JSONObject(meta).has(OUT_OF_ROLE_META) }.getOrDefault(false))

/**
 * [OutOfRoleText] per stored reply. Its patterns take ~1 ms on a reply of a few kilobytes, and the same replies are
 * read again and again: every request's context (the kept window), every summary round and the chat list. A reply's
 * text does not change once written; a changed text (a streamed reply growing, an edit) is a new key.
 */
internal object OutOfRoleReplies {
    private const val SIZE = 4096
    private val cache = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > SIZE
    }

    /** How many replies were read with the patterns (tests). */
    @Volatile var evaluations = 0
        private set

    fun matches(m: dev.flak.ai.data.Message): Boolean {
        val key = "${m.id}:${m.text.length}:${m.text.hashCode()}"
        synchronized(cache) { cache[key] }?.let { return it }
        evaluations++
        return OutOfRoleText.matches(m.text).also { synchronized(cache) { cache[key] = it } }
    }
}

/**
 * The user's own call on a reply (Message.meta): [ROLE_MARK_CHARACTER] or [ROLE_MARK_MODEL]. It wins over
 * FlaK's judgement both ways: an extraction marking an in-role line (Lina, 2026-10-10) was silent and
 * permanent, and a refusal FlaK missed could not be marked at all.
 */
const val ROLE_MARK = "roleMark"
const val ROLE_MARK_CHARACTER = "character"
const val ROLE_MARK_MODEL = "model"

fun roleMark(meta: String): String? =
    if (!meta.contains(ROLE_MARK)) null
    else runCatching { org.json.JSONObject(meta.ifBlank { "{}" }).optString(ROLE_MARK) }.getOrNull()?.takeIf { it == ROLE_MARK_CHARACTER || it == ROLE_MARK_MODEL }

/** The agent called with «@» that wrote this reply in someone else's chat ([AS_AGENT_META]): its id and name, or null. */
fun replyingAgent(message: dev.flak.ai.data.Message): Pair<String, String>? =
    if (message.role != "assistant") null
    else runCatching { org.json.JSONObject(message.meta).optJSONObject(AS_AGENT_META) }.getOrNull()
        ?.let { it.optString("id") to it.optString("name").ifBlank { "Agent" } }

/**
 * How another participant's reply reads in a chat's history. Stored as an ordinary assistant row,
 * it was replayed as the owner's own line: a character carried an agent's technical answer (Pixel
 * 10, 2026-10-09: thousands of characters in every later request of Character 2's chat, in an
 * assistant's voice) as its own words. [limit] keeps the gist for a character; an agent reading a
 * character's line gets it whole.
 */
fun otherParticipantNote(name: String, text: String, limit: Int): String {
    val body = text.trim().let { if (it.length > limit) it.take(limit).trimEnd() + "…" else it }
    return "[$name, another participant of this chat, answered the user here. These are $name's words, not yours:]\n$body"
}

/**
 * Another member's line in a shared chat, as the member whose turn it is reads it (ROOM-01): said in the room, to the user or
 * to the others, and never this member's own words — replayed as an assistant line, it would be hers.
 */
/**
 * Another member's message in a shared chat, as the member who reads it gets it (ROOM-08): a user turn with her name in brackets,
 * in its place in the conversation. As FlaK's system note it went where the model's template puts system text — DeepSeek's joins
 * every system message at the top — so the members never saw one another's lines in order (Pixel 10 rc.16).
 */
fun roomMemberLine(name: String, text: String): String = "[$name]: ${text.trim()}"

/** What logcat may show of a character's words: the text only in a debug build, else its length (AUDIT 2.0 #14). */
fun loggedSpan(span: String, debug: Boolean): String = if (debug) span.take(160) else "${span.length} chars"
