package dev.flak.ai.testing

import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject

/**
 * Refactor Stage 2.3 (STAGE2_TEST_PLAN_2026-12-11 § 4.1): the behaviour eval runs the app's real ChatEngine against Venice. Only when
 * `FLAK_BEHAVIOR_EVAL=1` and a `VENICE_API_KEY` are set (the manual `behavior-eval.yml` job) the app's injected HTTP client is a real
 * one; every other test keeps [TestServer]'s local client. Each model call is metered here: its `usage` (or, without one, an estimate
 * from the text) at the model's Venice price, so the run stops before its budget.
 */
object LiveEvalNetwork {
    val key: String get() = System.getenv("VENICE_API_KEY").orEmpty()
    val active: Boolean get() = System.getenv("FLAK_BEHAVIOR_EVAL") == "1" && System.getenv("FLAK_LIVE_EVAL") == "1" && key.isNotBlank()

    /**
     * Refactor Stage 2.4 (§ 4.4): the photo eval (`photo-eval.yml`, FLAK_PHOTO_EVAL=1). The app's photo pipeline runs for real and its
     * image request goes to Venice; the text helpers before it (the decision, the scene brief, the English of the request, her reply)
     * are answered by [script], so both arms of a before/after get the same scene and differ only by the app's photo code.
     */
    val photoActive: Boolean get() = System.getenv("FLAK_PHOTO_EVAL") == "1" && System.getenv("FLAK_LIVE_EVAL") == "1" && key.isNotBlank()

    /** Answers an app request without the network: (content type, body), or null to send it to Venice. Photo eval only. */
    @Volatile var script: ((path: String, body: String) -> Pair<String, String>?)? = null

    /** USD per picture by image model id; filled from Venice's catalogue before the run. */
    val imagePrices = java.util.concurrent.ConcurrentHashMap<String, Double>()

    /** The image requests the app sent and Venice's answers (body, response bytes, its content type), in order. */
    data class Picture(val path: String, val request: String, val bytes: ByteArray, val contentType: String, val status: Int)

    val pictures = java.util.concurrent.CopyOnWriteArrayList<Picture>()

    const val BASE_URL = "https://api.venice.ai/api/v1"

    /** USD per token, input and output, by model id; filled from Venice's catalogue before the run. */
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

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(300, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (request.url.host != "api.venice.ai") throw java.io.IOException("the behaviour eval only talks to Venice")
            val sent = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
            script?.invoke(request.url.encodedPath, sent)?.let { (type, text) ->
                return@addInterceptor okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", type).body(text.toResponseBody(type.toMediaTypeOrNull())).build()
            }
            val started = System.nanoTime()
            val response = chain.proceed(request)
            val path = request.url.encodedPath
            if (path.endsWith("/image/multi-edit") || path.endsWith("/image/generate")) {
                val bytes = response.peekBody(32L * 1024 * 1024).bytes()
                val model = runCatching { JSONObject(sent).let { it.optString("modelId").ifBlank { it.optString("model") } } }.getOrDefault("")
                val usd = if (response.isSuccessful) imagePrices[model] ?: 0.05 else 0.0
                calls += Call("image", model, 0, 0, usd, (System.nanoTime() - started) / 1_000_000, !imagePrices.containsKey(model), response.code)
                pictures += Picture(path, sent, bytes, response.header("Content-Type").orEmpty(), response.code)
                return@addInterceptor response
            }
            if (!path.endsWith("/chat/completions")) return@addInterceptor response
            // Reading the whole answer here holds a stream until it ends; the eval measures whole replies, not first tokens.
            val received = response.peekBody(8L * 1024 * 1024).string()
            val ms = (System.nanoTime() - started) / 1_000_000
            val model = runCatching { JSONObject(sent).optString("model") }.getOrDefault("")
            val u = usage(received)
            val input = u?.optInt("prompt_tokens") ?: ((sent.length + 2) / 3)
            val output = u?.optInt("completion_tokens") ?: ((received.length + 2) / 3 / 4)
            val (pin, pout) = prices[model] ?: (2.0e-6 to 6.0e-6)
            calls += Call(kind(sent), model, input, output, input * pin + output * pout, ms, u == null, response.code)
            response
        }
        .build()
}
