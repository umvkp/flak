package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.web.PublicUrl
import dev.flak.ai.domain.web.WebSecret
import dev.flak.ai.domain.web.WebService
import dev.flak.ai.domain.web.WebServices
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Settings → «Веб-пошук» (4.2.0-rc.11): FlaK searches and reads pages through the service the user picks. Each service's
 * request is the one its API documents (method, path, auth, body), and its answer becomes the same hits for chats,
 * agents and Deep Research. Mock server only: no real service is called.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebServicesTest {
    private val base get() = TestServer.namedBaseUrl()
    private lateinit var web: WebServices
    private val key = "sk-SECRET-123456"

    @Before fun setUp() {
        TestServer.reset()
        WebService.entries.forEach { WebServices.endpoints[it] = "$base/${it.name.lowercase()}" }
        web = WebServices(TestServer.client())
    }

    @After fun tearDown() { WebServices.endpoints.clear(); TestServer.reset() }

    /**
     * The SERP services were written from their docs and never met a live answer (rc.11). NetNut documents its answer
     * inside «data», Bright Data's parsed preview lists «results» with a «type»; under another key than the one read, a
     * search came back empty with no word of why — «nothing found» for every question.
     */
    @Test fun serpAnswersAreReadWhereverTheServiceDocumentsThem() = runBlocking {
        answer(JSONObject().put("data", JSONObject().put("organic", JSONArray().put(hit("title" to "N", "link" to "https://n.example", "description" to "nd")))))
        assertEquals("NetNut inside «data»", "https://n.example", web.search(WebService.NETNUT, "q", 5, WebSecret(key = "pass", user = "u")).single().url)
        answer(JSONObject().put("results", JSONArray()
            .put(hit("type" to "ads", "title" to "Ad", "url" to "https://ad.example"))
            .put(hit("type" to "organic", "title" to "BD", "url" to "https://bd.example", "description" to "d"))))
        assertEquals("Bright Data «results» of type organic", listOf("https://bd.example"), web.search(WebService.BRIGHT_DATA, "q", 5, WebSecret(key, zone = "z")).map { it.url })
        answer(JSONObject().put("organic_results", JSONArray().put(hit("title" to "S", "link" to "https://s.example", "snippet" to "s"))))
        assertEquals("https://s.example", web.search(WebService.SERPER, "q", 5, WebSecret(key)).single().url)
    }

    @Test fun anAnswerInAnUnknownShapeIsAnErrorNotNothingFound() = runBlocking {
        answer(JSONObject().put("status", "ok").put("payload", JSONObject().put("items", JSONArray())))
        val failure = runCatching { web.search(WebService.NETNUT, "q", 5, WebSecret(key = "pass", user = "u")) }.exceptionOrNull()
        assertNotNull("an unknown shape is no «nothing found»", failure)
        val raw = (failure as ApiFailure).raw
        assertTrue(raw, raw.startsWith("NetNut") && raw.contains("payload"))
        assertFalse(raw.contains("pass"))
        answer(JSONObject().put("organic", JSONArray()))
        assertTrue("an empty list is «nothing found»", web.search(WebService.NETNUT, "q", 5, WebSecret(key = "pass", user = "u")).isEmpty())
    }

    private fun answer(body: JSONObject, check: (RecordedRequest) -> Unit = {}) {
        TestServer.handler = { r -> check(r); MockResponse().setBody(body.toString()).setHeader("Content-Type", "application/json") }
    }

    private fun last() = TestServer.requests.last()
    private fun hit(vararg pairs: Pair<String, String>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

    @Test fun tavilyPostsQueryWithBearer() = runBlocking {
        answer(JSONObject().put("results", JSONArray().put(hit("title" to "T", "url" to "https://a.example/1", "content" to "C"))))
        val hits = web.search(WebService.TAVILY, "погода London", 5, WebSecret(key))
        assertEquals("POST", last().method)
        assertEquals("Bearer $key", last().getHeader("Authorization"))
        assertEquals("погода London", JSONObject(last().body.readUtf8()).getString("query"))
        assertEquals(listOf("https://a.example/1"), hits.map { it.url })
        assertEquals("C", hits.single().snippet)
    }

    @Test fun serperSendsTheKeyAndReadsOrganic() = runBlocking {
        answer(JSONObject().put("organic", JSONArray().put(hit("title" to "S", "link" to "https://s.example", "snippet" to "sn", "date" to "1 day ago"))))
        val hits = web.search(WebService.SERPER, "q", 5, WebSecret(key))
        assertEquals(key, last().getHeader("X-API-KEY"))
        assertEquals(5, JSONObject(last().body.readUtf8()).getInt("num"))
        assertEquals("https://s.example", hits.single().url)
        assertEquals("1 day ago", hits.single().date)
    }

    @Test fun braveGetsWithTheSubscriptionToken() = runBlocking {
        answer(JSONObject().put("web", JSONObject().put("results", JSONArray().put(hit("title" to "B", "url" to "https://b.example", "description" to "d")))))
        val hits = web.search(WebService.BRAVE, "q x", 3, WebSecret(key))
        assertEquals("GET", last().method)
        assertEquals(key, last().getHeader("X-Subscription-Token"))
        assertEquals("q x", last().requestUrl!!.queryParameter("q"))
        assertEquals("d", hits.single().snippet)
    }

    @Test fun firecrawlSearchesTheWebSource() = runBlocking {
        answer(JSONObject().put("success", true).put("data", JSONObject().put("web", JSONArray().put(hit("url" to "https://f.example", "title" to "F", "description" to "fd")))))
        val hits = web.search(WebService.FIRECRAWL, "q", 4, WebSecret(key))
        assertTrue(last().path!!.endsWith("/firecrawl/search"))
        assertEquals("Bearer $key", last().getHeader("Authorization"))
        val body = JSONObject(last().body.readUtf8())
        assertEquals(4, body.getInt("limit"))
        assertEquals("web", body.getJSONArray("sources").getJSONObject(0).getString("type"))
        assertEquals("fd", hits.single().snippet)
    }

    @Test fun tinyfishSearchesWithItsApiKeyHeader() = runBlocking {
        answer(JSONObject().put("query", "q").put("results", JSONArray().put(hit("title" to "TF", "url" to "https://t.example", "snippet" to "ts", "site_name" to "t.example"))))
        val hits = web.search(WebService.TINYFISH, "новини", 5, WebSecret(key), language = "uk")
        assertEquals("GET", last().method)
        assertEquals(key, last().getHeader("X-API-Key"))
        assertEquals("новини", last().requestUrl!!.queryParameter("query"))
        assertEquals("uk", last().requestUrl!!.queryParameter("language"))
        assertEquals("ts", hits.single().snippet)
    }

    @Test fun brightDataAsksGoogleThroughTheZoneAsParsedJson() = runBlocking {
        answer(JSONObject().put("organic", JSONArray().put(hit("title" to "BD", "link" to "https://bd.example", "description" to "bdd"))))
        val hits = web.search(WebService.BRIGHT_DATA, "ціна", 5, WebSecret(key, zone = "my_serp"))
        val body = JSONObject(last().body.readUtf8())
        assertEquals("Bearer $key", last().getHeader("Authorization"))
        assertEquals("my_serp", body.getString("zone"))
        assertEquals("raw", body.getString("format"))
        val google = okhttp3.HttpUrl.Builder().scheme("https").host("x").build().resolve(body.getString("url"))!!
        assertEquals("www.google.com", google.host)
        assertEquals("ціна", google.queryParameter("q"))
        assertEquals("1", google.queryParameter("brd_json"))
        assertEquals("bdd", hits.single().snippet)
    }

    @Test fun netnutUsesBasicAuthOfTheLoginAndPassword() = runBlocking {
        answer(JSONObject().put("organic", JSONArray().put(hit("title" to "N", "link" to "https://n.example", "description" to "nd"))))
        val hits = web.search(WebService.NETNUT, "q", 5, WebSecret(key = "pass", user = "user1"))
        assertEquals(okhttp3.Credentials.basic("user1", "pass"), last().getHeader("Authorization"))
        assertEquals("q", last().requestUrl!!.queryParameter("q"))
        assertEquals("nd", hits.single().snippet)
    }

    @Test fun readersReturnThePageAsMarkdown() = runBlocking {
        answer(JSONObject().put("success", true).put("data", JSONObject().put("markdown", "# Firecrawl page").put("metadata", JSONObject().put("title", "FT"))))
        val f = web.read(WebService.FIRECRAWL, "https://example.com/a", WebSecret(key))
        assertTrue(last().path!!.endsWith("/firecrawl/scrape"))
        assertEquals("https://example.com/a", JSONObject(last().body.readUtf8()).getString("url"))
        assertEquals("# Firecrawl page", f.text)

        answer(JSONObject().put("url", "https://example.com/b").put("content", "# Tabstack page").put("metadata", JSONObject().put("title", "TT")))
        val t = web.read(WebService.TABSTACK, "https://example.com/b", WebSecret(key))
        assertEquals("Bearer $key", last().getHeader("Authorization"))
        assertTrue(JSONObject(last().body.readUtf8()).getBoolean("metadata"))
        assertEquals("TT", t.title)

        answer(JSONObject().put("results", JSONArray().put(JSONObject().put("url", "https://example.com/c").put("final_url", "https://example.com/c2").put("title", "Fish").put("text", "# TinyFish page"))))
        val tf = web.read(WebService.TINYFISH, "https://example.com/c", WebSecret(key))
        assertTrue(last().path!!.endsWith("/fetch"))
        assertEquals(key, last().getHeader("X-API-Key"))
        assertEquals("markdown", JSONObject(last().body.readUtf8()).getString("format"))
        assertEquals("https://example.com/c2", tf.url)
        assertEquals("# TinyFish page", tf.text)
    }

    /** A rejected key is said as the service's failure; the key itself never reaches the message. */
    @Test fun aFailureNamesTheServiceAndNeverShowsTheKey() = runBlocking {
        TestServer.handler = { MockResponse().setResponseCode(401).setBody("""{"error":"invalid key $key"}""") }
        val e = runCatching { web.search(WebService.FIRECRAWL, "q", 3, WebSecret(key)) }.exceptionOrNull()
        assertTrue(e.toString(), e is ApiFailure)
        e as ApiFailure
        assertEquals(401, e.status)
        assertTrue(e.raw.startsWith("Firecrawl"))
        assertFalse(e.raw, e.raw.contains(key))
    }

    @Test fun aServiceWithoutItsSecretSaysWhatIsMissing() = runBlocking {
        val noKey = runCatching { web.search(WebService.TAVILY, "q", 3, WebSecret()) }.exceptionOrNull()!!
        assertTrue(noKey.message!!.contains("Tavily"))
        val noZone = runCatching { web.search(WebService.BRIGHT_DATA, "q", 3, WebSecret(key, zone = "")) }.exceptionOrNull()!!
        assertTrue(noZone.message!!.contains("зону"))
        val noLogin = runCatching { web.search(WebService.NETNUT, "q", 3, WebSecret(key = "pass")) }.exceptionOrNull()!!
        assertTrue(noLogin.message!!.contains("логін"))
        assertTrue(TestServer.requests.isEmpty())
    }

    /** One shared «search» key served Tavily, Brave, Serper and Custom before per-service keys; the new services never take it. */
    @Test fun theSharedKeyOfBeforeStillServesTheServicesItServed() {
        val credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
        credentials.put("search", "old-key")
        assertEquals("old-key", WebServices.secret(WebService.TAVILY, credentials, emptyMap()).key)
        assertEquals("", WebServices.secret(WebService.FIRECRAWL, credentials, emptyMap()).key)
        credentials.put(WebService.TAVILY.secretId, "own-key")
        assertEquals("own-key", WebServices.secret(WebService.TAVILY, credentials, emptyMap()).key)
        assertEquals(WebService.DEFAULT_ZONE, WebServices.secret(WebService.BRIGHT_DATA, credentials, emptyMap()).zone)
        assertNull("DuckDuckGo needs nothing", WebServices.missingSearchSecret(mapOf("searchBackend" to "DuckDuckGo"), credentials))
        assertEquals(WebService.TINYFISH, WebServices.missingSearchSecret(mapOf("searchBackend" to "TinyFish"), credentials))
        assertEquals("an unknown stored engine is DuckDuckGo", WebService.DUCKDUCKGO, WebService.search("Bing"))
    }

    /** Before rc.11 choosing Tavily stored its address in searchEndpoint (tests and users point it elsewhere); it is honoured. */
    @Test fun aSavedEndpointStillServesTheEnginesThatHadOne() = runBlocking {
        WebServices.endpoints.clear()
        answer(JSONObject().put("results", JSONArray()))
        web.search(WebService.TAVILY, "q", 3, WebSecret(key), savedEndpoint = "$base/custom-search")
        assertTrue(last().path!!.endsWith("/custom-search"))
    }

    /** A reading service fetches the page from its own servers: a local or private address is never handed to it. */
    @Test fun onlyPublicHttpsPagesGoToAReadingService() {
        listOf("http://example.com", "https://localhost/a", "https://192.168.1.1/admin", "https://router.local", "https://10.0.0.5/x").forEach { url ->
            assertTrue(url, runCatching { PublicUrl.require(url) }.isFailure)
        }
    }
}
