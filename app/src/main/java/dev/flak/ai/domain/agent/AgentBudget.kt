package dev.flak.ai.domain.agent

import dev.flak.ai.domain.UsageReport
import org.json.JSONObject

/**
 * An agent run's money budget (AGT-14, `config.budgetUsd`): a run stops before its next model step once what it spent reaches
 * it, as at its step limit — the plan and steps kept, «Продовжити» going on from there. Before, only the step count bounded a run
 * (50 by default), whatever its steps cost. What a step cost is read as Usage reads it (`UsageReport.totals`): the provider's
 * reported cost, else the catalog price's estimate; the agents it delegated to count too. A model with neither is not bounded.
 */
object AgentBudget {
    const val CONFIG_KEY = "budgetUsd"
    const val STATUS = "BUDGET_LIMIT"

    /** The budget in US dollars, or null when the agent has none. */
    fun of(config: JSONObject): Double? = config.optDouble(CONFIG_KEY).takeIf { !it.isNaN() && it > 0 }

    /** What one usage record cost (reported, else estimated); null when neither is known. */
    fun cost(usage: JSONObject, price: UsageReport.Price?): Double? {
        if (usage.length() == 0) return null
        val t = UsageReport.totals(usage, price)
        return if (t.reportedRequests == 0 && t.estimatedRequests == 0) null else t.reportedCost + t.estimatedCost
    }

    /** A dollar amount as the run's line and its notice show it. */
    fun format(usd: Double): String = if (usd < 0.01) "%.4f".format(java.util.Locale.US, usd) else "%.2f".format(java.util.Locale.US, usd)
}
