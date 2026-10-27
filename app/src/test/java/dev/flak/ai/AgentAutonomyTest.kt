package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.OUT_OF_ROLE_META
import dev.flak.ai.domain.context.AGENT_OUT_OF_ROLE_NOTE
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
 * Agent System (docs/AGENT_SYSTEM_PLAN.md): a provider refusal in an agent's history is that model's
 * response, not the agent's rule; several reads of one step all come back in order; a dropped search
 * connection is retried once; an agent that answers with its own plan still open hears it once.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentAutonomyTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    @Volatile private var script: (Int, JSONObject) -> MockResponse = { _, _ -> TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]") }

    private fun calls(vararg c: Pair<String, String>): MockResponse {
        val list = JSONArray()
        c.forEachIndexed { i, (name, args) ->
            list.put(JSONObject().put("index", i).put("id", "call_$i").put("type", "function").put("function", JSONObject().put("name", name).put("arguments", args)))
        }
        val delta = JSONObject().put("tool_calls", list)
        val chunk = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta)))
        return TestServer.sse(chunk.toString(), Fixtures.finish("tool_calls"), "[DONE]")
    }

    private fun text(t: String) = TestServer.sse(Fixtures.chunk(t), Fixtures.finish(), "[DONE]")

    @Before fun setUp(): Unit = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8())
            if (body.toString().contains("You maintain long-term memory")) MockResponse().setBody("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{}\"}}]}")
            else { bodies += body; script(bodies.size, body) }
        }
        Fixtures.seedProvider(dao, prefs)
    }

    @After fun tearDown() { TestServer.reset() }

    private suspend fun run(agent: Agent, text: String, chat: Conversation? = null): Conversation {
        val c = chat ?: Conversation.agent(agent).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val provider = dao.providers().first().first()
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        withTimeout(60_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
        return c
    }

    private fun messages(b: JSONObject) = b.getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun aRefusalInAnAgentsHistoryIsThatModelsResponseNotTheAgentsRule(): Unit = runBlocking {
        val agent = Agent(id = "refusal", name = "Kirk", instruction = "You are Kirk.", tools = "calculator").also { dao.save(it) }
        val c = Conversation.agent(agent).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Проаналізуй витрати", created = 1))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "I can't help with that.", status = "Completed", created = 2,
            meta = JSONObject().put(OUT_OF_ROLE_META, "provider").toString()))
        run(agent, "Спробуй ще раз", c)
        val replay = messages(bodies.last()).filter { it.getString("role") == "assistant" }.joinToString { it.getString("content") }
        val notes = messages(bodies.last()).filter { it.getString("role") != "assistant" && it.getString("content").startsWith("(FlaK, the app") }.joinToString { it.getString("content") }
        assertTrue(notes, notes.contains(AGENT_OUT_OF_ROLE_NOTE))
        assertFalse("not the character's wording", notes.contains("not the character's words"))
        assertFalse("never the agent's own line", replay.contains(AGENT_OUT_OF_ROLE_NOTE))
        assertFalse("the refusal is not replayed as the agent's line", replay.contains("I can't help with that."))
    }

    @Test fun severalReadsOfOneStepAllComeBackInOrder(): Unit = runBlocking {
        val agent = Agent(id = "reads", name = "Reader", instruction = "You are Reader.", tools = "calculator,current_datetime").also { dao.save(it) }
        script = { n, _ -> if (n == 1) calls("calculator" to """{"expression":"2+2"}""", "calculator" to """{"expression":"3*3"}""", "current_datetime" to "{}") else text("Готово.") }
        val c = run(agent, "Порахуй 2+2 і 3*3 і скажи дату")
        val tools = messages(bodies[1]).filter { it.getString("role") == "tool" }
        assertEquals(listOf("call_0", "call_1", "call_2"), tools.map { it.getString("tool_call_id") })
        assertTrue(tools[0].getString("content").contains("4"))
        assertTrue(tools[1].getString("content").contains("9"))
        assertEquals("Готово.", dao.history(c.id).last { it.role == "assistant" }.text)
    }

    @Test fun aDroppedReadIsRetriedOnceAndOnlyForReads(): Unit = runBlocking {
        engine.toolRetryDelayMs = 0
        var attempts = 0
        assertEquals("ok", engine.readWithRetry("web_search") { attempts++; if (attempts == 1) throw java.io.IOException("reset") else "ok" })
        assertEquals(2, attempts)
        assertThrows(java.io.IOException::class.java) { runBlocking { engine.readWithRetry("url_reader") { throw java.io.IOException("down") } } }
        var other = 0
        assertThrows(java.io.IOException::class.java) { runBlocking { engine.readWithRetry("calculator") { other++; throw java.io.IOException("x") } } }
        assertEquals("not retried", 1, other)
        engine.toolRetryDelayMs = 800
    }

    @Test fun anAgentAnsweringWithItsPlanOpenHearsItOnce(): Unit = runBlocking {
        val agent = Agent(id = "planner", name = "Planner", instruction = "You are Planner.", tools = "calculator").also { dao.save(it) }
        script = { n, body ->
            when {
                n == 1 -> calls("update_plan" to """{"steps":[{"title":"Collect data","status":"done"},{"title":"Write the report","status":"pending"}]}""")
                body.toString().contains("Your plan still has open steps") -> text("Звіт написано.")
                else -> text("Дані зібрано.")
            }
        }
        val c = run(agent, "Збери дані й напиши звіт")
        assertEquals("one reminder, then the finished answer", 3, bodies.size)
        val note = messages(bodies[2]).last()
        assertEquals("system", note.getString("role"))
        assertTrue(note.getString("content").contains("- [ ] Write the report"))
        assertFalse("done steps are not listed as open", note.getString("content").contains("Collect data"))
        // Its answer stays in the reply: it is told to add only what the open steps bring, never the report again.
        assertTrue(note.getString("content").contains("never repeat that answer"))
        assertFalse(note.getString("content").contains("give the finished result"))
        assertEquals("the answer it gave is in the request before the note", "Дані зібрано.", messages(bodies[2]).let { it[it.size - 2] }.getString("content"))
        val answer = dao.history(c.id).last { it.role == "assistant" }.text
        assertTrue(answer, answer.contains("Дані зібрано.") && answer.contains("Звіт написано."))
    }

    @Test fun theReminderComesOnlyOncePerRun(): Unit = runBlocking {
        val agent = Agent(id = "once", name = "Once", instruction = "You are Once.", tools = "calculator").also { dao.save(it) }
        script = { n, _ -> if (n == 1) calls("update_plan" to """{"steps":[{"title":"A","status":"pending"}]}""") else text("Не можу закінчити A без даних.") }
        run(agent, "Зроби A")
        assertEquals("no second reminder", 3, bodies.size)
    }
}
