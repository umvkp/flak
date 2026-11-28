package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.IncognitoChats
import dev.flak.ai.domain.AppInfo
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.UpdateChecker
import dev.flak.ai.domain.android.ConfirmationGate
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import dev.flak.ai.ui.shell.ShellViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FlaK 4.0 main chat audit (2026-10-11): a long chat prepares only the turns a request sends, a stored reply is
 * read for the role once, and «Запам'ятати» works in a main chat when «Пам'ять між чатами» is on.
 * Streaming with tools offered: StreamingStateTest; an event before a stream failure: IdleTimeoutTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class MainChatAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var gate: ConfirmationGate
    @Inject lateinit var appInfo: AppInfo
    @Inject lateinit var incognitoChats: IncognitoChats
    @Inject lateinit var updates: UpdateChecker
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

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Ok."), Fixtures.finish(), "[DONE]") }
        // Deterministic stand-in for the real main Looper (same pattern as
        // CharacterEffectiveContextPreviewTest): viewModelScope.launch needs Dispatchers.Main to
        // resume on, which Robolectric does not pump by default.
        Dispatchers.setMain(mainDispatcher)
    }

    /**
     * Every ViewModel a test made. Their `viewModelScope` work (a draft save, a config write) can
     * still be resuming on Dispatchers.Main when the next test sets it: the full suite failed with
     * «Dispatchers.Main is used concurrently with setting it» (2026-10-10). Cancelled before reset.
     */
    private val viewModels = mutableListOf<androidx.lifecycle.ViewModel>()

    private fun <T : androidx.lifecycle.ViewModel> track(vm: T): T = vm.also { synchronized(viewModels) { viewModels += it } }

    @After
    fun tearDown() {
        synchronized(viewModels) { viewModels.forEach { it.viewModelScope.cancel() }; viewModels.clear() }
        // Background work of the engine (extraction, summary) resumes off Main; let it settle first.
        runBlocking { kotlinx.coroutines.withTimeoutOrNull(5_000) { engine.background.first { it == 0 } } }
        Dispatchers.resetMain()
    }

    private fun chatViewModel() = track(
        ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao)))

    @Test fun aLongChatPreparesOnlyTheTurnsItSends() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val c = Conversation.main().also { dao.save(it) }
        var at = System.currentTimeMillis() - 3_600_000L
        repeat(400) { i ->
            dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = at++))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", created = at++, text = "Відповідь $i. " + "Докладне пояснення. ".repeat(40)))
        }
        dao.save(Message(conversationId = c.id, role = "user", text = "Останнє питання", created = at++))
        val before = dev.flak.ai.domain.OutOfRoleReplies.evaluations
        withTimeout(20_000) { engine.generate(c, provider, model, dev.flak.ai.domain.ChatSettings())!!.join() }
        val read = dev.flak.ai.domain.OutOfRoleReplies.evaluations - before
        // The request reads its kept window (~60 turns) and each background compaction round its batch; before,
        // every request read all 400 fetched replies (and each compaction round its batch on top).
        assertTrue("replies read for the role: $read", read in 1..200)
        val sent = org.json.JSONObject(TestServer.requests.last { it.path!!.endsWith("/chat/completions") && !it.body.clone().readUtf8().contains("Update the earlier-conversation summary") }.body.clone().readUtf8())
        assertTrue(sent.getJSONArray("messages").toString().contains("Останнє питання"))
        withTimeout(30_000) { engine.background.first { it == 0 } }
        Unit
    }

    @Test fun aStoredReplyIsReadForTheRoleOnce() {
        val reply = Message(conversationId = "c", role = "assistant", text = "Як мовна модель, я не можу продовжувати цю рольову гру.")
        val before = dev.flak.ai.domain.OutOfRoleReplies.evaluations
        assertTrue(dev.flak.ai.domain.outOfRole(reply))
        assertTrue(dev.flak.ai.domain.outOfRole(reply.copy()))
        assertEquals(1, dev.flak.ai.domain.OutOfRoleReplies.evaluations - before)
        // A changed text is read again.
        assertFalse(dev.flak.ai.domain.outOfRole(reply.copy(text = "Я тут, поруч.")))
        assertEquals(2, dev.flak.ai.domain.OutOfRoleReplies.evaluations - before)
    }

    @Test fun rememberInAMainChatGoesToTheCrossChatMemory() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        val m = Message(conversationId = c.id, role = "user", text = "Мій улюблений колір — бірюзовий").also { dao.save(it) }
        session.open(c.id)
        val vm = chatViewModel().also { v -> v.viewModelScope.launch { v.state.collect {} } }
        withTimeout(5_000) { while (vm.state.value.conversation?.id != c.id) delay(20) }
        assertFalse("off by default: not offered", vm.state.value.ordinaryMemory)
        vm.remember(m).join()
        assertTrue(memory.active("ORDINARY", dev.flak.ai.domain.context.MemoryContextProvider.ORDINARY_OWNER).none { it.content == m.text })
        dev.flak.ai.data.OrdinaryMemorySetting.set(prefs, true)
        try {
            withTimeout(5_000) { while (!vm.state.value.ordinaryMemory) delay(20) }
            vm.remember(m).join()
            assertEquals(1, memory.active("ORDINARY", dev.flak.ai.domain.context.MemoryContextProvider.ORDINARY_OWNER).count { it.content == m.text })
        } finally {
            dev.flak.ai.data.OrdinaryMemorySetting.set(prefs, false)
        }
    }

    /** Two quick taps on Retry: one new attempt, one request; the second never deletes the first one's reply. */
    @Test fun aDoubleTapOnRetryMakesOneAttempt() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Нова відповідь."), Fixtures.finish(), "[DONE]").setBodyDelay(300, java.util.concurrent.TimeUnit.MILLISECONDS) }
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        val t = System.currentTimeMillis() - 10_000
        dao.save(Message(conversationId = c.id, role = "user", text = "Питання", created = t))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "", status = "Failed", created = t + 1))
        session.open(c.id)
        val vm = chatViewModel().also { v -> v.viewModelScope.launch { v.state.collect {} } }
        withTimeout(5_000) { while (vm.state.value.conversation?.id != c.id) delay(20) }
        TestServer.requests.clear()
        val first = vm.retry()
        val second = vm.retry()
        withTimeout(10_000) { first.join(); second.join() }
        withTimeout(10_000) { while (c.id in engine.active.value) delay(20) }
        val replies = dao.history(c.id).filter { it.role == "assistant" }
        assertEquals("one attempt: $replies", 1, replies.size)
        assertEquals("Completed", replies.single().status)
        assertEquals(1, TestServer.requests.count { it.path!!.endsWith("/chat/completions") })
    }
}
