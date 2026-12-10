package dev.flak.ai.domain.research

import kotlinx.coroutines.flow.first
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.Research
import dev.flak.ai.domain.ToolCall
import dev.flak.ai.domain.ToolSpec
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.context.ModelResolver
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject

/**
 * Deep Research as agent tools. Isolation: an agent can start research only inside its own
 * conversation/project, and can read only research started from this conversation or belonging
 * to the agent's own project — never another project's or the global research list.
 */
@Singleton
class ResearchTools
@Inject
constructor(
    private val service: ResearchService,
    private val dao: LumaDao,
    private val rdao: ResearchDao,
    private val models: ModelResolver,
    private val prefs: dev.flak.ai.data.Preferences,
) {
    companion object {
        const val START = "start_research"
        const val STATUS = "check_research_status"
        const val REPORT = "read_research_report"
        val names = setOf(START, STATUS, REPORT)
    }

    fun specs(enabled: Collection<String>): List<ToolSpec> =
        buildList {
            if (START in enabled)
                add(
                    ToolSpec(
                        START,
                        "Start a multi-step Deep Research session (web search, reading sources, verified citations) that runs in the background. Returns its id; check progress with check_research_status.",
                        JSONObject("""{"type":"object","properties":{"question":{"type":"string"},"depth":{"type":"string","enum":["QUICK","STANDARD","DEEP"]},"instructions":{"type":"string"}},"required":["question"]}"""),
                    )
                )
            if (STATUS in enabled) add(ToolSpec(STATUS, "Status and progress of a research session started from this conversation or project.", JSONObject("""{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}""")))
            if (REPORT in enabled) add(ToolSpec(REPORT, "Summary, report and numbered sources of a completed research session from this conversation or project.", JSONObject("""{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}""")))
        }

    /** Whether [scope] may see research [r]. */
    fun visible(scope: ConversationScope, r: Research): Boolean =
        r.conversationId == scope.conversation.id || (r.projectId != null && r.projectId == scope.project?.id)

    /** [budgetUsd]: what is left of the calling run's money budget; a research it starts may spend at most that (BGA-13). */
    suspend fun run(call: ToolCall, scope: ConversationScope, budgetUsd: Double? = null): String {
        val a = runCatching { JSONObject(call.arguments.ifBlank { "{}" }) }.getOrElse { throw IllegalArgumentException("Tool arguments are not valid JSON") }
        return when (call.name) {
            START -> {
                val question = a.optString("question").trim()
                require(question.isNotBlank()) { "question is required" }
                val target = models.research(scope) ?: models.text(scope) ?: error("No research or text model configured")
                val depth = runCatching { ResearchDepth.valueOf(a.optString("depth", "STANDARD").uppercase()) }.getOrDefault(ResearchDepth.STANDARD)
                // The agent asked explicitly, so the plan starts without a separate approval step.
                val config = ResearchConfig.preset(depth).copy(autoStart = true, useProjectFiles = scope.project != null, instructions = a.optString("instructions").trim()).limitedBy(prefs.values.first())
                    .let { c -> budgetUsd?.let { left -> require(left > 0.0) { "The run's money budget is spent; no research was started." }
                        c.copy(maxCostUsd = if (c.maxCostUsd > 0) minOf(c.maxCostUsd, left) else left) } ?: c }
                val r = service.create(question, target.provider, target.model, config, scope.project?.id, conversationId = scope.conversation.id)
                JSONObject().put("id", r.id).put("status", ResearchStatus.of(r.state).name).put("note", "Research runs in the background; call check_research_status later.").toString()
            }
            STATUS -> {
                val r = dao.research(a.optString("id"))?.takeIf { visible(scope, it) } ?: error("Research not found in this conversation or project")
                val sources = rdao.sources(r.id)
                JSONObject()
                    .put("id", r.id)
                    .put("question", r.question)
                    .put("status", ResearchStatus.of(r.state).name)
                    .put("progress", r.progress)
                    .put("sourcesFound", sources.size)
                    .put("sourcesRead", sources.count { it.status == SourceStatus.READ.name })
                    .put("stopReason", r.stopReason)
                    .toString()
            }
            REPORT -> {
                val r = dao.research(a.optString("id"))?.takeIf { visible(scope, it) } ?: error("Research not found in this conversation or project")
                require(ResearchStatus.of(r.state) == ResearchStatus.COMPLETED) { "Research is not completed yet (status ${ResearchStatus.of(r.state).name})" }
                val sources = rdao.sources(r.id).filter { it.number > 0 }.sortedBy { it.number }
                JSONObject()
                    .put("question", r.question)
                    .put("summary", r.summary)
                    .put("report", r.report.take(24_000))
                    .put("sources", JSONArray(sources.map { JSONObject().put("n", it.number).put("title", it.title).put("url", it.canonicalUrl) }))
                    .toString()
            }
            else -> error("Unknown research tool ${call.name}")
        }
    }
}
