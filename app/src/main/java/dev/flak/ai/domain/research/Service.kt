package dev.flak.ai.domain.research

import android.content.Context
import androidx.room.withTransaction
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.dialect
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real model calls for research roles, with optional per-role models, an explicit fallback model
 * (never silent: the model used per step is recorded) and usage accounting per role.
 */
class ProviderResearchLlm(
    private val dao: LumaDao,
    private val client: ProviderClient,
    private val research: Research,
    private val config: ResearchConfig,
    private val text: dev.flak.ai.domain.UiText,
) : ResearchLlm {
    private val usage = runCatching { JSONObject(research.usage.ifBlank { "{}" }) }.getOrDefault(JSONObject())

    override fun spent(): Pair<Int, Double> {
        var tokens = 0
        var cost = 0.0
        usage.keys().forEach { k -> usage.optJSONObject(k)?.let { tokens += it.optInt("tokens"); cost += it.optDouble("cost", 0.0) } }
        return tokens to cost
    }

    override fun usageJson(): JSONObject = JSONObject(usage.toString())

    private suspend fun target(ref: String): Pair<ProviderEntity, ModelEntity>? {
        if (ref.isBlank()) return null
        val provider = dao.provider(ref.substringBefore('|')) ?: return null
        val model = dao.catalog(provider.id).find { it.id == ref.substringAfter('|') } ?: return null
        return provider to model
    }

    override suspend fun ask(role: String, prompt: String): String {
        if (role != "synthesis") {
            val (tokens, cost) = spent()
            if (config.maxTokens > 0 && tokens >= config.maxTokens) throw BudgetReached(text.t(dev.flak.ai.R.string.rs_p_budget_tokens, config.maxTokens))
            if (config.maxCostUsd > 0 && cost >= config.maxCostUsd) throw BudgetReached(text.t(dev.flak.ai.R.string.rs_p_budget_cost, config.maxCostUsd.toString()))
        }
        val roleRef = when (role) { "planner" -> config.plannerModel; "reader" -> config.readerModel; "synthesis" -> config.synthesisModel; else -> "" }
        val primary = target(roleRef) ?: (dao.provider(research.providerId) ?: error(text.t(dev.flak.ai.R.string.rs_p_provider_deleted))).let { p -> p to (dao.catalog(p.id).find { it.id == research.model } ?: ModelEntity(p.id, research.model, research.model, "{}", false)) }
        return try {
            call(role, primary.first, primary.second, prompt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val fallback = target(config.fallbackModel) ?: throw e
            val kind = e.normalized().kind
            if (kind !in setOf(ErrorKind.RateLimited, ErrorKind.ServerError, ErrorKind.NetworkError, ErrorKind.Timeout, ErrorKind.ProviderError)) throw e
            call(role, fallback.first, fallback.second, prompt, fallbackFrom = primary.second.id)
        }
    }

    private suspend fun call(role: String, provider: ProviderEntity, model: ModelEntity, prompt: String, fallbackFrom: String? = null): String {
        val out = StringBuilder()
        val u = JSONObject()
        val started = System.currentTimeMillis()
        val info = ModelInfo.parse(model.raw, model.image)
        client.chat(provider, ChatRequest(model.id, turnsJson(listOf(Turn("user", prompt)), dialect(provider) == Dialect.ANTHROPIC), info = info, stream = false)).collect { e ->
            when (e) {
                is StreamEvent.Text -> out.append(e.value)
                is StreamEvent.Usage -> runCatching { JSONObject(e.raw) }.getOrNull()?.let { UsageMath.mergeStep(u, it) }
                else -> Unit
            }
        }
        val tokens = u.optInt("total_tokens", u.optInt("input_tokens") + u.optInt("output_tokens")).takeIf { it > 0 } ?: ((prompt.length + out.length) / 3)
        val entry = usage.optJSONObject(role) ?: JSONObject()
        entry.put("tokens", entry.optInt("tokens") + tokens).put("calls", entry.optInt("calls") + 1).put("model", model.id)
        val totals = UsageReport.totals(u, UsageReport.Price.of(model.raw))
        val stepCost = totals.reportedCost + totals.estimatedCost
        if (stepCost > 0.0 || totals.reportedRequests > 0) {
            entry.put("cost", entry.optDouble("cost", 0.0) + stepCost)
        }
        if (fallbackFrom != null) entry.put("fallbackFrom", fallbackFrom)
        usage.put(role, entry)
        dao.save(Usage(conversationId = research.id, provider = provider.name, model = model.id, raw = u.toString(), latencyMs = System.currentTimeMillis() - started, projectId = research.projectId, kind = "research"))
        return out.toString()
    }
}

/**
 * Z5-01 (audit 9.5.0): an instruction to a finished research gets one more wave with limits of its own. It went to GAPS
 * with the limits the research had already reached, so only a new synthesis ran: the user paid for a rewritten report
 * without a single new source. The waves, queries, pages and sources limits grow by what one wave needs, the
 * no-new-evidence streak and the runtime clock restart; the cost and token limits stay the user's.
 */
fun reopenForInstruction(r: Research, queries: Int, pagesRead: Int, sources: Int, now: Long, progress: String): Research {
    val cp = JSONObject(r.checkpoint.ifBlank { "{}" })
    val config = ResearchConfig.parse(r.config)
    val wave = cp.optInt("wave", 1)
    fun grow(limit: Int, used: Int, extra: Int) = if (limit > 0) maxOf(limit, used + extra) else limit
    val reopened = config.copy(
        autoStart = true,
        maxWaves = grow(config.maxWaves, wave, 1),
        maxQueries = grow(config.maxQueries, queries, config.queriesPerTask.coerceAtLeast(1) * INSTRUCTION_TASKS),
        maxPages = grow(config.maxPages, pagesRead, INSTRUCTION_PAGES),
        maxSources = grow(config.maxSources, sources, INSTRUCTION_PAGES),
    )
    cp.put("phase", "GAPS").put("gains", JSONArray()).put("startedAt", now)
    return r.copy(checkpoint = cp.toString(), config = reopened.toJson().toString(), state = ResearchStatus.VERIFYING.name, progress = progress)
}

/** What one instruction's wave may use: queries for this many tasks, and this many new pages and sources. */
const val INSTRUCTION_TASKS = 3
const val INSTRUCTION_PAGES = 8

/** All user operations on research sessions. State lives in Room; the worker runs the engine. */
@Singleton
class ResearchService
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val dao: LumaDao,
    private val rdao: ResearchDao,
    private val client: ProviderClient,
    private val prefs: Preferences,
    private val credentials: Credentials,
    private val retriever: Retriever,
    private val memory: MemoryDao,
    private val agentReferences: AgentReferenceDao,
) {
    private val text = dev.flak.ai.domain.UiText.of(context)

    // A failure here must never take app startup down; it is logged instead.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> dev.flak.ai.domain.background.JobLog.error("RESEARCH_RECONCILE_FAILURE", error = e) })

    init {
        scope.launch { reconcileInterrupted() }
    }

    /**
     * A Research row can be left in an "active" state ([ResearchStatus.active]) by a process that no
     * longer exists: WorkManager itself is the only real source of truth for whether anything is
     * still executing it, so each such row is checked against it directly (no boot-time heuristic).
     * Genuinely re-scheduled WorkManager work (the normal, correct way this survives process death)
     * is left untouched; a row nobody is executing any more becomes PAUSED — same terminal-ish state
     * a graceful stop already leaves it in — with its collected plan/sources/claims intact and no
     * automatic resume (the user presses "Продовжити").
     */
    suspend fun reconcileInterrupted() {
        val workManager = WorkManager.getInstance(context)
        for (r in dao.activeResearch()) {
            val infos = runCatching { workManager.getWorkInfosForUniqueWork("research-${r.id}").get() }.getOrDefault(emptyList())
            val alive = infos.any { !it.state.isFinished }
            if (!alive) dao.save(r.copy(state = ResearchStatus.PAUSED.name, progress = text.t(dev.flak.ai.R.string.rs_p_interrupted_restart, text.t(dev.flak.ai.R.string.research_continue))))
        }
    }

    /** Engine with real providers; tests build [ResearchEngine] with fakes instead. */
    suspend fun engine(r: Research): ResearchEngine {
        val config = ResearchConfig.parse(r.config)
        val providers =
            buildList {
                if (config.useWeb) add(WebSearchProvider(prefs, credentials))
                // Project files only for this research's own project (isolation).
                if (config.useProjectFiles && r.projectId != null) {
                    val base = ProjectFilesProvider(dao, retriever, r.projectId)
                    val projectId = r.projectId
                    add(object : ResearchSearchProvider {
                        override val name = base.name
                        override suspend fun search(query: String, limit: Int): List<SearchHit> =
                            kotlinx.coroutines.withContext(CallCost(projectId, "", CallCost.EMBEDDING)) {
                                base.search(query, limit)
                            }
                    })
                }
            }
        // A deleted agent (or none picked) is Standard Deep Research — never a hard failure.
        val agentContext = r.agentId?.let { id -> dao.agent(id) }?.let { ResearchAgentCompiler.compile(it, memory, agentReferences) }
        return ResearchEngine(dao, rdao, providers, HttpDocumentFetcher(context), ProviderResearchLlm(dao, client, r, config, text), agentContext = agentContext, text = text)
    }

    suspend fun create(question: String, provider: ProviderEntity, model: ModelEntity, config: ResearchConfig, projectId: String?, conversationId: String? = null, parentId: String? = null, agentId: String? = null): Research {
        val r = Research(question = question, providerId = provider.id, model = model.id, projectId = projectId, conversationId = conversationId, parentId = parentId, config = config.toJson().toString(), state = ResearchStatus.PLANNING.name, progress = text.t(dev.flak.ai.R.string.rs_p_planning), agentId = agentId)
        dao.save(r)
        ResearchScheduler.enqueue(context, r.id)
        return r
    }

    /** User approved (possibly edited) plan. */
    suspend fun start(id: String, plan: ResearchPlan? = null) {
        val r = dao.research(id) ?: return
        val cp = JSONObject(r.checkpoint.ifBlank { "{}" }).put("phase", "QUERIES").put("wave", 1)
        dao.save(r.copy(state = ResearchStatus.SEARCHING.name, plan = plan?.toJson()?.toString(2) ?: r.plan, checkpoint = cp.toString(), config = ResearchConfig.parse(r.config).copy(autoStart = true).toJson().toString(), progress = text.t(dev.flak.ai.R.string.rs_p_starting_search)))
        ResearchScheduler.enqueue(context, id)
    }

    suspend fun pause(id: String) {
        dao.research(id)?.let { dao.save(it.copy(state = ResearchStatus.PAUSED.name, progress = text.t(dev.flak.ai.R.string.rs_p_paused))) }
        ResearchScheduler.cancel(context, id)
    }

    suspend fun cancel(id: String) {
        dao.research(id)?.let { dao.save(it.copy(state = ResearchStatus.CANCELLED.name, progress = text.t(dev.flak.ai.R.string.rs_p_cancelled))) }
        ResearchScheduler.cancel(context, id)
    }

    /** Resume from collected data (after pause, cancel, failure or process death). */
    suspend fun resume(id: String) {
        val r = dao.research(id) ?: return
        val phase = runCatching { JSONObject(r.checkpoint.ifBlank { "{}" }).optString("phase") }.getOrDefault("")
        val status =
            when {
                r.plan.isBlank() || ResearchPlan.parse(r.plan) == null -> ResearchStatus.PLANNING
                phase == "READ" -> ResearchStatus.READING
                phase == "ANALYZE" -> ResearchStatus.ANALYZING
                phase == "GAPS" -> ResearchStatus.VERIFYING
                phase == "SYNTH" -> ResearchStatus.SYNTHESIZING
                phase == "VALIDATE" -> ResearchStatus.VALIDATING
                else -> ResearchStatus.SEARCHING
            }
        dao.save(r.copy(state = status.name, config = ResearchConfig.parse(r.config).copy(autoStart = true).toJson().toString(), progress = text.t(dev.flak.ai.R.string.rs_p_resuming)))
        ResearchScheduler.enqueue(context, id)
    }

    /** "Also check German sources": becomes a new research task, not a restart. */
    suspend fun addInstruction(id: String, instruction: String) {
        val r = dao.research(id) ?: return
        val cp = JSONObject(r.checkpoint.ifBlank { "{}" })
        val pending = cp.optJSONArray("pendingInstructions") ?: JSONArray()
        pending.put(instruction.trim())
        cp.put("pendingInstructions", pending)
        val config = ResearchConfig.parse(r.config)
        val merged = config.copy(instructions = listOf(config.instructions, instruction.trim()).filter { it.isNotBlank() }.joinToString("\n"))
        val status = ResearchStatus.of(r.state)
        if (status == ResearchStatus.COMPLETED || status == ResearchStatus.CANCELLED || status == ResearchStatus.FAILED) {
            val sources = rdao.sources(id).filter { it.status != SourceStatus.EXCLUDED.name }
            val pagesRead = sources.count { it.status == SourceStatus.READ.name && it.origin != "PROJECT_FILE" }
            dao.save(reopenForInstruction(r.copy(checkpoint = cp.toString(), config = merged.toJson().toString()), rdao.queries(id).size, pagesRead, sources.size, System.currentTimeMillis(), text.t(dev.flak.ai.R.string.rs_p_adding_task, instruction)))
            ResearchScheduler.enqueue(context, id)
        } else dao.save(r.copy(checkpoint = cp.toString(), config = merged.toJson().toString()))
    }

    /** "Make sure to use this source": USER_PROVIDED, analysed like any other source. */
    suspend fun addSource(id: String, url: String): Boolean {
        val r = dao.research(id) ?: return false
        val canonical = UrlNormalizer.canonical(url) ?: return false
        if (rdao.sourceByUrl(id, canonical) != null) return false
        rdao.save(ResearchSource(researchId = id, url = url.trim(), canonicalUrl = canonical, domain = UrlNormalizer.domain(canonical), origin = "USER_PROVIDED", priority = 10, sourceType = SourceClassifier.classify(canonical).name))
        if (ResearchStatus.of(r.state) == ResearchStatus.COMPLETED) {
            val cp = JSONObject(r.checkpoint.ifBlank { "{}" }).put("phase", "READ")
            dao.save(r.copy(checkpoint = cp.toString(), state = ResearchStatus.READING.name, progress = text.t(dev.flak.ai.R.string.rs_p_reading_added)))
            ResearchScheduler.enqueue(context, id)
        }
        return true
    }

    suspend fun excludeSource(sourceId: String) {
        rdao.source(sourceId)?.let { rdao.save(it.copy(status = SourceStatus.EXCLUDED.name, number = 0)) }
    }

    suspend fun excludeDomain(researchId: String, domain: String) {
        val r = dao.research(researchId) ?: return
        val config = ResearchConfig.parse(r.config)
        dao.save(r.copy(config = config.copy(excludedDomains = (config.excludedDomains + domain).distinct()).toJson().toString()))
        rdao.sources(researchId).filter { it.domain == domain || it.domain.endsWith(".$domain") }.forEach { rdao.save(it.copy(status = SourceStatus.EXCLUDED.name, number = 0)) }
    }

    /** Child session that reuses already read sources and their text (no refetch). */
    suspend fun followUp(parentId: String, question: String): Research? {
        val parent = dao.research(parentId) ?: return null
        val provider = dao.provider(parent.providerId) ?: return null
        val model = dao.catalog(provider.id).find { it.id == parent.model } ?: ModelEntity(provider.id, parent.model, parent.model, "{}", false)
        val child = Research(question = question, providerId = provider.id, model = model.id, projectId = parent.projectId, conversationId = parent.conversationId, parentId = parent.id, config = parent.config, state = ResearchStatus.PLANNING.name, progress = text.t(dev.flak.ai.R.string.rs_p_planning_deeper), agentId = parent.agentId)
        database.withTransaction {
            dao.save(child)
            rdao.sources(parentId).filter { it.status == SourceStatus.READ.name }.forEach { s ->
                val copy = s.copy(id = uid(), researchId = child.id, number = 0, discoveredBy = null, citedBy = null, lineageId = null, priority = s.priority)
                rdao.save(copy)
                rdao.insertChunks(rdao.chunks(s.id).map { it.copy(id = uid(), researchId = child.id, sourceId = copy.id) })
            }
        }
        ResearchScheduler.enqueue(context, child.id)
        return child
    }

    suspend fun delete(id: String) {
        ResearchScheduler.cancel(context, id)
        dao.research(id)?.let { dao.delete(it) } // children cascade
    }

    fun markdown(r: Research, sources: List<ResearchSource>): String =
        buildString {
            append("# ").append(r.question).append("\n\n")
            if (r.summary.isNotBlank()) append("## ").append(text.t(dev.flak.ai.R.string.rs_export_summary)).append("\n\n").append(r.summary).append("\n\n")
            append(r.report).append("\n\n## ").append(text.t(dev.flak.ai.R.string.rs_export_sources)).append("\n\n")
            sources.filter { it.number > 0 }.sortedBy { it.number }.forEach { s ->
                append("[${s.number}] ${s.title.ifBlank { s.domain }} — ${s.canonicalUrl}")
                s.publishedAt?.let { append(" (").append(java.time.Instant.ofEpochMilli(it).toString().take(10)).append(')') }
                append(" · ").append(text.t(dev.flak.ai.R.string.rs_export_retrieved, java.time.Instant.ofEpochMilli(s.retrievedAt).toString().take(10))).append('\n')
            }
        }

    /** Structured archive: plan, queries, sources, claims, evidence, report. No secrets. */
    suspend fun json(id: String): String {
        val r = dao.research(id) ?: return "{}"
        fun <T> arr(items: List<T>, f: (T) -> JSONObject) = JSONArray(items.map(f))
        return JSONObject()
            .put("format", "FlaK research").put("version", 1)
            .put("question", r.question).put("status", r.state).put("model", r.model).put("config", JSONObject(r.config.ifBlank { "{}" }))
            .put("plan", runCatching { JSONObject(r.plan) }.getOrDefault(JSONObject()))
            .put("queries", arr(rdao.queries(id)) { JSONObject().put("wave", it.wave).put("query", it.query).put("purpose", it.purpose).put("status", it.status).put("results", it.resultCount) })
            .put("sources", arr(rdao.sources(id)) { JSONObject().put("id", it.id).put("number", it.number).put("url", it.canonicalUrl).put("title", it.title).put("type", it.sourceType).put("status", it.status).put("publishedAt", it.publishedAt ?: JSONObject.NULL).put("retrievedAt", it.retrievedAt).put("lineage", it.lineageId ?: JSONObject.NULL).put("citedBy", it.citedBy ?: JSONObject.NULL) })
            .put("claims", arr(rdao.claims(id)) { JSONObject().put("id", it.id).put("statement", it.statement).put("status", it.status).put("subQuestion", it.subQuestion) })
            .put("evidence", arr(rdao.evidence(id)) { JSONObject().put("claimId", it.claimId).put("sourceId", it.sourceId).put("stance", it.stance).put("passage", it.passage).put("page", it.page ?: JSONObject.NULL) })
            .put("contradictions", arr(rdao.contradictions(id)) { JSONObject().put("claimId", it.claimId).put("a", it.sourceA).put("b", it.sourceB).put("resolution", it.resolution) })
            .put("summary", r.summary).put("report", r.report).put("usage", JSONObject(r.usage.ifBlank { "{}" }))
            .toString(2)
    }

    /** Saves the report as a derived project document that references the session. */
    suspend fun addToProject(id: String): Boolean {
        val r = dao.research(id) ?: return false
        val projectId = r.projectId ?: return false
        val text = markdown(r, rdao.sources(id))
        Chunker.chunk(listOf(Page(null, text)), 3800, 300).forEachIndexed { i, (_, chunk) ->
            dao.saveDocument(Document(projectId = projectId, name = "Research: ${r.question.take(60)}" + if (i > 0) " · ${i + 1}" else "", text = chunk, source = "research:$id", chunk = i))
        }
        return true
    }
}
