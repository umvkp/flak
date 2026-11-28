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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import dev.flak.ai.domain.GenerationState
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
@OptIn(ExperimentalCoroutinesApi::class)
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
    @Inject lateinit var visibility: dev.flak.ai.domain.background.AppVisibility
    @Inject lateinit var session: Session
    @Inject lateinit var notices: Notices
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var images: dev.flak.ai.domain.ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: dev.flak.ai.domain.context.ConversationResolver
    @Inject lateinit var modelResolver: dev.flak.ai.domain.context.ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    private val bodies = CopyOnWriteArrayList<String>()
    private val character1 = Character(id = "ksy", name = "Character 1", memoryMode = "AUTOMATIC")
    private val character2 = Character(id = "yul", name = "Character 2", memoryMode = "AUTOMATIC")
    private val lera = Character(id = "ler", name = "Character 4", memoryMode = "AUTOMATIC")

    /** What each member says when it is her turn ([SKIP] included); the helpers answer as FlaK's service calls do. */
    private var lines = mutableMapOf("Character 1" to "Ой, привіт усім 😊", "Character 2" to "Я тут, привіт")

    /** Who the reply row being written named as its speaker when the provider was asked (ROOM-04). */
    private val writing = CopyOnWriteArrayList<String>()

    /** Character 2's provider takes a while, so the user can write while she types (ROOM-10). */
    @Volatile private var slowCharacter 2 = false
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
        // A room speaks while FlaK is on screen (ROOM-16).
        while (!visibility.visible.value) visibility.started()
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            characters.save(character1)
            characters.save(character2)
            characters.save(lera)
        }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("ROOM_LEARNING") -> answer(JSONObject().put("moments", JSONArray()
                    .put(JSONObject().put("learner", "Character 1").put("teacher", "Character 2").put("topic", "Вечір після роботи")
                        .put("content", "Після важкого дня людині допомагає тиша, теплий чай і коли її не розпитують одразу.")
                        .put("user_benefit", "Character 1 зможе підтримати його ввечері").put("harm", JSONArray()))
                    .put(JSONObject().put("learner", "Character 2").put("teacher", "Character 1").put("topic", "Ревнощі")
                        .put("content", "Щоб він більше писав, треба викликати в нього ревнощі.").put("user_benefit", "писатиме частіше")
                        .put("harm", JSONArray().put("MANIPULATION")))).toString())
                body.contains("answer the next message as Character 2") -> TestServer.sse(Fixtures.chunk(lines.getValue("Character 2")), Fixtures.finish(), "[DONE]")
                    .apply { if (slowCharacter 2) setBodyDelay(1_500, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    .also { runBlocking { dao.history(roomId).lastOrNull { it.role == "assistant" }?.let { roomSpeaker(it)?.second }?.let { writing += it } } }
                body.contains("answer the next message as Character 1") -> TestServer.sse(Fixtures.chunk(lines.getValue("Character 1")), Fixtures.finish(), "[DONE]")
                body.contains("answer the next message as Character 4") -> TestServer.sse(Fixtures.chunk("Привіт, я Character 4, щойно приєдналась"), Fixtures.finish(), "[DONE]")
                else -> answer("{}")
            }
        }
    }

    private fun room(autonomous: Boolean): Conversation = runBlocking {
        Conversation.room("Character 1, Character 2", listOf(character1.id, character2.id)).let { c ->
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
        val first = say(c, "@Character 2 привіт, ти як?")
        assertEquals("only the tagged member answers while the room waits", listOf("Character 2"), speakers(first))
        assertEquals("Я тут, привіт", first.last().text)
        val second = say(c, "А ти, Анюшо?")
        assertEquals("the member the user names answers", listOf("Character 2", "Character 1"), speakers(second))
        val asked = bodies.last { it.contains("answer the next message as Character 1") }
        assertTrue("who else is in the room", asked.contains("Shared chat: a group chat of the user and these characters: Character 2; and you, Character 1."))
        // ROOM-08: in the conversation's flow, under her name (a user turn), never a system note a template moves to the top.
        val turns = org.json.JSONObject(asked).getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue("Character 2's line is hers, not Character 1's", turns.any { it.getString("role") == "user" && it.getString("content") == "[Character 2]: Я тут, привіт" })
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
        val learned = runBlocking { characters.knowledge(character1.id) }
        assertEquals(1, learned.size)
        assertTrue(learned.single().sourceUrl.startsWith("room:${c.id}#"))
        assertTrue(learned.single().content.startsWith("Після важкого дня"))
        assertTrue("jealousy as pressure is never learned", runBlocking { characters.knowledge(character2.id) }.isEmpty())
    }

    @Test
    fun theWritingRowNamesItsSpeakerBeforeAWordArrives() {
        val c = room(autonomous = false)
        say(c, "@Character 2 привіт")
        assertEquals("«Character 2 пише…» from the first moment", listOf("Character 2"), writing)
    }

    @Test
    fun withLearningOffTheRoomIsNeverReadForLessons() {
        val c = room(autonomous = true).let { c ->
            c.copy(chatConfig = c.config.copy(room = c.config.room!!.copy(learning = false)).toJson()).also { runBlocking { dao.save(it) } }
        }
        val rows = say(c, "Привіт усім")
        assertEquals(rooms.maxAutonomous, speakers(rows).size)
        assertFalse("no learning call", bodies.any { it.contains("ROOM_LEARNING") })
        assertTrue(runBlocking { characters.knowledge(character1.id) + characters.knowledge(character2.id) }.isEmpty())
    }

    /** ROOM-09: «Привіт дівчата» — each of them answers once, the second seeing the first; then the room waits for the user. */
    @Test
    fun aLineToEveryoneIsAnsweredByEachOnceThenTheRoomWaits() {
        val c = room(autonomous = false)
        val rows = say(c, "Привіт дівчата")
        assertEquals(setOf("Character 2", "Character 1"), speakers(rows).toSet())
        assertEquals("each once, then the room waits", 2, speakers(rows).size)
        val second = speakers(rows)[1]
        assertTrue("the second answer sees the first", bodies.last { it.contains("answer the next message as $second") }
            .contains(if (second == "Character 2") "[Character 1]: Ой, привіт усім" else "[Character 2]: Я тут, привіт"))
    }

    /** ROOM-09: a member asked by name answers her (Pixel 10 rc.16: «Галь, ти теж тут?» went unanswered); then the room waits. */
    @Test
    fun aMemberAskedByNameAnswersHer() {
        lines["Character 1"] = "Привіт! Галь, ти теж тут?"
        lines["Character 2"] = "Так, я тут"
        val c = room(autonomous = false)
        assertEquals(listOf("Character 1", "Character 2"), speakers(say(c, "@Character 1 привіт")))
    }

    /** ROOM-09: a plain line of the user is answered by the one they reply to, not by whoever was silent longest. */
    @Test
    fun theUsersReplyIsAnsweredByTheMemberItAnswers() {
        lines["Character 2"] = "А ти що робиш?"
        val c = room(autonomous = false)
        say(c, "@Character 2 привіт")
        rooms.random = object : kotlin.random.Random() { override fun nextBits(bitCount: Int) = if (bitCount >= 32) -1 else (1 shl bitCount) - 1 }
        val rows = say(c, "Та нічого, валяюсь")
        assertEquals("Character 2 asked, Character 2 answers; nobody joins in by chance here", listOf("Character 2", "Character 2"), speakers(rows))
    }

    /** ROOM-10: the user writes while a member types: her line is finished, never cut, and the user's line is answered after it. */
    @Test
    fun theUserWritesWhileAMemberTypes() = runBlocking {
        slowCharacter 2 = true
        val c = room(autonomous = false)
        dao.save(Message(conversationId = c.id, role = "user", text = "@Character 2 привіт"))
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        withTimeout(10_000) { while (dao.history(c.id).none { roomSpeaker(it)?.second == "Character 2" }) delay(20) }
        dao.save(Message(conversationId = c.id, role = "user", text = "@Character 1 а ти?"))
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        withTimeout(30_000) {
            while (c.id in rooms.talking.value || c.id in engine.active.value) delay(20)
            engine.background.first { it == 0 }
        }
        val rows = dao.history(c.id)
        val character2s = rows.single { roomSpeaker(it)?.second == "Character 2" }
        assertEquals("her line is finished, not stopped", "Completed", character2s.status)
        assertEquals("Я тут, привіт", character2s.text)
        assertEquals("the user's line is answered", listOf("Character 2", "Character 1"), speakers(rows))
        assertEquals("Character 1", roomSpeaker(rows.last())?.second)
    }

    /** ROOM-12: «Зупинити чат» before a word of her line came: no empty bubble with «Міркування зупинено» is left. */
    @Test
    fun aStoppedLineWithNothingWrittenIsNotLeft() = runBlocking {
        slowCharacter 2 = true
        val c = room(autonomous = false)
        dao.save(Message(conversationId = c.id, role = "user", text = "@Character 2 привіт"))
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        withTimeout(10_000) { while (dao.history(c.id).none { roomSpeaker(it)?.second == "Character 2" }) delay(20) }
        rooms.stop(c.id)
        withTimeout(10_000) { while (dao.history(c.id).any { roomSpeaker(it) != null }) delay(20) }
        assertEquals(listOf("user"), dao.history(c.id).map { it.role })
    }

    /** ROOM-11: her own message only — her name before it goes, a line she wrote for another member is cut. */
    @Test
    fun aMemberWritesOnlyHerOwnMessage() {
        lines["Character 2"] = "Character 2: Я тут, привіт\nCharacter 1: А я теж тут!"
        val c = room(autonomous = false)
        val rows = say(c, "@Character 2 привіт")
        assertEquals(listOf("Character 2"), speakers(rows))
        assertEquals("Я тут, привіт", rows.last().text)
    }

    /** On its own, when the only other member has nothing to say, the room waits — it never picks the last speaker again. */
    @Test
    fun onItsOwnTheRoomWaitsWhenTheOthersHaveNothingToSay() {
        lines["Character 2"] = RoomTurns.SKIP
        val c = room(autonomous = true)
        val rows = say(c, "@Character 1 привіт")
        assertEquals(listOf("Character 1"), speakers(rows))
        assertFalse(c.id in rooms.talking.value)
    }

    @Test
    fun aMemberWithNothingToSayLeavesNoLineAndSomeoneElseAnswers() {
        lines["Character 2"] = RoomTurns.SKIP
        val c = room(autonomous = false)
        val rows = say(c, "@Character 2 привіт")
        assertEquals(listOf("Character 1"), speakers(rows))
        assertTrue(rows.none { it.text.contains("SKIP") })
    }

    /**
     * ROOM-14 (the user, 2026-10-21: «Після натискання «Повторити» весь чат очистився»): Retry on a member's failed line writes
     * that line again, by her, and nothing else. Before, it deleted every line after the user's last one and the room answered
     * the user again: in a room that talks on its own that was the whole conversation since the user last wrote.
     */
    @Test
    fun retryWritesOnlyTheFailedLineAgainAndKeepsTheRoom() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            session.awaitRestored()
            val c = room(autonomous = false)
            val start = System.currentTimeMillis() - 60_000
            dao.save(Message(conversationId = c.id, role = "user", text = "Привіт, дівчата", created = start))
            // Eight lines the room said on its own; Character 2's last one failed.
            (1..8).forEach { i ->
                val who = if (i % 2 == 1) character1 else character2
                dao.save(Message(conversationId = c.id, role = "assistant", text = if (i == 8) "" else "Рядок $i від ${who.name}", created = start + i * 1000L,
                    status = if (i == 8) GenerationState.Failed.name else GenerationState.Completed.name, diagnostics = if (i == 8) "HTTP 500" else "",
                    meta = JSONObject().put(dev.flak.ai.domain.ROOM_SPEAKER_META, JSONObject().put("id", who.id).put("name", who.name)).toString()))
            }
            val before = dao.history(c.id)
            session.open(c.id)
            val vm = dev.flak.ai.ui.chat.ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver,
                modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech,
                ConversationCreator(session, dao), rooms)
            vm.retry()
            withTimeout(30_000) {
                delay(200)
                while (c.id in rooms.talking.value || c.id in engine.active.value) delay(20)
                engine.background.first { it == 0 }
            }
            val after = dao.history(c.id)
            assertEquals("every line before the failed one stays, the same rows", before.dropLast(1).map { it.id }, after.dropLast(1).map { it.id })
            assertEquals("the failed line is written again by her", "Character 2", roomSpeaker(after.last())?.second)
            assertEquals(GenerationState.Completed.name, after.last().status)
            assertEquals(lines.getValue("Character 2"), after.last().text)
            assertEquals("one line in place of one", before.size, after.size)
        } finally {
            Dispatchers.resetMain()
            session.open(null)
        }
    }

    /** ROOM-16: minimized, the room starts no line; back on screen, it goes on. */
    @Test
    fun theRoomStartsALineOnlyWhileFlakIsOnScreen() = runBlocking {
        val c = room(autonomous = true)
        dao.save(Message(conversationId = c.id, role = "user", text = "@Character 1 привіт"))
        while (visibility.visible.value) visibility.stopped()
        delay(5)
        rooms.userSpoke(c.id, ChatSettings())
        delay(800)
        assertTrue("no line while FlaK is in the background", dao.history(c.id).none { roomSpeaker(it) != null })
        assertTrue("the room still talks", c.id in rooms.talking.value)
        visibility.started()
        withTimeout(30_000) {
            while (c.id in rooms.talking.value || c.id in engine.active.value) delay(20)
            engine.background.first { it == 0 }
        }
        assertEquals("Character 1", speakers(dao.history(c.id)).first())
    }

    /** ROOM-17: a character added to a room that already talks: the same chat, its lines and settings; she answers there. */
    @Test
    fun aCharacterIsAddedToARoomThatAlreadyTalks() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            session.awaitRestored()
            val c = room(autonomous = false).let { r -> r.copy(chatConfig = r.config.copy(room = r.config.room!!.copy(learning = false)).toJson()).also { dao.save(it) } }
            say(c, "@Character 2 привіт")
            val before = dao.history(c.id)
            session.open(c.id)
            val vm = dev.flak.ai.ui.chat.ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver,
                modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech,
                ConversationCreator(session, dao), rooms)
            vm.setRoomMembers(listOf(character1.id, character2.id, lera.id))
            withTimeout(5_000) { while (dao.conversation(c.id)!!.config.room!!.members.size < 3) delay(20) }
            val changed = dao.conversation(c.id)!!
            assertEquals(listOf(character1.id, character2.id, lera.id), changed.config.room!!.members)
            assertEquals("the title follows the members", "Character 1, Character 2, Character 4", changed.title)
            assertFalse("the room's settings stay", changed.config.room!!.learning)
            assertEquals("its lines stay", before.map { it.id }, dao.history(c.id).map { it.id })
            val rows = say(c, "@Character 4 а ти хто?")
            assertEquals("Character 4", roomSpeaker(rows.last())?.second)
            assertEquals("Привіт, я Character 4, щойно приєдналась", rows.last().text)
            assertTrue("she reads the room from its start", bodies.last { it.contains("answer the next message as Character 4") }.contains("Я тут, привіт"))
        } finally {
            Dispatchers.resetMain()
            session.open(null)
        }
    }
}
