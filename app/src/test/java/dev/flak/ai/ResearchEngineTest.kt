package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.research.*
import dev.flak.ai.testing.FakeCredentials
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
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
 * Source-first Deep Research end to end with deterministic search, pages and model:
 * duplicates collapse into one lineage, primary sources are followed, invented quotes are dropped,
 * disagreements are detected, and invalid citations never reach the final report.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ResearchEngineTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var rdao: ResearchDao

    private val claim = "Exampleville had 120,000 residents in 2025."
    private val newsText = "City news. $claim This figure comes from the city statistics office."
    private val govText = "Official count. $claim The census was completed in March 2025."
    private val blogText = "Opinion. Exampleville had only 90,000 residents in 2025, far fewer than claimed."

    private val pages =
        mapOf(
            "https://news.example.com/population" to FetchedDocument("", "https://news.example.com/population", 200, "text/html", emptyList(), 1, "Exampleville grows", listOf(Page(null, newsText)), null, links = listOf(Link("https://stats.example.gov/census-2025", "full census report"))),
            "https://mirror.example.net/population" to FetchedDocument("", "https://mirror.example.net/population", 200, "text/html", emptyList(), 1, "Exampleville grows (mirror)", listOf(Page(null, newsText)), null),
            "https://blog.example.org/doubts" to FetchedDocument("", "https://blog.example.org/doubts", 200, "text/html", emptyList(), 1, "Doubts about the count", listOf(Page(null, blogText)), null),
            "https://stats.example.gov/census-2025" to FetchedDocument("", "https://stats.example.gov/census-2025", 200, "text/html", emptyList(), 1, "Census 2025", listOf(Page(null, govText)), null),
        )

    private val prompts = CopyOnWriteArrayList<Pair<String, String>>()

    private val llm =
        object : ResearchLlm {
            override suspend fun ask(role: String, prompt: String): String {
                prompts += role to prompt
                return when {
                    role == "planner" && prompt.startsWith("You plan") ->
                        JSONObject().put("mainQuestion", "Population of Exampleville in 2025").put("subQuestions", JSONArray().put(JSONObject().put("id", "q1").put("text", "How many residents did Exampleville have in 2025?"))).put("targetTime", "2025").toString()
                    role == "planner" -> JSONArray().put(JSONObject().put("query", "Exampleville population 2025").put("purpose", "broad").put("subQuestion", "q1")).toString()
                    role == "reader" -> reader(prompt)
                    prompt.contains("failed validation") -> "Exampleville had 120,000 residents in 2025 [1]. A blog reports 90,000 [3]."
                    else -> "SUMMARY:\nExampleville had 120,000 residents in 2025 [1].\nREPORT:\nExampleville had 120,000 residents in 2025 [1]. A blog reports 90,000 [3]. The city has 5 million people [9]."
                }
            }

            fun ev(quote: String, stance: String) = JSONObject().put("chunk", 0).put("quote", quote).put("claim", claim).put("subQuestion", "q1").put("stance", stance).put("importance", 5)

            fun reader(prompt: String): String {
                val out = JSONArray()
                when {
                    prompt.contains("news.example.com") || prompt.contains("mirror.example.net") -> {
                        out.put(ev(claim, "SUPPORTS"))
                        // Invented passage: not in the source text, must be discarded.
                        out.put(ev("Exampleville has five million residents and a spaceport.", "SUPPORTS"))
                    }
                    prompt.contains("stats.example.gov") -> out.put(ev(claim, "SUPPORTS"))
                    prompt.contains("blog.example.org") -> out.put(ev("Exampleville had only 90,000 residents in 2025, far fewer than claimed.", "CONTRADICTS"))
                }
                return JSONObject().put("evidence", out).toString()
            }
        }

    private val search =
        object : ResearchSearchProvider {
            override val name = "fake"

            override suspend fun search(query: String, limit: Int) =
                listOf(
                    SearchHit("Exampleville grows", "https://news.example.com/population?utm_source=x", "…", rank = 0),
                    SearchHit("Exampleville grows (mirror)", "https://mirror.example.net/population", "…", rank = 1),
                    SearchHit("Doubts about the count", "https://blog.example.org/doubts", "…", rank = 2),
                )
        }

    private val fetcher =
        object : DocumentFetcher {
            override suspend fun fetch(url: String): FetchedDocument = pages[url.substringBefore('?')]?.copy(requestedUrl = url) ?: throw FetchException("404", false)
        }

    @Before fun setUp() = hilt.inject()

    private fun run(config: ResearchConfig): Research = runBlocking {
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val r = Research(question = "Скільки жителів мав Exampleville у 2025 році?", providerId = "or", model = "m", config = config.toJson().toString(), state = ResearchStatus.PLANNING.name)
        dao.save(r)
        kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(search), fetcher, llm).run(r.id) }
        dao.research(r.id)!!
    }

    @Test
    fun sourceFirstPipelineProducesVerifiedReport() = runBlocking {
        val r = run(ResearchConfig(autoStart = true, maxWaves = 1, parallelFetches = 1, parallelSearches = 1))
        assertEquals(ResearchStatus.COMPLETED.name, r.state)
        val sources = rdao.sources(r.id).associateBy { it.canonicalUrl.substringAfter("://").substringBefore('/') }

        // Tracking parameters are removed; one record per canonical URL.
        assertFalse(rdao.sources(r.id).any { it.canonicalUrl.contains("utm_") })
        // Mirror of the news article is one lineage, not an independent confirmation.
        val copies = listOf(sources.getValue("news.example.com"), sources.getValue("mirror.example.net"))
        // Whichever copy was read first is the lineage root; the other is its duplicate.
        val news = copies.single { it.status == SourceStatus.READ.name }
        val mirror = copies.single { it.status == SourceStatus.DUPLICATE.name }
        assertEquals(news.id, mirror.lineageId)
        // The official document linked from the article was found and read.
        val gov = sources.getValue("stats.example.gov")
        assertEquals("CITATION_FOLLOW", gov.origin)
        assertEquals(news.id, gov.citedBy)
        assertEquals(SourceStatus.READ.name, gov.status)

        // Invented quote dropped; only verbatim passages are evidence.
        val evidence = rdao.evidence(r.id)
        assertTrue(evidence.none { it.passage.contains("spaceport") })
        assertTrue(evidence.all { e -> rdao.chunks(e.sourceId).any { it.text.contains(e.passage) } })

        // Supporting lineage (article + the official report it cites) vs. a contradicting blog → disputed, recorded.
        val c = rdao.claims(r.id).single()
        assertEquals(ClaimStatus.DISPUTED.name, c.status)
        assertEquals(1, rdao.contradictions(r.id).size)
        assertEquals("UNRESOLVED", rdao.contradictions(r.id).single().resolution)

        // [9] points at nothing: repaired away; every stored citation points at a read source.
        assertTrue(prompts.any { it.second.contains("failed validation") })
        assertFalse(r.report.contains("[9]"))
        assertTrue(r.report.contains("[1]"))
        val citations = rdao.citations(r.id)
        assertTrue(citations.isNotEmpty())
        citations.filter { it.valid }.forEach { assertEquals(SourceStatus.READ.name, rdao.source(it.sourceId!!)!!.status) }
        assertTrue(r.summary.contains("120,000"))
        assertTrue(r.stopReason.isNotBlank())
    }

    @Test
    fun planWaitsForApprovalWithoutAutoStart() = runBlocking {
        val r = run(ResearchConfig(autoStart = false))
        assertEquals(ResearchStatus.PLAN_READY.name, r.state)
        assertTrue(r.plan.contains("q1"))
        assertTrue("no search before approval", rdao.queries(r.id).isEmpty())
    }

    @Test
    fun excludedDomainsAreNeverRead() = runBlocking {
        val r = run(ResearchConfig(autoStart = true, maxWaves = 1, parallelFetches = 1, excludedDomains = listOf("example.org")))
        assertTrue(rdao.sources(r.id).none { it.domain.endsWith("example.org") })
        // The article only repeats the official figure it links to: one lineage, not two
        // independent confirmations, so the claim is partially (not fully) supported.
        assertEquals(ClaimStatus.PARTIALLY_SUPPORTED.name, rdao.claims(r.id).single().status)
        assertTrue(rdao.contradictions(r.id).isEmpty())
    }

    /**
     * BUG4 (device report): "Додати вказівку" (add instruction) while a research is actively
     * running had no effect — the button/dialog wrote to the row, but [ResearchEngine.run] only
     * reads `checkpoint`/`config` once, at the very start of its (possibly long) single execution,
     * and every one of its own `save()` calls (many per wave) blindly overwrote the row with that
     * stale in-memory copy, discarding the just-added instruction before the engine ever reached a
     * point that would consume it. Root cause fixed in `ResearchEngine.save()`, which now merges any
     * externally-added `pendingInstructions` and adopts the freshest `config` on every save instead
     * of clobbering them.
     */
    @Test
    fun instructionAddedWhileResearchIsActivelyRunningReachesALaterWave() = runBlocking {
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val config = ResearchConfig(autoStart = true, maxWaves = 3, parallelFetches = 1, parallelSearches = 1)
        val r = Research(question = "Скільки жителів мав Exampleville у 2025 році?", providerId = "or", model = "m", config = config.toJson().toString(), state = ResearchStatus.PLANNING.name)
        dao.save(r)
        val instruction = "Also check archived mirror snapshots for this data."
        var injected = false
        val watchingLlm =
            object : ResearchLlm {
                override suspend fun ask(role: String, prompt: String): String {
                    if (!injected && role == "reader") {
                        injected = true
                        val row = dao.research(r.id)!!
                        // This must be a genuinely active run (not paused/terminal) for the race to be real.
                        assertTrue("research must still be actively running", ResearchStatus.of(row.state).active)
                        val cp = JSONObject(row.checkpoint.ifBlank { "{}" })
                        val pending = cp.optJSONArray("pendingInstructions") ?: JSONArray()
                        pending.put(instruction)
                        cp.put("pendingInstructions", pending)
                        val rowConfig = ResearchConfig.parse(row.config)
                        val merged = rowConfig.copy(instructions = listOf(rowConfig.instructions, instruction).filter { it.isNotBlank() }.joinToString("\n"))
                        // The exact DB write ResearchService.addInstruction() makes for a non-terminal research.
                        dao.save(row.copy(checkpoint = cp.toString(), config = merged.toJson().toString()))
                    }
                    return llm.ask(role, prompt)
                }

                override fun spent() = llm.spent()

                override fun usageJson() = llm.usageJson()
            }
        kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(search), fetcher, watchingLlm).run(r.id) }
        assertTrue("added mid-run", injected)
        assertTrue(
            "the instruction added while the research was running must reach a later wave's planning, not be silently dropped by the engine's own next save()",
            prompts.any { it.first == "planner" && it.second.contains(instruction) },
        )
    }

    @Test
    fun pausedResearchDoesNotContinue() = runBlocking {
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val r = Research(question = "Q?", providerId = "or", model = "m", config = ResearchConfig(autoStart = true).toJson().toString(), state = ResearchStatus.PAUSED.name)
        dao.save(r)
        ResearchEngine(dao, rdao, listOf(search), fetcher, llm).run(r.id)
        assertEquals(ResearchStatus.PAUSED.name, dao.research(r.id)!!.state)
        assertTrue(prompts.isEmpty())
    }
}
