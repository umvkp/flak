package dev.flak.ai

import dev.flak.ai.data.AgentRun
import dev.flak.ai.data.AgentRunStep
import dev.flak.ai.domain.agent.AgentProgress
import org.junit.Assert.*
import org.junit.Test

class AgentProgressTest {
    private val plan = """{"steps":[{"title":"Find the sources","status":"done"},{"title":"Compare prices","status":"in_progress"},{"title":"Write the table","status":"pending"}]}"""

    private fun run(status: String) = AgentRun(id = "r", agentId = "a", conversationId = "c", messageId = "m", status = status)

    @Test fun aValidPlanIsSavedAndCounted() {
        assertEquals("Plan saved: 1 of 3 steps done.", AgentProgress.planResult(plan))
        assertEquals("- [x] Find the sources\n- [~] Compare prices\n- [ ] Write the table", AgentProgress.render(AgentProgress.parsePlan(plan).getOrThrow()))
    }

    @Test fun anInvalidPlanIsAToolFailure() {
        assertTrue(AgentProgress.planResult("""{"steps":[]}""").startsWith("Tool failed"))
        assertTrue(AgentProgress.planResult("""{"steps":[{"title":"x","status":"later"}]}""").startsWith("Tool failed"))
        assertTrue(AgentProgress.planResult("""{"steps":[{"title":" ","status":"done"}]}""").startsWith("Tool failed"))
        assertTrue(AgentProgress.planResult("not json").startsWith("Tool failed"))
        val tooMany = (1..AgentProgress.MAX_PLAN_STEPS + 1).joinToString(",", "{\"steps\":[", "]}") { """{"title":"s$it","status":"pending"}""" }
        assertTrue(AgentProgress.planResult(tooMany).startsWith("Tool failed"))
    }

    @Test fun onlyAnUnfinishedRunWithWorkIsContinued() {
        val steps = listOf(AgentRunStep(runId = "r", type = "TOOL", name = "calculator", status = "DONE", input = """{"expression":"2+2"}""", output = "4"))
        assertNull(AgentProgress.continuation(run("COMPLETED"), steps))
        assertNull(AgentProgress.continuation(run("RUNNING"), steps))
        // A provider failure or a Stop mid-run: its work is carried, and the user's new message decides.
        for (status in listOf("FAILED", "CANCELLED")) {
            val note = AgentProgress.continuation(run(status), steps)!!
            assertTrue(note, note.contains("If the user's latest message continues that task") && note.contains("calculator"))
        }
        assertTrue(AgentProgress.continuation(run("FAILED"), steps)!!.contains("provider or network error"))
        assertNull("nothing was done", AgentProgress.continuation(run("FAILED"), listOf(AgentRunStep(runId = "r", type = "MODEL", name = "m", status = "FAILED"))))
        assertNull(AgentProgress.continuation(null, steps))
        assertNull("nothing was done", AgentProgress.continuation(run("STEP_LIMIT"), listOf(AgentRunStep(runId = "r", type = "MODEL", name = "m", status = "DONE"))))
        assertNotNull(AgentProgress.continuation(run("STEP_LIMIT"), steps))
    }

    @Test fun theContinuationCarriesTheLatestPlanAndTheToolSteps() {
        val steps = listOf(
            AgentRunStep(runId = "r", type = "MODEL", name = "m", status = "DONE", output = "1 call"),
            AgentRunStep(runId = "r", type = AgentProgress.PLAN_STEP, name = AgentProgress.PLAN_TOOL, status = "DONE", input = """{"steps":[{"title":"Old","status":"pending"}]}"""),
            AgentRunStep(runId = "r", type = "SEARCH", name = "web_search", status = "DONE", input = """{"query":"flights"}""", output = "[3 results]"),
            AgentRunStep(runId = "r", type = AgentProgress.PLAN_STEP, name = AgentProgress.PLAN_TOOL, status = "DONE", input = plan),
            AgentRunStep(runId = "r", type = "HTTP", name = "http_request", status = "FAILED", input = """{"path":"/x"}""", output = "Tool failed: 500"),
        )
        val note = AgentProgress.continuation(run("STEP_LIMIT"), steps)!!
        assertTrue(note, note.contains("- [x] Find the sources") && note.contains("- [~] Compare prices"))
        assertFalse("only the latest plan", note.contains("Old"))
        assertTrue(note, note.contains("1. web_search {\"query\":\"flights\"} → [3 results]"))
        assertTrue(note, note.contains("2. http_request {\"path\":\"/x\"} → FAILED: Tool failed: 500"))
        assertFalse("model steps are not tool work", note.contains("1 call"))
    }

    @Test fun aLongRunCarriesItsLatestSteps() {
        val steps = (1..30).map { AgentRunStep(runId = "r", type = "TOOL", name = "calculator", status = "DONE", input = "{\"expression\":\"$it\"}", output = "R$it") }
        val note = AgentProgress.continuation(run("STEP_LIMIT"), steps)!!
        assertTrue(note.contains("(30, latest ${AgentProgress.MAX_CARRIED_STEPS} shown)"))
        assertTrue(note.contains("→ R30") && note.contains("→ R11"))
        assertFalse(note.contains("→ R10\n"))
    }
}
