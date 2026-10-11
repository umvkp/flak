package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.research.*
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
 * DuckDuckGo removes the API-key requirement for web search but changes nothing else about who is
 * allowed to search, or what "read" means: the per-agent tool-capability gate ([ToolRegistry])
 * stays fully enforced (B), duplicate queries within one research run are still deduplicated (I),
 * and a source is only ever marked as actually read after a real fetch+extract succeeds — never
 * from a search snippet alone, and never after a failed fetch (J, K).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class DuckDuckGoIntegrationTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var rdao: ResearchDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var localTools: LocalTools

    @Before
    fun setUp() {
        hilt.inject()
        // Preferences is DataStore-backed and its file can outlive a single test method under
        // Robolectric, so every test starts from an explicit, known "user never touched Settings"
        // state instead of relying on an absent key.
        runBlocking { prefs.set("searchBackend", SEARCH_BACKEND_DUCKDUCKGO) }
    }

    private fun toolsModel() =
        ModelInfo(
            id = "m", name = "m", description = "", context = 8000, maxOutput = 1000,
            inputModalities = listOf("text"), outputModalities = listOf("text"),
            capabilities = Capabilities(tools = true), params = emptyList(),
            reasoning = ReasoningInfo(false), pricing = Pricing(null, null), api = ModelApi.CHAT,
            userConfigured = false, raw = JSONObject(),
        )

    // A: DuckDuckGo is usable with zero configuration — no search API key anywhere.
    @Test
    fun ddgIsUsableWithNoApiKeyConfigured() = runBlocking {
        assertTrue(credentials.get("search").isBlank())
        assertEquals(SEARCH_BACKEND_DUCKDUCKGO, prefs.values.first()["searchBackend"])
        assertTrue("DuckDuckGo needs no key, so search must be usable out of the box", localTools.searchConfigured())
    }

    // An explicitly chosen API backend is honoured: without its key that is a configuration error, not a silent switch.
    @Test
    fun explicitApiBackendWithoutAKeyIsAConfigurationError() = runBlocking {
        prefs.set("searchBackend", "Tavily")
        assertFalse(localTools.searchConfigured())
        assertEquals("Tavily", dev.flak.ai.domain.research.keylessApiBackend("Tavily", hasKey = false))
        credentials.put("search", "sk-test")
        assertTrue(localTools.searchConfigured())
        assertNull(dev.flak.ai.domain.research.keylessApiBackend("Tavily", hasKey = true))
    }

    // Device FAIL (dev.10): fresh/default configuration, no search key anywhere → DuckDuckGo, no configuration error.
    @Test
    fun freshConfigurationWithoutAnySearchKeyUsesDuckDuckGo() = runBlocking {
        prefs.set("searchBackend", "") // never chosen
        assertTrue(credentials.get("search").isBlank())
        assertTrue(localTools.searchConfigured())
        assertNull("no configuration error", dev.flak.ai.domain.research.keylessApiBackend(prefs.values.first()["searchBackend"], hasKey = false))
        assertEquals(SEARCH_BACKEND_DUCKDUCKGO, dev.flak.ai.domain.research.effectiveSearchBackend(prefs.values.first()["searchBackend"]))
        val provider = WebSearchProvider(prefs, credentials)
        // The sandbox may or may not reach the internet; either way the search ran on DuckDuckGo.
        val failure = runCatching { provider.search("kotlin coroutines", 5) }.exceptionOrNull()
        assertEquals(SEARCH_BACKEND_DUCKDUCKGO, provider.name)
        assertTrue("a failure, if any, is DuckDuckGo's own, never a key error", failure == null || failure is dev.flak.ai.domain.DdgSearchException)
    }

    // B: per-agent web tool permission is enforced regardless of DDG needing no key.
    @Test
    fun agentWithoutWebToolsNeverGetsSearchToolEvenThoughNoKeyIsNeeded() = runBlocking {
        assertTrue("global: DuckDuckGo is usable", localTools.searchConfigured())
        val project = Project(id = "p", name = "P")
        dao.save(project)
        val agentOff = Agent(id = "off", name = "Off", instruction = "", projectId = "p", tools = "calculator")
        val agentOn = Agent(id = "on", name = "On", instruction = "", projectId = "p", tools = "web_search,url_reader")
        dao.save(agentOff)
        dao.save(agentOn)
        val convOff = Conversation.agent(agentOff)
        val convOn = Conversation.agent(agentOn)
        val info = toolsModel()

        // webLocal=false isolates the per-agent capability gate itself (ToolRegistry.select also
        // ORs in the chat-level "Веб" toggle for agent chats, which is separate, pre-existing
        // behavior unrelated to DuckDuckGo — not what this test is about).
        val offSelection = ToolRegistry.select(ConversationScope.AgentChat(convOff, agentOff, project), info, localTools, webLocal = false, imageAvailable = false)
        assertTrue("agent without web_search in its tool list must never see the tool", offSelection.tools.none { it.name == "web_search" || it.name == "url_reader" })

        val onSelection = ToolRegistry.select(ConversationScope.AgentChat(convOn, agentOn, project), info, localTools, webLocal = false, imageAvailable = false)
        assertTrue("agent explicitly enabled for web tools must see them", onSelection.tools.any { it.name == "web_search" } && onSelection.tools.any { it.name == "url_reader" })
    }

    // ---------------------------------------------------------------- engine-level: I, J, K

    private class FakeFetcher(private val ok: Set<String>) : DocumentFetcher {
        val fetchedUrls = mutableListOf<String>()

        override suspend fun fetch(url: String): FetchedDocument {
            fetchedUrls += url
            if (url !in ok) throw FetchException("simulated fetch failure", permanent = true)
            return FetchedDocument(url, url, 200, "text/html", emptyList(), 1L, "Title for $url", listOf(Page(null, "Extracted full text for $url, long enough to be kept as real content for the pipeline.")), null)
        }
    }

    /** A DDG-shaped provider returning only title/url/snippet — exactly what the real
     *  DuckDuckGoBackend-backed provider returns before anything is fetched. */
    private class SnippetOnlyProvider(private val hits: List<SearchHit>) : ResearchSearchProvider {
        override val name = "DuckDuckGo"

        override suspend fun search(query: String, limit: Int): List<SearchHit> = hits
    }

    private val fixedLlm =
        object : ResearchLlm {
            override suspend fun ask(role: String, prompt: String): String =
                when (role) {
                    "planner" -> JSONArray().put(JSONObject().put("query", "q").put("purpose", "broad").put("subQuestion", "q1")).toString()
                    else -> "[]"
                }
        }

    private suspend fun seedResearch(question: String = "Test question"): Research {
        val r = Research(question = question, providerId = "p", model = "m", state = ResearchStatus.SEARCHING.name)
        dao.save(r)
        return r
    }

    // J: a search hit that was actually fetched+extracted is marked READ, not left as a bare snippet.
    // K: a search hit whose fetch fails is marked FAILED, never READ — a failed fetch is never a silent success.
    @Test
    fun fetchOutcomeDeterminesProvenanceReadVsFailed() = runBlocking {
        val r = seedResearch()
        val hits = listOf(SearchHit("Good page", "https://good.example.com/a", "a snippet only"), SearchHit("Bad page", "https://bad.example.com/b", "another snippet only", rank = 1))
        val fetcher = FakeFetcher(ok = setOf("https://good.example.com/a"))
        val engine = ResearchEngine(dao, rdao, listOf(SnippetOnlyProvider(hits)), fetcher, fixedLlm, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext()))
        val cp = JSONObject().put("phase", "SEARCH").put("wave", 1)
        dao.save(r.copy(checkpoint = cp.toString(), plan = ResearchPlan(mainQuestion = "Test question").toJson().toString()))
        rdao.save(ResearchQuery(researchId = r.id, wave = 1, query = "q", status = "QUEUED"))

        engine.run(r.id)

        val sources = rdao.sources(r.id).associateBy { it.canonicalUrl }
        val good = sources.getValue("https://good.example.com/a")
        val bad = sources.getValue("https://bad.example.com/b")
        assertEquals("a real fetch+extract succeeded, so this is genuinely READ", SourceStatus.READ.name, good.status)
        assertEquals("the extracted content must be stored, not just the snippet", "Extracted full text for https://good.example.com/a, long enough to be kept as real content for the pipeline.", rdao.chunks(good.id).joinToString(" ") { it.text })
        assertEquals("a failed fetch must never be silently treated as read", SourceStatus.FAILED.name, bad.status)
        assertTrue("both discovered sources must have actually been attempted", fetcher.fetchedUrls.containsAll(listOf("https://good.example.com/a", "https://bad.example.com/b")))
    }

    // Legacy #14: search found pages but none could be read → no report "from memory"; the research fails honestly.
    @Test
    fun noReadableSourceMeansNoReport() = runBlocking {
        val r = seedResearch()
        val hits = listOf(SearchHit("A", "https://a.example.com/x", "snippet"), SearchHit("B", "https://b.example.com/y", "snippet", rank = 1))
        val asked = mutableListOf<String>()
        val llm = object : ResearchLlm {
            override suspend fun ask(role: String, prompt: String): String {
                asked += role
                return if (role == "planner") JSONArray().put(JSONObject().put("query", "q").put("purpose", "broad").put("subQuestion", "q1")).toString() else "Report from memory."
            }
        }
        val engine = ResearchEngine(dao, rdao, listOf(SnippetOnlyProvider(hits)), FakeFetcher(ok = emptySet()), llm, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext()))
        dao.save(r.copy(checkpoint = JSONObject().put("phase", "SEARCH").put("wave", 1).toString(), plan = ResearchPlan(mainQuestion = "Test question").toJson().toString()))
        rdao.save(ResearchQuery(researchId = r.id, wave = 1, query = "q", status = "QUEUED"))
        val failure = runCatching { engine.run(r.id) }.exceptionOrNull()
        val after = dao.research(r.id)!!
        val reasons = listOf(appText(R.string.rs_p_no_sources_found), appText(R.string.rs_p_no_sources_read, rdao.sources(r.id).size))
        val failedHonestly = failure?.message.orEmpty() in reasons || ResearchStatus.of(after.state) == ResearchStatus.FAILED && after.progress in reasons
        assertTrue("fails with a clear reason (${failure?.message} / ${after.state} ${after.progress})", failedHonestly)
        assertTrue("no report text was written", after.report.isBlank())
        assertTrue("both pages were really attempted", rdao.sources(r.id).all { it.status == SourceStatus.FAILED.name })
    }

    // I: repeated/duplicate queries across waves do not accumulate without bound — the engine's
    // existing near-duplicate detection (Text.normalize/Text.similar) rejects a repeat query.
    @Test
    fun duplicateQueriesAreNotReQueued() = runBlocking {
        val r = seedResearch()
        val repeating =
            object : ResearchLlm {
                override suspend fun ask(role: String, prompt: String): String =
                    if (role == "planner" && prompt.startsWith("Current date")) JSONArray().put(JSONObject().put("query", "same exact query")).toString() else "[]"
            }
        val engine = ResearchEngine(dao, rdao, listOf(SnippetOnlyProvider(emptyList())), FakeFetcher(emptySet()), repeating, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext()))
        dao.save(r.copy(plan = ResearchPlan(mainQuestion = "Test question").toJson().toString()))
        // Query already exists from a previous wave — the planner is asked to produce the same one again.
        rdao.save(ResearchQuery(researchId = r.id, wave = 1, query = "same exact query", status = "DONE"))
        val cp = JSONObject().put("phase", "QUERIES").put("wave", 2)
        dao.save(r.copy(checkpoint = cp.toString()))

        // No page is ever read here, so the run ends in "no sources" (by design); only the queries matter.
        runCatching { engine.run(r.id) }

        val queries = rdao.queries(r.id).filter { it.query.equals("same exact query", ignoreCase = true) }
        assertEquals("the duplicate must be rejected, not queued a second time", 1, queries.size)
    }

    // N: existing API-key providers keep behaving exactly as before — unchanged by adding DuckDuckGo.
    @Test
    fun explicitApiBackendWithoutAKeyFailsResearchSearchWithAClearMessage() = runBlocking {
        prefs.set("searchBackend", "Tavily")
        val provider = WebSearchProvider(prefs, credentials)
        val failure = runCatching { provider.search("q", 5) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals(dev.flak.ai.domain.research.keylessBackendMessage("Tavily"), failure!!.message)
    }
}
