package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
 * The two scenarios of the old device `ChatEngineTest`, which built the engine by hand with a constructor that no longer exists
 * and so had not compiled since 2026-10 (audit 8.2.0): a message of only an image reaches the provider as an image part, and an
 * agent runs its tool, sends the result back and keeps its final answer and the tool's row.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ChatEngineScenariosTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8().ifBlank { "{}" })
            if (!body.optBoolean("stream")) TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
            else {
                bodies += body
                val messages = body.getJSONArray("messages")
                val last = messages.getJSONObject(messages.length() - 1)
                when {
                    last.optString("role") == "tool" -> TestServer.sse(Fixtures.chunk("Результат: 5"), Fixtures.finish(), "[DONE]")
                    body.has("tools") && last.optString("content").contains("2 + 3") -> TestServer.sse(
                        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                            JSONObject().put("index", 0).put("id", "calc").put("function", JSONObject().put("name", "calculator").put("arguments", """{"expression":"2+3"}""")))))))
                            .toString(), Fixtures.finish("tool_calls"), "[DONE]")
                    else -> TestServer.sse(Fixtures.chunk("Бачу зображення."), Fixtures.finish(), "[DONE]")
                }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    @After fun tearDown() = TestServer.reset()

    private fun run(c: Conversation): Message = runBlocking {
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        dao.history(c.id).last { it.role == "assistant" }
    }

    @Test fun aMessageOfOnlyAnImageReachesTheProviderAsAnImage() {
        val c = Conversation(title = "").also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "", images = """["data:image/png;base64,iVBORw0KGgo="]""")) }
        val answer = run(c)
        assertEquals(answer.diagnostics, "Completed", answer.status)
        assertEquals("Бачу зображення.", answer.text)
        val messages = bodies.last().getJSONArray("messages")
        val user = (0 until messages.length()).map { messages.getJSONObject(it) }.last { it.optString("role") == "user" }
        val parts = user.getJSONArray("content")
        assertTrue("an image part: $user", (0 until parts.length()).any { parts.getJSONObject(it).optString("type") == "image_url" })
    }

    @Test fun anAgentRunsItsToolAndKeepsItsFinalAnswer() {
        val agent = Agent(id = "calc", name = "Calculator", instruction = "Use the calculator for arithmetic.", tools = "calculator").also { runBlocking { dao.save(it) } }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "2 + 3?")) }
        val answer = run(c)
        assertEquals(answer.diagnostics, "Completed", answer.status)
        assertEquals("Результат: 5", answer.text)
        assertTrue("the tool's result went back to the model", bodies.last().getJSONArray("messages").toString().contains("\"role\":\"tool\""))
        assertTrue("the tool's row is kept", runBlocking { dao.history(c.id) }.any { it.role == "tool" && it.text.contains("calculator") })
    }
}
