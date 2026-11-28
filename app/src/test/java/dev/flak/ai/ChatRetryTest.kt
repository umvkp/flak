package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * «Згенерувати ще раз» (ChatViewModel.retry) through the real engine and HTTP stack: the reply is
 * replaced exactly once, the history stays, the replaced reply's character state is taken back,
 * rapid repeated taps run one generation, and a turn cut by process death is retried once by the
 * user and never re-sent on its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ChatRetryTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var images: ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val answers = AtomicInteger(0)
    private val extractions = AtomicInteger(0)
    @Volatile private var throttle = false

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        engine.networkRetryDelays = emptyList()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") ->
                    if (extractions.incrementAndGet() == 1) plain(JSONObject()
                        .put("memories", JSONArray())
                        .put("open_loops", JSONArray().put(JSONObject().put("summary", "LOOP_FROM_REPLACED_REPLY").put("type", "PLAN")))
                        .put("state", JSONObject().put("mood", "REPLACED_REPLY_MOOD"))
                        .toString())
                    else plain(JSONObject().put("memories", JSONArray()).put("open_loops", JSONArray()).put("state", JSONObject()).toString())
                body.contains("Update the earlier-conversation summary") || body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> {
                    val n = answers.incrementAndGet()
                    val sse = TestServer.sse(Fixtures.chunk("Відповідь $n. "), *Array(if (throttle) 40 else 0) { Fixtures.chunk("слово ") }, Fixtures.finish(), "[DONE]")
                    if (throttle) sse.throttleBody(256, 50, TimeUnit.MILLISECONDS) else sse
                }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            session.awaitRestored()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        runBlocking { session.open(null) }
    }

    private fun vm() = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver,
        modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))

    /** Waits until nothing runs for [c] and background continuity work is done. */
    private suspend fun settle(c: Conversation) = withTimeout(20_000) {
        // A retry launched on the main dispatcher may not have registered its job yet.
        delay(200)
        while (c.id in engine.active.value) delay(20)
        engine.background.first { it == 0 }
    }

    private fun afterLastUser(history: List<Message>) = history.drop(history.indexOfLast { it.role == "user" } + 1)

    @Test
    fun retryReplacesTheReplyOnceKeepsTheHistoryAndTakesBackTheReplysCharacterState() = runBlocking {
        val ch = Character(id = "retry-state", name = "Character 2", instructions = "Ти Character 2.")
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"calm"}"""))
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Привіт", created = 1_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Привіт!", status = "Completed", created = 1_001))
        dao.save(Message(conversationId = c.id, role = "user", text = "Запам'ятай: я люблю міцну каву", created = 2_000))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join() }
        settle(c)
        assertEquals("the first reply's extraction ran", 1, extractions.get())
        assertEquals("REPLACED_REPLY_MOOD", StateSnapshot.parse(characters.state(ch.id)!!.state).mood)
        assertTrue(characters.openLoops(ch.id, 50).any { it.summary == "LOOP_FROM_REPLACED_REPLY" })
        val replaced = afterLastUser(dao.history(c.id)).single()
        assertTrue("the reply carries its undo", JSONObject(replaced.meta).has(dev.flak.ai.domain.character.CONTINUITY_UNDO))

        session.open(c.id)
        vm().retry()
        settle(c)

        val history = dao.history(c.id)
        assertEquals("both user turns stay", listOf("Привіт", "Запам'ятай: я люблю міцну каву"), history.filter { it.role == "user" }.map { it.text })
        assertTrue("earlier replies stay", history.any { it.role == "assistant" && it.text == "Привіт!" })
        val reply = afterLastUser(history).single()
        assertNotEquals(replaced.id, reply.id)
        assertEquals("Completed", reply.status)
        assertTrue(reply.text.startsWith("Відповідь 2"))
        assertNull(dao.message(replaced.id))
        assertEquals("one request per reply", 2, answers.get())
        // ContinuityEngine.forgetReplies: the replaced reply's mood and open topic go with it.
        assertEquals("calm", StateSnapshot.parse(characters.state(ch.id)!!.state).mood)
        assertTrue(characters.openLoops(ch.id, 50).none { it.summary == "LOOP_FROM_REPLACED_REPLY" })
    }

    @Test
    fun rapidRegenerateTapsRunOneGenerationAndLeaveOneReply() = runBlocking {
        val c = Conversation(title = "Швидкі натискання").also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Питання", created = 1_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Стара відповідь", status = "Completed", created = 1_001,
            model = model.id, provider = provider.name))
        session.open(c.id)
        throttle = true
        val vm = vm()
        // Three taps in quick succession, as a double/triple tap on «Згенерувати ще раз».
        vm.retry()
        vm.retry()
        vm.retry()
        settle(c)

        val history = dao.history(c.id)
        val after = afterLastUser(history)
        assertEquals("one reply after the user turn, not a stack: ${after.map { it.status + ":" + it.text.take(20) }}", 1, after.size)
        assertEquals("Completed", after.single().status)
        assertEquals("one user turn", 1, history.count { it.role == "user" })
        assertEquals("one provider request for three taps", 1, answers.get())
        assertTrue(jobDao.unfinished().none { it.conversationId == c.id })
        assertTrue(c.id !in engine.active.value)
    }

    @Test
    fun aTurnCutByProcessDeathIsRetriedOnceByTheUserAndNeverResentOnItsOwn() = runBlocking {
        val c = Conversation(title = "Перерваний").also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = "Розкажи про Карпати", created = 1_000)
        val cut = Message(conversationId = c.id, role = "assistant", status = "Streaming", text = "Карпати — це", created = 1_001,
            model = model.id, provider = provider.name)
        dao.save(user)
        dao.save(cut)
        jobDao.save(GenerationJob(id = "dead-text-retry", conversationId = c.id, messageId = cut.id, requestMessageId = user.id,
            kind = GenerationJob.KIND_CHAT, provider = provider.name, state = "GENERATING", created = 1_000, updated = 1_000))

        // Next start: the leftover job of the dead process.
        engine.reconcileInterrupted()
        assertEquals("INTERRUPTED", jobDao.job("dead-text-retry")!!.state)
        val interrupted = dao.message(cut.id)!!
        assertEquals("Failed", interrupted.status)
        val error = dev.flak.ai.domain.NormalizedError.from(JSONObject(interrupted.meta).getJSONObject("error"))!!
        assertEquals("Генерацію перервано", dev.flak.ai.domain.FailurePresenter.present(error, dev.flak.ai.domain.FailureOperation.ANSWER).title)
        delay(300)
        assertTrue("nothing is re-sent automatically", TestServer.requests.isEmpty())
        // A second reconcile (another start) changes nothing and sends nothing.
        engine.reconcileInterrupted()
        assertTrue(TestServer.requests.isEmpty())

        session.open(c.id)
        val vm = vm()
        vm.retry()
        vm.retry()
        settle(c)
        val after = afterLastUser(dao.history(c.id))
        assertEquals(1, after.size)
        assertEquals("Completed", after.single().status)
        assertTrue(after.single().text.startsWith("Відповідь 1"))
        assertEquals("exactly one request after the user's Retry", 1, answers.get())
    }

    /**
     * Pixel 10 (rc.4): «@Марк …» answered in Character 2's chat with the agent's model, but «Згенерувати ще
     * раз» used the chat's own text model — none was set — and silently did nothing. The turn is
     * regenerated as it was sent: as the agent, with its model.
     */
    @Test
    fun regeneratingAnAgentsTurnUsesTheAgentsModelInAChatWithoutItsOwn() = runBlocking {
        val textModel = prefs.values.first()["textModel"]
        prefs.set("textModel", "")
        try {
            val agent = Agent(id = "mark", name = "Марк", instruction = "AGENT_KIRK", model = "${provider.id}|${model.id}")
            dao.save(agent)
            val ch = Character(id = "retry-agent", name = "Character 2", instructions = "Ти Character 2.")
            characters.save(ch)
            val c = Conversation.character(ch).also { dao.save(it) }
            dao.save(Message(conversationId = c.id, role = "user", text = "@Марк скільки буде 2+2?", created = 1_000,
                meta = JSONObject().put(dev.flak.ai.domain.Mention.KEY, dev.flak.ai.domain.Mention(dev.flak.ai.domain.Mention.AGENT, agent.id, agent.name).toJson()).toString()))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "4.", status = "Completed", created = 1_001, model = model.id, provider = provider.name))
            session.open(c.id)
            vm().retry()
            settle(c)
            val reply = afterLastUser(dao.history(c.id)).single()
            assertNotEquals("4.", reply.text)
            assertEquals(model.id, reply.model)
            assertEquals("Марк", JSONObject(reply.meta).getJSONObject(dev.flak.ai.domain.AS_AGENT_META).getString("name"))
        } finally { prefs.set("textModel", textModel.orEmpty()) }
    }
}
