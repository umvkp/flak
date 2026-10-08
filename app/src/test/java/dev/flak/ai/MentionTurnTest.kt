package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.AS_AGENT_META
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.Mention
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

/** FlaK 3.0, direction 5: «@агент» answers one turn in this chat; «@персонаж» gives read-only data. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class MentionTurnTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            bodies += r.body.clone().readUtf8()
            TestServer.sse(Fixtures.chunk("Відповідь."), Fixtures.finish(), "[DONE]")
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun send(c: Conversation, text: String, mention: Mention?): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text,
            meta = JSONObject().apply { mention?.let { put(Mention.KEY, it.toJson()) } }.toString()))
        withTimeout(30_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun chatBodies() = bodies.filterNot { it.contains("You maintain long-term memory") || it.contains("RUNTIME_TRUTH_CHECK") || it.contains("CHARACTER_TURN_DECISION") }

    @Test
    fun aMentionedAgentAnswersInThisChatWithItsOwnInstructionAndTools() {
        val agent = Agent(id = "res", name = "Researcher", instruction = "AGENT_INSTRUCTION_X", tools = "calculator", memoryMode = "AUTOMATIC")
        runBlocking { dao.save(agent) }
        val main = Conversation().also { runBlocking { dao.save(it) } }

        val answer = send(main, "@Researcher запам'ятай: я люблю гори", Mention(Mention.AGENT, agent.id, agent.name))
        val body = chatBodies().last()
        assertTrue("the agent's instruction", body.contains("AGENT_INSTRUCTION_X"))
        assertTrue("the agent's tools", body.contains("\"calculator\""))
        assertEquals(main.id, answer.conversationId)
        assertEquals("Researcher", JSONObject(answer.meta).getJSONObject(AS_AGENT_META).getString("name"))
        assertTrue("the agent learns nothing from another chat", bodies.none { it.contains("You maintain long-term memory") })
        assertTrue(runBlocking { memory.active("AGENT", agent.id) }.isEmpty())

        bodies.clear()
        val plain = send(main, "А тепер просто питання", null)
        assertFalse("the next turn is this chat's own again", chatBodies().last().contains("AGENT_INSTRUCTION_X"))
        assertFalse(JSONObject(plain.meta).has(AS_AGENT_META))
    }

    @Test
    fun aMentionedCharacterGivesReadOnlyDataButNotItsInstructions() {
        val yu = Character(id = "yu", name = "Юля", description = "Подруга з Чернівців.", instructions = "CHAR_INSTRUCTION_SECRET", canon = "CHAR_CANON_SECRET")
        runBlocking {
            characters.save(yu)
            val own = Conversation.character(yu).also { dao.save(it) }
            dao.save(Message(conversationId = own.id, role = "user", text = "LINE_FROM_HER_CHAT поїдемо в гори?"))
            dao.save(Message(conversationId = own.id, role = "assistant", text = "Так, у суботу!", status = "Completed"))
            val temp = Conversation.character(yu).copy(incognito = true).also { dao.save(it) }
            dao.save(Message(conversationId = temp.id, role = "user", text = "TEMP_CHAT_LINE"))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = yu.id, content = "MEMORY_MOUNTAINS user loves mountains"))
        }
        val main = Conversation().also { runBlocking { dao.save(it) } }
        send(main, "@Юля про що ми домовились?", Mention(Mention.CHARACTER, yu.id, yu.name))
        val body = chatBodies().last()
        assertTrue(body.contains("Read-only data of «Юля»"))
        assertTrue(body.contains("MEMORY_MOUNTAINS") && body.contains("LINE_FROM_HER_CHAT"))
        assertFalse("never her instructions or canon", body.contains("CHAR_INSTRUCTION_SECRET") || body.contains("CHAR_CANON_SECRET"))
        assertFalse("temporary chats leave no trace", body.contains("TEMP_CHAT_LINE"))
    }

    /** `/clear` in her chat: nothing before the divider is sent again, also not as her data in another chat. */
    @Test
    fun linesBeforeAClearInHerChatNeverTravelWithHerData() {
        val yu = Character(id = "yu-clear", name = "Юля")
        runBlocking {
            characters.save(yu)
            val own = Conversation.character(yu).also { dao.save(it) }
            dao.save(Message(conversationId = own.id, role = "user", text = "CLEARED_SECRET_LINE", created = 1_000))
            dao.save(Message(conversationId = own.id, role = "assistant", text = "CLEARED_SECRET_REPLY", status = "Completed", created = 2_000))
            dao.save(Message(conversationId = own.id, role = Message.CONTEXT_RESET, text = "Контекст очищено", created = 3_000))
            dao.save(Message(conversationId = own.id, role = "user", text = "AFTER_CLEAR_LINE", created = 4_000))
        }
        val main = Conversation().also { runBlocking { dao.save(it) } }
        send(main, "@Юля що нового?", Mention(Mention.CHARACTER, yu.id, yu.name))
        val body = chatBodies().last()
        assertTrue(body.contains("AFTER_CLEAR_LINE"))
        assertFalse("lines before /clear stay cleared", body.contains("CLEARED_SECRET_LINE") || body.contains("CLEARED_SECRET_REPLY"))
    }

    /** A fallback model rebuilds the request from the turns: the turn's notes must survive it. */
    @Test
    fun theFallbackModelGetsTheSameReadOnlyData() {
        val yu = Character(id = "yu2", name = "Юля", description = "Подруга.")
        runBlocking {
            characters.save(yu)
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = yu.id, content = "MEMORY_FALLBACK_X"))
        }
        val agent = Agent(id = "fb", name = "Helper", instruction = "Допомагай.", tools = "calculator", fallbackModel = "${provider.id}|${model.id}")
        runBlocking { dao.save(agent) }
        val chat = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        val failedOnce = java.util.concurrent.atomic.AtomicBoolean(false)
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            if (!body.contains("You maintain long-term memory") && failedOnce.compareAndSet(false, true)) okhttp3.mockwebserver.MockResponse().setResponseCode(503).setBody("""{"error":{"message":"overloaded"}}""")
            else TestServer.sse(Fixtures.chunk("Відповідь."), Fixtures.finish(), "[DONE]")
        }
        send(chat, "@Юля що вона любить?", Mention(Mention.CHARACTER, yu.id, yu.name))
        val chats = chatBodies()
        assertTrue("the first model failed and the fallback answered: ${chats.size}", chats.size >= 2)
        assertTrue("the fallback request carries the data too", chats.last().contains("MEMORY_FALLBACK_X"))
    }
}
