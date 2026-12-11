package dev.flak.ai.testing

import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject

/**
 * Refactor Stage 2.3 (STAGE2_TEST_PLAN_2026-12-11 § 4.1): the behaviour eval runs the app's real ChatEngine against a real provider —
 * OpenRouter (the owner, 2026-12-11: «використай опен роутер»; OPENROUTER_API_KEY) or Venice (EVAL_PROVIDER=venice, VENICE_API_KEY).
 * Only when `FLAK_BEHAVIOR_EVAL=1` and the key are set (the manual eval jobs) the app's injected HTTP client is a real one; every other
 * test keeps [TestServer]'s local client. Each model call is metered here: the provider's own `usage.cost`, else its tokens at the
 * model's catalogue price (or, with no usage, an estimate from the text), so the run stops before its budget.
 */
object LiveEvalNetwork {
    val provider: String get() = System.getenv("EVAL_PROVIDER")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "openrouter"
    val venice: Boolean get() = provider == "venice"
    val key: String get() = System.getenv(if (venice) "VENICE_API_KEY" else "OPENROUTER_API_KEY")?.trim().orEmpty()
    val BASE_URL: String get() = if (venice) "https://api.venice.ai/api/v1" else "https://openrouter.ai/api/v1"
    private val host: String get() = if (venice) "api.venice.ai" else "openrouter.ai"
    val active: Boolean get() = System.getenv("FLAK_BEHAVIOR_EVAL") == "1" && System.getenv("FLAK_LIVE_EVAL") == "1" && key.isNotBlank()

    /**
     * Refactor Stage 2.4 (§ 4.4): the photo eval (`photo-eval.yml`, FLAK_PHOTO_EVAL=1). The app's photo pipeline runs for real and its
     * image request goes to the provider; the text helpers before it (the decision, the scene brief, the English of the request, her reply)
     * are answered by [script], so both arms of a before/after get the same scene and differ only by the app's photo code.
     */
    val photoActive: Boolean get() = System.getenv("FLAK_PHOTO_EVAL") == "1" && System.getenv("FLAK_LIVE_EVAL") == "1" && key.isNotBlank()

    /** Answers an app request without the network: (content type, body), or null to send it to the provider. Photo eval only. */
    @Volatile var script: ((path: String, body: String) -> Pair<String, String>?)? = null

    /** USD per picture by image model id; filled from the provider's catalogue before the run. */
    val imagePrices = java.util.concurrent.ConcurrentHashMap<String, Double>()

    /** The image requests the app sent and the provider's answers (body, response bytes, its content type), in order. */
    data class Picture(val path: String, val request: String, val bytes: ByteArray, val contentType: String, val status: Int)

    val pictures = java.util.concurrent.CopyOnWriteArrayList<Picture>()

    /** USD per token, input and output, by model id; filled from the provider's catalogue before the run. */
    val prices = java.util.concurrent.ConcurrentHashMap<String, Pair<Double, Double>>()

    data class Call(val kind: String, val model: String, val inputTokens: Int, val outputTokens: Int, val usd: Double, val ms: Long, val estimated: Boolean, val status: Int)

    private val calls = java.util.Collections.synchronizedList(mutableListOf<Call>())

    val spentUsd: Double get() = synchronized(calls) { calls.sumOf { it.usd } }

    /** The calls since [from] (an index of [mark]). */
    fun callsSince(from: Int): List<Call> = synchronized(calls) { calls.drop(from).toList() }

    fun mark(): Int = calls.size

    /** What a request body is, by the markers the app's helper prompts carry (as in CostBenchmarkTest). */
    fun kind(body: String) = when {
        body.contains("CHARACTER_TURN_DECISION") -> "decision"
        body.contains("RUNTIME_TRUTH_CHECK") -> "truth"
        body.contains("You maintain long-term memory") -> "extraction"
        body.contains("Update the earlier-conversation summary") -> "summary"
        body.contains("BEHAVIOR_EVAL_JUDGE") || body.contains("PHOTO_EVAL_JUDGE") -> "judge"
        body.contains("\"stream\":true") -> "main"
        else -> "helper"
    }

    /** The last `usage` object of a JSON answer or of an SSE stream. */
    internal fun usage(body: String): JSONObject? {
        runCatching { JSONObject(body).optJSONObject("usage") }.getOrNull()?.let { return it }
        return body.lineSequence().filter { it.startsWith("data:") }.map { it.removePrefix("data:").trim() }
            .filter { it.startsWith("{") }.mapNotNull { runCatching { JSONObject(it).optJSONObject("usage") }.getOrNull() }.lastOrNull()
    }

    private val DATA_URL = Regex("data:[a-z]+/[a-z0-9.+-]+;base64,[A-Za-z0-9+/=_-]+")

