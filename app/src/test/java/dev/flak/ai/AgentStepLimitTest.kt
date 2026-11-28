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
 * An agent's run stops at its configured step limit, says so, and the next run in the chat continues
 * from the plan and the tool steps already done (the history carries no tool results).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentStepLimitTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var runs: RunDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val chat = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    private val script = java.util.concurrent.ConcurrentLinkedQueue<String>()

    private fun toolCall(name: String, arguments: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", "call_${chat.size}").put("function", JSONObject().put("name", name).put("arguments", arguments))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8())
            chat += body
            when (val next = script.poll()) {
                "plan" -> toolCall(AgentProgress.PLAN_TOOL, """{"steps":[{"title":"Add the numbers","status":"in_progress"},{"title":"Report","status":"pending"}]}""")
                "calc" -> toolCall("calculator", """{"expression":"21*2"}""")
                else -> TestServer.sse(Fixtures.chunk(next ?: "Готово."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun system(body: JSONObject): String {
        val m = body.getJSONArray("messages")
        return (0 until m.length()).map { m.getJSONObject(it) }.filter { it.optString("role") == "system" }.joinToString("\n") { it.optString("content") }
    }

    @Test
    fun aRunStoppedAtTheLimitIsContinuedFromItsPlanAndSteps() {
        val agent = Agent(id = "counter", name = "Counter", instruction = "Count.", tools = "calculator", maxSteps = 2)
        runBlocking { dao.save(agent) }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }

        script.addAll(listOf("plan", "calc"))
        val stopped = send(c, "Порахуй 21*2 і звітуй")
        assertEquals("exactly the configured steps", 2, chat.size)
        assertEquals(GenerationState.Cancelled.name, stopped.status)
        assertTrue(stopped.diagnostics, stopped.diagnostics.contains("step limit (2)"))
        val first = runBlocking { runs.latest(c.id) }!!
        assertEquals("STEP_LIMIT", first.status)
        assertEquals(listOf(AgentProgress.PLAN_TOOL, "calculator"), runBlocking { runs.steps(first.id) }.filter { it.type != "MODEL" }.map { it.name })
        assertTrue("both steps were offered the plan tool", chat.all { b -> b.optJSONArray("tools")?.toString()?.contains(AgentProgress.PLAN_TOOL) == true })
        assertFalse(system(chat[0]).contains("stopped at its step limit"))

        script.add("42. Готово.")
        val resumed = send(c, "Продовж")
        val note = system(chat.last())
        assertTrue(note, note.contains("stopped at its step limit"))
        assertTrue(note, note.contains("- [~] Add the numbers") && note.contains("- [ ] Report"))
        assertTrue(note, note.contains("calculator {\"expression\":\"21*2\"} → 42"))
        assertEquals(GenerationState.Completed.name, resumed.status)
        assertEquals("COMPLETED", runBlocking { runs.latest(c.id) }!!.status)

        send(c, "Дякую")
        assertFalse("a completed run is not carried on", system(chat.last()).contains("stopped at its step limit"))
    }

    /** `/clear` after a run stopped at the limit: its plan and tool outputs are before the divider and are not sent again. */
    @Test
    fun aClearAfterTheStoppedRunDropsItsContinuation() {
        val agent = Agent(id = "counter-clear", name = "Counter", instruction = "Count.", tools = "calculator", maxSteps = 2)
        runBlocking { dao.save(agent) }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        script.addAll(listOf("plan", "calc"))
        send(c, "Порахуй 21*2 і звітуй")
        assertEquals("STEP_LIMIT", runBlocking { runs.latest(c.id) }!!.status)
        runBlocking { dao.save(Message(conversationId = c.id, role = Message.CONTEXT_RESET, text = "Контекст очищено")) }

        script.add("Нова тема.")
        send(c, "Продовж")
        val body = chat.last().toString()
        assertFalse(system(chat.last()), system(chat.last()).contains("stopped at its step limit"))
        assertFalse("no tool output from before /clear", body.contains("21*2"))
    }
}
