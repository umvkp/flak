package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.UsageReport
import dev.flak.ai.domain.agent.AgentBudget
import dev.flak.ai.domain.agent.AgentDelegation
import dev.flak.ai.domain.agent.AgentProgress
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AGT-14: an agent run stops before its next step once it has spent its money budget, as at its step limit — plan and steps
 * kept, «Продовжити» going on from there. Before, a run was bounded only by its step count (50 by default), whatever the steps
 * cost. Every step of the scripted model calls a tool and reports its cost; the budget decides how many steps run.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentBudgetTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var runs: RunDao

    private val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** What a helper agent's one answer costs (the delegation test). */
    private var helperCost = 0.0

    private fun calculatorCall(n: Int) = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls",
        JSONArray().put(JSONObject().put("index", 0).put("id", "call_$n").put("function", JSONObject().put("name", "calculator").put("arguments", """{"expression":"$n+1"}"""))))))).toString()

    private fun delegation() = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls",
        JSONArray().put(JSONObject().put("index", 0).put("id", "call_d").put("function", JSONObject().put("name", AgentDelegation.TOOL)
            .put("arguments", """{"agent":"Helper","task":"Count."}"""))))))).toString()

    @Before fun setUp(): Unit = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (!r.path!!.endsWith("/chat/completions")) MockResponse().setResponseCode(404)
            else {
                requests += body
                when {
                    body.contains("You are agent-helper.") -> TestServer.sse(Fixtures.chunk("Helper: 42."), Fixtures.usage(100, 10, helperCost), Fixtures.finish(), "[DONE]")
                    body.contains("You are agent-lead.") && !body.contains("\"role\":\"tool\"") -> TestServer.sse(delegation(), Fixtures.usage(100, 10, 0.0001), Fixtures.finish("tool_calls"), "[DONE]")
                    body.contains("You are agent-lead.") -> TestServer.sse(Fixtures.chunk("Lead done."), Fixtures.usage(100, 10, 0.0001), Fixtures.finish(), "[DONE]")
                    // Each step of the spender calls a tool and costs $0.0006; never answers on its own.
                    else -> TestServer.sse(calculatorCall(requests.size), Fixtures.usage(100, 10, 0.0006), Fixtures.finish("tool_calls"), "[DONE]")
                }
            }
        }
        prefs.removeWithPrefix(AgentDelegation.CHAT_KEY)
        Fixtures.seedProvider(dao, prefs)
    }

    @After fun tearDown(): Unit = runBlocking { TestServer.reset(); prefs.removeWithPrefix(AgentDelegation.CHAT_KEY) }

    private suspend fun agent(key: String, budget: Double?, tools: String = "calculator", steps: Int = 10) =
        Agent(id = key, name = key.replaceFirstChar { it.uppercase() }, instruction = "You are agent-$key.", tools = tools, maxSteps = steps,
            config = JSONObject().apply { budget?.let { put(AgentBudget.CONFIG_KEY, it) } }.toString()).also { dao.save(it) }

    private suspend fun run(agent: Agent): Conversation {
        val c = Conversation.agent(agent).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Порахуй"))
        val provider = dao.providers().first().first()
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        withTimeout(60_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
        return c
    }

    private fun steps(key: String) = requests.count { it.contains("You are agent-$key.") }

    @Test fun aRunStopsBeforeTheStepAfterItsBudgetIsSpent(): Unit = runBlocking {
        val c = run(agent("spender", budget = 0.001))
        // $0.0006 after the first step, $0.0012 after the second: no third step.
        assertEquals(2, steps("spender"))
        val run = runs.latest(c.id)!!
        assertEquals(AgentBudget.STATUS, run.status)
        val reply = dao.history(c.id).last { it.role == "assistant" }
        assertEquals("Cancelled", reply.status)
        assertTrue(reply.diagnostics, reply.diagnostics.contains("0.0012") && reply.diagnostics.contains("0.0010"))
        // The work is kept for «Продовжити».
        val note = AgentProgress.continuation(run, runs.steps(run.id))!!
        assertTrue(note, note.contains("cost budget") && note.contains("calculator"))
    }

    @Test fun withoutABudgetOnlyTheStepLimitBoundsTheRun(): Unit = runBlocking {
        val c = run(agent("free", budget = null, steps = 4))
        assertEquals(4, steps("free"))
        assertEquals("STEP_LIMIT", runs.latest(c.id)!!.status)
    }

    @Test fun whatTheAgentsItDelegatedToSpentCountsToo(): Unit = runBlocking {
        helperCost = 0.002
        agent("helper", budget = null)
        val c = run(agent("lead", budget = 0.001, tools = AgentDelegation.TOOL))
        assertEquals("the helper ran once", 1, steps("helper"))
        assertEquals("the lead did not take another step after its helper spent its budget", 1, steps("lead"))
        assertEquals(AgentBudget.STATUS, runs.latest(c.id)!!.status)
    }

    @Test fun aStepsCostIsReportedElseEstimatedElseUnknown() {
        val price = UsageReport.Price(prompt = 0.000002, completion = 0.00001)
        assertEquals(0.0006, AgentBudget.cost(JSONObject(Fixtures.usage(100, 10, 0.0006)).getJSONObject("usage"), price)!!, 1e-12)
        assertEquals(100 * 0.000002 + 10 * 0.00001, AgentBudget.cost(JSONObject(Fixtures.usage(100, 10)).getJSONObject("usage"), price)!!, 1e-12)
        assertNull(AgentBudget.cost(JSONObject(Fixtures.usage(100, 10)).getJSONObject("usage"), null))
        assertEquals(0.5, AgentBudget.of(JSONObject().put(AgentBudget.CONFIG_KEY, 0.5))!!, 0.0)
        assertNull(AgentBudget.of(JSONObject().put(AgentBudget.CONFIG_KEY, 0)))
        assertNull(AgentBudget.of(JSONObject()))
    }
}
