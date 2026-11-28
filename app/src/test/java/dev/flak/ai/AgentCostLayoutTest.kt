package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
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
 * The rc.11 cost changes (per-turn context layout, fewer helper calls) must not change who answers
 * or what an agent reads. «@Mark» in a character's chat answers on the agent's model with its own
 * instruction leading the request and the character's lines in it; the character's replies stay on
 * the chat's model; Mark's reply never becomes the character's memory; an agent's own chat keeps its
 * instruction in the fixed prefix and its retrieved memories right before the latest message.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentCostLayoutTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var chatModel: ModelEntity
    private lateinit var agentModel: ModelEntity
    private data class Sent(val model: String, val kind: String, val body: String)
    private val sent = java.util.concurrent.CopyOnWriteArrayList<Sent>()

    private fun kind(body: String) = when {
        body.contains("CHARACTER_TURN_DECISION") -> "decision"
        body.contains("RUNTIME_TRUTH_CHECK") -> "truth"
        body.contains("You maintain long-term memory") -> "extraction"
        body.contains("Update the earlier-conversation summary") -> "summary"
        else -> "reply"
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before fun setUp() = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            val k = kind(body)
            sent += Sent(JSONObject(body).optString("model"), k, body)
            when (k) {
                "decision" -> plain(Fixtures.characterDecision(body).toString())
                "truth" -> plain("{\"unsupported_spans\":[]}")
                "extraction" -> plain("{\"memories\":[],\"out_of_character\":false}")
                "summary" -> plain("summary")
                else -> TestServer.sse(Fixtures.chunk(if (body.contains("KIRK_INSTRUCTION")) "KIRK_ANSWER технічний розбір" else "CHARACTER2_LINE привіт"), Fixtures.finish(), "[DONE]")
            }
        }
        provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        chatModel = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        agentModel = dao.catalog(provider.id).first { it.id == "google/gemini-3.8-flash" }
    }

    private fun send(c: Conversation, text: String, mention: Mention? = null, with: ModelEntity = chatModel) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text, meta = JSONObject().apply { mention?.let { put(Mention.KEY, it.toJson()) } }.toString()))
        withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, with, ChatSettings())!!.join(); engine.background.first { it == 0 } }
    }

    private fun messages(body: String) = JSONObject(body).getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun markInACharacter 2ChatAnswersOnItsModelWithItsInstructionLeadingAndNeverBecomesHerMemory() {
        val mark = Agent(id = "mark", name = "Mark", instruction = "KIRK_INSTRUCTION", model = "${provider.id}|${agentModel.id}")
        val ch = Character(id = "layout-character2", name = "Character 2", instructions = "Ти Character 2.")
        runBlocking { dao.save(mark); characters.save(ch) }
        val chat = Conversation.character(ch).also { runBlocking { dao.save(it) } }
        listOf("Привіт", "Як минув день?", "Що робиш?").forEach { send(chat, it) }
        send(chat, "@Mark поясни, як працює кеш", Mention(Mention.AGENT, mark.id, mark.name), with = agentModel)
        listOf("Дякую", "А ти що думаєш?", "Добре", "Ще трохи", "Розкажи щось").forEach { send(chat, it) }
        val replies = sent.filter { it.kind == "reply" }
        val markTurn = replies.single { it.body.contains("KIRK_INSTRUCTION") }
        assertEquals("the @agent turn uses the agent's model", agentModel.id, markTurn.model)
        val m = messages(markTurn.body)
        assertTrue("the agent's instruction leads its request", m.first().getString("role") == "system" && m.first().getString("content").contains("KIRK_INSTRUCTION"))
        assertTrue("the agent reads the character's lines", m.any { it.optString("content").contains("CHARACTER2_LINE") })
        assertTrue("the character's replies use the chat's model", replies.filter { it !== markTurn }.all { it.model == chatModel.id })
        assertTrue("an extraction ran", sent.any { it.kind == "extraction" })
        sent.filter { it.kind == "extraction" }.forEach { assertFalse("Mark's reply is never extracted as the character's", it.body.contains("KIRK_ANSWER")) }
        // After Mark's turn the character's next request carries his line attributed, not as hers.
        val after = replies.last { !it.body.contains("KIRK_INSTRUCTION") }
        assertTrue(messages(after.body).filter { it.getString("role") != "assistant" }.any { it.getString("content").contains("Mark, another participant") })
        assertTrue(messages(after.body).filter { it.getString("role") == "assistant" }.none { it.getString("content").contains("Mark, another participant") })
    }

    @Test fun anAgentsOwnChatKeepsItsInstructionFixedAndItsMemoriesLast() = runBlocking {
        val agent = Agent(id = "own", name = "Own", instruction = "OWN_AGENT_INSTRUCTION", memoryMode = "AUTOMATIC", model = "${provider.id}|${agentModel.id}")
        dao.save(agent)
        memory.save(MemoryRecord(ownerType = "AGENT", ownerId = agent.id, content = "Користувач любить гори", importance = 4))
        val chat = Conversation.agent(agent).also { dao.save(it) }
        listOf("Розкажи про гори", "А ще про гори в Карпатах").forEach { send(chat, it, with = agentModel) }
        val bodies = sent.filter { it.kind == "reply" }
        assertTrue(bodies.all { it.model == agentModel.id })
        val m = messages(bodies.last().body)
        assertTrue("the agent's instruction leads the request", m.first().getString("content").contains("OWN_AGENT_INSTRUCTION"))
        assertFalse("its memories are not in the fixed prefix", m.first().getString("content").contains("Користувач любить гори"))
        val perTurn = m[m.size - 2]
        assertTrue("its retrieved memory rides right before the latest message", perTurn.getString("role") == "system" && perTurn.getString("content").contains("Користувач любить гори"))
        val earlier = messages(bodies.first().body).dropLast(2).map { it.toString() }
        assertEquals("the second request repeats the first one's prefix exactly", earlier, m.take(earlier.size).map { it.toString() })
    }
}