    /** The provider's own price of a call (OpenRouter's `usage.cost`), when it says one. */
    internal fun cost(usage: JSONObject?): Double? {
        if (usage == null) return null
        usage.optDouble("cost", Double.NaN).takeIf { !it.isNaN() && it > 0 }?.let { return it }
        return usage.optJSONObject("cost_details")?.optDouble("upstream_inference_cost", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
    }

    /**
     * The provider's models as the app reads them (`ModelEntity.raw`), by id. Venice: its catalogue through [dev.flak.ai.network.VeniceCatalog].
     * OpenRouter: `/models` (chat) and `/images/models` (images), marked with the API the app calls, as the app's own catalogue does.
     * Fills [prices] and [imagePrices].
     */
    fun catalogue(http: OkHttpClient): Map<String, JSONObject> {
        fun get(path: String): JSONObject {
            val request = okhttp3.Request.Builder().url("$BASE_URL$path").header("Authorization", "Bearer $key").build()
            return http.newCall(request).execute().use { r -> check(r.isSuccessful) { "GET $path HTTP ${r.code}" }; JSONObject(r.body!!.string()) }
        }
        fun list(o: JSONObject) = o.getJSONArray("data").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val entries = if (venice) dev.flak.ai.network.VeniceCatalog.entries(get("/models?type=all").getJSONArray("data"))
            else list(get("/models")).map { it.put("_api", "chat") } + list(get("/images/models")).map { it.put("_api", "images") }
        entries.forEach { e ->
            val id = e.optString("id")
            val p = e.optJSONObject("pricing") ?: return@forEach
            val pin = p.optString("prompt").toDoubleOrNull()
            val pout = p.optString("completion").toDoubleOrNull()
            if (pin != null && pout != null && e.optString("_api") != "images") prices[id] = pin to pout
            (p.optString("image").toDoubleOrNull())?.takeIf { e.optString("_api") == "images" || dev.flak.ai.network.VeniceImages.isEdit(e) }?.let { imagePrices[id] = it }
        }
        return entries.associateBy { it.optString("id") }
    }

    /**
     * One judge call: [messages] to [model], the JSON object it answers. A judge that thinks first spent the whole old 200–400 token
     * limit on its thinking and answered nothing (the first OpenRouter trial, 2026-12-11), so it gets room and low effort. On failure
     * the object holds only a safe `error` (an HTTP code, a finish reason or an exception's name), which the public progress may print.
     */
    fun judge(http: OkHttpClient, model: String, messages: org.json.JSONArray): JSONObject {
        val body = JSONObject().put("model", model).put("temperature", 0).put("max_tokens", 2000).put("messages", messages)
        if (!venice) body.put("reasoning", JSONObject().put("effort", "low").put("exclude", true))
        return try {
            val request = okhttp3.Request.Builder().url("$BASE_URL/chat/completions").header("Authorization", "Bearer $key")
                .post(body.toString().toRequestBody("application/json".toMediaTypeOrNull())).build()
            val (code, text) = http.newCall(request).execute().use { r -> r.code to r.body!!.string() }
            if (code !in 200..299) return JSONObject().put("error", "HTTP $code")
            val choice = JSONObject(text).optJSONArray("choices")?.optJSONObject(0) ?: return JSONObject().put("error", "no_choice")
            val content = when (val c = choice.optJSONObject("message")?.opt("content")) {
                is String -> c
                is org.json.JSONArray -> (0 until c.length()).joinToString("") { c.optJSONObject(it)?.optString("text").orEmpty() }
                else -> ""
            }
            val from = content.indexOf('{'); val to = content.lastIndexOf('}')
            if (from < 0 || to <= from) JSONObject().put("error", "no_json:" + choice.optString("finish_reason").ifBlank { "none" }.take(20))
            else JSONObject(content.substring(from, to + 1))
        } catch (e: Exception) {
            JSONObject().put("error", e.javaClass.simpleName)
        }
    }

    /** The provider as the app stores it. */
    fun providerEntity(): dev.flak.ai.data.ProviderEntity =
        if (venice) dev.flak.ai.data.ProviderEntity(id = "venice", name = "Venice", baseUrl = BASE_URL)
        else dev.flak.ai.data.ProviderEntity(id = "or", name = "OpenRouter", baseUrl = BASE_URL, imagePath = "images")

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(300, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (request.url.host != host) throw java.io.IOException("the eval only talks to its provider")
            val sent = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
            script?.invoke(request.url.encodedPath, sent)?.let { (type, text) ->
                return@addInterceptor okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", type).body(text.toResponseBody(type.toMediaTypeOrNull())).build()
            }
            val started = System.nanoTime()
            val response = chain.proceed(request)
            val path = request.url.encodedPath
            if (path.endsWith("/image/multi-edit") || path.endsWith("/image/generate") || path.endsWith("/images") || path.endsWith("/images/generations")) {
                val bytes = response.peekBody(64L * 1024 * 1024).bytes()
                val model = runCatching { JSONObject(sent).let { it.optString("modelId").ifBlank { it.optString("model") } } }.getOrDefault("")
                val reported = runCatching { cost(JSONObject(String(bytes)).optJSONObject("usage")) }.getOrNull()
                val usd = if (response.isSuccessful) reported ?: imagePrices[model] ?: 0.05 else 0.0
                calls += Call("image", model, 0, 0, usd, (System.nanoTime() - started) / 1_000_000, reported == null && !imagePrices.containsKey(model), response.code)
                pictures += Picture(path, sent, bytes, response.header("Content-Type").orEmpty(), response.code)
                return@addInterceptor response
            }
            if (!path.endsWith("/chat/completions")) return@addInterceptor response
            // Reading the whole answer here holds a stream until it ends; the eval measures whole replies, not first tokens.
            val received = response.peekBody(8L * 1024 * 1024).string()
            val ms = (System.nanoTime() - started) / 1_000_000
            val model = runCatching { JSONObject(sent).optString("model") }.getOrDefault("")
            val u = usage(received)
            // A picture in the request is about a thousand tokens, not its base64 length (the 2026-12-11 baseline counted a judge's two
            // photos as millions of tokens); a refused call costs nothing.
            val pictures = DATA_URL.findAll(sent).count()
            val input = u?.optInt("prompt_tokens") ?: ((DATA_URL.replace(sent, "").length + 2) / 3 + pictures * 1_500)
            val output = u?.optInt("completion_tokens") ?: ((received.length + 2) / 3 / 4)
            val (pin, pout) = prices[model] ?: (2.0e-6 to 6.0e-6)
            val reported = cost(u)
            val usd = if (response.isSuccessful) reported ?: (input * pin + output * pout) else 0.0
            calls += Call(kind(sent), model, input, output, usd, ms, u == null, response.code)
            response
        }
        .build()
}
