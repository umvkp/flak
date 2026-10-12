package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.GenerationState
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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Model switching and resuming in a long agent run (Agent System audit, 2026-10-12):
 * - the fallback model took over only at the first step: a 502 at step 12 ended the run, though a fallback was set;
 * - the fallback got only the selection's tools: research, delegation and device tools were gone;
 * - a run ended by a provider failure was never continued, so «Продовжити» and «Повторити» paid for every search
 *   and page again.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentModelSwitchTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var runs: RunDao

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    /** What the first model answers, request by request; the fallback always finishes. */
    private val primary = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun toolCall(name: String, arguments: String): MockResponse {
        fun chunk(delta: JSONObject) = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta))).toString()
        // A model that signs its reasoning (OpenRouter reasoning_details) before the call.
        val reasoning = JSONObject().put("reasoning_details", JSONArray().put(JSONObject().put("type", "reasoning.encrypted").put("data", "PRIMARY_SIGNED_REASONING").put("index", 0)))
        val call = JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", "call_${bodies.size}")
            .put("function", JSONObject().put("name", name).put("arguments", arguments))))
        return TestServer.sse(chunk(reasoning), chunk(call), Fixtures.finish("tool_calls"), "[DONE]")
    }

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val text = r.body.clone().readUtf8()
            if (!r.path!!.endsWith("/chat/completions")) MockResponse().setResponseCode(404)
            else {
                val body = JSONObject(text)
                if (body.optBoolean("stream")) bodies += body
                when {
                    !body.optBoolean("stream") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                    body.optString("model") == FALLBACK -> TestServer.sse(Fixtures.chunk("FALLBACK_FINISHED"), Fixtures.finish(), "[DONE]")
                    else -> when (primary.poll()) {
                        "calc" -> toolCall("calculator", """{"expression":"21*2"}""")
                        "502" -> MockResponse().setResponseCode(502).setBody("""{"error":{"code":502,"message":"upstream overloaded"}}""")
                        else -> TestServer.sse(Fixtures.chunk("PRIMARY_FINISHED"), Fixtures.finish(), "[DONE]")
                    }
                }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun agentChat(id: String, tools: String = "calculator", fallback: String = "or|$FALLBACK"): Conversation = runBlocking {
        val agent = Agent(id = id, name = "Аналітик", instruction = "Аналізуй.", tools = tools, fallbackModel = fallback)
        dao.save(agent)
        Conversation.agent(agent).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String? = null, regenerate: Boolean = false): Message = runBlocking {
        if (text != null) dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), regenerate)!!.join(); engine.background.first { it == 0 } }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun system(body: JSONObject) = body.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }
        .filter { it.optString("role") == "system" }.joinToString("\n") { it.optString("content") }

    @Test fun aFailureAtALaterStepIsContinuedByTheFallbackWithTheRunsSteps() {
        val c = agentChat("later")
        primary.addAll(listOf("calc", "502"))
        val answer = send(c, "Порахуй 21*2 і поясни")
        assertEquals(answer.diagnostics, GenerationState.Completed.name, answer.status)
        assertEquals("FALLBACK_FINISHED", answer.text)
        val switched = bodies.last()
        assertEquals(FALLBACK, switched.getString("model"))
        val wire = switched.getJSONArray("messages").toString()
        assertTrue("the run's tool call and its result travel on: $wire", wire.contains("21*2") && wire.contains("\"role\":\"tool\"") && wire.contains("42"))
        assertFalse("the first model's reasoning stays with it", wire.contains("PRIMARY_SIGNED_REASONING"))
        assertTrue("its tools too", switched.getJSONArray("tools").toString().contains("calculator"))
        val run = runBlocking { runs.latest(c.id) }!!
        assertEquals("COMPLETED", run.status)
        assertEquals(FALLBACK, run.model)
    }

    @Test fun theFallbackIsOfferedEveryToolOfTheAgent() {
        val c = agentChat("tools", tools = "calculator,start_research,${dev.flak.ai.domain.agent.AgentDelegation.TOOL}")
        runBlocking { dao.save(Agent(id = "helper", name = "Помічник", instruction = "Допомагай.")) }
        primary.add("502")
        send(c, "Досліди тему")
        val first = bodies.first().getJSONArray("tools").toString()
        val switched = bodies.last().getJSONArray("tools").toString()
        assertEquals(FALLBACK, bodies.last().getString("model"))
        for (tool in listOf("calculator", "start_research", dev.flak.ai.domain.agent.AgentDelegation.TOOL, AgentProgress.PLAN_TOOL)) {
            assertTrue("$tool offered to the first model", first.contains("\"$tool\""))
            assertTrue("$tool still offered to the fallback: $switched", switched.contains("\"$tool\""))
        }
    }

    @Test fun aRunEndedByAProviderFailureIsContinuedAndRetriedWithItsWork() {
        // No fallback: the failure ends the run after its first tool step.
        val c = agentChat("failed", fallback = "")
        primary.addAll(listOf("calc", "502"))
        val failed = send(c, "Порахуй 21*2 і поясни")
        assertEquals(GenerationState.Failed.name, failed.status)
        assertEquals("FAILED", runBlocking { runs.latest(c.id) }!!.status)

        // «Повторити»: the failed answer goes, the user's turn stays; the new run gets what the failed one found.
        runBlocking { dao.delete(failed) }
        primary.add("finish")
        send(c, regenerate = true)
        val retried = system(bodies.last())
        assertTrue(retried, retried.contains("ended with a provider or network error") && retried.contains("calculator {\"expression\":\"21*2\"} → 42"))
        assertTrue(retried.contains("If the user's latest message continues that task"))

        // A completed run is never carried on.
        primary.add("finish")
        send(c, "Дякую")
        assertFalse(system(bodies.last()).contains("Your previous run"))
    }

    @Test fun aRetryAfterAStepLimitStillStartsOver() {
        val c = agentChat("limit", fallback = "")
        runBlocking { dao.save(dao.agents().first().first { it.id == "limit" }.copy(maxSteps = 1)) }
        primary.add("calc")
        val stopped = send(c, "Порахуй 21*2")
        assertEquals("STEP_LIMIT", runBlocking { runs.latest(c.id) }!!.status)
        // In the app's language, not a hardcoded English line.
        assertTrue(stopped.diagnostics, stopped.diagnostics.contains("(1)"))
        runBlocking { dao.delete(stopped) }
        primary.add("finish")
        send(c, regenerate = true)
        assertFalse("Retry redoes a stopped answer", system(bodies.last()).contains("Your previous run"))
    }

    private companion object { const val FALLBACK = "deepseek/deepseek-v4.1-flash" }
}
