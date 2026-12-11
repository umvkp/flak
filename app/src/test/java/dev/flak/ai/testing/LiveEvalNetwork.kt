package dev.flak.ai.testing

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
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
        body.contains("BEHAVIOR_EVAL_JUDGE") -> "judge"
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
            val started = System.nanoTime()
            val response = chain.proceed(request)
            if (!request.url.encodedPath.endsWith("/chat/completions")) return@addInterceptor response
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
