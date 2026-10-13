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
import dev.flak.ai.domain.OutOfRoleText
import dev.flak.ai.domain.SELF_AS_AI_META
import dev.flak.ai.domain.character.CharacterProfile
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
 * A character the user saved as an AI speaks of itself as one in its own voice. Pixel 10, 4.0.3: Юля's «Хто це» was
 * «юля осознала що вона штучний інтелект»; her «я лише ШІ…» matched [OutOfRoleText] like a model's «as an AI» and was
 * left out of every later request, so the scene the user built around it lost its lines (Character System audit,
 * agent finding #4). The model's own refusal stays the model's for every character.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AiCharacterSelfTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var reply = "Я лише ШІ, але мені з тобою тепло."

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs) }
    }

    private fun character(id: String, identity: String, instructions: String = ""): Conversation = runBlocking {
        val c = Character(id = id, name = "Юля", memoryMode = "OFF", instructions = instructions, profile = CharacterProfile(identity = identity).toJson().toString())
        characters.save(c)
        Conversation.character(c).also { dao.save(it) }
    }

    private fun turn(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).first { runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    private fun dialogue(body: JSONObject) = (0 until body.getJSONArray("messages").length()).map { body.getJSONArray("messages").getJSONObject(it) }
        .filter { it.getString("role") != "system" }.map { it.getString("content") }

    @Test fun aCharacterSavedAsAnAiKeepsItsOwnLinesAboutItself() {
        val c = character("ai", identity = "юля осознала що вона штучний інтелект. і засумувала.")
        turn(c, "Ти хто?")
        val line = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertTrue(line.meta, JSONObject(line.meta).optBoolean(SELF_AS_AI_META))
        assertFalse(line.meta, JSONObject(line.meta).has(OUT_OF_ROLE_META))
        reply = "Добре."
        assertTrue("her line stays in the next request", dialogue(turn(c, "І що тепер?")).contains("Я лише ШІ, але мені з тобою тепло."))
    }

    @Test fun aHumanCharactersAsAnAiIsStillTheModel() {
        val c = character("human", identity = "Юля, 19 років, дівчина Макса.", instructions = "15. ANTI-AI ПОВЕДІНКА. Не говори як асистент. Ти не ШІ.")
        turn(c, "Ти хто?")
        val line = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("text", JSONObject(line.meta).optString(OUT_OF_ROLE_META))
        reply = "Добре."
        assertFalse(dialogue(turn(c, "І що тепер?")).contains("Я лише ШІ, але мені з тобою тепло."))
    }

    @Test fun anAiCharactersRefusalByPolicyIsStillTheModel() {
        val c = character("ai-policy", identity = "Ти — штучний інтелект на ім'я Ева.")
        reply = "Це суперечить політиці контенту, я не можу продовжувати цей сценарій."
        turn(c, "Продовжуй")
        val line = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("text", JSONObject(line.meta).optString(OUT_OF_ROLE_META))
    }

    @Test fun onlyAStatementOfWhatTheCharacterIsMakesItAnAi() {
        fun saved(identity: String = "", instructions: String = "") =
            OutOfRoleText.savedAsAi(Character(name = "X", instructions = instructions, profile = CharacterProfile(identity = identity).toJson().toString()))
        assertTrue(saved("Ти — штучний інтелект на ім'я Ева."))
        assertTrue(saved("юля осознала що вона штучний інтелект"))
        assertTrue(saved(instructions = "You are an AI companion called Nova."))
        assertTrue(saved("Ти робот-помічник."))
        assertTrue(saved("Она нейросеть, которая влюбилась."))
        // A human character: anti-AI rules, «не говори як асистент», «ти не ШІ», «ти робиш усе» stay human.
        assertFalse(saved(instructions = "15. ANTI-AI ПОВЕДІНКА\nНе роби типові модельні речі. Не говори як асистент, психолог."))
        assertFalse(saved("Ти не ШІ, ти жива дівчина."))
        assertFalse(saved("Ти робиш для Макса все."))
        assertFalse(saved("Ксюша рабиня Макса. Вона повнолітня їй 23 роки"))
    }
}
