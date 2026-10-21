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

import dev.flak.ai.domain.character.OpenLoopLife

/**
 * The memory model of the character audit (the user, 2026-10-17: «Так, роби за цим планом»): a moment of a scene is the
 * conversation's, never a memory (MEM-11); one stored before is its chat's alone (MEM-12); «now» has one owner and a pause
 * ends it (CTX-10); an open topic lives by its kind (CTX-11). Every request assertion reads the body the mock provider received.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterMemoryModelTest {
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
    @Volatile private var extraction: JSONObject = JSONObject().put("memories", JSONArray())
    private val hour = 3_600_000L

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

    private fun ksyusha(): Character = Character(id = "ksy-model", name = "Ксюха", memoryMode = "AUTOMATIC",
        instructions = "Закохана сусідка 22 роки. Кохає Макса.").also { runBlocking { characters.save(it) } }

    private fun chat(c: Character) = Conversation.character(c).also { runBlocking { dao.save(it) } }

    private fun lines(chat: Conversation, start: Long, vararg pairs: Pair<String, String>) = runBlocking {
        pairs.forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = chat.id, role = role, text = text, status = "Completed", created = start + i * 1000L)) }
    }

    private fun send(c: Conversation, text: String): String = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        bodies.drop(before).first { it.contains("\"stream\":true") && !it.contains("You maintain long-term memory") }
    }

    private fun candidate(content: String, type: String, quote: String) =
        JSONObject().put("content", content).put("type", type).put("certainty", "CONFIRMED").put("importance", 4).put("subject", "USER").put("source_quote", quote)

    /** rc.45 backup: 28 of Ksyusha's 49 memories were moments of one scene. What lasts beyond the moment stays. */
    @Test fun aMomentOfASceneIsNeverAMemory() {
        val c = ksyusha()
        val chat = chat(c)
        lines(chat, System.currentTimeMillis() - 60_000, "user" to "Обнімаю тебе міцно", "assistant" to "Ммм, тепло.",
            "user" to "Зараз 6 ранку", "assistant" to "Рано ще.", "user" to "Ти моя дружина, я зроблю тобі пропозицію", "assistant" to "Я чекала цього.",
            "user" to "Я не люблю каву, п'ю тільки чай", "assistant" to "Запам'ятаю.")
        extraction = JSONObject().put("memories", JSONArray()
            .put(candidate("Макс обійняв Ксюху", "EVENT", "Обнімаю тебе міцно"))
            .put(candidate("Зараз 6 ранку", "OTHER", "Зараз 6 ранку"))
            .put(candidate("Макс назвав Ксюху дружиною і пообіцяв пропозицію", "RELATIONSHIP", "Ти моя дружина, я зроблю тобі пропозицію"))
            .put(candidate("Макс не любить каву, п'є чай", "PREFERENCE", "Я не люблю каву, п'ю тільки чай")))
        runBlocking { withTimeout(20_000) { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(chat.id)!!, provider, model, withState = true) } }
        val stored = runBlocking { memory.active("CHARACTER", c.id) }.map { it.content }
        assertTrue("what is between them stays: $stored", stored.any { it.contains("дружиною") })
        assertTrue("a lasting fact about him stays: $stored", stored.any { it.contains("каву") })
        assertFalse("a moment of the scene is no memory: $stored", stored.any { it.contains("обійняв") })
        assertFalse("a moment of the day is no memory: $stored", stored.any { it.contains("6 ранку") })
        val prompt = bodies.last { it.contains("You maintain long-term memory") }
        assertTrue("the extraction is told so", prompt.contains("is never a memory: the conversation and its summary keep it"))
        // MEM-14: offered only the lasting kinds, the model filed the scene's moments as LONG_TERM (backup 2026-10-21). A moment
        // has its own type, which FlaK leaves to the conversation; no other kind is offered.
        assertTrue("a moment has a type of its own", prompt.contains("\\\"type\\\":\\\"PREFERENCE|LONG_TERM|RELATIONSHIP|EVENT\\\""))
        assertTrue("and FlaK does not keep it", prompt.contains("give such a line the type EVENT and FlaK leaves it to the conversation"))
        assertFalse("the extraction is not asked for a scene focus any more", prompt.contains("\\\"focus\\\""))
    }

    /**
     * MEM-15 (backup 2026-10-21): on the user's «Люблю тебе. Дуже сильно» Ksyusha answered «Так, що аж десь під грудьми тягне»,
     * and the memory «Ксюша каже, що любить Макса дуже сильно, так, що аж під грудьми тягне» went with every request — her
     * «аж під грудьми стиснуло» came back five times. A memory in her words is her reply retold, not what the user said.
     */
    @Test fun aMemoryInHerWordsIsHerReplyRetold() {
        val c = ksyusha()
        val chat = chat(c)
        lines(chat, System.currentTimeMillis() - 60_000,
            "user" to "Люблю тебе. Дуже сильно", "assistant" to "І я тебе. Так, що аж десь під грудьми тягне ❤️ Стою тут у коридорі, посміхаюсь як дурна",
            "user" to "Я хочу з тобою на море влітку", "assistant" to "На море влітку? Я за!",
            "user" to "Я працюю водієм автобуса", "assistant" to "Водієм? Серйозно? Ого.")
        extraction = JSONObject().put("memories", JSONArray()
            .put(candidate("Ксюха каже, що любить Макса дуже сильно, так, що аж під грудьми тягне.", "RELATIONSHIP", "Люблю тебе. Дуже сильно").put("subject", "OWNER"))
            .put(candidate("Макс хоче поїхати з Ксюхою на море влітку.", "PREFERENCE", "Я хочу з тобою на море влітку"))
            .put(candidate("Макс працює водієм автобуса.", "LONG_TERM", "Я працюю водієм автобуса")))
        runBlocking { withTimeout(20_000) { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(chat.id)!!, provider, model, withState = true) } }
        val stored = runBlocking { memory.active("CHARACTER", c.id) }.map { it.content }
        assertFalse("her words are her reply retold: $stored", stored.any { it.contains("грудьми") })
        assertTrue("words in a row from the user's own line stay his: $stored", stored.any { it.contains("на море влітку") })
        assertTrue("a fact she only echoed stays: $stored", stored.any { it.contains("водієм автобуса") })
        val prompt = bodies.last { it.contains("You maintain long-term memory") }
        assertTrue(prompt.contains("never in the words of Ксюха's replies"))
        // The rule itself: three words in a row of hers that no user line has, one of them a word the user never used.
        val replies = listOf("І я тебе люблю, Максе. Так, що аж під грудьми тягне")
        assertTrue(dev.flak.ai.domain.character.MemoryGrounding.borrowsReply("Ксюша любить так, що аж під грудьми тягне", replies, listOf("Люблю тебе")))
        assertFalse("the user's words she repeated are the user's", dev.flak.ai.domain.character.MemoryGrounding.borrowsReply("Макс сказав: я тебе люблю", replies, listOf("Я тебе люблю")))
        assertFalse("short words of hers alone are no phrase of hers", dev.flak.ai.domain.character.MemoryGrounding.borrowsReply("так що аж", replies, listOf("Люблю тебе")))
    }

    /** A moment stored before MEM-11 with whatever certainty the model gave it stays in its chat; a lasting fact goes everywhere. */
    @Test fun anOldMomentOfASceneStaysInItsChat() {
        val c = ksyusha()
        val there = chat(c)
        val here = chat(c)
        runBlocking {
            for ((type, content) in listOf("EVENT" to "Макс мазав крем на дивані ZXQ-EVENT", "RELATIONSHIP" to "Макс подарував крем на дивані ZXQ-REL"))
                memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = type, certainty = "CONFIRMED", content = content, importance = 3,
                    subject = "USER", sourceConversationId = there.id, created = System.currentTimeMillis() - hour, updated = System.currentTimeMillis() - hour))
        }
        val elsewhere = send(here, "Пам'ятаєш крем на дивані?")
        assertFalse("a moment of the other chat's scene stays there", elsewhere.contains("ZXQ-EVENT"))
        assertTrue("what is between them travels", elsewhere.contains("ZXQ-REL"))
        assertTrue("in its own chat the moment is still told", send(there, "Пам'ятаєш крем на дивані?").contains("ZXQ-EVENT"))
    }

    /**
     * «Now» after a pause (CTX-10): a scene set before 7 quiet hours is told as where they were, not what is happening; the
     * extraction's focus, a second store of the scene, is not told at all. Without a pause the scene stands.
     */
    @Test fun aPauseEndsTheSceneButNotThePlace() {
        val c = ksyusha()
        val chat = chat(c)
        val start = System.currentTimeMillis() - 8 * hour
        runBlocking {
            visual.save(VisualState(conversationId = chat.id, characterId = c.id, world = CharacterWorld(characterLocation = "вдома ZXQ-HOME",
                characterActivity = "мастить попу кремом ZXQ-ACT", updated = start - 1000).toJson()))
            characters.save(CharacterState(characterId = c.id, state = dev.flak.ai.domain.character.StateSnapshot(focus = "догляд ZXQ-FOCUS", focusChat = chat.id, focusAt = start - 1000).toJson().toString(),
                lastInteractionAt = start + 2000))
        }
        lines(chat, start, "user" to "Привіт", "assistant" to "Привіт)", "user" to "Як ти?")
        // The newest line seven hours ago: the history ends with a pause.
        runBlocking { dao.save(Message(conversationId = chat.id, role = "assistant", text = "Добре", status = "Completed", created = System.currentTimeMillis() - 7 * hour)) }
        val body = send(chat, "Я вдома")
        assertTrue("the place stays: ${body.takeLast(1500)}", body.contains("ZXQ-HOME"))
        assertTrue("said as before the pause", body.contains("set before a pause of about 7 hours"))
        assertFalse("what she did before the pause is not now", body.contains("ZXQ-ACT"))
        assertFalse("the focus is no longer told", body.contains("ZXQ-FOCUS"))

        val calm = chat(c)
        val t = System.currentTimeMillis() - 30 * 60_000
        runBlocking { visual.save(VisualState(conversationId = calm.id, characterId = c.id, world = CharacterWorld(characterLocation = "вдома ZXQ-HOME",
            characterActivity = "мастить попу кремом ZXQ-ACT", updated = t - 1000).toJson())) }
        lines(calm, t, "user" to "Привіт", "assistant" to "Привіт)")
        assertTrue("without a pause the scene stands", send(calm, "Я вдома").contains("ZXQ-ACT"))
    }

    @Test fun theWorldAfterAPauseIsOneRuleForEveryReader() {
        val now = 100 * hour
        val world = CharacterWorld(characterLocation = "вдома", characterActivity = "мастить крем", characterClothing = "халат", present = "Макс", updated = now - 8 * hour)
        val paused = world.now(photoAt = 0, lastMessageAt = now - 7 * hour, now = now)
        assertEquals("вдома", paused.characterLocation)
        assertEquals("", paused.characterActivity); assertEquals("", paused.characterClothing); assertEquals("", paused.present)
        assertTrue(paused.describe("Ксюха").contains("before a pause of about 7 hours"))
        assertEquals("an hour of quiet is no pause", world, world.now(0, now - hour, now))
        assertEquals("a scene set after the last line (this turn) stands", world.copy(updated = now - 10), world.copy(updated = now - 10).now(0, now - 7 * hour, now))
    }

    /** rc.45: 23 of 54 topics were OPEN TASKs of one evening. A task of the moment expires; a promise does not. */
    @Test fun anOpenTopicLivesByItsKind() {
        val now = 1_000 * hour
        fun loop(type: String, age: Long) = OpenLoop(characterId = "x", type = type, summary = "s", created = now - age, lastMentioned = now - age)
        assertTrue(OpenLoopLife.live(loop("TASK", 5 * hour), now)); assertFalse(OpenLoopLife.live(loop("TASK", 7 * hour), now))
        assertTrue(OpenLoopLife.live(loop("PLAN", 70 * hour), now)); assertFalse(OpenLoopLife.live(loop("PLAN", 73 * hour), now))
        assertFalse(OpenLoopLife.live(loop("QUESTION", 8 * 24 * hour), now))
        assertTrue("a promise waits until it is kept", OpenLoopLife.live(loop("PROMISE", 30 * 24 * hour), now))

        val c = ksyusha()
        val chat = chat(c)
        val old = System.currentTimeMillis() - 7 * hour
        runBlocking {
            characters.save(OpenLoop(characterId = c.id, conversationId = chat.id, type = "TASK", summary = "Подай рушник ZXQ-TASK", created = old, lastMentioned = old))
            characters.save(OpenLoop(characterId = c.id, conversationId = chat.id, type = "PROMISE", summary = "Обіцяв поїхати на море ZXQ-PROMISE", created = old, lastMentioned = old))
        }
        val body = send(chat, "Подай рушник. І пам'ятаєш, я обіцяв поїхати на море?")
        assertTrue("a promise is told", body.contains("ZXQ-PROMISE"))
        assertFalse("a task of seven hours ago is not", body.contains("ZXQ-TASK"))
        val prompt = bodies.lastOrNull { it.contains("You maintain long-term memory") }
        if (prompt != null) assertFalse("nor shown to the extraction", prompt.contains("ZXQ-TASK"))
    }
}
