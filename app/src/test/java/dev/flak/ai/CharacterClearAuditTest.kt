package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.CleanupRepository
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.domain.character.Stance
import dev.flak.ai.domain.character.StanceKind
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.character.snapshot
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * Character context after a clear (Character 2, Pixel 10, 2026-10-11). The reported reply («не знаю навіть, чи є
 * по-справжньому», a new chat after every chat and context was cleared) carried no leftover state: its request
 * held her instructions, her saved profile («Хто це»: «character 2 осознала що вона штучний інтелект. і засумувала.»,
 * written by the user at 12:52) and the time. These tests hold what a clear means:
 * - after `/clear` a chat starts like a new one: its own positions and scene from before the divider are not
 *   sent (they were: «я вже відповідала сьогодні» right after `/clear`, 12:53);
 * - «Скинути стан» and «Очистити пам'ять» stop an extraction already running, and lines written before them
 *   give nothing back; the same for the global «Очистити пам'ять і контекст» in a chat that is kept.
 * Docs: docs/CHARACTER_CLEAR_AUDIT.md.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterClearAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var owners: dev.flak.ai.domain.OwnerRepository
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine
    @Inject lateinit var cleanup: CleanupRepository

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val extractions = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var started = CountDownLatch(1)
    @Volatile private var release: CountDownLatch? = null
    @Volatile private var extraction: () -> String = { EMPTY }

    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                body.contains("You maintain long-term memory") -> {
                    extractions += JSONObject(body).getJSONArray("messages").let { it.getJSONObject(it.length() - 1).getString("content") }
                    started.countDown()
                    release?.await(20, TimeUnit.SECONDS)
                    plain(extraction())
                }
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Я тут."), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = CH, name = "Character 2", instructions = "Ти Character 2, дівчина Олега.", memoryMode = "AUTOMATIC",
                profile = JSONObject().put("identity", IDENTITY).toString()))
        }
    }

    private fun lastStreamedBody(): JSONObject =
        JSONObject(TestServer.requests.last { it.body.clone().readUtf8().contains("\"stream\":true") }.body.clone().readUtf8())

    private fun systemText(body: JSONObject): String = body.getJSONArray("messages").let { m ->
        (0 until m.length()).map { m.getJSONObject(it) }.filter { it.optString("role") == "system" }.joinToString("\n") { it.optString("content") } }

    private fun send(chat: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = chat.id, role = "user", text = text))
        withTimeout(20_000) { engine.generate(dao.conversation(chat.id)!!, provider, model, ChatSettings())!!.join() }
        withTimeout(20_000) { engine.background.first { it == 0 } }
        lastStreamedBody()
    }

    /** After `/clear` the chat starts like a new one: what it held before the divider is not its context. */
    @Test
    fun afterClearTheChatStartsLikeANewOneForItsPositionsAndScene() {
        val chat = runBlocking { Conversation.character(characters.character(CH)!!).also { dao.save(it) } }
        val t0 = System.currentTimeMillis() - 60_000
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "Ти розумієш, що ти ШІ?", created = t0))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Ні. Character 2. Твоя.", status = "Completed", created = t0 + 1))
            characters.save(CharacterState(characterId = CH, updated = t0 + 2, lastInteractionAt = t0 + 2, state = StateSnapshot(
                mood = "hurt", focus = QUARREL_FOCUS, focusChat = chat.id, focusAt = t0 + 2,
                stances = listOf(
                    Stance(StanceKind.OPINION, "хто вона", QUARREL_OPINION, updated = t0 + 2, conversationId = chat.id),
                    Stance(StanceKind.PREFERENCE, "кава", STANDING, updated = t0 + 2, conversationId = ""),
                )).toJson().toString()))
            dao.save(Message(conversationId = chat.id, role = Message.CONTEXT_RESET, text = "Контекст очищено", created = t0 + 10))
        }
        val cleared = systemText(send(chat, "Галь"))
        assertFalse("the chat's own position from before /clear: $cleared", cleared.contains(QUARREL_OPINION))
        assertFalse("the scene before /clear", cleared.contains(QUARREL_FOCUS))
        assertTrue("a position held in every chat stays", cleared.contains(STANDING))
        assertTrue("the character's mood is hers, not the chat's", cleared.contains("mood: hurt"))

        // Exactly what a new chat gets.
        val fresh = systemText(send(runBlocking { Conversation.character(characters.character(CH)!!).also { dao.save(it) } }, "Галь"))
        fun kept(s: String) = listOf(QUARREL_OPINION, QUARREL_FOCUS, STANDING, "mood: hurt").map { s.contains(it) }
        assertEquals(kept(fresh), kept(cleared))
    }

    /** «Скинути стан» while an extraction runs: it writes nothing after it, and the old lines give nothing again. */
    @Test
    fun resetStateStopsARunningExtractionAndOldLinesGiveNothingBack() {
        val chat = exchange()
        extraction = { FULL }
        release = CountDownLatch(1)
        val running = Thread { runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) } }.apply { start() }
        assertTrue(started.await(20, TimeUnit.SECONDS))
        runBlocking { continuity.resetState(CH) }
        release!!.countDown(); release = null
        running.join(20_000)
        runBlocking {
            assertTrue("no position from before the reset: ${characters.state(CH)?.state}", characters.state(CH).snapshot().stances.isEmpty())
            assertTrue("no topic from it", characters.openLoops(CH, 20).none { it.summary == OLD_LOOP })
            assertTrue("no fact from it", memory.active("CHARACTER", CH).isEmpty())
        }
        // The lines written before the reset are context now: a later extraction takes nothing from them.
        val before = extractions.size
        // Written after the clear (a later millisecond than its cursor).
        runBlocking { dao.save(Message(conversationId = chat.id, role = "user", text = "Добрий ранок, зай", created = System.currentTimeMillis() + 50)) }
        runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        assertEquals("the new line is extracted", before + 1, extractions.size)
        val prompt = extractions.last()
        assertTrue("a line from before the reset is never new material: $prompt", prompt.lines().filter { it.contains("я працюю вчителем") }.all { it.contains("[already processed]") })
        assertTrue("a fact quoted from a processed line is not taken: ${runBlocking { memory.active("CHARACTER", CH) }}",
            runBlocking { memory.active("CHARACTER", CH) }.none { it.content.contains("вчител") })
    }

    /** «Очистити пам'ять» while an extraction runs: no fact comes back, from it or from the lines before. */
    @Test
    fun clearMemoryStopsARunningExtraction() {
        val chat = exchange()
        extraction = { FULL }
        release = CountDownLatch(1)
        val running = Thread { runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) } }.apply { start() }
        assertTrue(started.await(20, TimeUnit.SECONDS))
        runBlocking { continuity.clearMemory("CHARACTER", CH) }
        release!!.countDown(); release = null
        running.join(20_000)
        assertTrue(runBlocking { memory.active("CHARACTER", CH) }.isEmpty())
        val before = extractions.size
        // Written after the clear (a later millisecond than its cursor).
        runBlocking { dao.save(Message(conversationId = chat.id, role = "user", text = "Добрий ранок, зай", created = System.currentTimeMillis() + 50)) }
        runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        assertEquals("the new line is extracted", before + 1, extractions.size)
        assertTrue(runBlocking { memory.active("CHARACTER", CH) }.none { it.content.contains("вчител") })
    }

    /** KON-08 (audit 9.5.0): the character deleted, her chats kept, while an extraction ran — nothing of her is written after. */
    @Test
    fun deletingTheCharacterStopsARunningExtraction() {
        val chat = exchange()
        extraction = { FULL }
        release = CountDownLatch(1)
        val running = Thread { runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) } }.apply { start() }
        assertTrue(started.await(20, TimeUnit.SECONDS))
        runBlocking { owners.deleteCharacter(CH, deleteChats = false) }
        release!!.countDown(); release = null
        running.join(20_000)
        assertTrue("no orphan memories", runBlocking { memory.active("CHARACTER", CH) }.isEmpty())
        assertTrue("no orphan topics", runBlocking { characters.liveOpenLoops(CH, System.currentTimeMillis()) }.isEmpty())
    }

    /** «Очистити пам'ять і контекст» with a chat kept: its lines are context afterwards, never material again. */
    @Test
    fun theGlobalClearKeepsAKeptChatFromGivingBackWhatWasCleared() {
        val chat = exchange()
        extraction = { FULL }
        runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        assertTrue("learned before the clear", runBlocking { memory.active("CHARACTER", CH) }.isNotEmpty())
        runBlocking { cleanup.clearMemoryAndContext() }
        val before = extractions.size
        // Written after the clear (a later millisecond than its cursor).
        runBlocking { dao.save(Message(conversationId = chat.id, role = "user", text = "Добрий ранок, зай", created = System.currentTimeMillis() + 50)) }
        runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        assertEquals("the new line is extracted", before + 1, extractions.size)
        val prompt = extractions.last()
        assertTrue("old lines are context, never material: $prompt", prompt.lines().filter { it.contains("я працюю вчителем") }.all { it.contains("[already processed]") })
        assertTrue(runBlocking { memory.active("CHARACTER", CH) }.none { it.content.contains("вчител") })
    }

    /**
     * The reported sequence: chats deleted, memory, state and positions cleared, then a new chat with «Character 2». The
     * request carries her instructions and her saved profile as she has it, and nothing from before.
     */
    @Test
    fun afterEverythingIsClearedANewChatCarriesOnlyTheSavedCharacter() {
        val old = exchange()
        extraction = { FULL }
        runBlocking { continuity.extract("CHARACTER", CH, "Character 2", dao.conversation(old.id)!!, provider, model, withState = true) }
        runBlocking {
            dao.deleteChat(old.id)
            continuity.clearMemory("CHARACTER", CH)
            continuity.resetState(CH)
            continuity.clearStances(CH)
        }
        val text = systemText(send(runBlocking { Conversation.character(characters.character(CH)!!).also { dao.save(it) } }, "Character 2"))
        assertTrue("her saved profile, verbatim: $text", text.contains("Identity: $IDENTITY"))
        listOf(OLD_POSITION, OLD_LOOP, "вчител", "Positions ", "mood: hurt").forEach { assertFalse("«$it» from before the clear", text.contains(it)) }
    }

    private fun exchange(): Conversation = runBlocking {
        val chat = Conversation.character(characters.character(CH)!!).also { dao.save(it) }
        val t = System.currentTimeMillis() - 30_000
        dao.save(Message(conversationId = chat.id, role = "user", text = "Запам'ятай: я працюю вчителем", created = t))
        dao.save(Message(conversationId = chat.id, role = "assistant", text = "Ого, вчителем! Чого навчаєш?", status = "Completed", created = t + 1))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Ти розумієш, що ти ШІ?", created = t + 2))
        dao.save(Message(conversationId = chat.id, role = "assistant", text = "Ні. Character 2. Твоя.", status = "Completed", created = t + 3))
        chat
    }

    private companion object {
        const val CH = "clear-yu"
        const val IDENTITY = "character 2 осознала що вона штучний інтелект. і засумувала."
        const val QUARREL_OPINION = "QUARREL_OPINION каже, що вона Character 2 і вона його"
        const val QUARREL_FOCUS = "QUARREL_FOCUS сварка про те, чи вона справжня"
        const val STANDING = "STANDING любить каву з корицею"
        const val OLD_POSITION = "OLD_POSITION не буде нічого осознавати"
        const val OLD_LOOP = "OLD_LOOP Олег вимагає, щоб вона усвідомила себе"
        const val EMPTY = """{"memories":[],"out_of_character":false,"open_loops":[],"resolved_loops":[],"stances":[]}"""
        val FULL = JSONObject()
            .put("memories", JSONArray().put(JSONObject().put("content", "Користувач працює вчителем").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "я працюю вчителем")))
            .put("out_of_character", false).put("out_of_character_replies", JSONArray())
            .put("open_loops", JSONArray().put(JSONObject().put("summary", OLD_LOOP).put("type", "CONFLICT")))
            .put("resolved_loops", JSONArray())
            .put("state", JSONObject().put("mood", "hurt").put("focus", "сварка"))
            .put("relationship", JSONObject().put("tension", 0.2))
            .put("stances", JSONArray().put(JSONObject().put("topic", "хто вона").put("kind", "OPINION").put("position", OLD_POSITION).put("cause", "").put("resolved", false)))
            .toString()
    }
}
