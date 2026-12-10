package dev.flak.ai.domain

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

/** One organic result from DuckDuckGo's HTML (no-JS) results page, already de-redirected. */
data class DdgHit(val title: String, val url: String, val snippet: String, val rank: Int)

/**
 * Every DuckDuckGo-HTML-page selector and heuristic lives here, isolated from HTTP transport
 * ([DuckDuckGoBackend]) and error-retry logic, so a markup change only touches this file and the
 * fixture tests in DuckDuckGoParserTest catch it immediately instead of degrading into silent
 * empty results.
 *
 * DuckDuckGo's no-JS results endpoint (`https://html.duckduckgo.com/html/`) renders a simple,
 * long-stable table/div layout: each result is a `div.result` (or, on the very similar `/lite/`
 * variant, a `tr.result-link`) containing a `result__a` title anchor whose `href` is either the
 * real destination or a `//duckduckgo.com/l/?uddg=<encoded>` redirect wrapper, plus a
 * `result__snippet` element with the description text.
 */
object DuckDuckGoParser {
    sealed class Result {
        data class Hits(val hits: List<DdgHit>) : Result()
        object NoResults : Result()
        data class ParseError(val reason: String) : Result()
        data class RateLimited(val reason: String) : Result()
        data class Blocked(val reason: String) : Result()
    }

    private val rateLimitMarkers = listOf("unusual traffic", "too many requests", "rate limit exceeded", "try your search again later")
    private val blockMarkers = listOf("captcha", "are you a robot", "verify you are a human", "unusual activity from your computer network", "detected unusual traffic from your computer network")
    private val anomalyMarkers = listOf("bots use duckduckgo too", "complete the following challenge")
    private val noResultsMarkers = listOf("no results", "did not match any documents", "no more results")

    private val resultSelector = "div.result, div.web-result, tr.result-link, div.results_links, div.results_links_deep"
    private val titleSelector = "a.result__a, a.result-link, a.result__url, h2 a"
    private val snippetSelector = ".result__snippet, .snippet, td.result-snippet, .results_links_snippet"
    /** Any element that indicates "this is a DDG results page" even when it holds zero results,
     *  so an empty match set can be told apart from a page whose whole structure changed. */
    private val containerSelector = "#links, .results, .result, #zero_click_wrapper"

    fun parse(html: String, limit: Int): Result {
        if (html.isBlank()) return Result.ParseError("Empty response body")
        val doc = runCatching { Jsoup.parse(html) }.getOrElse { return Result.ParseError("Malformed HTML: ${it.message}") }
        val lowerText = doc.text().lowercase()

        val nodes = doc.select(resultSelector)
        // Anti-bot / rate-limit interstitials sometimes come back with HTTP 200, so the body must be inspected even on a «successful»
        // response — but only when it holds no results: NET-04 (audit 9.5.0), a search for «HTTP 429 too many requests» or «як працює
        // captcha» has those words in its own snippets, and it failed every time.
        if (nodes.isEmpty() && blockMarkers.any { lowerText.contains(it) }) return Result.Blocked("Anti-bot challenge page detected")
        if (nodes.isEmpty() && rateLimitMarkers.any { lowerText.contains(it) }) return Result.RateLimited("Rate-limit page detected")
        // The HTML endpoint's own check (HTTP 202, «Unfortunately, bots use DuckDuckGo too… complete the following
        // challenge»): after a few quick searches of one agent run (Pixel 10, 2026-10-12, 3 of 8) it was reported as
        // «page structure may have changed», and the agent was told the parser was broken.
        if (html.contains("anomaly-modal") || anomalyMarkers.any { lowerText.contains(it) })
            return Result.Blocked("DuckDuckGo showed its anti-bot check instead of results; this query got none. Search again a little later, with other words, or use another source")

        if (nodes.isEmpty()) {
            if (noResultsMarkers.any { lowerText.contains(it) }) return Result.NoResults
            if (doc.select(containerSelector).isEmpty()) return Result.ParseError("No recognizable DuckDuckGo result container in response — page structure may have changed")
            // A known container is present (so this is plausibly a real DDG page) but it holds no
            // result rows at all: treat as genuinely empty rather than guessing.
            return Result.NoResults
        }

        val hits =
            nodes.mapIndexedNotNull { i, node ->
                val anchor = node.selectFirst(titleSelector) ?: return@mapIndexedNotNull null
                val title = anchor.text().trim()
                if (title.isBlank()) return@mapIndexedNotNull null
                val url = normalizeUrl(anchor.attr("href")) ?: return@mapIndexedNotNull null
                val snippet = node.selectFirst(snippetSelector)?.text()?.trim().orEmpty()
                DdgHit(title, url, snippet, i)
            }.take(limit.coerceAtLeast(0))

        if (hits.isEmpty()) return Result.ParseError("Result containers found but none could be parsed — selectors are likely stale")
        return Result.Hits(hits)
    }

    /**
     * Decodes DuckDuckGo's own tracking/redirect wrapper
     * (`//duckduckgo.com/l/?uddg=<url-encoded-real-url>&rut=...`) to the real destination URL.
     * A plain absolute http(s) URL passes through unchanged. Returns null for anything else
     * (relative, javascript:, mailto:, …) so callers never fetch or show a bogus URL.
     */
    fun normalizeUrl(href: String): String? {
        val raw = href.trim()
        if (raw.isBlank()) return null
        val withScheme = if (raw.startsWith("//")) "https:$raw" else raw
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.host.equals("duckduckgo.com", true) && url.encodedPath.startsWith("/l/")) {
            val target = url.queryParameter("uddg")?.trim()
            return target?.takeIf { it.isNotBlank() }?.let { d -> if (d.toHttpUrlOrNull() != null) d else null }
        }
        return withScheme.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }
}
