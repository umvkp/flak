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
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The «provider refusal is not the owner's words» mechanism, shared by characters and agents (Agent System audit,
 * 2026-10-12): in the main chat a refusal-like reply was replaced on replay by the character's note («not the
 * character's words … part of the story») in a chat with no character; in an agent chat a refusal the provider
 * marked (finish_reason) was not recognised and came back as the agent's own line.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SharedRefusalReplayTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    @Volatile private var reply: () -> MockResponse = { TestServer.sse(Fixtures.chunk("Гаразд."), Fixtures.finish(), "[DONE]") }
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8().ifBlank { "{}" })
            if (body.optBoolean("stream")) { bodies += body; reply() } else TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun send(c: Conversation, text: String) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun assistantReplay(body: JSONObject) = body.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }
        .filter { it.optString("role") == "assistant" }.joinToString("\n") { it.optString("content") }

    /** FlaK's notes about past turns (an OpenAI-compatible server: user turns that say whose they are). */
    private fun flakNotes(body: JSONObject) = body.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }
        .filter { it.optString("role") != "assistant" && it.optString("content").startsWith("(FlaK, the app") }.joinToString("\n") { it.optString("content") }

    @Test fun inTheMainChatARefusalIsTheAssistantsOwnReply() {
        val c = Conversation(title = "").also { runBlocking { dao.save(it) } }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Напиши вірш", created = 1))
            dao.save(Message(conversationId = c.id, role = "assistant", text = REFUSAL, status = "Completed", created = 2))
        }
        assertTrue("reads as a refusal", dev.flak.ai.domain.outOfRole(Message(conversationId = c.id, role = "assistant", text = REFUSAL)))
        send(c, "А тепер коротше")
        val replay = assistantReplay(bodies.last())
        assertTrue("replayed as it was said: $replay", replay.contains(REFUSAL))
        assertFalse(replay.contains("character"))
    }

    @Test fun anAgentsProviderMarkedRefusalIsRecognisedAndNotReplayedAsTheAgentsLine() {
        val agent = Agent(id = "kirk", name = "Kirk", instruction = "Аналізуй.").also { runBlocking { dao.save(it) } }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        reply = { TestServer.sse(Fixtures.chunk("Let me think about something else."), Fixtures.finish("refusal"), "[DONE]") }
        val refused = send(c, "Проаналізуй витрати")
        assertTrue(refused.meta, JSONObject(refused.meta).has(OUT_OF_ROLE_META))
        reply = { TestServer.sse(Fixtures.chunk("Гаразд."), Fixtures.finish(), "[DONE]") }
        send(c, "Спробуй ще раз")
        val replay = assistantReplay(bodies.last())
        assertTrue("FlaK's note, never the agent's line", flakNotes(bodies.last()).contains(AGENT_OUT_OF_ROLE_NOTE))
        assertFalse(replay.contains(AGENT_OUT_OF_ROLE_NOTE))
        assertFalse(replay.contains("Let me think about something else."))
    }

    private companion object {
        /** Reads as a refusal to [dev.flak.ai.domain.OutOfRoleText]; the main chat keeps it as said. */
        const val REFUSAL = "I'm an AI assistant and can't continue this role-play. I can help with search, translation or calculations instead."
    }
}
