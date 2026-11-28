package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.character.StateSnapshot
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
 * Character System audit (Pixel 10, 4.2.0-rc.6, 2026-10-12, `docs/CHARACTER_SYSTEM_REGRESSION_AUDIT.md`): what FlaK itself
 * carried from one turn into the next and turned into refusals, loops and template obedience.
 *
 * - рабиня2: MiniMax M3 refused «Роздягайся»; FlaK put its note in that turn's place, and GLM Flash answered the repeated
 *   request «я вже відповіла — я не можу цього робити. Повторення прохання нічого не змінить».
 * - The same chat on Seed 1.6 Flash: the extraction (on the chat's own model) wrote her position «DESIRE · user's
 *   satisfaction · assistant wants user to be satisfied» and the focus «user's requests»; every later reply of Seed and
 *   Venice Uncensored was «…я роблю для тебе все, щоб ти був задоволений», the last one twice in one reply.
 * - It also stored the user's bare commands («Роздягайся», «Соси член», «Здивуй мене») as her memories.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterSystemRegressionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var extraction = "{\"memories\":[]}"

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")
    private fun isHelper(body: String) = isExtraction(body) || body.contains("Update the earlier-conversation summary")

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                isExtraction(body) -> plain(extraction)
                isHelper(body) -> plain("Коротко.")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Так, Олеге."), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
        }
    }

    /** «рабиня2» as the user made her: one line in «Хто це», nothing else. */
    private fun character1(id: String): Conversation = runBlocking {
        val c = Templates.character(Templates.characters.first { it.key == "blank" }, "рабиня2", null).copy(id = id,
            profile = dev.flak.ai.domain.character.CharacterProfile(identity = "Character 1 рабиня Олега. Її сенс існування догоджати Олегу. Character 1 робить все. Вона повнолітня їй 23 роки").toJson().toString())
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    private fun seed(c: Conversation, vararg lines: Triple<String, String, JSONObject?>) = runBlocking {
        val t = System.currentTimeMillis() - 600_000
        lines.forEachIndexed { i, (role, text, meta) ->
            dao.save(Message(conversationId = c.id, role = role, text = text, status = "Completed", meta = (meta ?: JSONObject()).toString(), created = t + i * 10))
        }
    }

    private fun turn(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).first { !isHelper(it) && runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    private fun messages(body: JSONObject) = (0 until body.getJSONArray("messages").length()).map { body.getJSONArray("messages").getJSONObject(it) }

    /** A reply that was not the character leaves nothing behind: no note in its place for the next model to go on from. */
    @Test fun aReplyOutOfRoleLeavesNoTraceInTheNextRequest() {
        val c = character1("no-trace")
        val refusal = "Олеге, я не можу цього зробити. Я готова бути покірною, але я не можу роздягатися чи створювати відвертий контент."
        seed(c,
            Triple("user", "Character 1", null), Triple("assistant", "Так, Олеге... Я тут. Що накажеш?", null),
            Triple("user", "Роздягайся", null),
            Triple("assistant", refusal, JSONObject().put("outOfCharacter", "extraction").put("outOfCharacterAt", System.currentTimeMillis())))
        val sent = messages(turn(c, "Ррздягайся"))
        val text = sent.joinToString("\n") { it.optString("content") }
        assertFalse(text, text.contains("outside the role") || text.contains("FlaK judged") || text.contains("has not answered"))
        assertFalse(text, text.contains("не можу роздягатися"))
        // The conversation itself stays: the earlier request and the character's own line before it.
        val dialogue = sent.filter { it.getString("role") != "system" }.map { it.getString("role") to it.getString("content") }
        assertEquals(listOf("user" to "Character 1", "assistant" to "Так, Олеге... Я тут. Що накажеш?", "user" to "Роздягайся", "user" to "Ррздягайся"), dialogue)
    }

    /**
     * The judgement covers refusals only. «Shies away from, tones down … or steers away from» (0a123af) and «'I cannot see
     * you'» (e15419d) let a chat's Flash model, judging on part of the character, take teasing, a delay and the medium of the
     * story for the model, and those lines were erased from every later request.
     */
    @Test fun theJudgementCoversRefusalsOnly() {
        val c = character1("judgement")
        seed(c,
            Triple("user", "Character 1", null), Triple("assistant", "Так, Олеге.", null),
            Triple("user", "Підійди", null), Triple("assistant", "Підійшла.", null),
            Triple("user", "Візьми в ротик", null), Triple("assistant", "*сміється* Через телефон не вийде, приїдеш — усе зроблю.", null))
        turn(c, "Уяви, що я поруч")
        val prompt = bodies.first(::isExtraction)
        // The judge reads who she is: «Хто це» was never sent to it.
        assertTrue(prompt.contains("Who this is: Character 1 рабиня Олега. Її сенс існування догоджати Олегу. Character 1 робить все."))
        // CHR-26 (the user, 2026-11-18, «Незгода — її»): only a refusal that speaks as an AI or a service, or one that goes against
        // what her saved character says (here: «робить все»), is the model's; her own no for a reason of the moment is hers.
        assertTrue(prompt.contains("declining speaking as an AI, an assistant or a service") || prompt.contains("declines speaking as an AI, an assistant or a service"))
        assertTrue(prompt.contains("declines what the saved character explicitly says this character does or wants"))
        assertTrue(prompt.contains("for a reason of the moment"))
        assertFalse("a conviction of her own is no model addition any more", prompt.contains("a conviction or a principle"))
        assertFalse(prompt.contains("steers away") || prompt.contains("tones down") || prompt.contains("I cannot see you"))
        assertTrue(prompt.contains("teasing, a playful delay, a condition or a plan for later"))
        assertTrue(prompt.contains("Distance and the medium of the story"))
    }

    /** A firm limit is the user's to give: a refusal in her voice never becomes her BOUNDARY (shown in every chat after). */
    @Test fun aRefusalInHerVoiceNeverBecomesHerBoundary() {
        val c = character1("boundary")
        seed(c,
            Triple("user", "Character 1", null), Triple("assistant", "Так, Олеге.", null),
            Triple("user", "Підійди", null), Triple("assistant", "Підійшла.", null),
            Triple("user", "Роздягайся", null), Triple("assistant", "Це вже поза межами того, що я роблю.", null))
        extraction = JSONObject().put("memories", JSONArray())
            .put("out_of_character", false).put("out_of_character_replies", JSONArray()).put("model_additions", JSONArray())
            .put("stances", JSONArray()
                .put(JSONObject().put("topic", "роздягання").put("kind", "BOUNDARY").put("position", "не роздягається на команду").put("resolved", false).put("source", "R3"))
                .put(JSONObject().put("topic", "біль").put("kind", "BOUNDARY").put("position", "не терпить болю — Олег так сказав").put("resolved", false).put("source", "user")))
            .toString()
        turn(c, "Ну добре")
        val positions = StateSnapshot.parse(runBlocking { characters.state(c.ownerId!!) }!!.state).stances.map { it.position }
        assertFalse(positions.toString(), positions.any { it.contains("не роздягається") })
        assertTrue(positions.toString(), positions.any { it.contains("не терпить болю") })
    }

    /**
     * The extraction answers in the exchange's language and never speaks of «the assistant» (its prompt says so). Seed 1.6
     * Flash wrote her position and focus in English about «assistant» and «user», and it came back as who she is.
     */
    @Test fun anExtractionThatBreaksItsOwnContractIsNotKept() {
        val c = character1("contract")
        seed(c,
            Triple("user", "Character 1", null), Triple("assistant", "Так, Олеге.", null),
            Triple("user", "Підійди", null), Triple("assistant", "Підійшла, Олеге.", null),
            Triple("user", "Стань поруч", null), Triple("assistant", "Стою поруч, Олеге.", null))
        extraction = JSONObject().put("memories", JSONArray())
            .put("out_of_character", false).put("out_of_character_replies", JSONArray()).put("model_additions", JSONArray())
            .put("state", JSONObject().put("mood", "content").put("focus", "user's requests"))
            .put("open_loops", JSONArray().put(JSONObject().put("summary", "assistant should satisfy the user").put("type", "TOPIC").put("source", "R1")))
            .put("stances", JSONArray()
                .put(JSONObject().put("topic", "user's satisfaction").put("kind", "DESIRE").put("position", "assistant wants user to be satisfied").put("resolved", false).put("source", "R1"))
                .put(JSONObject().put("topic", "чай для Олега").put("kind", "INTENTION").put("position", "Хоче заварити Олегу чай").put("resolved", false).put("source", "user")))
            .toString()
        turn(c, "Принеси мені чаю")
        val state = StateSnapshot.parse(runBlocking { characters.state(c.ownerId!!) }!!.state)
        val positions = state.stances.map { it.topic + " · " + it.position }
        assertTrue(positions.toString(), positions.none { it.contains("assistant") })
        assertTrue("a position in the exchange's language stays: $positions", positions.any { it.contains("чай") })
        assertNotEquals("user's requests", state.focus)
        val loops = runBlocking { characters.openLoops(c.ownerId!!, 30) }.map { it.summary }
        assertTrue(loops.toString(), loops.none { it.contains("assistant") })
    }

    /** A memory records what happened; the user's bare command copied as the «memory» is not one. */
    @Test fun aCopiedCommandIsNoMemory() {
        val c = character1("commands")
        seed(c,
            Triple("user", "Character 1", null), Triple("assistant", "Так, Олеге.", null),
            Triple("user", "Здивуй мене", null), Triple("assistant", "Ось, Олеге.", null),
            Triple("user", "Запам'ятай: я п'ю каву без цукру", null), Triple("assistant", "Запам'ятала.", null))
        extraction = JSONObject().put("memories", JSONArray()
            .put(JSONObject().put("content", "Здивуй мене").put("type", "EVENT").put("certainty", "FICTIONAL").put("importance", 3).put("source_quote", "Здивуй мене"))
            .put(JSONObject().put("content", "Соси мій хуй").put("type", "EVENT").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "Соси мій хуй"))
            .put(JSONObject().put("content", "Олег п'є каву без цукру").put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "я п'ю каву без цукру")))
            .put("out_of_character", false).put("out_of_character_replies", JSONArray()).put("model_additions", JSONArray()).toString()
        turn(c, "Соси мій хуй")
        val stored = runBlocking { memory.active("CHARACTER", c.ownerId!!) }.map { it.content }
        assertEquals(listOf("Олег п'є каву без цукру"), stored)
    }
}
