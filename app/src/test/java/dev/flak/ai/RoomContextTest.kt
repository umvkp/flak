package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ROOM_SPEAKER_META
import dev.flak.ai.domain.room.RoomEngine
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
 * ROOM-07: what a member reads of the room and of her other chats, from the serialized requests. Found reading the real
 * requests (2026-10-20): the room's summary named every member's line as the speaking member's, her repeated words counted
 * the other members' words, her private chat came into the room unmarked, and her private chat knew nothing of the room.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class RoomContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var rooms: RoomEngine
    @Inject lateinit var visibility: dev.flak.ai.domain.background.AppVisibility
    private val bodies = CopyOnWriteArrayList<String>()
    private val character1 = Character(id = "ksy", name = "Character 1", memoryMode = "AUTOMATIC")
    private val character2 = Character(id = "yul", name = "Character 2", memoryMode = "AUTOMATIC")
    private var character2Says = "Я тут, привіт усім"
    private var character1Says = "Ой, привіт"

    @Before fun setUp() {
        hilt.inject(); TestServer.reset(); TestServer.semanticFixture = true
        rooms.pause = { _, _ -> 0L }
        // Whoever may join in does, and the room goes on whenever it may: the limits are what is checked.
        rooms.random = object : kotlin.random.Random() { override fun nextBits(bitCount: Int) = 0 }
        // The limit is what is checked, not fifty paid-looking lines a test (RoomTurnsTest checks the fifty).
        rooms.maxAutonomous = 10
        // A room speaks while FlaK is on screen (ROOM-16).
        while (!visibility.visible.value) visibility.started()
        runBlocking { Fixtures.seedProvider(dao, prefs); characters.save(character1); characters.save(character2) }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8(); bodies += body
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("Update the summary of a shared chat") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("Character 2 привіталась, Character 1 відповіла."), Fixtures.finish(), "[DONE]")
                body.contains("answer the next message as Character 2") -> TestServer.sse(Fixtures.chunk(character2Says), Fixtures.finish(), "[DONE]")
                body.contains("answer the next message as Character 1") -> TestServer.sse(Fixtures.chunk(character1Says), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", "{}")))).toString())
            }
        }
    }

    private fun room(): Conversation = Conversation.room("Character 1, Character 2", listOf(character1.id, character2.id))
        .let { c -> c.copy(chatConfig = c.config.copy(room = c.config.room!!.copy(autonomous = false)).toJson()) }
        .also { runBlocking { dao.save(it) } }

    private fun say(c: Conversation, text: String, settings: ChatSettings = ChatSettings()) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text)); delay(5)
        rooms.userSpoke(c.id, settings)
        withTimeout(30_000) { while (c.id in rooms.talking.value || c.id in engine.active.value) delay(20); engine.background.first { it == 0 } }
    }

    private fun member(c: Conversation, who: Character, text: String, at: Long) = Message(conversationId = c.id, role = "assistant", text = text, created = at,
        status = "Completed", meta = JSONObject().put(ROOM_SPEAKER_META, JSONObject().put("id", who.id).put("name", who.name)).toString())

    private fun last(name: String) = bodies.last { it.contains("answer the next message as $name") }

    @Test fun herPrivateChatIsSaidAsPrivateInTheRoomAndTheRoomIsKnownInHerPrivateChat() = runBlocking {
        val own = Conversation.character(character1).also { dao.save(it) }
        dao.save(Message(conversationId = own.id, role = "user", text = "Ти зараз у ліжку?", created = System.currentTimeMillis() - 60_000))
        dao.save(Message(conversationId = own.id, role = "assistant", text = "Так, під ковдрою, чекаю тебе", created = System.currentTimeMillis() - 50_000))
        val room = room()
        say(room, "@Character 2 привіт")
        say(room, "@Character 1 а ти?")
        assertTrue("in the room her private chat is hers and the user's alone",
            last("Character 1").contains("(only you and the user; the other members of this shared chat did not see it)"))
        bodies.clear()
        dao.save(Message(conversationId = own.id, role = "user", text = "Про що ви з Галею говорили?"))
        engine.generate(own, dao.providers().first().first(), dao.models().first().first(), ChatSettings())
        withTimeout(30_000) { while (own.id in engine.active.value) delay(20); engine.background.first { it == 0 } }
        val private = last("Character 1")
        assertTrue("her private chat knows the room as a written group chat the user is in (ROOM-13)",
            private.contains("### Group chat «Character 1, Character 2» in the messenger: written messages of the user, Character 1 and Character 2 — a chat, not a meeting or a visit; the user is in it and read every line."))
        assertTrue("each line under its speaker", private.contains("Character 2: Я тут, привіт усім") && private.contains("Character 1: Ой, привіт"))
        assertFalse("the private chat is not called private in itself", private.contains("did not see it"))
    }

    @Test fun herRepeatedWordsAreHersNotTheOtherMembers() = runBlocking {
        val room = room()
        val t = System.currentTimeMillis() - 100_000
        dao.save(Message(conversationId = room.id, role = "user", text = "Привіт", created = t))
        repeat(5) { i ->
            dao.save(member(room, character2, "Сонечко, я тут, сонечко", t + i * 2_000 + 500))
            dao.save(member(room, character1, "Ну привіт ${i + 1}", t + i * 2_000 + 1_000))
        }
        say(room, "@Character 1 як ти?")
        val note = last("Character 1").substringAfter("Repeated words", "").substringBefore("Leave them out"); assertFalse("Character 2's «сонечко» is not Character 1's repeated word: $note", note.lowercase().contains("сонечко"))
    }

    /** ROOM-13 (Pixel 10 rc.17, 19:40: she knew only the room's end and took it for a visit): her private chat tells more of it. */
    @Test fun herPrivateChatTellsMoreThanTheRoomsEnd() = runBlocking {
        val room = room()
        val t = System.currentTimeMillis() - 900_000
        dao.save(Message(conversationId = room.id, role = "user", text = "Привіт дівчата", created = t))
        repeat(12) { i -> dao.save(member(room, if (i % 2 == 0) character2 else character1, "Репліка ${i + 1}", t + (i + 1) * 5_000)) }
        val own = Conversation.character(character1).also { dao.save(it) }
        dao.save(Message(conversationId = own.id, role = "user", text = "Що там у кімнаті було?"))
        engine.generate(own, dao.providers().first().first(), dao.models().first().first(), ChatSettings())
        withTimeout(30_000) { while (own.id in engine.active.value) delay(20); engine.background.first { it == 0 } }
        val private = last("Character 1")
        assertTrue("the room's start too, not only its last six lines", private.contains("User: Привіт дівчата") && private.contains("Character 2: Репліка 1"))
        assertTrue(private.contains("Character 1: Репліка 12"))
    }

    /** REP-02 (Pixel 10 rc.17, «бачиш знову були фрази про каву»): her habit from her own chat is named to her in the room. */
    @Test fun herHabitFromHerOwnChatIsNamedInTheRoom() = runBlocking {
        val own = Conversation.character(character1).also { dao.save(it) }
        val t = System.currentTimeMillis() - 500_000
        listOf("Привіт", "Як ти?", "Що робиш?").forEachIndexed { i, q ->
            dao.save(Message(conversationId = own.id, role = "user", text = q, created = t + i * 10_000))
        }
        listOf("Сиджу з кавою і чекаю тебе", "Та нормально, кава вже холодна", "П'ю каву і думаю про тебе").forEachIndexed { i, a ->
            dao.save(Message(conversationId = own.id, role = "assistant", text = a, status = "Completed", created = t + i * 10_000 + 5_000))
        }
        val room = room()
        // REP-03: in a room where nobody has said it, her habit is not named — named, it put coffee into her first line there.
        say(room, "@Character 1 як ти?")
        assertFalse("not named where it was never said", last("Character 1").contains("«кав"))
        // Once she brings it into the room, the habit of her other chats is named here, with too few room lines to count it (REP-02).
        character1Says = "Та я тут, допиваю каву"
        say(room, "@Character 1 а що робиш?")
        say(room, "@Character 1 і як настрій?")
        val note = last("Character 1").substringAfter("Repeated words", "").substringBefore("unless the user")
        assertTrue("her coffee is named in the room: $note", note.contains("«кав"))
        assertTrue(note.contains("Leave them out"))
    }

    @Test fun anotherMembersRefusalIsNotHerWordsInTheRoom() = runBlocking {
        character2Says = "As an AI language model, I can't continue this role-play."
        val room = room()
        say(room, "@Character 2 привіт")
        say(room, "@Character 1 а ти?")
        // Her refusal itself, whatever FlaK's own lines name (CHR-14 says Character 1 is a person).
        assertFalse(last("Character 1").contains("As an AI language model, I can't continue"))
    }

    /** ROOM-08 (Pixel 10 rc.16, 16:19): the history ended at the user's «Ау», so each member greeted it again, blind to the other. */
    @Test fun aMemberReadsWhatTheOthersSaidAfterTheUsersLine() = runBlocking {
        val room = room().let { c -> c.copy(chatConfig = c.config.copy(room = c.config.room!!.copy(autonomous = true)).toJson()).also { dao.save(it) } }
        say(room, "@Character 2 Ау")
        val second = bodies.first { it.contains("answer the next message as Character 1") }
        assertTrue("Character 1 reads Character 2's answer to the user's line", second.contains("Я тут, привіт усім"))
        val messages = JSONObject(second).getJSONArray("messages")
        val lastText = messages.getJSONObject(messages.length() - 1).opt("content").toString()
        assertTrue("the request ends on what was said last, not on the user's line: $lastText", lastText.contains("Я тут, привіт усім"))
        // FACT-04 is not a room's: there another member's line is a user turn that starts with her name (the independent verify of 8.6.1).
        assertFalse(second, second.contains("whatever they call themselves"))
        assertTrue(second.contains("another member's message is a user turn that starts with her name in brackets"))
    }

    /** ROOM-08: a member speaks with the model of her own chat with the user (the profile's model is often blank). */
    @Test fun eachMemberSpeaksWithTheModelOfHerOwnChat() = runBlocking {
        dao.save(Conversation.character(character2).copy(modelOverride = "or|openai/gpt-6-luna"))
        dao.save(Conversation.character(character1).copy(modelOverride = "or|x-ai/grok-4.7"))
        val room = room()
        say(room, "@Character 2 привіт")
        say(room, "@Character 1 а ти?")
        assertEquals("openai/gpt-6-luna", JSONObject(last("Character 2")).getString("model"))
        assertEquals("x-ai/grok-4.7", JSONObject(last("Character 1")).getString("model"))
    }

    @Test fun theRoomsSummaryKeepsEachLineWithItsSpeaker() = runBlocking {
        val room = room()
        val t = System.currentTimeMillis() - 1_000_000
        repeat(15) { i ->
            dao.save(Message(conversationId = room.id, role = "user", text = "Питання $i", created = t + i * 3_000))
            dao.save(member(room, if (i % 2 == 0) character2 else character1, "Відповідь $i від ${if (i % 2 == 0) "Character 2" else "Анюші"}", t + i * 3_000 + 1_000))
        }
        say(room, "@Character 1 підсумуй", ChatSettings(limit = 8))
        val summary = withTimeout(10_000) { while (bodies.none { it.contains("Update the summary of a shared chat") }) delay(20); bodies.first { it.contains("Update the summary of a shared chat") } }
        assertTrue("Character 2's line is hers", summary.contains("Character 2: Відповідь 0 від Character 2"))
        assertTrue(summary.contains("Character 1: Відповідь 1 від Анюші"))
        assertFalse("never every line as the speaking member's", summary.contains("Character 1: Відповідь 0 від Character 2"))
        assertFalse("the summary is the room's, not one member's", summary.contains("between the user and Character 1"))
        // FACT-05: what a member or the user only says happened elsewhere stays said.
        assertTrue(summary, summary.contains("is told as what they said, never as what happened"))
    }
}
