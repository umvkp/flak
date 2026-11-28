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
 * Regression (Pixel 10, after RC10): a new chat with Character 2, after «Видалити всі чати» and «Очистити
 * пам'ять і контекст», knew the conflict of the previous chat («після вчорашнього», a refusal, a
 * threat to leave). After clearing, a new chat's request may carry only the character's saved
 * definition (instructions, canon, profile): no event or line of an earlier chat.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ContextClearIsolationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var cleanup: CleanupRepository

    private val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    @Volatile private var extractionStarted = CountDownLatch(1)
    @Volatile private var release: CountDownLatch? = null
    @Volatile private var summaryStarted = CountDownLatch(1)
    @Volatile private var summaryRelease: CountDownLatch? = null
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var goals: dev.flak.ai.domain.character.GoalManager
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())

    /** What the extraction of the conflict exchange returns: every persistent layer gets a trace of it. */
    private val conflict = JSONObject()
        .put("memories", JSONArray().put(JSONObject().put("content", "CONFLICT_MEMORY user and Character 2 quarrelled; she threatened to leave").put("type", "RELATIONSHIP").put("certainty", "CONFIRMED").put("importance", 5).put("source_quote", "я не хочу тебе більше бачити")))
        .put("open_loops", JSONArray().put(JSONObject().put("summary", "CONFLICT_LOOP make up after yesterday's quarrel").put("type", "CONFLICT")))
        .put("state", JSONObject().put("mood", "CONFLICT_MOOD").put("irritation", 0.2))
        .put("relationship", JSONObject().put("tension", 0.2).put("trust", -0.2))
        .put("stances", JSONArray().put(JSONObject().put("topic", "CONFLICT_STANCE leaving him").put("kind", "INTENTION").put("position", "will leave if it happens again").put("cause", "the quarrel").put("resolved", false)))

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
                    extractionStarted.countDown()
                    release?.await(20, TimeUnit.SECONDS)
                    plain(conflict.toString())
                }
                body.contains("Update the earlier-conversation summary") -> {
                    summaryStarted.countDown()
                    summaryRelease?.await(20, TimeUnit.SECONDS)
                    TestServer.sse(Fixtures.chunk("CONFLICT_SUMMARY they quarrelled yesterday"), Fixtures.finish(), "[DONE]")
                }
                body.contains("RUNTIME_TRUTH_CHECK") || body.contains("CHARACTER_TURN_DECISION") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { requests += JSONObject(body); TestServer.sse(Fixtures.chunk("Я піду, якщо це повториться."), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "yu", name = "Character 2", description = "Character 2, 26 років.", instructions = "Ти Character 2, тепла і грайлива.", canon = "CANON_FACT Character 2 любить гори.",
                profile = """{"relationshipLabel":"partner"}"""))
        }
    }

    private fun send(c: Conversation, text: String) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join() }
    }

    private fun conflictChat(): Conversation {
        val old = runBlocking { Conversation.character(characters.character("yu")!!).also { dao.save(it) } }
        send(old, "Запам'ятай: я не хочу тебе більше бачити")
        return old
    }

    private fun newChatRequest(): String {
        requests.clear()
        val fresh = runBlocking { Conversation.character(characters.character("yu")!!).also { dao.save(it) } }
        send(fresh, "Привіт")
        runBlocking { withTimeout(30_000) { engine.background.first { it == 0 } } }
        return requests.single().toString()
    }

    private fun assertOnlyTheSavedCharacter(request: String) {
        assertTrue("the saved definition travels", request.contains("CANON_FACT") && request.contains("Ти Character 2, тепла і грайлива."))
        for (marker in listOf("CONFLICT_MEMORY", "CONFLICT_LOOP", "CONFLICT_MOOD", "CONFLICT_STANCE", "CONFLICT_SUMMARY", "не хочу тебе більше бачити", "Я піду, якщо це повториться", "tension: ", "Time since the previous message in this chat"))
            assertFalse("$marker reached the new chat:\n$request", request.contains(marker))
    }

    private fun assertEveryLayerCleared() = runBlocking {
        assertTrue("memories: ${memory.active("CHARACTER", "yu").map { it.content }}", memory.active("CHARACTER", "yu").isEmpty())
        assertTrue("topics: ${characters.openLoops("yu", 100).map { it.summary }}", characters.openLoops("yu", 100).isEmpty())
        val state = characters.state("yu")
        assertTrue("no state survives: $state", state == null || (!state.state.contains("CONFLICT") && state.snapshot0().isEmpty()))
        assertTrue("no relationship change survives: ${state?.relationship}", state == null || JSONObject(state.relationship.ifBlank { "{}" }).optDouble("tension", 0.1) <= 0.1 + 1e-9)
        assertTrue("summaries: ${prefs.values.first().keys.filter { it.startsWith("summary") }}", prefs.values.first().keys.none { it.startsWith("summary") })
    }

    private fun CharacterState.snapshot0() = dev.flak.ai.domain.character.StateSnapshot.parse(state).stances

    @Test
    fun clearingThenANewChatCarriesNothingOfTheOldChat() {
        conflictChat()
        runBlocking { withTimeout(30_000) { engine.background.first { it == 0 } } }
        assertTrue("the conflict was stored", runBlocking { memory.active("CHARACTER", "yu") }.isNotEmpty())
        runBlocking { cleanup.deleteAllChats(); cleanup.clearMemoryAndContext() }
        assertEveryLayerCleared()
        assertOnlyTheSavedCharacter(newChatRequest())
    }

    /** The clear came while the conflict chat's memory extraction was still running. */
    @Test
    fun clearingWhileTheOldChatIsStillBeingExtractedLeavesNoTrace() {
        release = CountDownLatch(1)
        conflictChat()
        assertTrue(extractionStarted.await(20, TimeUnit.SECONDS))
        runBlocking { cleanup.deleteAllChats(); cleanup.clearMemoryAndContext() }
        release!!.countDown()
        release = null
        runBlocking { withTimeout(30_000) { engine.background.first { it == 0 } } }
        assertEveryLayerCleared()
        assertOnlyTheSavedCharacter(newChatRequest())
    }

    /** A summary refresh of the old chat was running when memory and context were cleared. */
    @Test
    fun aSummaryRefreshRunningDuringTheClearWritesNothing() {
        val old = runBlocking { Conversation.character(characters.character("yu")!!).also { dao.save(it) } }
        runBlocking { (1..30).forEach { i -> dao.save(Message(conversationId = old.id, role = if (i % 2 == 1) "user" else "assistant", text = "line $i", status = "Completed", created = System.currentTimeMillis() - 100_000 + i)) } }
        summaryRelease = CountDownLatch(1)
        runBlocking {
            dao.save(Message(conversationId = old.id, role = "user", text = "Я не хочу тебе більше бачити"))
            withTimeout(30_000) { engine.generate(dao.conversation(old.id)!!, provider, model, ChatSettings(strategy = dev.flak.ai.domain.ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2))!!.join() }
        }
        assertTrue("the refresh is running", summaryStarted.await(20, TimeUnit.SECONDS))
        runBlocking { cleanup.clearMemoryAndContext() }
        summaryRelease!!.countDown()
        summaryRelease = null
        runBlocking { withTimeout(30_000) { engine.background.first { it == 0 } } }
        assertTrue(runBlocking { prefs.values.first() }.keys.none { it.startsWith("summary") })
    }

    /** One chat was deleted while its extraction ran: nothing of it is written for the character. */
    @Test
    fun aChatDeletedWhileItIsExtractedLeavesNoTrace() {
        release = CountDownLatch(1)
        val old = conflictChat()
        assertTrue(extractionStarted.await(20, TimeUnit.SECONDS))
        runBlocking { dao.delete(dao.conversation(old.id)!!) }
        release!!.countDown()
        release = null
        runBlocking { withTimeout(30_000) { engine.background.first { it == 0 } } }
        assertEveryLayerCleared()
    }

    /** «Очистити позиції» while an extraction of earlier replies was still running. */
    @Test
    fun clearingPositionsDuringAnExtractionLeavesNoPosition() {
        release = CountDownLatch(1)
        conflictChat()
        assertTrue(extractionStarted.await(20, TimeUnit.SECONDS))
        val clear = Thread { runBlocking { continuity.clearStances("yu") } }.apply { start() }
        Thread.sleep(300)
        release!!.countDown()
        release = null
        clear.join(20_000)
        runBlocking { withTimeout(30_000) { engine.background.first { it == 0 } } }
        assertTrue(runBlocking { characters.state("yu") }!!.snapshot0().isEmpty())
    }

    @Test
    fun goalManagerRespectsContextResetAfterClear() = runBlocking {
        val aim = "Дізнатися плани"
        val ch = Character(
            id = "goal-clear",
            name = "Character 2",
            instructions = "Ти Character 2.",
            profile = dev.flak.ai.domain.character.CharacterProfile(hiddenGoal = aim).toJson().toString(),
        ).also { characters.save(it) }
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "BEFORE_CLEAR_GOAL_SECRET їду в Рим", created = 1_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Цікаво!", status = "Completed", created = 2_000))
        // Simulate /clear leaving a CONTEXT_RESET boundary.
        dao.save(Message(conversationId = c.id, role = Message.CONTEXT_RESET, text = "", created = 3_000))

        // No turns after /clear: GoalManager must not read pre-/clear lines.
        assertFalse(goals.afterAnswer(ch, c, provider, model, now = 3_500))
        assertNull(characters.goal(ch.id))

        // Even if a message after /clear triggers GoalManager, pre-/clear lines are excluded.
        dao.save(Message(conversationId = c.id, role = "user", text = "AFTER_CLEAR_LINE привіт", created = 4_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Привіт!", status = "Completed", created = 5_000))
        val goalPrompts = mutableListOf<String>()
        val prevHandler = TestServer.handler
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (body.contains("CHARACTER_GOAL")) {
                goalPrompts += body
                plain("""{"learned":[],"plan":[],"next_step":"","where_it_stands":"","progress":0.0,"achieved":{"shown_by":"","only_their_word":false}}""")
            } else prevHandler(r)
        }
        goals.afterAnswer(ch, c, provider, model, now = 5_500)
        assertTrue(goalPrompts.single().contains("AFTER_CLEAR_LINE"))
        assertFalse(goalPrompts.single().contains("BEFORE_CLEAR_GOAL_SECRET"))
    }
}
