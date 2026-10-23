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
import dev.flak.ai.domain.character.MemoryRanker

/**
 * What a turn brings back from a character's memory, and what becomes one (MEM-09, MEM-10; the character audit of 2026-10-17,
 * rc.43 backup). Every request assertion reads the body the mock provider received.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterMemoryRelevanceTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var extraction: JSONObject = JSONObject().put("memories", JSONArray())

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

    private fun ksyusha(): Character = Character(id = "ksy-mem", name = "Ксюха", memoryMode = "AUTOMATIC",
        instructions = "Закохана сусідка 22 роки. Кохає Макса і хоче бути з ним. Дуже лояльна з Максом.").also { runBlocking { characters.save(it) } }

    private fun remember(c: Character, chat: Conversation, content: String, certainty: String = "CONFIRMED") = runBlocking {
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "EVENT", certainty = certainty, content = content, importance = 3,
            subject = "USER", sourceConversationId = chat.id, created = System.currentTimeMillis() - 3_600_000, updated = System.currentTimeMillis() - 3_600_000))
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

    /**
     * rc.43 backup: «Зай я на роботі. Сумую за тобою. Що робиш?» brought three memories of an intimate scene: «зай» began «зайшов»
     * and «зайти», and her name in every memory matched «Ксюш». What the turn is about (her work) still finds its memory.
     */
    @Test fun anAddressNeverBringsBackAMemoryOnlyTheTopicDoes() {
        val c = ksyusha()
        val chat = Conversation.character(c).also { runBlocking { dao.save(it) } }
        remember(c, chat, "Макс зайшов до Ксюхи і увійшов їй у попу ZXQ-SCENE.", "FICTIONAL")
        remember(c, chat, "Макс погодився зайти повільно («Так зай») ZXQ-SLOW.", "FICTIONAL")
        remember(c, chat, "Макс попередив на роботі, щоб мати час із Ксюхою ZXQ-WORK.")
        remember(c, chat, "Ксюха любить каву з корицею ZXQ-COFFEE.")
        val body = send(chat, "Зай я на роботі. Сумую за тобою. Що робиш?")
        assertTrue("the topic of the turn finds its memory", body.contains("ZXQ-WORK"))
        listOf("ZXQ-SCENE", "ZXQ-SLOW", "ZXQ-COFFEE").forEach { assertFalse("an address or her name brought $it", body.contains(it)) }
        // The search reads the turns before it too («роботі» above): an address alone, in a new chat, finds nothing.
        val bare = send(Conversation.character(c).also { runBlocking { dao.save(it) } }, "Ксюш, зай")
        listOf("ZXQ-SCENE", "ZXQ-SLOW", "ZXQ-COFFEE", "ZXQ-WORK").forEach { assertFalse("«Ксюш, зай» is no topic: $it", bare.contains(it)) }
    }

    /**
     * MEM-13 (2026-10-18 backup, «вона забуває банальні речі»): Yulia's lasting facts — «майбутня дружина», what he likes — reached
     * 17 of 122 turns and no new chat, found by words only. What a character knows for good travels with every turn; a scene's
     * moment (MEM-09, MEM-12) still does not.
     */
    @Test fun whatACharacterKnowsForGoodTravelsWithEveryTurn() {
        val c = ksyusha()
        val chat = Conversation.character(c).also { runBlocking { dao.save(it) } }
        runBlocking {
            // His own words, as the extraction keeps them (sourceMessageId).
            val wife = Message(conversationId = chat.id, role = "user", text = "Моя майбутня дружина").also { dao.save(it) }
            val coffee = Message(conversationId = chat.id, role = "user", text = "Я п'ю каву без цукру").also { dao.save(it) }
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "RELATIONSHIP", certainty = "CONFIRMED", content = "Макс називає Ксюху своєю майбутньою дружиною ZXQ-WIFE.",
                importance = 4, subject = "BOTH", sourceConversationId = chat.id, sourceMessageId = wife.id))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "PREFERENCE", certainty = "CONFIRMED", content = "Макс п'є каву без цукру ZXQ-COFFEE.",
                importance = 3, subject = "USER", sourceConversationId = chat.id, sourceMessageId = coffee.id))
            // A day's plan filed as LONG_TERM, and a reading of her line: not his word for good.
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "LONG_TERM", certainty = "CONFIRMED", content = "Макс сьогодні хоче поголитися ZXQ-TODAY.",
                importance = 3, subject = "USER", sourceConversationId = chat.id, sourceMessageId = coffee.id))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "RELATIONSHIP", certainty = "INFERENCE", content = "Ксюха давно належить Максу ZXQ-READING.",
                importance = 4, subject = "OWNER", sourceConversationId = chat.id))
        }
        remember(c, chat, "Макс зайшов до Ксюхи і увійшов їй у попу ZXQ-SCENE.", "FICTIONAL")
        val fresh = send(Conversation.character(c).also { runBlocking { dao.save(it) } }, "Ксюш, зай")
        assertTrue("a relationship fact is known in a new chat", fresh.contains("ZXQ-WIFE"))
        assertTrue("a preference of his is known", fresh.contains("ZXQ-COFFEE"))
        assertFalse("a scene's moment stays its chat's", fresh.contains("ZXQ-SCENE"))
        assertFalse("a day's plan is found by words only", fresh.contains("ZXQ-TODAY"))
        assertFalse("a reading of her line is no fact of his", fresh.contains("ZXQ-READING"))
    }

    /**
     * MEM-16 (the user, 2026-10-24: «я прошу їх матюкатися то вони роблять це лиш одне наступне повідомлення і все»; backups 13–22.10:
     * every request to swear held for one to three replies). The extraction kept «Макс хоче, щоб Ксюша під час інтиму постійно говорила
     * з матюками» (21.10), but while his line was still in the history the memory was dropped as an echo of it, so a few turns later
     * his request was one old line among dozens. What he asked of her for good travels with every turn; a moment of the scene from a
     * line still in the history is not told twice.
     */
    @Test fun hisStandingRequestTravelsWhileHisLineIsStillInTheHistory() {
        val c = ksyusha()
        val chat = Conversation.character(c).also { runBlocking { dao.save(it) } }
        val t = System.currentTimeMillis() - 600_000
        runBlocking {
            val ask = Message(conversationId = chat.id, role = "user", text = "Тільки говори з матюками постійно добре?", created = t).also { dao.save(it) }
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Бля, добре, Мась", status = "Completed", created = t + 1000))
            val moment = Message(conversationId = chat.id, role = "user", text = "Я тебе цілую в шию", created = t + 2000).also { dao.save(it) }
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Ммм", status = "Completed", created = t + 3000))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "PREFERENCE", certainty = "CONFIRMED", content = "Макс хоче, щоб Ксюха постійно говорила з матюками ZXQ-SWEAR.",
                importance = 3, subject = "USER", sourceConversationId = chat.id, sourceMessageId = ask.id, created = t + 500, updated = t + 500))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "EVENT", certainty = "CONFIRMED", content = "Макс цілує Ксюху в шию ZXQ-KISS.",
                importance = 3, subject = "USER", sourceConversationId = chat.id, sourceMessageId = moment.id, created = t + 2500, updated = t + 2500))
        }
        val body = send(chat, "Я трахаю тебе в зад")
        assertTrue("his line is still in the history", body.contains("Тільки говори з матюками постійно"))
        assertTrue("and his standing request is told with this turn: $body", body.contains("ZXQ-SWEAR"))
        assertFalse("a moment from a line in the history is not told twice", body.contains("ZXQ-KISS"))
    }

    @Test fun oneRuleForWhetherTwoWordsAreOneTopic() {
        assertFalse("a short word never matches by its start", MemoryRanker.related("зай", "зайшов"))
        assertTrue("the same word in another case", MemoryRanker.related("кава", "каву"))
        assertTrue("two long words with the same start", MemoryRanker.related("роботі", "робота"))
        assertFalse(MemoryRanker.related("робиш", "роботі"))
        val names = listOf("Ксюха", "Макс")
        assertEquals(listOf("роботі"), MemoryRanker.topicTokens("Зай я на роботі, Ксюш", names))
        assertEquals("a word that only starts like her name stays", listOf("ксюшина", "мама").filter { it in MemoryRanker.topicTokens("Ксюшина мама", listOf("Ксю")) }.size, 2)
        assertTrue("«Максиміліан» is not «Макс»", "максиміліан" in MemoryRanker.topicTokens("Максиміліан приїхав", names))
    }

    /**
     * rc.43 backup: «Гола попа ксюш», «Стань як кішка фото» stood as EVENT memories hours after the photos came. A request FlaK
     * carried out as a photo is the chat's own record; what the user says in an ordinary line is still remembered.
     */
    @Test fun aPhotoRequestFlakCarriedOutIsNoMemory() {
        val c = ksyusha()
        val chat = Conversation.character(c).also { runBlocking { dao.save(it) } }
        val t = System.currentTimeMillis() - 60_000
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "Гола попа ксюш, скинь фото", created = t))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "", images = JSONArray().put("/tmp/x.png").toString(), status = "Completed", created = t + 1000,
                meta = JSONObject().put("route", JSONObject().put("intent", "CHARACTER_PHOTO")).toString()))
            dao.save(Message(conversationId = chat.id, role = "user", text = "Я переїхав до Львова минулого тижня", created = t + 2000))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Ого, вітаю з переїздом!", status = "Completed", created = t + 3000))
        }
        extraction = JSONObject().put("memories", JSONArray()
            .put(JSONObject().put("content", "Макс просить Ксюху сфотографувати голу попу").put("type", "EVENT").put("certainty", "CONFIRMED").put("importance", 3).put("subject", "USER").put("source_quote", "Гола попа ксюш, скинь фото"))
            .put(JSONObject().put("content", "Макс переїхав до Львова").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("subject", "USER").put("source_quote", "Я переїхав до Львова")))
        runBlocking { withTimeout(20_000) { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(chat.id)!!, provider, model, withState = true) } }
        val stored = runBlocking { memory.active("CHARACTER", c.id) }.map { it.content }
        assertTrue("an ordinary fact is remembered: $stored", stored.any { it.contains("Львова") })
        assertFalse("a carried-out photo request is no memory: $stored", stored.any { it.contains("сфотографувати") })
        val prompt = bodies.last { it.contains("You maintain long-term memory") }
        assertTrue("the extractor is told which line was a media request", prompt.contains("[media request] Гола попа ксюш"))
    }

    /**
     * rc.43 backup, her real request: after any delivered photo of the window every later reply of hers was left out of the
     * extraction — «Лежу на дивані, тебе чекаю)» never reached it. A reply whose recorded route says it was talk is her line;
     * one with no recorded route (written before routes were kept) after a photo still stays out.
     */
    @Test fun herTalkAfterAPhotoReachesTheExtraction() {
        val c = ksyusha()
        val chat = Conversation.character(c).also { runBlocking { dao.save(it) } }
        val t = System.currentTimeMillis() - 60_000
        val talk = JSONObject().put("route", JSONObject().put("intent", "TEXT_RESPONSE")).toString()
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "Скинь фото", created = t))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "", images = JSONArray().put("/tmp/x.png").toString(), status = "Completed", created = t + 1000,
                meta = JSONObject().put("route", JSONObject().put("intent", "CHARACTER_PHOTO")).toString()))
            dao.save(Message(conversationId = chat.id, role = "user", text = "Що робиш?", created = t + 2000))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Лежу на дивані ZXQ-TALK", status = "Completed", created = t + 3000, meta = talk))
            dao.save(Message(conversationId = chat.id, role = "user", text = "А зараз?", created = t + 4000))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Старий рядок ZXQ-LEGACY", status = "Completed", created = t + 5000))
        }
        runBlocking { withTimeout(20_000) { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(chat.id)!!, provider, model, withState = true) } }
        val prompt = bodies.last { it.contains("You maintain long-term memory") }
        assertTrue("her talk after a photo is read, labelled", Regex("Ксюха \\[R\\d+\\]: Лежу на дивані ZXQ-TALK").containsMatchIn(prompt))
        assertFalse("a reply with no recorded route after a photo stays out", prompt.contains("ZXQ-LEGACY"))
    }
}
