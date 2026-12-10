package dev.flak.ai

import dev.flak.ai.domain.DuckDuckGoParser
import dev.flak.ai.testing.Fixtures
import org.junit.Assert.*
import org.junit.Test

/**
 * Pure HTML-parsing tests against saved DuckDuckGo result-page fixtures (see
 * app/src/test/resources/fixtures/ddg/). No network, no Robolectric: [DuckDuckGoParser] is a plain
 * Kotlin object, so these run as ordinary JVM unit tests.
 *
 * Fixtures were hand-built to match DuckDuckGo's long-stable HTML (no-JS) results markup, because
 * this sandbox's network egress could not reach html.duckduckgo.com to capture a live page (see
 * the final report's Known Limitations).
 */
class DuckDuckGoParserTest {
    private fun ddg(name: String) = Fixtures.resource("ddg/$name")

    // C: normal results page → title/url/snippet parsed correctly, in rank order.
    @Test
    fun parsesNormalResultsPage() {
        val result = DuckDuckGoParser.parse(ddg("normal.html"), limit = 10)
        val hits = (result as DuckDuckGoParser.Result.Hits).hits
        assertEquals(3, hits.size)
        assertEquals("Jetpack Compose | Android Developers", hits[0].title)
        assertTrue(hits[0].snippet.contains("modern toolkit"))
        assertEquals(0, hits[0].rank)
        assertEquals(1, hits[1].rank)
        // A plain absolute URL (no DDG redirect wrapper) passes through unchanged.
        assertEquals("https://en.wikipedia.org/wiki/Jetpack_Compose", hits[1].url)
    }

    /** NET-04 (audit 9.5.0): results whose snippets say «captcha» or «too many requests» are results, not a block. */
    @Test
    fun resultsAboutCaptchaOrRateLimitsAreResults() {
        val page = ddg("normal.html").replace("modern toolkit", "modern toolkit; how captcha works; HTTP 429 too many requests")
        val result = DuckDuckGoParser.parse(page, limit = 10)
        assertTrue("$result", result is DuckDuckGoParser.Result.Hits)
    }

    // Real page captured from html.duckduckgo.com on 2026-09-24 with FlaK's User-Agent (device FAIL follow-up).
    @Test
    fun parsesTheLiveResultsPageCapturedToday() {
        val result = DuckDuckGoParser.parse(ddg("live_2026_09_24.html"), limit = 10)
        val hits = (result as? DuckDuckGoParser.Result.Hits)?.hits ?: error("live page parsed as $result")
        assertTrue("real results found (${hits.size})", hits.size >= 5)
        assertTrue("real destinations, not DDG wrappers", hits.all { it.url.startsWith("https://") && !it.url.contains("duckduckgo.com/l/") })
        assertTrue(hits.all { it.title.isNotBlank() })
    }

    // D: DDG's own redirect/tracking wrapper is decoded to the real destination URL.
    @Test
    fun normalizesRedirectWrapperUrls() {
        val hits = (DuckDuckGoParser.parse(ddg("normal.html"), limit = 10) as DuckDuckGoParser.Result.Hits).hits
        assertEquals("https://developer.android.com/jetpack/compose", hits[0].url)
        assertEquals("https://www.raywenderlich.com/jetpack-compose-tutorial", hits[2].url)
        // Never the DDG-internal URL.
        hits.forEach { assertFalse(it.url.contains("duckduckgo.com/l/")) }
    }

    @Test
    fun normalizeUrlHandlesEdgeCases() {
        assertEquals("https://example.com/page", DuckDuckGoParser.normalizeUrl("https://example.com/page"))
        assertEquals("https://example.com/x", DuckDuckGoParser.normalizeUrl("//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fx&rut=1"))
        assertNull(DuckDuckGoParser.normalizeUrl(""))
        assertNull(DuckDuckGoParser.normalizeUrl("/relative/path"))
        assertNull(DuckDuckGoParser.normalizeUrl("javascript:void(0)"))
        assertNull(DuckDuckGoParser.normalizeUrl("mailto:a@b.com"))
    }

    // E: a genuine no-results page is NO_RESULTS, not PARSE_ERROR.
    @Test
    fun noResultsPageIsClassifiedAsNoResults() {
        val result = DuckDuckGoParser.parse(ddg("no_results.html"), limit = 10)
        assertEquals(DuckDuckGoParser.Result.NoResults, result)
    }

    // F: a page whose structure changed entirely is PARSE_ERROR, never a silently-empty list.
    @Test
    fun unrecognizableStructureIsParseError() {
        val result = DuckDuckGoParser.parse(ddg("broken_structure.html"), limit = 10)
        assertTrue(result is DuckDuckGoParser.Result.ParseError)
    }

    // F (variant): result containers exist but the title-anchor markup changed underneath them —
    // must still surface as PARSE_ERROR, not an empty/successful search.
    @Test
    fun partiallyBrokenAnchorsIsParseError() {
        val result = DuckDuckGoParser.parse(ddg("broken_anchors.html"), limit = 10)
        assertTrue(result is DuckDuckGoParser.Result.ParseError)
    }

    @Test
    fun emptyBodyIsParseError() {
        assertTrue(DuckDuckGoParser.parse("", limit = 10) is DuckDuckGoParser.Result.ParseError)
    }

    @Test
    fun rateLimitInterstitialIsClassifiedSeparately() {
        val result = DuckDuckGoParser.parse(ddg("rate_limited.html"), limit = 10)
        assertTrue(result is DuckDuckGoParser.Result.RateLimited)
    }

    @Test
    fun antiBotChallengeIsClassifiedAsBlocked() {
        val result = DuckDuckGoParser.parse(ddg("blocked.html"), limit = 10)
        assertTrue(result is DuckDuckGoParser.Result.Blocked)
    }

    @Test
    fun limitIsRespected() {
        val hits = (DuckDuckGoParser.parse(ddg("normal.html"), limit = 2) as DuckDuckGoParser.Result.Hits).hits
        assertEquals(2, hits.size)
    }

    /** The HTML endpoint's own check page (HTTP 202) is a block, not a changed page structure (Pixel 10, 2026-10-12). */
    @Test
    fun theAnomalyCheckPageIsABlockNotAParseError() {
        val page = """<html><body><form id="challenge-form" action="//duckduckgo.com/anomaly.js"><div class="anomaly-modal__title">Unfortunately, bots use DuckDuckGo too.</div>
            <div class="anomaly-modal__description">Please complete the following challenge to confirm this search was made by a human.</div></form></body></html>"""
        val parsed = DuckDuckGoParser.parse(page, 5)
        assertTrue(parsed.toString(), parsed is DuckDuckGoParser.Result.Blocked)
        assertFalse((parsed as DuckDuckGoParser.Result.Blocked).reason.contains("structure"))
        // Only the class name (localised text): still recognised.
        assertTrue(DuckDuckGoParser.parse("<html><body><div class=\"anomaly-modal__title\">…</div></body></html>", 5) is DuckDuckGoParser.Result.Blocked)
    }
}
