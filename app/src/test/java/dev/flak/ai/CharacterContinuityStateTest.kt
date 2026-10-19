package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.domain.context.CharacterWorld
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
 * The user's spec of 2026-10-16 (after the «character_lifelike» report): one state of «now» read by the chat and the photo
 * (CTX-05), memories updated rather than only added (CTX-04), a short role reminder right before the message it answers and
 * the character's own dialogue examples (CTX-06). Every request assertion reads the body the mock provider received.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterContinuityStateTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** What the extraction model answers. */
    @Volatile private var extraction: JSONObject = JSONObject()

    private fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
        JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") -> answer(extraction.toString())
                body.contains("Update the earlier-conversation summary") -> TestServer.sse(Fixtures.chunk("SUMMARY"), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun character(id: String, examples: String = "") = Character(id = id, name = "Ксюша", memoryMode = "AUTOMATIC",
        instructions = "Ти Ксюша.", profile = dev.flak.ai.domain.character.CharacterProfile(dialogueExamples = examples).toJson().toString())

    private fun extract(c: Conversation, ch: Character) = runBlocking {
        withTimeout(20_000) { continuity.extract("CHARACTER", ch.id, ch.name, dao.conversation(c.id)!!, provider, model, withState = true) }
    }

    private fun send(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).last { !it.contains("You maintain long-term memory") && !it.contains("CHARACTER_TURN_DECISION") && !it.contains("RUNTIME_TRUTH_CHECK") && !it.contains("earlier-conversation summary") })
    }

    private fun everything(body: JSONObject) = body.getJSONArray("messages").let { a -> (0 until a.length()).joinToString("\n") { a.getJSONObject(it).getString("content") } }

    // --- CTX-05: one state of «now» ---

    @Test fun aNewPlaceReplacesTheOldSceneAndClothingAloneNeverMovesIt() {
        val shower = CharacterWorld().applyScene(JSONObject().put("location", "the shower").put("clothing", "nothing").put("activity", "washing her hair"), "m1", "CHARACTER", 1_000)
        val kitchen = shower.applyScene(JSONObject().put("location", "the kitchen").put("activity", "making coffee"), "m2", "CHARACTER", 2_000)
        assertEquals("the kitchen", kitchen.characterLocation)
        assertEquals("the shower's clothing does not follow her to the kitchen", "", kitchen.characterClothing)
        assertEquals("making coffee", kitchen.characterActivity)
        val robe = kitchen.applyScene(JSONObject().put("clothing", "a bathrobe"), "m3", "CHARACTER", 3_000)
        assertEquals("clothing alone keeps the place", "the kitchen", robe.characterLocation)
        assertEquals("making coffee", robe.characterActivity)
        assertEquals("an older line never overrides a newer scene", robe, robe.applyScene(JSONObject().put("location", "the bedroom"), "m0", "CHARACTER", 500))
        val moved = robe.applyUserDelta(JSONObject().put("subject", "CHARACTER").put("location", "the bedroom").put("source_quote", "йди в спальню"), "Ксюш, йди в спальню", "m4", 4_000)
        assertEquals("the bedroom", moved.characterLocation)
        assertEquals("the user moved her: the robe and the coffee belonged to the kitchen", "", moved.characterClothing + moved.characterActivity)
        assertEquals("USER", moved.sceneSource)
        assertEquals(robe.characterClothing, CharacterWorld.parse(robe.toJson()).characterClothing)
    }

    @Test fun herLineSetsTheSceneTheChatAndThePhotoReadButNotAReplyThatWasNotHer() {
        val ch = character("scene")
        val c = Conversation.character(ch)
        runBlocking {
            characters.save(ch); dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Що робиш?", created = 1_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Стою з тобою на кухні в халаті, варю каву.", status = "Completed", created = 1_001))
        }
        extraction = JSONObject().put("memories", JSONArray()).put("scene", JSONObject().put("location", "the kitchen").put("clothing", "a bathrobe")
            .put("activity", "making coffee").put("present", "the user").put("source", "R1"))
        extract(c, ch)
        val world = CharacterWorld.parse(runBlocking { visual.state(c.id) }?.world)
        assertEquals("the kitchen", world.characterLocation)
        assertEquals("a bathrobe", world.characterClothing)
        assertEquals("CHARACTER", world.sceneSource)

        // A reply judged out of role sets nothing.
        val c2 = Conversation.character(ch)
        runBlocking {
            dao.save(c2)
            dao.save(Message(conversationId = c2.id, role = "user", text = "Де ти?", created = 2_000))
            dao.save(Message(conversationId = c2.id, role = "assistant", text = "Я лише ШІ й не маю тіла.", status = "Completed", created = 2_001))
        }
        extraction = JSONObject().put("memories", JSONArray()).put("out_of_character_replies", JSONArray().put("R1"))
            .put("scene", JSONObject().put("location", "a server room").put("source", "R1"))
        extract(c2, ch)
        assertTrue("an out-of-role reply sets no scene", CharacterWorld.parse(runBlocking { visual.state(c2.id) }?.world).isEmpty)
    }

    // --- CTX-04: memories are updated, not only added ---

    @Test fun aNewFactReplacesTheOldOneAndWhatTheUserEnteredStays() {
        val ch = character("mem")
        val c = Conversation.character(ch)
        val old = MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = "Користувач живе в Києві", importance = 4, subject = "USER", created = 1_000, updated = 1_000)
        val entered = MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, type = "USER_DEFINED", certainty = "USER_DEFINED", content = "Користувач любить каву без цукру", importance = 4, subject = "USER", created = 1_000, updated = 1_000)
        runBlocking {
            characters.save(ch); dao.save(c); memory.save(old); memory.save(entered)
            dao.save(Message(conversationId = c.id, role = "user", text = "Я переїхав до Львова минулого тижня.", created = 5_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Ого, Львів!", status = "Completed", created = 5_001))
        }
        // Known memories are listed as M1, M2 in the order the store returns them: find the labels the prompt used.
        extraction = JSONObject()
        extract(c, ch)
        val prompt = bodies.last { it.contains("You maintain long-term memory") }
        assertTrue("known memories carry labels", Regex("- M\\d \\[about USER").containsMatchIn(prompt))
        assertTrue("the extractor is asked for updates", prompt.contains("\\\"supersedes\\\"") || prompt.contains("supersedes"))
        fun label(text: String) = Regex("- (M\\d) \\[[^]]*] ${Regex.escape(text)}").find(JSONObject(prompt).getJSONArray("messages").getJSONObject(0).getString("content"))!!.groupValues[1]
        val kyiv = label("Користувач живе в Києві")
        val coffee = label("Користувач любить каву без цукру")

        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "Нагадую: я тепер у Львові живу.", created = 6_000)) }
        extraction = JSONObject().put("memories", JSONArray().put(JSONObject().put("content", "Користувач живе у Львові").put("subject", "USER")
            .put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "я тепер у Львові живу")
            .put("supersedes", JSONArray().put(kyiv).put(coffee))))
        extract(c, ch)
        val all = runBlocking { memory.active("CHARACTER", ch.id) }.map { it.content }
        assertTrue("the new fact is stored", all.contains("Користувач живе у Львові"))
        assertFalse("the replaced one is no longer current", all.contains("Користувач живе в Києві"))
        assertTrue("what the user entered is never replaced from a chat", all.contains("Користувач любить каву без цукру"))
        val body = send(c, "Де я живу?")
        assertFalse("a replaced fact is never sent again", everything(body).contains("живе в Києві"))
    }

    // --- CTX-06: the role reminder and dialogue examples ---

    @Test fun theRoleReminderStandsRightBeforeTheMessageAndTheExamplesTravelWithTheProfile() {
        val ch = character("voice", examples = "Ти: як справи?\nКсюша: та норм) а в тебе?")
        val c = Conversation.character(ch)
        runBlocking { characters.save(ch); dao.save(c) }
        val body = send(c, "Привіт")
        val messages = body.getJSONArray("messages")
        val beforeLast = messages.getJSONObject(messages.length() - 2)
        assertEquals("system", beforeLast.getString("role"))
        assertTrue("the reminder is next to the message it answers: ${beforeLast.getString("content").take(200)}",
            beforeLast.getString("content").contains("Reminder: answer the next message as Ксюша"))
        assertTrue("the examples are in the request", everything(body).contains("Ксюша: та норм) а в тебе?"))
        assertTrue("told as her voice, not as events", everything(body).contains("Dialogue examples (the character's voice; not events that happened)"))
    }

    /**
     * Pixel 10, 6.0.0-rc.1, Юля: the user's «Твоя мама підходить» is her mother, yet she answered «з твоєю мамою» about her own,
     * and the extraction kept «Максова мама» and «спільна мама». The reply is told whose «твоя» is right before the message it answers.
     */
    @Test fun theReplyIsToldWhoseTheUsersYoursIs() {
        val ch = character("ownership")
        val c = Conversation.character(ch)
        runBlocking { characters.save(ch); dao.save(c) }
        val body = send(c, "Твоя мама підходить")
        val messages = body.getJSONArray("messages")
        val beforeLast = messages.getJSONObject(messages.length() - 2).getString("content")
        assertTrue("next to the message: ${beforeLast.take(300)}", beforeLast.contains("«твоя/твій…» is yours (Ксюша's)"))
    }
}
