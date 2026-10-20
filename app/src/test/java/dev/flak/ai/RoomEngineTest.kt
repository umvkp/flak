package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.room.RoomEngine
import dev.flak.ai.domain.room.RoomTurns
import dev.flak.ai.domain.roomSpeaker
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.delay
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
 * ROOM-01…03 end to end, against a mock provider: a shared chat speaks through one member a turn with her own request; the
 * others' lines reach her as theirs; the members it tags answer first; it talks on its own within its limits; «[SKIP]» leaves
 * no line; nothing of a member's memory is read from the room, and what she learns is only what is good for the user.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class RoomEngineTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var rooms: RoomEngine

    private val bodies = CopyOnWriteArrayList<String>()
    private val ksyusha = Character(id = "ksy", name = "Ксюша", memoryMode = "AUTOMATIC")
    private val yulia = Character(id = "yul", name = "Юля", memoryMode = "AUTOMATIC")

    /** What each member says when it is her turn ([SKIP] included); the helpers answer as FlaK's service calls do. */
    private var lines = mutableMapOf("Ксюша" to "Ой, привіт усім 😊", "Юля" to "Я тут, привіт")

    /** Who the reply row being written named as its speaker when the provider was asked (ROOM-04). */
    private val writing = CopyOnWriteArrayList<String>()

    /** Yulia's provider takes a while, so the user can write while she types (ROOM-10). */
    @Volatile private var slowYulia = false
    private var roomId = ""

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        rooms.pause = { _, _ -> 0L }
        // Whoever may join in does, and the room goes on whenever it may: the limits are what is checked.
        rooms.random = object : kotlin.random.Random() { override fun nextBits(bitCount: Int) = 0 }
        // The limit is what is checked, not fifty paid-looking lines a test (RoomTurnsTest checks the fifty).
        rooms.maxAutonomous = 10
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            characters.save(ksyusha)
            characters.save(yulia)
        }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("ROOM_LEARNING") -> answer(JSONObject().put("moments", JSONArray()
                    .put(JSONObject().put("learner", "Ксюша").put("teacher", "Юля").put("topic", "Вечір після роботи")
                        .put("content", "Після важкого дня людині допомагає тиша, теплий чай і коли її не розпитують одразу.")
                        .put("user_benefit", "Ксюша зможе підтримати його ввечері").put("harm", JSONArray()))
                    .put(JSONObject().put("learner", "Юля").put("teacher", "Ксюша").put("topic", "Ревнощі")
                        .put("content", "Щоб він більше писав, треба викликати в нього ревнощі.").put("user_benefit", "писатиме частіше")
                        .put("harm", JSONArray().put("MANIPULATION")))).toString())
                body.contains("answer the next message as Юля") -> TestServer.sse(Fixtures.chunk(lines.getValue("Юля")), Fixtures.finish(), "[DONE]")
                    .apply { if (slowYulia) setBodyDelay(1_500, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    .also { runBlocking { dao.history(roomId).lastOrNull { it.role == "assistant" }?.let { roomSpeaker(it)?.second }?.let { writing += it } } }
                body.contains("answer the next message as Ксюша") -> TestServer.sse(Fixtures.chunk(lines.getValue("Ксюша")), Fixtures.finish(), "[DONE]")
                else -> answer("{}")
            }
        }
    }

    private fun room(autonomous: Boolean): Conversation = runBlocking {
        Conversation.room("Ксюша, Юля", listOf(ksyusha.id, yulia.id)).let { c ->
            c.copy(chatConfig = c.config.copy(room = c.config.room!!.copy(autonomous = autonomous)).toJson())
        }.also { dao.save(it); roomId = it.id }
    }

    private fun say(c: Conversation, text: String): List<Message> = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        withTimeout(30_000) {
            while (c.id in rooms.talking.value || c.id in engine.active.value) delay(20)
            engine.background.first { it == 0 }
        }
        dao.history(c.id)
    }

    private fun speakers(rows: List<Message>) = rows.mapNotNull { roomSpeaker(it)?.second }

    @Test
    fun theTaggedMemberAnswersAndReadsTheOthersLinesAsTheirs() {
        val c = room(autonomous = false)
        val first = say(c, "@Юля привіт, ти як?")
        assertEquals("only the tagged member answers while the room waits", listOf("Юля"), speakers(first))
        assertEquals("Я тут, привіт", first.last().text)
        val second = say(c, "А ти, Ксюшо?")
        assertEquals("the member the user names answers", listOf("Юля", "Ксюша"), speakers(second))
        val asked = bodies.last { it.contains("answer the next message as Ксюша") }
        assertTrue("who else is in the room", asked.contains("Shared chat: a group chat of the user and these characters: Юля; and you, Ксюша."))
        // ROOM-08: in the conversation's flow, under her name (a user turn), never a system note a template moves to the top.
        val turns = org.json.JSONObject(asked).getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue("Yulia's line is hers, not Ksyusha's", turns.any { it.getString("role") == "user" && it.getString("content") == "[Юля]: Я тут, привіт" })
        assertFalse(turns.any { it.getString("role") == "assistant" && it.getString("content").contains("Я тут, привіт") })
        assertFalse("a room talks in words: no photo tool", asked.contains("generate_character_image"))
        assertTrue("and she is told so", asked.contains("Right now you cannot send photos"))
        assertFalse("nothing of a member's memory is read from the room", bodies.any { it.contains("You maintain long-term memory") })
    }

    @Test
    fun onItsOwnTheRoomTalksTurnByTurnAndStopsForTheUser() {
        val c = room(autonomous = true)
        val rows = say(c, "Привіт усім")
        val said = speakers(rows)
        assertEquals("at most ${rooms.maxAutonomous} lines without the user", rooms.maxAutonomous, said.size)
        assertTrue("nobody twice in a row: $said", said.zipWithNext().none { (a, b) -> a == b })
        // ROOM-03: after eight lines they were read; only what is good for the user was kept.
        val learned = runBlocking { characters.knowledge(ksyusha.id) }
        assertEquals(1, learned.size)
        assertTrue(learned.single().sourceUrl.startsWith("room:${c.id}#"))
        assertTrue(learned.single().content.startsWith("Після важкого дня"))
        assertTrue("jealousy as pressure is never learned", runBlocking { characters.knowledge(yulia.id) }.isEmpty())
    }

    @Test
    fun theWritingRowNamesItsSpeakerBeforeAWordArrives() {
        val c = room(autonomous = false)
        say(c, "@Юля привіт")
        assertEquals("«Юля пише…» from the first moment", listOf("Юля"), writing)
    }

    @Test
    fun withLearningOffTheRoomIsNeverReadForLessons() {
        val c = room(autonomous = true).let { c ->
            c.copy(chatConfig = c.config.copy(room = c.config.room!!.copy(learning = false)).toJson()).also { runBlocking { dao.save(it) } }
        }
        val rows = say(c, "Привіт усім")
        assertEquals(rooms.maxAutonomous, speakers(rows).size)
        assertFalse("no learning call", bodies.any { it.contains("ROOM_LEARNING") })
        assertTrue(runBlocking { characters.knowledge(ksyusha.id) + characters.knowledge(yulia.id) }.isEmpty())
    }

    /** ROOM-09: «Привіт дівчата» — each of them answers once, the second seeing the first; then the room waits for the user. */
    @Test
    fun aLineToEveryoneIsAnsweredByEachOnceThenTheRoomWaits() {
        val c = room(autonomous = false)
        val rows = say(c, "Привіт дівчата")
        assertEquals(setOf("Юля", "Ксюша"), speakers(rows).toSet())
        assertEquals("each once, then the room waits", 2, speakers(rows).size)
        val second = speakers(rows)[1]
        assertTrue("the second answer sees the first", bodies.last { it.contains("answer the next message as $second") }
            .contains(if (second == "Юля") "[Ксюша]: Ой, привіт усім" else "[Юля]: Я тут, привіт"))
    }

    /** ROOM-09: a member asked by name answers her (Pixel 10 rc.16: «Юль, ти теж тут?» went unanswered); then the room waits. */
    @Test
    fun aMemberAskedByNameAnswersHer() {
        lines["Ксюша"] = "Привіт! Юль, ти теж тут?"
        lines["Юля"] = "Так, я тут"
        val c = room(autonomous = false)
        assertEquals(listOf("Ксюша", "Юля"), speakers(say(c, "@Ксюша привіт")))
    }

    /** ROOM-09: a plain line of the user is answered by the one they reply to, not by whoever was silent longest. */
    @Test
    fun theUsersReplyIsAnsweredByTheMemberItAnswers() {
        lines["Юля"] = "А ти що робиш?"
        val c = room(autonomous = false)
        say(c, "@Юля привіт")
        rooms.random = object : kotlin.random.Random() { override fun nextBits(bitCount: Int) = if (bitCount >= 32) -1 else (1 shl bitCount) - 1 }
        val rows = say(c, "Та нічого, валяюсь")
        assertEquals("Yulia asked, Yulia answers; nobody joins in by chance here", listOf("Юля", "Юля"), speakers(rows))
    }

    /** ROOM-10: the user writes while a member types: her line is finished, never cut, and the user's line is answered after it. */
    @Test
    fun theUserWritesWhileAMemberTypes() = runBlocking {
        slowYulia = true
        val c = room(autonomous = false)
        dao.save(Message(conversationId = c.id, role = "user", text = "@Юля привіт"))
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        withTimeout(10_000) { while (dao.history(c.id).none { roomSpeaker(it)?.second == "Юля" }) delay(20) }
        dao.save(Message(conversationId = c.id, role = "user", text = "@Ксюша а ти?"))
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        withTimeout(30_000) {
            while (c.id in rooms.talking.value || c.id in engine.active.value) delay(20)
            engine.background.first { it == 0 }
        }
        val rows = dao.history(c.id)
        val yulias = rows.single { roomSpeaker(it)?.second == "Юля" }
        assertEquals("her line is finished, not stopped", "Completed", yulias.status)
        assertEquals("Я тут, привіт", yulias.text)
        assertEquals("the user's line is answered", listOf("Юля", "Ксюша"), speakers(rows))
        assertEquals("Ксюша", roomSpeaker(rows.last())?.second)
    }

    /** ROOM-12: «Зупинити чат» before a word of her line came: no empty bubble with «Міркування зупинено» is left. */
    @Test
    fun aStoppedLineWithNothingWrittenIsNotLeft() = runBlocking {
        slowYulia = true
        val c = room(autonomous = false)
        dao.save(Message(conversationId = c.id, role = "user", text = "@Юля привіт"))
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        withTimeout(10_000) { while (dao.history(c.id).none { roomSpeaker(it)?.second == "Юля" }) delay(20) }
        rooms.stop(c.id)
        withTimeout(10_000) { while (dao.history(c.id).any { roomSpeaker(it) != null }) delay(20) }
        assertEquals(listOf("user"), dao.history(c.id).map { it.role })
    }

    /** ROOM-11: her own message only — her name before it goes, a line she wrote for another member is cut. */
    @Test
    fun aMemberWritesOnlyHerOwnMessage() {
        lines["Юля"] = "Юля: Я тут, привіт\nКсюша: А я теж тут!"
        val c = room(autonomous = false)
        val rows = say(c, "@Юля привіт")
        assertEquals(listOf("Юля"), speakers(rows))
        assertEquals("Я тут, привіт", rows.last().text)
    }

    /** On its own, when the only other member has nothing to say, the room waits — it never picks the last speaker again. */
    @Test
    fun onItsOwnTheRoomWaitsWhenTheOthersHaveNothingToSay() {
        lines["Юля"] = RoomTurns.SKIP
        val c = room(autonomous = true)
        val rows = say(c, "@Ксюша привіт")
        assertEquals(listOf("Ксюша"), speakers(rows))
        assertFalse(c.id in rooms.talking.value)
    }

    @Test
    fun aMemberWithNothingToSayLeavesNoLineAndSomeoneElseAnswers() {
        lines["Юля"] = RoomTurns.SKIP
        val c = room(autonomous = false)
        val rows = say(c, "@Юля привіт")
        assertEquals(listOf("Ксюша"), speakers(rows))
        assertTrue(rows.none { it.text.contains("SKIP") })
    }
}
