package dev.flak.ai.domain

import dev.flak.ai.network.Ssrf
import dev.flak.ai.network.awaitResponse
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Why one DuckDuckGo search attempt failed — kept separate from a genuine zero-result search
 * (which is a successful [DuckDuckGoBackend.search] returning an empty list, never this).
 */
enum class DdgErrorKind { RATE_LIMITED, BLOCKED, NETWORK_ERROR, PARSE_ERROR, TIMEOUT }

/** Carries [kind] so callers (the research engine's per-query error recording, the chat tool) can
 *  react appropriately instead of treating every failure the same way. */
class DdgSearchException(val kind: DdgErrorKind, message: String) : IOException(message)

/**
 * No-API-key web search against DuckDuckGo's ordinary HTML results endpoint
 * (`html.duckduckgo.com/html/`), the same no-JS form real browsers with JS disabled use — NOT the
 * Instant Answer API, which does not return organic web results.
 *
 * Owns only HTTP transport concerns: the SSRF guard (shared with [dev.flak.ai.network.PageReader]
 * and [dev.flak.ai.domain.research.HttpDocumentFetcher] via [Ssrf]), request timeout, response
 * size limit and a small bounded backoff for transient failures. All markup parsing is delegated
 * to [DuckDuckGoParser], which is the only place that knows about DDG's page structure.
 *
 * Retry policy is deliberately conservative: only RATE_LIMITED, NETWORK_ERROR and TIMEOUT are
 * retried, at most [maxRetries] times with exponential backoff, and BLOCKED/PARSE_ERROR are never
 * retried — there is no CAPTCHA solving, no proxy rotation and no aggressive hammering here.
 */
class DuckDuckGoBackend(
    private val endpoint: String = "https://html.duckduckgo.com/html/",
    private val maxBytes: Int = 2 * 1024 * 1024,
    private val maxRetries: Int = 2,
    private val userAgent: String = "Mozilla/5.0 (Linux; Android 17) FlaK-Research/0.9",
    /** Overridable so tests can point at a local HTTPS MockWebServer; production callers always
     *  use the default, which carries the SSRF-guarded DNS. */
    private val http: OkHttpClient =
        OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false) // DDG's HTML endpoint does not redirect for a normal query; SSRF is still checked below for safety.
            .dns(Ssrf.guardedDns())
            .build(),
) : SearchBackend {

    override suspend fun search(query: String, limit: Int): List<JSONObject> =
        withContext(Dispatchers.IO) {
            require(query.isNotBlank()) { "Empty query" }
            var attempt = 0
            while (true) {
                try {
                    return@withContext attemptOnce(query, limit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DdgSearchException) {
                    if (e.kind !in RETRYABLE || attempt >= maxRetries) throw e
                }
                delay(BASE_BACKOFF_MS shl attempt) // 400ms, 800ms
                attempt++
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }

    private suspend fun attemptOnce(query: String, limit: Int): List<JSONObject> {
        val url = endpoint.toHttpUrl().newBuilder().addQueryParameter("q", query).build()
        if (!url.isHttps) throw DdgSearchException(DdgErrorKind.NETWORK_ERROR, "DuckDuckGo endpoint must be HTTPS")
        val request =
            Request.Builder().url(url)
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml")
                .build()
        val response =
            try {
                http.newCall(request).awaitResponse()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw DdgSearchException(DdgErrorKind.TIMEOUT, e.message ?: "DuckDuckGo search timed out")
            } catch (e: InterruptedIOException) {
                // OkHttp's callTimeout() surfaces as a plain InterruptedIOException("timeout"),
                // not always a SocketTimeoutException — both mean the same thing here.
                throw DdgSearchException(DdgErrorKind.TIMEOUT, e.message ?: "DuckDuckGo search timed out")
            } catch (e: IOException) {
                throw DdgSearchException(DdgErrorKind.NETWORK_ERROR, e.message ?: "Network error contacting DuckDuckGo")
            }
        return response.use { res ->
            when {
                res.code == 429 -> throw DdgSearchException(DdgErrorKind.RATE_LIMITED, "HTTP 429 from DuckDuckGo")
                res.code == 403 -> throw DdgSearchException(DdgErrorKind.BLOCKED, "HTTP 403 from DuckDuckGo (likely anti-bot)")
                res.code >= 500 -> throw DdgSearchException(DdgErrorKind.NETWORK_ERROR, "HTTP ${res.code} from DuckDuckGo")
                !res.isSuccessful -> throw DdgSearchException(DdgErrorKind.PARSE_ERROR, "Unexpected HTTP ${res.code} from DuckDuckGo")
                else -> Unit
            }
            val bytes = res.body?.byteStream()?.readBounded(maxBytes)
            val html = bytes?.let { String(it, res.body?.contentType()?.charset() ?: Charsets.UTF_8) }.orEmpty()
            when (val parsed = DuckDuckGoParser.parse(html, limit)) {
                is DuckDuckGoParser.Result.RateLimited -> throw DdgSearchException(DdgErrorKind.RATE_LIMITED, parsed.reason)
                is DuckDuckGoParser.Result.Blocked -> throw DdgSearchException(DdgErrorKind.BLOCKED, parsed.reason)
                is DuckDuckGoParser.Result.ParseError -> throw DdgSearchException(DdgErrorKind.PARSE_ERROR, parsed.reason)
                DuckDuckGoParser.Result.NoResults -> emptyList()
                is DuckDuckGoParser.Result.Hits ->
                    parsed.hits.map { h ->
                        JSONObject()
                            .put("title", h.title)
                            .put("url", h.url)
                            .put("snippet", h.snippet)
                            .put("retrieved", System.currentTimeMillis())
                    }
            }
        }
    }

    companion object {
        private val RETRYABLE = setOf(DdgErrorKind.RATE_LIMITED, DdgErrorKind.NETWORK_ERROR, DdgErrorKind.TIMEOUT)
        private const val BASE_BACKOFF_MS = 400L
    }
}
