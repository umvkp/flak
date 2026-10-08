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
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The temperature that reaches the provider in an agent chat: the chat's own choice wins over the
 * agent's (which used to be merged in after it), the agent's over the global one, and a model that
 * takes no temperature gets none, whichever of them set it.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentTemperatureTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private val chat = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (r.path!!.endsWith("/chat/completions") && !body.contains("You maintain long-term memory")) chat += JSONObject(body)
            TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs) }
    }

    /** The preferences file outlives the test: leave no global temperature for the next class (ChatLifecycleTest saw 1.8). */
    @org.junit.After
    fun tearDown() { runBlocking { prefs.set("rawParams", "{}"); prefs.set("generation", "{}") } }

    private fun send(c: Conversation, modelId: String = "anthropic/claude-opus-5.5"): JSONObject = runBlocking {
        val conversation = dao.conversation(c.id)!!
        val model = dao.catalog(provider.id).first { it.id == modelId }
        dao.save(Message(conversationId = c.id, role = "user", text = "привіт"))
        val settings = ChatSettings.resolve(prefs.values.first(), conversation.config, canWeb = false)
        withTimeout(30_000) {
            engine.generate(conversation, provider, model, settings)!!.join()
            engine.background.first { it == 0 }
        }
        chat.last()
    }

    @Test
    fun theChatsOwnTemperatureWinsOverTheAgentsAndTheAgentsOverTheGlobal() {
        runBlocking { prefs.set("generation", """{"temperature":0.9}""") }
        val agent = Agent(id = "warm", name = "Warm", instruction = "Help.", parameters = """{"temperature":1.5}""")
        runBlocking { dao.save(agent) }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }

        assertEquals("the agent's over the global", 1.5, send(c).getDouble("temperature"), 0.0)

        runBlocking { dao.save(dao.conversation(c.id)!!.copy(chatConfig = ChatConfig(temperature = 0.3).toJson())) }
        assertEquals("the chat's own wins", 0.3, send(c).getDouble("temperature"), 0.0)

        runBlocking { dao.save(dao.conversation(c.id)!!.copy(chatConfig = ChatConfig(temperature = 0.0).toJson())) }
        assertEquals("the minimum is sent, not dropped", 0.0, send(c).getDouble("temperature"), 0.0)

        runBlocking { dao.save(dao.conversation(c.id)!!.copy(chatConfig = ChatConfig(temperature = 2.0).toJson())) }
        assertEquals("the maximum", 2.0, send(c).getDouble("temperature"), 0.0)

        // Switching to a model that publishes no temperature: none is sent, the chat keeps its value.
        assertFalse(send(c, "anthropic/claude-fable-5.1").has("temperature"))
        assertEquals(2.0, runBlocking { dao.conversation(c.id) }!!.config.temperature!!, 0.0)
        assertEquals("back on the first model the value returns", 2.0, send(c).getDouble("temperature"), 0.0)
    }

    @Test
    fun theChatsOwnTemperatureWinsOverTheGlobalRawJson() {
        runBlocking { prefs.set("rawParams", """{"temperature":1.8}""") }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        assertEquals("raw JSON over the typed global", 1.8, send(c).getDouble("temperature"), 0.0)
        runBlocking { dao.save(dao.conversation(c.id)!!.copy(chatConfig = ChatConfig(temperature = 0.4).toJson())) }
        assertEquals(0.4, send(c).getDouble("temperature"), 0.0)
    }
}
