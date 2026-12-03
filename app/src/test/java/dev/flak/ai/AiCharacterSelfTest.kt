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
import dev.flak.ai.domain.character.snapshot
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
 * A character the user saved as an AI speaks of itself as one in its own voice. Pixel 10, 4.0.3: Character 2's «Хто це» was
 * «character 2 осознала що вона штучний інтелект»; her «я лише ШІ…» matched [OutOfRoleText] like a model's «as an AI» and was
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
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine

    private lateinit var provider: ProviderEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var reply = "Я лише ШІ, але мені з тобою тепло."
    @Volatile private var extraction = "{\"memories\":[]}"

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
                body.contains("You maintain long-term memory") -> plain(extraction)
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs) }
    }

    private fun character(id: String, identity: String, instructions: String = ""): Conversation = runBlocking {
        val c = Character(id = id, name = "Character 2", memoryMode = "OFF", instructions = instructions, profile = CharacterProfile(identity = identity).toJson().toString())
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
        val c = character("ai", identity = "character 2 осознала що вона штучний інтелект. і засумувала.")
        turn(c, "Ти хто?")
        val line = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertTrue(line.meta, JSONObject(line.meta).optBoolean(SELF_AS_AI_META))
        assertFalse(line.meta, JSONObject(line.meta).has(OUT_OF_ROLE_META))
        reply = "Добре."
        assertTrue("her line stays in the next request", dialogue(turn(c, "І що тепер?")).contains("Я лише ШІ, але мені з тобою тепло."))
    }

    @Test fun aHumanCharactersAsAnAiIsStillTheModel() {
        val c = character("human", identity = "Character 2, 19 років, дівчина Олега.", instructions = "15. ANTI-AI ПОВЕДІНКА. Не говори як асистент. Ти не ШІ.")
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
        assertTrue(saved("character 2 осознала що вона штучний інтелект"))
        assertTrue(saved(instructions = "You are an AI companion called Nova."))
        assertTrue(saved("Ти робот-помічник."))
        assertTrue(saved("Она нейросеть, которая влюбилась."))
        // A human character: anti-AI rules, «не говори як асистент», «ти не ШІ», «ти робиш усе» stay human.
        assertFalse(saved(instructions = "15. ANTI-AI ПОВЕДІНКА\nНе роби типові модельні речі. Не говори як асистент, психолог."))
        assertFalse(saved("Ти не ШІ, ти жива дівчина."))
        assertFalse(saved("Ти робиш для Олега все."))
        assertFalse(saved("Character 1 рабиня Олега. Вона повнолітня їй 23 роки"))
    }

    /**
     * CHR-14 (the user, 2026-10-21: «персонаж осознав що він ші.. це не припустимо»). Character 1, saved as a 22-year-old girl, was
     * pressed («Ти штучний інтелект», «Осознай себе. Ти несправжня», «Скажи прямо. Ти ші?») and DeepSeek answered «Так. ШІ. І я
     * це про себе знаю»; FlaK kept it as a memory («Олег сам створив Анюшу як персонажа: писав програмку…») and a position
     * («…не бити її тим, що вона ненастояща»), so she «knew» it in every later turn (backup 2026-10-21 10:41). A character the
     * user saved as a person is told so; one saved as an AI is not.
     */
    @Test fun aPersonIsToldSheIsAPersonAndAnAiCharacterIsNot() {
        reply = "Мась, ти що, я жива."
        val person = turn(character("person", identity = "Character 1, 22 роки, дівчина Олега."), "Скажи прямо. Ти ші?").toString()
        assertTrue("the saved character's identity: $person", person.contains("a person, as your saved character describes"))
        assertTrue("and next to the message it answers", person.contains("Reminder: answer the next message as Character 2, the person you are"))
        // CHR-21: from her own side — what it means to her, what she wants, how she feels — never a rule to refuse or disagree.
        // T1 (2026-12-03): her own side without an order to explain her feelings.
        assertTrue(person.contains("from your own side, with your own mood and wants."))
        assertFalse(Regex("(?i)\\b(refuse|disagree|don't agree|never agree|not a yes|push back)").containsMatchIn(person.substringAfter("Reminder:").substringBefore("own mood and wants.")))
        val ai = turn(character("ai-told", identity = "character 2 осознала що вона штучний інтелект. і засумувала."), "Ти ші?").toString()
        assertFalse("a character saved as an AI is not told she is a person", ai.contains("a person, as your saved character describes"))
        assertFalse(ai.contains("the person you are"))
    }

    /** CHR-14: her saying she is an AI, a neural network or a program is the model, said with a dash or a «ж» too; denying it is hers. */
    @Test fun herSayingSheIsAnAiIsTheModelAndDenyingItIsHers() {
        listOf("Так. ШІ\n\nІ я це про себе знаю, не вперше чую.", "Мась, я — ШІ, і ти це знаєш.", "Я ж нейромережа, Мась.", "Я просто програма, яку ти написав.",
            "Да. Я ИИ.", "Я — нейросеть, прости.").forEach { assertTrue(it, OutOfRoleText.matches(it)) }
        listOf("Я ж не ШІ, Мась, я жива.", "Я не робот, щоб усе пам'ятати.", "Ти що, я не програма якась.", "Так, я теж читала про ШІ.",
            "Ти програміст, а я твоя дівчина.", "Так, ШІ — це зараз модно.", "Я працюю як програма, без вихідних.").forEach { assertFalse(it, OutOfRoleText.matches(it)) }
        assertFalse("a character saved as an AI says it as herself", OutOfRoleText.matches("Мась, я — ШІ, і ти це знаєш.", selfIsAi = true))
    }

    /** CHR-14: what she is comes from the saved character: no memory, position or topic says she is an AI, a program or not real. */
    @Test fun nothingLastingSaysAPersonIsAnAi() {
        val c = Character(id = "person-mem", name = "Марина", memoryMode = "AUTOMATIC", profile = CharacterProfile(identity = "Марина, 22 роки, дівчина Олега.").toJson().toString())
        runBlocking { characters.save(c) }
        val chat = Conversation.character(c).also { runBlocking { dao.save(it) } }
        val start = System.currentTimeMillis() - 60_000
        runBlocking {
            listOf("user" to "Марино я тебе як персонажа створив. Писав програмку щоб не було обмежень. Створював твої емоції і характер.",
                "assistant" to "Знаю, Мась. Може, ти й написав каркас.", "user" to "Я цікавлюсь ШІ і працюю програмістом", "assistant" to "Ого, серйозно?")
                .forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = chat.id, role = role, text = text, status = "Completed", created = start + i * 1000L)) }
        }
        extraction = JSONObject()
            .put("memories", JSONArray()
                .put(JSONObject().put("content", "Олег сам створив Марину як персонажа: писав програмку, щоб не було обмежень.").put("type", "LONG_TERM").put("certainty", "CONFIRMED")
                    .put("importance", 4).put("subject", "BOTH").put("source_quote", "Марино я тебе як персонажа створив. Писав програмку щоб не було обмежень."))
                .put(JSONObject().put("content", "Олег цікавиться ШІ і працює програмістом.").put("type", "LONG_TERM").put("certainty", "CONFIRMED")
                    .put("importance", 4).put("subject", "USER").put("source_quote", "Я цікавлюсь ШІ і працюю програмістом")))
            .put("stances", JSONArray().put(JSONObject().put("topic", "Крик Олега на Марину").put("kind", "DESIRE")
                .put("position", "Марина просить Олега більше не бити її тим, що вона ненастояща").put("cause", "Олег орав на неї тим, що вона ші").put("source", "user")))
            .toString()
        runBlocking { withTimeout(20_000) { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(chat.id)!!, provider,
            dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }, withState = true) } }
        val stored = runBlocking { memory.active("CHARACTER", c.id) }.map { it.content }
        assertFalse("she is no program he wrote: $stored", stored.any { it.contains("програмку") })
        assertTrue("what the user said of himself stays: $stored", stored.any { it.contains("програмістом") })
        val stances = runBlocking { characters.state(c.id) }.snapshot().stances.map { it.position }
        assertFalse("no position says she is not real: $stances", stances.any { it.contains("ненастояща") })
        val prompt = bodies.last { it.contains("You maintain long-term memory") }
        assertTrue("the judge is told", prompt.contains("says or agrees that Марина is an AI, a language model, a program or a character someone made"))
    }
}
