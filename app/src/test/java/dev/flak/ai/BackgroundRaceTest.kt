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
import dev.flak.ai.domain.character.StateSnapshot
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
 * Background work that started before a user action and finishes after it. The provider calls
 * here are held open with a latch, so each race is deterministic.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class BackgroundRaceTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine
    @Inject lateinit var cleanup: dev.flak.ai.domain.CleanupRepository
    private val extractions = java.util.concurrent.atomic.AtomicInteger()

    private val extractionStarted = CountDownLatch(1)
    private val releaseExtraction = CountDownLatch(1)
    private val summaryStarted = CountDownLatch(1)
    private val releaseSummary = CountDownLatch(1)
    private val chats = java.util.Collections.synchronizedList(mutableListOf<String>())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") -> {
                    extractions.incrementAndGet()
                    extractionStarted.countDown()
                    releaseExtraction.await(10, TimeUnit.SECONDS)
                    plain(JSONObject()
                        .put("memories", JSONArray().put(JSONObject().put("content", "Користувач любить міцну каву").put("type", "PREFERENCE")
                            .put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "я люблю міцну каву")))
                        .put("open_loops", JSONArray().put(JSONObject().put("summary", "LOOP_FROM_DELETED_REPLY").put("type", "PLAN")))
                        .put("state", JSONObject().put("mood", "DELETED_REPLY_MOOD"))
                        .put("stances", JSONArray().put(JSONObject().put("topic", "кава").put("kind", "PREFERENCE").put("position", "STANCE_FROM_DELETED_REPLY")))
                        .toString())
                }
                body.contains("Update the earlier-conversation summary") -> {
                    summaryStarted.countDown()
                    releaseSummary.await(10, TimeUnit.SECONDS)
                    TestServer.sse(Fixtures.chunk("PRE_CLEAR_SUMMARY of the cleared conversation"), Fixtures.finish(), "[DONE]")
                }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { chats += body; TestServer.sse(Fixtures.chunk("Ммм, кава — це святе."), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    @Test
    fun aReplyDeletedWhileItsExtractionRunsLeavesNoStateBehind() = runBlocking {
        val ch = Character(id = "retry-race", name = "Character 2", instructions = "Ти Character 2.")
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"calm"}"""))
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Запам'ятай: я люблю міцну каву"))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join() }
        assertTrue("the extraction is in flight", extractionStarted.await(10, TimeUnit.SECONDS))

        // Retry (ChatViewModel.retry): the reply is replaced before its extraction has finished.
        val replaced = dao.history(c.id).filter { it.role == "assistant" }
        continuity.forgetReplies(ch.id, replaced)
        replaced.forEach { dao.delete(it) }
        releaseExtraction.countDown()
        withTimeout(15_000) { engine.background.first { it == 0 } }

        val state = StateSnapshot.parse(characters.state(ch.id)!!.state)
        assertEquals("calm", state.mood)
        assertTrue(state.stances.none { it.position.contains("DELETED_REPLY") })
        assertTrue(characters.openLoops(ch.id, 50).none { it.summary == "LOOP_FROM_DELETED_REPLY" })
        // The user's own fact comes from the user's message, which stays.
        assertTrue(memory.active("CHARACTER", ch.id).any { it.content == "Користувач любить міцну каву" })
    }

    @Test
    fun aSummaryFinishedAfterClearNeverBringsTheClearedConversationBack() = runBlocking {
        val c = Conversation.main().also { dao.save(it) }
        repeat(70) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "chat line $i", status = "Completed")) }
        dao.save(Message(conversationId = c.id, role = "user", text = "How are you?"))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join() }
        assertTrue("a compaction is in flight", summaryStarted.await(10, TimeUnit.SECONDS))

        // /clear (ChatViewModel.clearContext) while the compaction request runs.
        dao.save(Message(conversationId = c.id, role = Message.CONTEXT_RESET, text = "cleared"))
        listOf("summary", "summaryHash", "summaryFormat", "summaryState").forEach { prefs.set("$it.${c.id}", "") }
        releaseSummary.countDown()
        withTimeout(15_000) { engine.background.first { it == 0 } }

        dao.save(Message(conversationId = c.id, role = "user", text = "Start fresh: what is 2+2?"))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        val after = chats.last()
        assertFalse("the summary written after /clear is not sent", after.contains("PRE_CLEAR_SUMMARY"))
        assertFalse(after.contains("chat line 3"))
        assertTrue(after.contains("Start fresh: what is 2+2?"))
    }

    private fun character(id: String): Conversation = runBlocking {
        val ch = Character(id = id, name = "Character 2", instructions = "Ти Character 2.")
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"calm"}"""))
        Conversation.character(ch).also { dao.save(it) }
    }

    private suspend fun answer(c: Conversation, text: String) {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join() }
    }

    @Test
    fun aClearDuringAnExtractionLeavesNoExtractionCursorBehind() = runBlocking {
        val c = character("clear-cursor")
        answer(c, "Запам'ятай: я люблю міцну каву")
        assertTrue(extractionStarted.await(10, TimeUnit.SECONDS))
        val clearedAt = System.currentTimeMillis()
        cleanup.clearMemoryAndContext()
        releaseExtraction.countDown()
        withTimeout(15_000) { engine.background.first { it == 0 } }
        val config = dao.conversation(c.id)!!.memoryConfig
        // The clear moves the cursor to itself (what the chat held before is context only); the stale run,
        // whose cursor would be the line it read, must not write its own back over it.
        assertTrue("the clear's cursor, not the stale run's: $config", org.json.JSONObject(config).optLong("lastExtraction") >= clearedAt)
        assertTrue("nothing read before the clear is stored", memory.active("CHARACTER", c.ownerId!!).isEmpty())
    }

    @Test
    fun anAnswerFinishingWhileTheExtractionRunsDoesNotSendASecondOne() = runBlocking {
        val c = character("one-extraction")
        // Three earlier exchanges: the fourth user turn makes the extraction due by count.
        repeat(3) { i ->
            dao.save(Message(conversationId = c.id, role = "user", text = "Репліка $i"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i", status = "Completed"))
        }
        answer(c, "Як минув день?")
        assertTrue(extractionStarted.await(10, TimeUnit.SECONDS))
        // The fifth answer completes while the fourth turn's extraction still runs.
        answer(c, "А що ввечері?")
        // Its continuity work is running and has judged the extraction due on the old cursor.
        withTimeout(10_000) { engine.background.first { it >= 2 } }
        kotlinx.coroutines.delay(300)
        releaseExtraction.countDown()
        withTimeout(15_000) { engine.background.first { it == 0 } }
        assertEquals("one extraction for the window, not a second almost wholly [already processed] one", 1, extractions.get())
    }
}
