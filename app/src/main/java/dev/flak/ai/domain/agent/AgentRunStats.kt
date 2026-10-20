package dev.flak.ai.domain.agent

import dev.flak.ai.data.AgentRun
import dev.flak.ai.data.AgentRunStep
import org.json.JSONObject

/** What the agent's «Аналітика» shows for one run, from its run row and steps only. */
data class AgentRunStats(
    val run: AgentRun,
    /** Model requests (steps of the tool loop). */
    val modelSteps: Int,
    /** Distinct tools used, in first-use order (the plan tool excluded). */
    val tools: List<String>,
    val failedTools: Int,
    val durationMs: Long?,
    val tokens: Long?,
    val cost: Double?,
    val plan: List<AgentProgress.PlanStep>?,
    val delegations: Int,
    /** What the answer check said (AGT-13): «ok», the problems it named, or null when the run had none. */
    val verification: String? = null,
) {
    companion object {
        fun of(run: AgentRun, steps: List<AgentRunStep>, now: Long = System.currentTimeMillis()): AgentRunStats {
            // The answer check (AGT-13) is no tool of the agent's: it has its own line.
            val work = steps.filter { it.type != "MODEL" && it.type != AgentProgress.PLAN_STEP && it.type != AgentVerification.STEP_TYPE }
            val usage = runCatching { JSONObject(run.usage.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            fun long(vararg keys: String) = keys.firstNotNullOfOrNull { k -> usage.optLong(k, -1).takeIf { it >= 0 } }
            val tokens = long("total_tokens") ?: listOfNotNull(long("prompt_tokens", "input_tokens"), long("completion_tokens", "output_tokens")).takeIf { it.isNotEmpty() }?.sum()
            return AgentRunStats(
                run = run,
                modelSteps = steps.count { it.type == "MODEL" },
                tools = work.map { it.name }.distinct(),
                failedTools = work.count { it.status == "FAILED" },
                durationMs = when {
                    run.finished > 0 -> run.finished - run.started
                    run.status == "RUNNING" -> now - run.started
                    else -> null
                }?.coerceAtLeast(0),
                tokens = tokens,
                cost = run.cost ?: usage.optDouble("cost").takeIf { !it.isNaN() },
                plan = steps.lastOrNull { it.type == AgentProgress.PLAN_STEP && it.status == "DONE" }?.let { AgentProgress.parsePlan(it.input).getOrNull() },
                delegations = steps.count { it.type == AgentDelegation.STEP_TYPE },
                verification = steps.lastOrNull { it.type == AgentVerification.STEP_TYPE && it.status == "DONE" }?.output,
            )
        }
    }
}
