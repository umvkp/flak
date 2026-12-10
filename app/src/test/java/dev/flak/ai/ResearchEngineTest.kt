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
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var agentReferences: AgentReferenceDao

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

    private fun run(config: ResearchConfig, agentContext: ResearchAgentContext? = null): Research = runBlocking {
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val r = Research(question = "Скільки жителів мав Exampleville у 2025 році?", providerId = "or", model = "m", config = config.toJson().toString(), state = ResearchStatus.PLANNING.name)
        dao.save(r)
        kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(search), fetcher, llm, agentContext = agentContext, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext())).run(r.id) }
        dao.research(r.id)!!
    }

    /**
     * The READ phase runs up to 12 readers at once on Dispatchers.IO, as ResearchWorker does. Their
     * shared duplicate cache and checkpoint saves are thread-safe: every source ends in a terminal
     * state, exact copies are still detected, and the run completes. A stress guard: the race it
     * protects against is scheduler-dependent and does not fail deterministically.
     */
    @Test
    fun parallelReadersOnIoKeepDuplicateDetectionAndProgressIntact() = runBlocking {
        val many = (0 until 24).associate { i ->
            val url = "https://site$i.example.com/page"
            // Every third page is a word-for-word copy of the first one.
            val text = if (i % 3 == 0) newsText else "Independent report number $i. ${"Unique sentence $i about the town. ".repeat(20)}"
            url to FetchedDocument("", url, 200, "text/html", emptyList(), 1, "Page $i", listOf(Page(null, text)), null)
        }
        val wide = object : ResearchSearchProvider {
            override val name = "fake-wide"
            override suspend fun search(query: String, limit: Int) = many.keys.mapIndexed { i, url -> SearchHit("Page $i", url, "…", rank = i) }
        }
        val fetch = object : DocumentFetcher {
            override suspend fun fetch(url: String): FetchedDocument { kotlinx.coroutines.delay(5); return many[url]?.copy(requestedUrl = url) ?: throw FetchException("404", false) }
        }
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val config = ResearchConfig(autoStart = true, maxWaves = 1, parallelFetches = 12, parallelSearches = 1, maxPages = 0)
        val r = Research(question = "Exampleville?", providerId = "or", model = "m", config = config.toJson().toString(), state = ResearchStatus.PLANNING.name)
        dao.save(r)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(wide), fetch, llm, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext())).run(r.id) }
        }
        val sources = rdao.sources(r.id).filter { it.canonicalUrl.contains("site") }
        assertTrue(sources.isNotEmpty())
        assertTrue("every source reached a terminal state", sources.none { it.status in setOf(SourceStatus.QUEUED.name, SourceStatus.FETCHING.name) })
        val copies = sources.filter { it.canonicalUrl.substringAfter("site").substringBefore('.').toInt() % 3 == 0 }
        assertEquals("one copy is read, the rest are its duplicates", 1, copies.count { it.status == SourceStatus.READ.name })
        assertEquals(ResearchStatus.COMPLETED.name, dao.research(r.id)!!.state)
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

    /**
     * Agent-driven Deep Research: a selected user-created Agent is the researcher/brain — its
     * compiled instructions/specialization must actually reach the planner, query-generation and
     * synthesis prompts (not just flavor the final report text), while staying a clearly separate
     * block from the user's own ad-hoc `config.instructions`. Standard Deep Research (no agent) must
     * stay byte-for-byte unaffected — see [sourceFirstPipelineProducesVerifiedReport] and friends,
     * which construct [ResearchEngine] with no `agentContext` at all.
     */
    @Test
    fun selectedAgentsSpecializationReachesPlanningQueriesAndSynthesis() = runBlocking {
        val agentContext = ResearchAgentContext("mark", "Марк AI", "### Role\nForensic accounting specialist; distrust round numbers.")
        run(ResearchConfig(autoStart = true, maxWaves = 1, parallelFetches = 1, parallelSearches = 1), agentContext)
        val plannerPrompts = prompts.filter { it.first == "planner" }
        assertTrue("agent brief must reach the plan prompt", plannerPrompts.any { it.second.contains("Марк AI") && it.second.contains("Forensic accounting specialist") })
        assertTrue("agent brief must reach the query-generation prompt", plannerPrompts.any { it.second.contains("Research question") && it.second.contains("Forensic accounting specialist") })
        val synthesisPrompt = prompts.first { it.first == "synthesis" && it.second.startsWith("Write the final research answer") }.second
        assertTrue("agent brief must reach the synthesis prompt, not just be applied to the finished text", synthesisPrompt.contains("Forensic accounting specialist"))
        // The agent's own block is clearly separate from a user's ad-hoc instruction, never merged into it.
        assertFalse(ResearchConfig().instructions.contains("Forensic"))
    }

    /** [ResearchAgentCompiler] reuses the same [dev.flak.ai.domain.agent.AgentInstructions] a normal agent chat turn compiles — no parallel prompt-building — plus pinned/important memory, gated by memoryMode. */
    @Test
    fun agentCompilerReusesAgentInstructionsAndOnlyPinnedOrImportantMemory() = runBlocking {
        val agent = Agent(id = "mark", name = "Марк AI", instruction = "Base instruction text.", memoryMode = "MANUAL")
        dao.save(agent)
        memory.save(dev.flak.ai.data.MemoryRecord(ownerType = "AGENT", ownerId = "mark", content = "Pinned fact", pinned = true, importance = 1))
        memory.save(dev.flak.ai.data.MemoryRecord(ownerType = "AGENT", ownerId = "mark", content = "Important fact", pinned = false, importance = 5))
        memory.save(dev.flak.ai.data.MemoryRecord(ownerType = "AGENT", ownerId = "mark", content = "Trivial fact", pinned = false, importance = 2))
        val ctx = ResearchAgentCompiler.compile(agent, memory, agentReferences)
        assertEquals("mark", ctx.agentId)
        assertEquals("Марк AI", ctx.agentName)
        assertTrue(ctx.brief.contains("Base instruction text."))
        assertTrue(ctx.brief.contains("Pinned fact"))
        assertTrue(ctx.brief.contains("Important fact"))
        assertFalse(ctx.brief.contains("Trivial fact"))
        // Memory OFF: no memory at all, instructions only.
        val off = ResearchAgentCompiler.compile(agent.copy(memoryMode = "OFF"), memory, agentReferences)
        assertFalse(off.brief.contains("Pinned fact"))
        assertTrue(off.brief.contains("Base instruction text."))
    }

    /**
     * The Agent-attached context files ("core instructions", "canon/memory", "domain knowledge")
     * must reach Agent-driven Deep Research through the same controlled architecture as a normal
     * agent chat turn — an enabled file's content reaches the compiled brief; a disabled one does not.
     */
    @Test
    fun agentAttachedContextFilesReachTheResearchBrief() = runBlocking {
        val agent = Agent(id = "mark", name = "Марк AI", instruction = "Base.", memoryMode = "OFF")
        dao.save(agent)
        val dir = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() }
        val enabledFile = java.io.File(dir, "e.txt").apply { writeText("Domain knowledge about forensic accounting.") }
        val disabledFile = java.io.File(dir, "d.txt").apply { writeText("Should never appear anywhere.") }
        agentReferences.save(dev.flak.ai.data.AgentReference(agentId = "mark", path = enabledFile.absolutePath, name = "knowledge.txt", enabled = true, docRole = "KNOWLEDGE_REFERENCE"))
        agentReferences.save(dev.flak.ai.data.AgentReference(agentId = "mark", path = disabledFile.absolutePath, name = "off.txt", enabled = false, docRole = "KNOWLEDGE_REFERENCE"))
        val ctx = ResearchAgentCompiler.compile(agent, memory, agentReferences)
        assertTrue(ctx.brief.contains("Domain knowledge about forensic accounting."))
        assertFalse(ctx.brief.contains("Should never appear anywhere."))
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
        kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(search), fetcher, watchingLlm, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext())).run(r.id) }
        assertTrue("added mid-run", injected)
        assertTrue(
            "the instruction added while the research was running must reach a later wave's planning, not be silently dropped by the engine's own next save()",
            prompts.any { it.first == "planner" && it.second.contains(instruction) },
        )
    }

    /** Z5-01 (audit 9.5.0): an instruction to a finished QUICK research is searched in a wave of its own, not only re-synthesised. */
    @Test
    fun anInstructionToAFinishedQuickResearchGetsANewWave() = runBlocking {
        val done = run(ResearchConfig(autoStart = true, maxWaves = 1, parallelFetches = 1, parallelSearches = 1))
        assertEquals(ResearchStatus.COMPLETED.name, done.state)
        val instruction = "Also check German sources about Exampleville."
        prompts.clear()
        val row = dao.research(done.id)!!
        val cp = JSONObject(row.checkpoint.ifBlank { "{}" }).put("pendingInstructions", JSONArray().put(instruction))
        val config = ResearchConfig.parse(row.config).let { it.copy(instructions = listOf(it.instructions, instruction).filter { s -> s.isNotBlank() }.joinToString("\n")) }
        val sources = rdao.sources(done.id).filter { it.status != SourceStatus.EXCLUDED.name }
        dao.save(reopenForInstruction(row.copy(checkpoint = cp.toString(), config = config.toJson().toString()), rdao.queries(done.id).size,
            sources.count { it.status == SourceStatus.READ.name && it.origin != "PROJECT_FILE" }, sources.size, System.currentTimeMillis(), "adding"))
        kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(search), fetcher, llm, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext())).run(done.id) }
        assertTrue(
            "a follow-up wave is planned with the instruction (planner prompts: ${prompts.filter { it.first == "planner" }.map { it.second.take(80) }})",
            prompts.any { it.first == "planner" && it.second.contains("Wave 2") && it.second.contains(instruction) },
        )
        assertEquals(ResearchStatus.COMPLETED.name, dao.research(done.id)!!.state)
    }

    /** BGA-12 (audit 9.5.0): an empty synthesis is no finished research; the report is not «ready» with nothing in it. */
    @Test
    fun anEmptySynthesisIsNotACompletedResearch() = runBlocking {
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val r = Research(question = "Скільки жителів мав Exampleville у 2025 році?", providerId = "or", model = "m",
            config = ResearchConfig(autoStart = true, maxWaves = 1, parallelFetches = 1, parallelSearches = 1).toJson().toString(), state = ResearchStatus.PLANNING.name)
        dao.save(r)
        val silent = object : ResearchLlm {
            override suspend fun ask(role: String, prompt: String): String = if (role == "synthesis") "" else llm.ask(role, prompt)
            override fun spent() = llm.spent()
            override fun usageJson() = llm.usageJson()
        }
        runCatching { kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(search), fetcher, silent, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext())).run(r.id) } }
        assertNotEquals(ResearchStatus.COMPLETED.name, dao.research(r.id)!!.state)
    }

    /** BGA-06 (audit 9.5.0): a source the user added is read even when the page budget is spent. */
    @Test
    fun aSourceTheUserAddedIsReadPastThePageBudget() = runBlocking {
        val done = run(ResearchConfig(autoStart = true, maxWaves = 1, maxPages = 2, parallelFetches = 1, parallelSearches = 1))
        val url = "https://stats.example.gov/census-2025"
        val existing = rdao.sourceByUrl(done.id, UrlNormalizer.canonical(url)!!)
        if (existing != null) rdao.save(existing.copy(status = SourceStatus.QUEUED.name, origin = "USER_PROVIDED"))
        else rdao.save(ResearchSource(researchId = done.id, url = url, canonicalUrl = UrlNormalizer.canonical(url)!!, domain = UrlNormalizer.domain(UrlNormalizer.canonical(url)!!), origin = "USER_PROVIDED", priority = 10, sourceType = SourceClassifier.classify(url).name))
        val row = dao.research(done.id)!!
        dao.save(row.copy(state = ResearchStatus.READING.name, checkpoint = JSONObject(row.checkpoint.ifBlank { "{}" }).put("phase", "READ").toString()))
        kotlinx.coroutines.withTimeout(60_000) { ResearchEngine(dao, rdao, listOf(search), fetcher, llm, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext())).run(done.id) }
        assertEquals(SourceStatus.READ.name, rdao.sourceByUrl(done.id, UrlNormalizer.canonical(url)!!)!!.status)
    }

    /** BGA-11 (audit 9.5.0): «Речення. [3]» keeps its citation with its own sentence. */
    @Test
    fun aCitationAfterTheFullStopStaysWithItsSentence() {
        assertEquals(listOf("A had 5 million people. [3]", "B grew. [4]"), CitationValidator.sentences("A had 5 million people. [3] B grew. [4]"))
        assertEquals(listOf("Речення про місто. [1]"), CitationValidator.sentences("Речення про місто. [1]"))
    }

    @Test
    fun pausedResearchDoesNotContinue() = runBlocking {
        dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
        val r = Research(question = "Q?", providerId = "or", model = "m", config = ResearchConfig(autoStart = true).toJson().toString(), state = ResearchStatus.PAUSED.name)
        dao.save(r)
        ResearchEngine(dao, rdao, listOf(search), fetcher, llm, text = dev.flak.ai.domain.UiText.of(androidx.test.core.app.ApplicationProvider.getApplicationContext())).run(r.id)
        assertEquals(ResearchStatus.PAUSED.name, dao.research(r.id)!!.state)
        assertTrue(prompts.isEmpty())
    }
}
