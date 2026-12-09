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

    private fun character1(): Character = Character(id = "ksy-model", name = "Character 1", memoryMode = "AUTOMATIC",
        instructions = "Закохана сусідка 22 роки. Кохає Олега.").also { runBlocking { characters.save(it) } }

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

    /** rc.45 backup: 28 of Character 1's 49 memories were moments of one scene. What lasts beyond the moment stays. */
    @Test fun aMomentOfASceneIsNeverAMemory() {
        val c = character1()
        val chat = chat(c)
        lines(chat, System.currentTimeMillis() - 60_000, "user" to "Обнімаю тебе міцно", "assistant" to "Ммм, тепло.",
            "user" to "Зараз 6 ранку", "assistant" to "Рано ще.", "user" to "Ти моя дружина, я зроблю тобі пропозицію", "assistant" to "Я чекала цього.",
            "user" to "Я не люблю каву, п'ю тільки чай", "assistant" to "Запам'ятаю.")
        extraction = JSONObject().put("memories", JSONArray()
            .put(candidate("Олег обійняв Анюху", "EVENT", "Обнімаю тебе міцно"))
            .put(candidate("Зараз 6 ранку", "OTHER", "Зараз 6 ранку"))
            .put(candidate("Олег назвав Анюху дружиною і пообіцяв пропозицію", "RELATIONSHIP", "Ти моя дружина, я зроблю тобі пропозицію"))
            .put(candidate("Олег не любить каву, п'є чай", "PREFERENCE", "Я не люблю каву, п'ю тільки чай")))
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
        assertTrue("a moment has a type of its own", prompt.contains("\\\"type\\\":\\\"PREFERENCE|PERSONAL_FACT|LONG_TERM|RELATIONSHIP|EVENT\\\""))
        assertTrue("and FlaK does not keep it", prompt.contains("give such a line the type EVENT and FlaK leaves it to the conversation"))
        assertFalse("the extraction is not asked for a scene focus any more", prompt.contains("\\\"focus\\\""))
    }

    /**
     * MEM-15 (backup 2026-10-21): on the user's «Люблю тебе. Дуже сильно» Character 1 answered «Так, що аж десь під грудьми тягне»,
     * and the memory «Character 1 каже, що любить Олега дуже сильно, так, що аж під грудьми тягне» went with every request — her
     * «аж під грудьми стиснуло» came back five times. A memory in her words is her reply retold, not what the user said.
     */
    @Test fun aMemoryInHerWordsIsHerReplyRetold() {
        val c = character1()
        val chat = chat(c)
        lines(chat, System.currentTimeMillis() - 60_000,
            "user" to "Люблю тебе. Дуже сильно", "assistant" to "І я тебе. Так, що аж десь під грудьми тягне ❤️ Стою тут у коридорі, посміхаюсь як дурна",
            "user" to "Я хочу з тобою на море влітку", "assistant" to "На море влітку? Я за!",
            "user" to "Я працюю водієм автобуса", "assistant" to "Водієм? Серйозно? Ого.")
        extraction = JSONObject().put("memories", JSONArray()
            .put(candidate("Character 1 каже, що любить Олега дуже сильно, так, що аж під грудьми тягне.", "RELATIONSHIP", "Люблю тебе. Дуже сильно").put("subject", "OWNER"))
            .put(candidate("Олег хоче поїхати з Анюхою на море влітку.", "PREFERENCE", "Я хочу з тобою на море влітку"))
            .put(candidate("Олег працює водієм автобуса.", "LONG_TERM", "Я працюю водієм автобуса")))
        runBlocking { withTimeout(20_000) { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(chat.id)!!, provider, model, withState = true) } }
        val stored = runBlocking { memory.active("CHARACTER", c.id) }.map { it.content }
        assertFalse("her words are her reply retold: $stored", stored.any { it.contains("грудьми") })
        assertTrue("words in a row from the user's own line stay his: $stored", stored.any { it.contains("на море влітку") })
        assertTrue("a fact she only echoed stays: $stored", stored.any { it.contains("водієм автобуса") })
        val prompt = bodies.last { it.contains("You maintain long-term memory") }
        assertTrue(prompt.contains("never in the words of Character 1's replies"))
        // The rule itself: three words in a row of hers that no user line has, one of them a word the user never used.
        val replies = listOf("І я тебе люблю, Олеге. Так, що аж під грудьми тягне")
        assertTrue(dev.flak.ai.domain.character.MemoryGrounding.borrowsReply("Character 1 любить так, що аж під грудьми тягне", replies, listOf("Люблю тебе")))
        assertFalse("the user's words she repeated are the user's", dev.flak.ai.domain.character.MemoryGrounding.borrowsReply("Олег сказав: я тебе люблю", replies, listOf("Я тебе люблю")))
        assertFalse("short words of hers alone are no phrase of hers", dev.flak.ai.domain.character.MemoryGrounding.borrowsReply("так що аж", replies, listOf("Люблю тебе")))
    }

    /** A moment stored before MEM-11 with whatever certainty the model gave it stays in its chat; a lasting fact goes everywhere. */
    @Test fun anOldMomentOfASceneStaysInItsChat() {
        val c = character1()
        val there = chat(c)
        val here = chat(c)
        runBlocking {
            for ((type, content) in listOf("EVENT" to "Олег мазав крем на дивані ZXQ-EVENT", "RELATIONSHIP" to "Олег подарував крем на дивані ZXQ-REL"))
                memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = type, certainty = "CONFIRMED", content = content, importance = 3,
                    subject = "USER", sourceConversationId = there.id, created = System.currentTimeMillis() - hour, updated = System.currentTimeMillis() - hour))
        }
        val elsewhere = send(here, "Пам'ятаєш крем на дивані?")
        assertFalse("a moment of the other chat's scene stays there", elsewhere.contains("ZXQ-EVENT"))
        assertTrue("what is between them travels", elsewhere.contains("ZXQ-REL"))
        assertTrue("in its own chat the moment is still told", send(there, "Пам'ятаєш крем на дивані?").contains("ZXQ-EVENT"))
    }

    /**
     * The owner, 2026-12-09: «вчора я сказав що йду спати … сьогодні я написав привіт і вона побажала надобраніч». The scene the
     * evening wrote a minute after its last line (the extraction runs after the reply) counted as newer than the pause and was
     * told as now; and from the morning's second line on no pause was seen at all (KON-01). Neither message may get last night.
     */
    @Test fun lastNightsSceneIsNotNowInTheMorningOnTheFirstOrTheSecondLine() {
        val c = character1()
        val chat = chat(c)
        val evening = System.currentTimeMillis() - 10 * hour
        lines(chat, evening, "user" to "Все, я йду спати", "assistant" to "Солодких снів")
        runBlocking {
            visual.save(VisualState(conversationId = chat.id, characterId = c.id, world = CharacterWorld(characterLocation = "вдома ZXQ-HOME",
                characterActivity = "лягає спати ZXQ-SLEEP", present = "Олег лягає спати ZXQ-PRESENT", updated = evening + 60_000).toJson()))
        }
        val first = send(chat, "Привіт")
        assertFalse("the first morning line does not get last night's scene: ${first.takeLast(1500)}", first.contains("ZXQ-SLEEP") || first.contains("ZXQ-PRESENT"))
        assertTrue("the place is told as before the pause", first.contains("set before a pause of about"))
        val second = send(chat, "Як ти?")
        assertFalse("nor does the second: ${second.takeLast(1500)}", second.contains("ZXQ-SLEEP") || second.contains("ZXQ-PRESENT"))
    }

    /**
     * «Now» after a pause (CTX-10): a scene set before 7 quiet hours is told as where they were, not what is happening; the
     * extraction's focus, a second store of the scene, is not told at all. Without a pause the scene stands.
     */
    @Test fun aPauseEndsTheSceneButNotThePlace() {
        val c = character1()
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
        val world = CharacterWorld(characterLocation = "вдома", characterActivity = "мастить крем", characterClothing = "халат", present = "Олег", updated = now - 8 * hour)
        val paused = world.now(photoAt = 0, lastMessageAt = now - 7 * hour, now = now)
        assertEquals("вдома", paused.characterLocation)
        assertEquals("", paused.characterActivity); assertEquals("", paused.characterClothing); assertEquals("", paused.present)
        assertTrue(paused.describe("Character 1").contains("before a pause of about 7 hours"))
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

        val c = character1()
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

    @Test fun timeoutClassifierInheritsEpisodeAndEverydayArrangementSurvivesIntimateEpisode() {
        assertEquals(
            dev.flak.ai.domain.character.AdultWordsSection.Moment.UNKNOWN,
            dev.flak.ai.domain.character.AdultMoment.parse(""),
        )
        val now = 1_000 * hour
        val history = listOf(
            Message(conversationId = "c", role = "user", text = "хочу тебе", created = now - 20 * 60_000L),
            Message(conversationId = "c", role = "assistant", text = "іді сюди", status = "Completed", meta = "{\"contextSubstagesMs\":{\"speechMoment\":\"AROUSED\"}}", created = now - 19 * 60_000L),
            Message(conversationId = "c", role = "user", text = "а потім?", created = now - 10 * 60_000L),
        )
        assertEquals(
            dev.flak.ai.domain.character.AdultWordsSection.Moment.AROUSED,
            dev.flak.ai.domain.character.AdultMoment.resolveEpisodeMoment(
                dev.flak.ai.domain.character.AdultWordsSection.Moment.UNKNOWN,
                history,
                now,
            ),
        )

        // Clarification #1: evening flirt -> 5 min later "у суботу зустрічаємось о шостій" -> next day
        // the character still remembers the Saturday arrangement in an everyday chat, while the intimate preference is quarantined.
        val c = character1()
        val chat = chat(c)
        val evening = System.currentTimeMillis() - 14 * hour
        runBlocking {
            val uFlirt = Message(conversationId = chat.id, role = "user", text = "сьогодні хочу дику, не слухняну", created = evening)
            val aFlirt = Message(conversationId = chat.id, role = "assistant", text = "мм, іди сюди", status = "Completed", meta = "{\"contextSubstagesMs\":{\"speechMoment\":\"AROUSED\"}}", created = evening + 30_000L)
            val uPlan = Message(conversationId = chat.id, role = "user", text = "у суботу зустрічаємось о шостій", created = evening + 5 * 60_000L)
            val aPlan = Message(conversationId = chat.id, role = "assistant", text = "домовились, буду чекати", status = "Completed", meta = "{\"contextSubstagesMs\":{\"speechMoment\":\"NONE\"}}", created = evening + 5 * 60_000L + 30_000L)
            listOf(uFlirt, aFlirt, uPlan, aPlan).forEach { dao.save(it) }
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "PREFERENCE", certainty = "CONFIRMED", content = "хоче сьогодні дику ZXQ-INTIMATE", sourceConversationId = chat.id, sourceMessageId = uFlirt.id, created = evening))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "LONG_TERM", certainty = "CONFIRMED", content = "у суботу зустрічаємось о шостій ZXQ-SAT", sourceConversationId = chat.id, sourceMessageId = uPlan.id, created = evening + 5 * 60_000L))
        }
        val nextDayChat = chat(c)
        val body = send(nextDayChat, "Доброго ранку, що у нас в суботу?")
        assertFalse("intimate preference must stay quarantined", body.contains("ZXQ-INTIMATE"))
        assertTrue("everyday arrangement from same 30-min conversation must be remembered next day", body.contains("ZXQ-SAT"))
    }

    @Test fun roleDifferentiationJealousyCondensationAndEllipticRecallWorkTogether() {
        val couple = dev.flak.ai.domain.character.Relationship(label = "beloved").standing()
        val friend = dev.flak.ai.domain.character.Relationship(label = "friend").standing()
        assertTrue(couple.closeness > friend.closeness)
        val coupleTone = dev.flak.ai.domain.character.Relationship.roleGuidance("beloved", person = true)!!
        val friendTone = dev.flak.ai.domain.character.Relationship.roleGuidance("friend", person = true)!!
        assertTrue(coupleTone.contains("jealousy", ignoreCase = true) && coupleTone.contains("cools down"))
        assertTrue(friendTone.contains("non-romantic by default") && friendTone.contains("cools down"))

        // Earlier intimate chat is condensed in a fresh morning chat, while elliptic <=3-word turn recalls recent event.
        val c = character1()
        val eveningChat = chat(c)
        val now = System.currentTimeMillis()
        runBlocking {
            dao.save(Message(conversationId = eveningChat.id, role = "user", text = "роздягайся", created = now - 8 * hour))
            dao.save(Message(conversationId = eveningChat.id, role = "assistant", text = "ZXQ-EXPLICIT-INTIMATE-LINE", status = "Completed", meta = "{\"contextSubstagesMs\":{\"speechMoment\":\"AROUSED\"}}", created = now - 8 * hour + 10_000L))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "LONG_TERM", certainty = "CONFIRMED", content = "у п'ятницю складна розмова з шефом ZXQ-MEETING", sourceConversationId = eveningChat.id, created = now - 10 * hour, updated = now - 10 * hour))
        }
        val morningChat = chat(c)
        val body = send(morningChat, "Відбувся?")
        assertFalse("verbatim intimate line must be condensed in earlierChats", body.contains("ZXQ-EXPLICIT-INTIMATE-LINE"))
        assertTrue("condensed note present", body.contains("Earlier intimate moment between them"))
        assertTrue("elliptic <=3-word turn recalls recent 72h LONG_TERM event", body.contains("ZXQ-MEETING"))
    }
}
