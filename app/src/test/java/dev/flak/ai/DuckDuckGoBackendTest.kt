package dev.flak.ai

import dev.flak.ai.domain.DdgErrorKind
import dev.flak.ai.domain.DdgSearchException
import dev.flak.ai.domain.DuckDuckGoBackend
import dev.flak.ai.testing.Fixtures
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/**
 * HTTP-transport behavior of [DuckDuckGoBackend] against a local HTTPS MockWebServer: error
 * classification (RATE_LIMITED / BLOCKED / NETWORK_ERROR / TIMEOUT / PARSE_ERROR), bounded
 * backoff that never hammers, and NO_RESULTS vs an exception. Deterministic and offline — no live
 * DuckDuckGo traffic, so it never gets CI rate-limited (see the final report's Known Limitations
 * for why fixtures were hand-built instead of captured live).
 */
class DuckDuckGoBackendTest {
    private val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
    private val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
    private val server = MockWebServer().apply { useHttps(serverCerts.sslSocketFactory(), false); start() }

    private fun testClient(callTimeoutMs: Long = 3000) =
        OkHttpClient.Builder()
            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()

    /** Same SSRF-guarded transport a production instance would use, minus the DNS guard (a local
     *  MockWebServer necessarily lives on loopback, which the guard would otherwise reject) —
     *  the guard itself is covered separately in SsrfTest. */
    private fun backend(retries: Int = 2, client: OkHttpClient = testClient()) =
        DuckDuckGoBackend(endpoint = server.url("/html/").toString(), maxRetries = retries, http = client)

    @After
    fun tearDown() {
        server.shutdown()
    }

    // C/D end-to-end through real HTTP transport (parsing itself is unit-tested in DuckDuckGoParserTest).
    @Test
    fun endToEndParsesRealisticResponse() = runBlocking {
        server.enqueue(MockResponse().setBody(Fixtures.resource("ddg/normal.html")).setHeader("Content-Type", "text/html; charset=utf-8"))
        val hits = backend().search("android jetpack compose", 10)
        assertEquals(3, hits.size)
        assertEquals("https://developer.android.com/jetpack/compose", hits[0].getString("url"))
        assertFalse(hits[0].getString("url").contains("duckduckgo.com/l/"))
    }

    // G: 429 → RATE_LIMITED, retried with bounded exponential backoff, never hammered.
    @Test
    fun rateLimitedRetriesBoundedThenFails() = runBlocking {
        repeat(5) { server.enqueue(MockResponse().setResponseCode(429)) }
        val failure = runCatching { backend(retries = 2).search("q", 5) }.exceptionOrNull()
        assertTrue(failure is DdgSearchException)
        assertEquals(DdgErrorKind.RATE_LIMITED, (failure as DdgSearchException).kind)
        // maxRetries=2 → at most 3 attempts total (1 initial + 2 retries), never more.
        assertEquals(3, server.requestCount)
    }

    // H: no response within the call timeout → TIMEOUT classification.
    @Test
    fun socketTimeoutIsClassifiedAsTimeout() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val failure = runCatching { backend(retries = 0, client = testClient(300)).search("q", 5) }.exceptionOrNull()
        assertTrue(failure is DdgSearchException)
        assertEquals(DdgErrorKind.TIMEOUT, (failure as DdgSearchException).kind)
    }

    @Test
    fun connectionRefusedIsClassifiedAsNetworkError() = runBlocking {
        server.shutdown() // nothing is listening any more
        val failure = runCatching { backend(retries = 0).search("q", 5) }.exceptionOrNull()
        assertTrue(failure is DdgSearchException)
        assertEquals(DdgErrorKind.NETWORK_ERROR, (failure as DdgSearchException).kind)
    }

    @Test
    fun forbiddenIsClassifiedAsBlockedAndNeverRetried() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        val failure = runCatching { backend(retries = 3).search("q", 5) }.exceptionOrNull()
        assertTrue(failure is DdgSearchException)
        assertEquals(DdgErrorKind.BLOCKED, (failure as DdgSearchException).kind)
        assertEquals(1, server.requestCount) // CAPTCHA/anti-bot pages are never retried
    }

    // E: a genuine no-results page is a successful, empty list — not an exception.
    @Test
    fun noResultsPageReturnsEmptyListNotAnException() = runBlocking {
        server.enqueue(MockResponse().setBody(Fixtures.resource("ddg/no_results.html")))
        assertTrue(backend().search("zzzz-no-such-query", 10).isEmpty())
    }

    // F: unrecognizable page structure surfaces as PARSE_ERROR and is never retried
    // (a structural change is not transient — retrying would just repeat the same failure).
    @Test
    fun parseErrorIsNeverRetried() = runBlocking {
        server.enqueue(MockResponse().setBody(Fixtures.resource("ddg/broken_structure.html")))
        val failure = runCatching { backend(retries = 3).search("q", 5) }.exceptionOrNull()
        assertTrue(failure is DdgSearchException)
        assertEquals(DdgErrorKind.PARSE_ERROR, (failure as DdgSearchException).kind)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun rateLimitInterstitialWithHttp200IsStillClassifiedRateLimited() = runBlocking {
        // DDG sometimes returns 200 OK with a rate-limit/anti-bot HTML page instead of 429/403;
        // the body must be inspected even on a "successful" HTTP response.
        repeat(3) { server.enqueue(MockResponse().setResponseCode(200).setBody(Fixtures.resource("ddg/rate_limited.html"))) }
        val failure = runCatching { backend(retries = 2).search("q", 5) }.exceptionOrNull()
        assertEquals(DdgErrorKind.RATE_LIMITED, (failure as DdgSearchException).kind)
    }
}
