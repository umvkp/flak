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
import dev.flak.ai.ui.shell.newChatTarget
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
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Send shows the message and empties the composer in the frame of the tap (SendScrollUiTest, CI red since
 * rc.15): before, the message appeared only after the send preparation (5–7 serial reads, the model, the
 * write) and Room's invalidation, so under load it was not there yet, and text typed meanwhile was wiped.
 * The preparation is held open here (a slow character lookup) to make the window deterministic.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SendEchoTest {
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

    /** Delegates every CharacterDao call to the real one, except `character(id)` — the exact
     * suspend point `ShellViewModel.newChatNow()` awaits — which is held open for [delayMs].
     * A real `Thread.sleep` on `Dispatchers.IO` (not `delay`): `viewModelScope` runs on the test's
     * virtual-time `UnconfinedTestDispatcher` (see `Dispatchers.setMain` below), where a plain
     * `delay()` never elapses without a driving `runTest` scheduler — this needs a genuine,
     * wall-clock suspend point instead. */
    private class DelayedCharacterDao(private val real: CharacterDao, private val delayMs: Long) : CharacterDao by real {
        override suspend fun character(id: String): Character? {
            kotlinx.coroutines.withContext(Dispatchers.IO) { Thread.sleep(delayMs) }
            return real.character(id)
        }
    }

    /** A new character chat has no model until the user picks one (ChatConfig.chooseModel). */
    private suspend fun pickModel(vm: ChatViewModel) {
        val entry = models.catalog.first { list -> list.any { it.entity.id == "anthropic/claude-opus-5.5" } }.first { it.entity.id == "anthropic/claude-opus-5.5" }
        vm.chooseModel(entry).join()
    }

    private fun chatViewModel() = track(
        ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao)))

    private fun shown(vm: ChatViewModel, text: String) = vm.state.value.messages.count { it.role == "user" && it.text == text }

    @Test fun theMessageIsShownAndTheFieldEmptiedBeforeThePreparationEnds() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        session.open(c.id)
        val vm = chatViewModel().also { v -> v.viewModelScope.launch { v.state.collect {} } }
        withTimeout(5_000) { while (vm.state.value.conversation?.id != c.id) delay(20) }
        vm.updateDraft("Привіт")
        val job = vm.send()
        // Before anything is read or written.
        withTimeout(1_000) { while (shown(vm, "Привіт") == 0) delay(5) }
        assertEquals("", vm.draft.value)
        // Typed right after Send: never wiped by the send.
        vm.updateDraft("ще")
        var maxCopies = 0
        withTimeout(10_000) {
            while (job.isActive || dao.history(c.id).none { it.role == "user" && it.text == "Привіт" }) { maxCopies = maxOf(maxCopies, shown(vm, "Привіт")); delay(5) }
        }
        withTimeout(5_000) { while (dao.history(c.id).none { it.role == "assistant" && it.status == "Completed" }) { maxCopies = maxOf(maxCopies, shown(vm, "Привіт")); delay(5) } }
        delay(200)
        assertEquals("one message, never two copies", 1, maxOf(maxCopies, shown(vm, "Привіт")))
        assertEquals(1, dao.history(c.id).count { it.role == "user" && it.text == "Привіт" })
        assertEquals("text typed after Send stays", "ще", vm.draft.value)
    }

    /**
     * UI-23 (Pixel 10 rc.19, Character 2, «дьоргана анімація під час відправки повідомлення»): in a character chat her «Пише…» row
     * comes with the sent message, so both glide up as one; the reply is written under the same id, never a second row.
     */
    @Test fun aCharactersWritingRowComesWithTheSentMessage() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        TestServer.semanticFixture = true
        session.awaitRestored()
        val character2 = Character(id = "yul", name = "Character 2").also { characters.save(it) }
        val c = Conversation.character(character2).copy(modelOverride = "or|anthropic/claude-opus-5.5").also { dao.save(it) }
        session.open(c.id)
        val vm = chatViewModel().also { v -> v.viewModelScope.launch { v.state.collect {} } }
        withTimeout(5_000) { while (vm.state.value.conversation?.id != c.id || vm.state.value.model == null) delay(20) }
        vm.updateDraft("Привіт")
        vm.send()
        withTimeout(1_000) { while (shown(vm, "Привіт") == 0) delay(5) }
        val first = vm.state.value.messages
        assertEquals("her «Пише…» in the same state as the message", "assistant", first.last().role)
        assertEquals("Preparing", first.last().status)
        val pendingId = first.last().id
        var most = 0
        withTimeout(10_000) {
            while (dao.history(c.id).none { it.role == "assistant" && it.status == "Completed" }) {
                most = maxOf(most, vm.state.value.messages.count { it.role == "assistant" }); delay(5)
            }
        }
        assertEquals("the reply is written under the row already shown", pendingId, dao.history(c.id).single { it.role == "assistant" }.id)
        assertEquals("never two reply rows", 1, maxOf(most, vm.state.value.messages.count { it.role == "assistant" }))
    }

    /**
     * Pixel 10 rc.30: a new main chat with a provider but no default text model — Send said «Додайте провайдера», opened
     * nothing and kept the text; the main chat seemed not to work. Now Send opens the model picker and the draft stays. The chosen
     * model is the chat's own: it never becomes the global default (the user, 2026-10-18: a default cleared in Settings came back).
     */
    @Test fun aMainChatWithoutAModelOpensThePickerAndTheChoiceStaysTheChats() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        models.clear(ModelSlot.TEXT)
        session.awaitRestored()
        session.open(null)
        val vm = chatViewModel().also { v -> v.viewModelScope.launch { v.state.collect {} } }
        val effects = mutableListOf<dev.flak.ai.ui.chat.ChatEffect>()
        vm.viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { vm.effects.collect { effects += it } }
        vm.updateDraft("Привіт")
        vm.send().join()
        withTimeout(2_000) { while (dev.flak.ai.ui.chat.ChatEffect.PickModel !in effects) delay(10) }
        assertTrue("the picker opens", effects.contains(dev.flak.ai.ui.chat.ChatEffect.PickModel))
        assertEquals("the text stays", "Привіт", vm.draft.value)
        pickModel(vm)
        assertNull("a chat's pick is never the global default", models.selected(ModelSlot.TEXT))
        val own = session.current.value?.let { dao.conversation(it)?.modelOverride } ?: session.pending.value.model
        assertTrue("the chat keeps it: $own", own.contains("claude-opus-5.5"))
    }

    /** A send that cannot go (here: a new character chat with no model yet) gives the text back. */
    @Test fun aSendThatDoesNotGoGivesTheTextBack() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        characters.save(Character(id = "B", name = "B", memoryMode = "OFF"))
        val shell = track(ShellViewModel(dao, prefs, ThemeRepository(ApplicationProvider.getApplicationContext(), prefs), session, engine, DelayedCharacterDao(characters, delayMs = 1_500), notices, gate, appInfo, incognitoChats, updates, dev.flak.ai.domain.background.AppVisibility(), ApplicationProvider.getApplicationContext()))
        val vm = chatViewModel().also { v -> v.viewModelScope.launch { v.state.collect {} } }
        shell.newChat(ShellViewModel.Target.Character("B"))
        vm.updateDraft("Ти тут?")
        val job = vm.send()
        withTimeout(1_000) { while (shown(vm, "Ти тут?") == 0) delay(5) }
        assertEquals("emptied at the tap, while the chat still opens", "", vm.draft.value)
        withTimeout(10_000) { job.join() }
        assertEquals("the text comes back", "Ти тут?", vm.draft.value)
        withTimeout(2_000) { while (shown(vm, "Ти тут?") != 0) delay(10) }
        assertTrue(dao.conversations().first().none { conv -> dao.history(conv.id).any { it.text == "Ти тут?" } })
    }

    @Test fun mainChatColdStartVideoRequestRoutesToVideoAndClearsDraft() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val rawVideo = """{"id":"google/veo-3.1-lite","name":"Google: Veo 3.1 Lite","_api":"videos","supported_durations":[4,6,8],"supported_resolutions":["720p","1080p"],"supported_aspect_ratios":["16:9","9:16"]}"""
        val videoProvider = ProviderEntity(id = "video", name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        val videoModel = ModelEntity(id = "google/veo-3.1-lite", providerId = videoProvider.id, name = "Google: Veo 3.1 Lite", raw = rawVideo)
        dao.save(videoProvider)
        dao.saveModels(listOf(videoModel))
        credentials.put(videoProvider.id, "test-video-key")
        models.select(ModelSlot.VIDEO, videoModel)
        models.clear(ModelSlot.TEXT)
        TestServer.handler = { r -> when {
            r.method == "POST" && r.path!!.endsWith("/videos") -> MockResponse().setResponseCode(202).setBody("""{"id":"job_main_video","status":"pending"}""")
            r.path!!.contains("/content") -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(okio.Buffer().write(byteArrayOf(0, 0, 0, 24) + "ftypisom0000".toByteArray()))
            r.path!!.contains("/videos/") -> MockResponse().setBody("""{"status":"completed"}""")
            else -> TestServer.sse(Fixtures.chunk("Ok."), Fixtures.finish(), "[DONE]")
        } }
        session.awaitRestored()
        session.open(null)
        val vm = chatViewModel().also { v -> v.viewModelScope.launch { v.state.collect {} } }
        withTimeout(5_000) { while (vm.state.value.videoModel == null) delay(10) }
        assertNull(vm.state.value.conversation)
        assertEquals(ConversationType.MAIN, vm.state.value.ownerType)
        assertNull(vm.state.value.model)

        val prevPollMs = dev.flak.ai.domain.ChatEngine.videoPollMs
        dev.flak.ai.domain.ChatEngine.videoPollMs = 20
        try {
            vm.updateDraft("зроби відео про море")
            withTimeout(15_000) { vm.send().join() }
            withTimeout(15_000) { while (engine.active.value.isNotEmpty()) delay(20) }
            val convId = session.current.value!!
            val userRows = dao.history(convId).filter { it.role == "user" }
            assertEquals(1, userRows.size)
            assertEquals("{\"mode\":\"video\"}", userRows.single().meta)
            assertTrue(TestServer.requests.any { it.method == "POST" && it.path!!.endsWith("/videos") })
            assertTrue(TestServer.requests.none { it.path!!.endsWith("/chat/completions") })
            assertEquals("draft stays cleared after video send", "", vm.draft.value)
            assertEquals("no phantom echo row left alongside the video row", 1, vm.state.value.messages.count { it.role == "user" })
            val assistantMeta = dao.history(convId).lastOrNull { it.role == "assistant" }?.meta.orEmpty()
            val videoPath = runCatching { org.json.JSONObject(assistantMeta).optString("video").substringAfter('|') }.getOrDefault("")
            if (videoPath.isNotEmpty()) java.io.File(videoPath).delete()
        } finally {
            dev.flak.ai.domain.ChatEngine.videoPollMs = prevPollMs
        }
    }

    @Test fun characterChatColdStartFirstMessageAttachesPendingReplyUnderSameId() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        TestServer.semanticFixture = true
        val releaseReply = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = {
            releaseReply.await(5, java.util.concurrent.TimeUnit.SECONDS)
            TestServer.sse(Fixtures.chunk("Тут я."), Fixtures.finish(), "[DONE]")
        }
        try {
            session.awaitRestored()
            val ch = Character(id = "cold-char", name = "Cold Character", memoryMode = "OFF").also { characters.save(it) }
            val c = Conversation.character(ch).copy(modelOverride = "or|anthropic/claude-opus-5.5").also { dao.save(it) }
            session.open(c.id)
            val vm = chatViewModel()
            assertNull(vm.state.value.conversation)
            assertEquals(ConversationType.MAIN, vm.state.value.ownerType)
            assertNull(vm.state.value.model)

            vm.updateDraft("Привіт")
            vm.send()
            val seenAssistantIds = java.util.concurrent.CopyOnWriteArraySet<String>()
            var maxAssistantRows = 0
            vm.viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                vm.state.collect { s ->
                    val assistants = s.messages.filter { it.role == "assistant" }
                    maxAssistantRows = maxOf(maxAssistantRows, assistants.size)
                    assistants.forEach { seenAssistantIds += it.id }
                }
            }
            withTimeout(5_000) { while (vm.state.value.messages.none { it.role == "assistant" }) delay(5) }
            val pendingId = vm.state.value.messages.last { it.role == "assistant" }.id
            releaseReply.countDown()
            withTimeout(10_000) { while (dao.history(c.id).none { it.role == "assistant" && it.status == "Completed" }) delay(10) }
            val savedAssistant = dao.history(c.id).single { it.role == "assistant" }
            assertEquals("final reply uses the cold-start pending id", pendingId, savedAssistant.id)
            assertEquals("single stable assistant id across all state emissions", setOf(savedAssistant.id), seenAssistantIds)
            assertEquals("never two assistant rows", 1, maxAssistantRows)
        } finally {
            releaseReply.countDown()
        }
    }

    @Test fun mainChatColdStartTextMessageDoesNotShowCharacterWritingRow() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val releaseReply = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = {
            releaseReply.await(5, java.util.concurrent.TimeUnit.SECONDS)
            TestServer.sse(Fixtures.chunk("Привіт!"), Fixtures.finish(), "[DONE]")
        }
        try {
            session.awaitRestored()
            val c = Conversation.main().also { dao.save(it) }
            session.open(c.id)
            val vm = chatViewModel()
            assertNull(vm.state.value.conversation)
            assertEquals(ConversationType.MAIN, vm.state.value.ownerType)
            assertNull(vm.state.value.model)

            vm.updateDraft("Привіт")
            vm.send()
            val seenAssistantIds = java.util.concurrent.CopyOnWriteArraySet<String>()
            var maxAssistantRows = 0
            vm.viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                vm.state.collect { s ->
                    val assistants = s.messages.filter { it.role == "assistant" }
                    maxAssistantRows = maxOf(maxAssistantRows, assistants.size)
                    assistants.forEach { seenAssistantIds += it.id }
                }
            }
            withTimeout(5_000) { while (shown(vm, "Привіт") == 0) delay(5) }
            releaseReply.countDown()
            withTimeout(10_000) { while (dao.history(c.id).none { it.role == "assistant" && it.status == "Completed" }) delay(10) }
            val savedAssistant = dao.history(c.id).single { it.role == "assistant" }
            assertEquals("no synthetic character placeholder id ever emitted in main chat", setOf(savedAssistant.id), seenAssistantIds)
            assertEquals("never two assistant rows", 1, maxAssistantRows)
            assertEquals(1, dao.history(c.id).count { it.role == "user" && it.text == "Привіт" })
            assertEquals(1, vm.state.value.messages.count { it.role == "user" && it.text == "Привіт" })
            assertEquals("", vm.draft.value)
        } finally {
            releaseReply.countDown()
        }
    }
}
