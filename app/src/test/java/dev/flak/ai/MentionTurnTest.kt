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
    @Inject lateinit var characterDao: CharacterDao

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

    private fun send(c: Conversation, text: String, mention: Mention?, with: ModelEntity = model): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text,
            meta = JSONObject().apply { mention?.let { put(Mention.KEY, it.toJson()) } }.toString()))
        withTimeout(30_000) {
            engine.generate(dao.conversation(c.id)!!, provider, with, ChatSettings())!!.join()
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

    /** «@агент» works in every kind of chat, not only the main one; the chat keeps its own turns. */
    @Test
    fun aMentionedAgentAnswersInEveryKindOfChat() {
        val agent = Agent(id = "helper", name = "Helper", instruction = "HELPER_INSTRUCTION_Y", tools = "calculator")
        val other = Agent(id = "other", name = "Other", instruction = "OTHER_AGENT_INSTRUCTION")
        val ch = Character(id = "character2-m", name = "Character 2", instructions = "Ти Character 2.")
        val project = Project(id = "p1", name = "Проєкт")
        runBlocking { dao.save(agent); dao.save(other); characterDao.save(ch); dao.save(project) }
        val chats = listOf(
            "character" to Conversation.character(ch),
            "project" to Conversation.project(project.id),
            "another agent" to Conversation.agent(other),
            "temporary" to Conversation(incognito = true),
        ).onEach { runBlocking { dao.save(it.second) } }
        chats.forEach { (kind, chat) ->
            bodies.clear()
            val answer = send(chat, "@Helper порахуй 2+2", Mention(Mention.AGENT, agent.id, agent.name))
            assertTrue("$kind: the agent's instruction", chatBodies().last().contains("HELPER_INSTRUCTION_Y"))
            assertEquals("$kind: the answer stays in this chat", chat.id, answer.conversationId)
            assertEquals(kind, "Helper", JSONObject(answer.meta).getJSONObject(AS_AGENT_META).getString("name"))
        }
    }

    /**
     * Pixel 10, 2026-10-09: an agent's long technical answer in Character 2's chat travelled in every
     * later request as Character 2's own line. It is attributed and cut to its gist for the character;
     * the agent reads the character's lines as hers, whole; neither is the other's words.
     */
    @Test
    fun anAgentsReplyInACharactersChatIsNeverTheCharactersOwnLine() {
        val agent = Agent(id = "mark", name = "Mark", instruction = "KIRK_INSTRUCTION")
        val ch = Character(id = "character2-a", name = "Character 2", instructions = "Ти Character 2.")
        runBlocking { dao.save(agent); characterDao.save(ch) }
        val chat = Conversation.character(ch).also { runBlocking { dao.save(it) } }
        val long = "AGENT_ANSWER_START " + "технічний розбір ".repeat(400) + "AGENT_ANSWER_END"
        TestServer.handler = { r ->
            val b = r.body.clone().readUtf8(); bodies += b
            TestServer.sse(Fixtures.chunk(if (b.contains("KIRK_INSTRUCTION")) long else "CHARACTER2_LINE привіт"), Fixtures.finish(), "[DONE]")
        }
        send(chat, "Привіт", null)
        send(chat, "@Mark поясни щось", Mention(Mention.AGENT, agent.id, agent.name))
        bodies.clear()
        send(chat, "Галю, як ти?", null)
        val messages = JSONObject(chatBodies().last()).getJSONArray("messages")
        val all = (0 until messages.length()).map { messages.getJSONObject(it) }
        val replay = all.filter { it.optString("role") == "assistant" }.map { it.optString("content") }
        // Another participant's line is FlaK's note, never the character's (assistant's) turn.
        assertTrue(replay.none { it.contains("AGENT_ANSWER_START") })
        val agentLine = all.filter { it.optString("role") != "assistant" }.map { it.optString("content") }.single { it.contains("AGENT_ANSWER_START") }
        assertTrue("attributed to the agent", agentLine.contains("Mark, another participant"))
        assertFalse("only its gist travels", agentLine.contains("AGENT_ANSWER_END"))
        assertTrue("her own line stays hers", replay.any { it.contains("CHARACTER2_LINE") && !it.contains("another participant") })

        bodies.clear()
        send(chat, "@Mark а що вона сказала?", Mention(Mention.AGENT, agent.id, agent.name))
        val agentRequest = JSONObject(chatBodies().last()).getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val forAgent = agentRequest.filter { it.optString("role") == "assistant" }.map { it.optString("content") }
        assertTrue("the agent reads its own earlier answer whole", forAgent.any { it.contains("AGENT_ANSWER_END") && !it.contains("another participant") })
        assertTrue("and Character 2's line as hers, in FlaK's note", agentRequest.filter { it.optString("role") != "assistant" }.map { it.optString("content") }
            .any { it.contains("CHARACTER2_LINE") && it.contains("Character 2, another participant") })
    }

    @Test
    fun anAgentReadsWhatWasAskedAndSentForACharactersPhoto() {
        val meta = JSONObject().put("visual", JSONObject().put("rawRequest", "фото на кухні біля вікна").put("intent", "CHARACTER_PHOTO")
            .put("imageModel", "bytedance-seed/seedream-4.5").put("prompt", "FINAL_PROMPT kitchen window").put("references", org.json.JSONArray().put("PRIMARY")))
        val record = dev.flak.ai.domain.context.generationRecord(meta, 1)!!
        listOf("фото на кухні біля вікна", "CHARACTER_PHOTO", "seedream-4.5", "FINAL_PROMPT kitchen window", "PRIMARY", "delivered 1").forEach { assertTrue(it, record.contains(it)) }
        val failed = dev.flak.ai.domain.context.generationRecord(JSONObject().put("imageFailure", JSONObject().put("kind", "CONTENT_REFUSED").put("message", "provider refused")), 0)!!
        assertTrue(failed.contains("no image delivered") && failed.contains("CONTENT_REFUSED"))
        assertNull("a text turn has no record", dev.flak.ai.domain.context.generationRecord(JSONObject(), 0))
    }

    @Test
    fun aMentionedCharacterGivesReadOnlyDataButNotItsInstructions() {
        val yu = Character(id = "yu", name = "Character 2", description = "Подруга з Чернівців.", instructions = "CHAR_INSTRUCTION_SECRET", canon = "CHAR_CANON_SECRET")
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
        send(main, "@Character 2 про що ми домовились?", Mention(Mention.CHARACTER, yu.id, yu.name))
        val body = chatBodies().last()
        assertTrue(body.contains("Read-only data of «Character 2»"))
        assertTrue(body.contains("MEMORY_MOUNTAINS") && body.contains("LINE_FROM_HER_CHAT"))
        assertFalse("never her instructions or canon", body.contains("CHAR_INSTRUCTION_SECRET") || body.contains("CHAR_CANON_SECRET"))
        assertFalse("temporary chats leave no trace", body.contains("TEMP_CHAT_LINE"))
    }

    /** `/clear` in her chat: nothing before the divider is sent again, also not as her data in another chat. */
    @Test
    fun linesBeforeAClearInHerChatNeverTravelWithHerData() {
        val yu = Character(id = "yu-clear", name = "Character 2")
        runBlocking {
            characters.save(yu)
            val own = Conversation.character(yu).also { dao.save(it) }
            dao.save(Message(conversationId = own.id, role = "user", text = "CLEARED_SECRET_LINE", created = 1_000))
            dao.save(Message(conversationId = own.id, role = "assistant", text = "CLEARED_SECRET_REPLY", status = "Completed", created = 2_000))
            dao.save(Message(conversationId = own.id, role = Message.CONTEXT_RESET, text = "Контекст очищено", created = 3_000))
            dao.save(Message(conversationId = own.id, role = "user", text = "AFTER_CLEAR_LINE", created = 4_000))
        }
        val main = Conversation().also { runBlocking { dao.save(it) } }
        send(main, "@Character 2 що нового?", Mention(Mention.CHARACTER, yu.id, yu.name))
        val body = chatBodies().last()
        assertTrue(body.contains("AFTER_CLEAR_LINE"))
        assertFalse("lines before /clear stay cleared", body.contains("CLEARED_SECRET_LINE") || body.contains("CLEARED_SECRET_REPLY"))
    }

    /**
     * The turn's notes (here a heavy «@персонаж») count against the model's context: on an 8k model
     * the request with them stays inside the input budget instead of overflowing it.
     */
    @Test
    fun theNotesFitTheModelsContextWithTheHistory() {
        val small = model.copy(id = "small/model-8k", raw = JSONObject(model.raw).put("id", "small/model-8k").put("context_length", 8000)
            .put("top_provider", JSONObject().put("context_length", 8000).put("max_completion_tokens", 1000)).toString())
        val heavy = Character(id = "heavy", name = "Важка", description = "Опис.")
        val main = Conversation()
        runBlocking {
            dao.saveModels(listOf(small))
            characters.save(heavy)
            repeat(30) { i -> memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = heavy.id, content = "Спогад $i " + "м".repeat(290))) }
            val own = Conversation.character(heavy).also { dao.save(it) }
            repeat(30) { i -> dao.save(Message(conversationId = own.id, role = if (i % 2 == 0) "user" else "assistant", text = "Рядок $i " + "р".repeat(290), status = "Completed", created = 1_000L + i)) }
            dao.save(main)
            repeat(40) { i -> dao.save(Message(conversationId = main.id, role = if (i % 2 == 0) "user" else "assistant", text = "Історія $i " + "і".repeat(590), status = "Completed", created = 10_000L + i)) }
        }
        send(main, "@Важка що в тебе нового?", Mention(Mention.CHARACTER, heavy.id, heavy.name), with = small)
        val body = JSONObject(chatBodies().last())
        val messages = body.getJSONArray("messages")
        val text = (0 until messages.length()).joinToString("\n") { messages.getJSONObject(it).opt("content").toString() }
        val tokens = dev.flak.ai.domain.estimateTokens(text)
        assertTrue("the request ($tokens tokens) fits 8000 − 1000 for the answer", tokens <= 7000)
        assertTrue("her data still travels", text.contains("Read-only data of «Важка»"))
        assertTrue("the user's request travels", text.contains("що в тебе нового"))
    }

    /** A fallback model rebuilds the request from the turns: the turn's notes must survive it. */
    @Test
    fun theFallbackModelGetsTheSameReadOnlyData() {
        val yu = Character(id = "yu2", name = "Character 2", description = "Подруга.")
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
        send(chat, "@Character 2 що вона любить?", Mention(Mention.CHARACTER, yu.id, yu.name))
        val chats = chatBodies()
        assertTrue("the first model failed and the fallback answered: ${chats.size}", chats.size >= 2)
        assertTrue("the fallback request carries the data too", chats.last().contains("MEMORY_FALLBACK_X"))
    }
}
