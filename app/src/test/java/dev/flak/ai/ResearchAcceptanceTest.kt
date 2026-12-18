package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.research.*
import dev.flak.ai.testing.FakeCredentials
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deep Research against the user's acceptance criteria of 2026-10-21 (3, 7, 8, 9, 10, 11): thirty sources in Ukrainian,
 * English and German, some of them down (a timeout after the fetcher's retries, a 429, a 404, a paywall); at least twenty
 * read, every failure kept with its reason and none fatal; every passage of evidence verbatim in its source; every citation
 * of the report pointing at a read source; and a run stopped while it reads goes on from where it was, without reading a
 * source twice. Search, pages and the model are deterministic stand-ins: no network is pretended to be real.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ResearchAcceptanceTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var rdao: ResearchDao

    private val claim = "The bridge reopened on 12 May 2026."
    private val text = mapOf(
        "uk" to "Міст відкрили 12 травня 2026 року після ремонту.",
        "en" to claim,
        "de" to "Die Brücke wurde am 12. Mai 2026 wieder eröffnet.",
    )

    /** Thirty pages: ten in each language; 3 time out, 1 is rate-limited, 1 is missing, 1 is paywalled. */
    private val urls = (0 until 30).map { i -> "https://src$i.${listOf("ua", "com", "de")[i % 3]}/bridge" }
    private val failing = mapOf(4 to FetchException("timeout", permanent = false), 11 to FetchException("timeout", permanent = false),
        17 to FetchException("timeout", permanent = false), 20 to FetchException("HTTP 429", permanent = false), 23 to FetchException("HTTP 404", permanent = true),
        26 to FetchException("HTTP 402 (access blocked or paywalled)", permanent = true, blocked = true))
    private val fetches = ConcurrentHashMap<String, AtomicInteger>()

    private fun page(i: Int): FetchedDocument {
        val lang = listOf("uk", "en", "de")[i % 3]
        val body = text.getValue(lang) + " Report $i. " + "Unique detail $i of source $i. ".repeat(12)
        return FetchedDocument("", urls[i], 200, "text/html", emptyList(), 1, "Source $i ($lang)", listOf(Page(null, body)), null)
    }

    private val search = object : ResearchSearchProvider {
        override val name = "stand-in"
        override suspend fun search(query: String, limit: Int) = urls.mapIndexed { i, u -> SearchHit("Source $i", u, "…", rank = i) }
    }

    /** Lets a test stop the run once [stopAfter] pages were read. */
    @Volatile private var stopAfter = Int.MAX_VALUE
    private var reachedStop = CompletableDeferred<Unit>()

    private val fetcher = object : DocumentFetcher {
        override suspend fun fetch(url: String): FetchedDocument {
            fetches.getOrPut(url) { AtomicInteger() }.incrementAndGet()
            val i = urls.indexOf(url)
            failing[i]?.let { throw it }
            if (fetches.values.sumOf { it.get() } >= stopAfter) { reachedStop.complete(Unit); kotlinx.coroutines.awaitCancellation() }
            return page(i).copy(requestedUrl = url)
        }
    }

    private val llm = object : ResearchLlm {
        override suspend fun ask(role: String, prompt: String): String = when {
            role == "planner" && prompt.startsWith("You plan") ->
                JSONObject().put("mainQuestion", "When did the bridge reopen?").put("subQuestions", JSONArray().put(JSONObject().put("id", "q1").put("text", "When did the bridge reopen?"))).toString()
            role == "planner" -> JSONArray().put(JSONObject().put("query", "міст відкрили травень 2026").put("purpose", "uk").put("subQuestion", "q1"))
                .put(JSONObject().put("query", "bridge reopened May 2026").put("purpose", "en").put("subQuestion", "q1"))
                .put(JSONObject().put("query", "Brücke wieder eröffnet Mai 2026").put("purpose", "de").put("subQuestion", "q1")).toString()
            role == "reader" -> {
                // The page's own sentence: the English one also stands in the prompt as the question's claim.
                val lang = listOf("de", "uk", "en").map { text.getValue(it) }.firstOrNull { prompt.contains(it) }
                JSONObject().put("evidence", JSONArray().apply {
                    if (lang != null) put(JSONObject().put("chunk", 0).put("quote", lang).put("claim", claim).put("subQuestion", "q1").put("stance", "SUPPORTS").put("importance", 5))
                    // A quote the page does not have: never evidence.
                    put(JSONObject().put("chunk", 0).put("quote", "The bridge was closed forever.").put("claim", claim).put("subQuestion", "q1").put("stance", "CONTRADICTS").put("importance", 5))
                }).toString()
            }
            else -> "SUMMARY:\nThe bridge reopened on 12 May 2026 [1].\nREPORT:\nThe bridge reopened on 12 May 2026 [1][2][3]. Sources in Ukrainian, English and German agree [4]."
        }
    }

    @Before fun setUp() = hilt.inject()

    private fun engine() = ResearchEngine(dao, rdao, listOf(search), fetcher, llm, text = dev.flak.ai.domain.UiText.of(ApplicationProvider.getApplicationContext()))

    private suspend fun start(): Research {
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val config = ResearchConfig(autoStart = true, maxWaves = 1, maxPages = 0, parallelFetches = 4, parallelSearches = 1, contradictionSearch = false)
        return Research(question = "Коли знову відкрили міст?", providerId = "or", model = "m", config = config.toJson().toString(), state = ResearchStatus.PLANNING.name).also { dao.save(it) }
    }

    @Test fun twentyOfThirtySourcesInThreeLanguagesAreReadAndEveryFailureIsKept() = runBlocking {
        val r = start()
        withContext(Dispatchers.IO) { withTimeout(120_000) { engine().run(r.id) } }
        val done = dao.research(r.id)!!
        assertEquals(done.stopReason, ResearchStatus.COMPLETED.name, done.state)
        val sources = rdao.sources(r.id)
        val read = sources.filter { it.status == SourceStatus.READ.name }
        assertTrue("read: ${read.size}", read.size >= 20)
        assertEquals("all three languages are read", setOf("ua", "com", "de"), read.map { it.canonicalUrl.substringAfter("://").substringBefore('/').substringAfterLast('.') }.toSet())
        // Every failure stays with its reason; none stops the research.
        val failed = sources.filter { it.status in setOf(SourceStatus.FAILED.name, SourceStatus.BLOCKED.name) }
        assertEquals(failing.size, failed.size)
        assertTrue("failures keep their reason", failed.all { it.error.isNotBlank() })
        assertEquals(SourceStatus.BLOCKED.name, sources.single { it.canonicalUrl.contains("src26.") }.status)
        // Evidence is verbatim; the invented passage never is.
        val evidence = rdao.evidence(r.id)
        assertTrue("evidence from ${evidence.map { it.sourceId }.distinct().size} of ${read.size} read sources", evidence.map { it.sourceId }.distinct().size >= 20)
        assertTrue("no invented passage", evidence.none { it.passage.contains("closed forever") })
        assertTrue("verbatim", evidence.all { e -> rdao.chunks(e.sourceId).any { it.text.contains(e.passage) } })
        // Every valid citation of the report is a read source.
        val citations = rdao.citations(r.id)
        assertTrue("citations: ${citations.size}; report: ${done.report.take(300)}", citations.isNotEmpty())
        citations.filter { it.valid }.forEach { assertEquals(SourceStatus.READ.name, rdao.source(it.sourceId!!)!!.status) }
    }

    @Test fun aRunStoppedWhileReadingGoesOnWithoutReadingASourceTwice() = runBlocking {
        val r = start()
        stopAfter = 10
        withContext(Dispatchers.IO) {
            val first = async { engine().run(r.id) }
            withTimeout(60_000) { reachedStop.await() }
            first.cancel()
            runCatching { first.await() }
            // BACKLOG (flaky): a read in flight puts its source back after the stop on its own coroutine; the test waits for that
            // cleanup (at most 10 s) instead of racing it.
            withTimeoutOrNull(10_000) { while (rdao.sources(r.id).any { it.status == SourceStatus.FETCHING.name }) delay(20) }
        }
        val readBefore = rdao.sources(r.id).filter { it.status == SourceStatus.READ.name }.map { it.canonicalUrl }.toSet()
        assertTrue("some sources were read before the stop: ${readBefore.size}", readBefore.isNotEmpty())
        assertTrue("a stopped read is back in the queue: " + rdao.sources(r.id).map { it.status }, rdao.sources(r.id).none { it.status == SourceStatus.FETCHING.name })
        stopAfter = Int.MAX_VALUE
        withContext(Dispatchers.IO) { withTimeout(120_000) { engine().run(r.id) } }
        assertEquals(ResearchStatus.COMPLETED.name, dao.research(r.id)!!.state)
        readBefore.forEach { url -> assertEquals("$url was read once", 1, fetches.getValue(url).get()) }
        assertTrue(rdao.sources(r.id).count { it.status == SourceStatus.READ.name } >= 20)
    }
}
