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
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression test for the `ShellViewModel.newChatNow()` race fixed alongside f48d6c5: the new
 * conversation used to be created and `session.open(c.id)` called INSIDE a fire-and-forget
 * `viewModelScope.launch`, while the UI navigates to the chat screen synchronously right after —
 * so for however long the character lookup took to suspend off the calling thread,
 * `session.current` still named whichever conversation was open before. A message sent in that
 * window would have been saved by `ChatViewModel.ensureConversation()` into that STALE conversation
 * instead of the new one actually loading. Fixed by clearing `session.open(null)` synchronously
 * before the suspending lookup, so the old conversation is never the "current" one — and so never
 * reachable by `ensureConversation()` — from the instant `newChat()` is called.
 *
 * A hand-written `DelayedCharacterDao` widens the real suspend point (the same
 * `characters.character(id)` lookup `newChatNow()` performs) into a reliable window, so this test
 * does not depend on incidental Room/Robolectric timing to reproduce the race.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ShellNewChatRaceTest {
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

    @Test fun toolbarNewChatKeepsTheCurrentOwner() {
        val character = Character(id = "character2", name = "Character 2", textModel = "video-provider|text-model")
        val old = Conversation.character(character)
        assertEquals(ShellViewModel.Target.Character(character.id), newChatTarget(old))
        assertEquals(ShellViewModel.Target.Main, newChatTarget(Conversation.main()))
        assertEquals(ShellViewModel.Target.Main, newChatTarget(null))
        assertEquals(ShellViewModel.Target.Unavailable, newChatTarget(old.copy(ownerId = null)))
    }

    @Test
    fun aMessageSentWhileTheNewCharactersConversationIsStillLoadingNeverLandsInTheStaleOldConversation() = runBlocking {
        Fixtures.seedProvider(dao, prefs)

        characters.save(Character(id = "A", name = "A", memoryMode = "OFF"))
        val convA = Conversation.character(characters.character("A")!!).also { dao.save(it) }
        dao.save(Message(conversationId = convA.id, role = "assistant", text = "A's own earlier line"))
        session.open(convA.id)
        assertEquals("sanity: A is the active conversation before the switch", convA.id, session.current.value)

        characters.save(Character(id = "B", name = "B", memoryMode = "OFF"))
        val shell = track(ShellViewModel(dao, prefs, ThemeRepository(ApplicationProvider.getApplicationContext(), prefs), session, engine, DelayedCharacterDao(characters, delayMs = 300), notices, gate, appInfo, incognitoChats, updates, dev.flak.ai.domain.background.AppVisibility(), ApplicationProvider.getApplicationContext()))
        val chatVm = chatViewModel()

        // The exact real-device sequence: "New Character" → open chat for B, done from the UI
        // synchronously right after (go(Routes.CHAT)), while B's own lookup is still in flight.
        shell.newChat(ShellViewModel.Target.Character("B"))
        assertNotEquals("stale conversation A must stop being 'current' the instant newChat() is called, not after the lookup finishes", convA.id, session.current.value)

        // Every notice the send path posts (it reports failures as notices, not exceptions).
        val posted = java.util.concurrent.CopyOnWriteArrayList<String>()
        val listening = launch(Dispatchers.Unconfined) { notices.events.collect { posted += it.text + " | " + it.details.take(200) } }
        // A message sent RIGHT NOW waits for B's pending owner lookup and must belong to B.
        chatVm.updateDraft("hello during the race")
        val draftAtSend = chatVm.draft.value
        withTimeout(5_000) { chatVm.send().join() }
        val targetAfterSend = session.target()
        assertTrue("A's history must be unchanged while B is still loading", dao.history(convA.id).none { it.text == "hello during the race" })
        // B opens with no model: that send stopped before saving anything, and the text stayed in the composer.
        assertTrue("nothing is saved before a model is chosen", dao.conversations().first().none { c -> dao.history(c.id).any { it.text == "hello during the race" } })
        assertEquals("hello during the race", chatVm.draft.value)

        // Once B's lookup actually completes, session.current must settle on B's own, fresh conversation.
        withTimeout(5_000) { while (session.current.value == null || dao.conversation(session.current.value!!)?.ownerId != "B") delay(20) }
        val convB = dao.conversation(session.current.value!!)!!
        assertEquals("B", convB.ownerId)
        assertNotEquals("B must be a genuinely different conversation than A, never A reused", convA.id, convB.id)
        pickModel(chatVm)
        withTimeout(5_000) { chatVm.send().join() }

        chatVm.updateDraft("hello to B")
        withTimeout(5_000) { chatVm.send().join() }
        assertTrue("B's own conversation must have the message actually meant for B", dao.history(convB.id).any { it.text == "hello to B" })
        assertTrue("A's conversation must never receive a message meant for B", dao.history(convA.id).none { it.text == "hello to B" })
        // Where the race-window message went, for a failure report: chat id, type, owner (or nowhere).
        val where = dao.conversations().first().filter { c -> dao.history(c.id).any { it.text == "hello during the race" } }
            .joinToString { "${it.id.take(8)}:${it.type}:${it.ownerId}" }.ifBlank { "nowhere" }
        listening.cancel()
        assertTrue("the race-window message must land in B (${convB.id.take(8)}), not a new global chat; it is in: $where; " +
            "draft at send: «$draftAtSend»; target after send: $targetAfterSend; notices: $posted",
            dao.history(convB.id).any { it.text == "hello during the race" })
    }

    /**
     * The message was lost before Send: the composer's draft loader ran when the character's chat
     * appeared (or, in a slow start, when it first saw the new-chat selection) and replaced the
     * text typed since «Новий чат» with the new chat's empty saved draft. Send then found a blank
     * draft and did nothing — the race message was «nowhere» (CI 30, 33).
     */
    @Test fun textTypedWhileTheCharactersChatOpensStaysInTheComposerAndIsSent() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        characters.save(Character(id = "B", name = "B", memoryMode = "OFF"))
        val shell = track(ShellViewModel(dao, prefs, ThemeRepository(ApplicationProvider.getApplicationContext(), prefs), session, engine, DelayedCharacterDao(characters, delayMs = 300), notices, gate, appInfo, incognitoChats, updates, dev.flak.ai.domain.background.AppVisibility(), ApplicationProvider.getApplicationContext()))
        val chatVm = chatViewModel()
        shell.newChat(ShellViewModel.Target.Character("B"))
        chatVm.updateDraft("typed while B opens")
        withTimeout(5_000) { while (session.current.value == null) delay(20) }
        val convB = session.current.value!!
        delay(300) // the loader's Room read of B's (empty) draft
        assertEquals("text typed after «Новий чат» belongs to the chat that opens", "typed while B opens", chatVm.draft.value)
        pickModel(chatVm)
        withTimeout(5_000) { chatVm.send().join() }
        assertTrue(dao.history(convB).any { it.text == "typed while B opens" })
    }

    /** A character's temporary chat: the chat left behind stayed current during the lookup, so a
     * message sent then went into it. */
    @Test fun aMessageSentWhileTheCharactersTemporaryChatOpensGoesIntoIt() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val old = Conversation.main().also { dao.save(it) }
        session.open(old.id)
        characters.save(Character(id = "B", name = "B", memoryMode = "OFF"))
        val shell = track(ShellViewModel(dao, prefs, ThemeRepository(ApplicationProvider.getApplicationContext(), prefs), session, engine, DelayedCharacterDao(characters, delayMs = 300), notices, gate, appInfo, incognitoChats, updates, dev.flak.ai.domain.background.AppVisibility(), ApplicationProvider.getApplicationContext()))
        val chatVm = chatViewModel()
        shell.newIncognito(ShellViewModel.Target.Character("B"))
        chatVm.updateDraft("for B's temporary chat")
        withTimeout(5_000) { chatVm.send().join() }
        assertTrue("the chat left behind gets nothing", dao.history(old.id).isEmpty())
        // The temporary chat opens with no model: the text waits in the composer until one is chosen.
        withTimeout(5_000) { while (session.current.value?.let { dao.conversation(it)?.ownerId } != "B") delay(20) }
        assertEquals("for B's temporary chat", chatVm.draft.value)
        pickModel(chatVm)
        withTimeout(5_000) { chatVm.send().join() }
        assertTrue("the chat left behind gets nothing", dao.history(old.id).isEmpty())
        val temp = dao.conversation(session.current.value!!)!!
        assertEquals("B", temp.ownerId)
        assertTrue(temp.incognito)
        assertEquals(temp.id, session.incognito.value)
        assertTrue(dao.history(temp.id).any { it.text == "for B's temporary chat" })
    }

    /** The other side: an explicit switch to another chat still shows that chat's own draft. */
    @Test fun switchingChatsStillLoadsTheOpenedChatsDraft() = runBlocking {
        session.awaitRestored()
        val a = Conversation.main().also { dao.save(it) }
        val b = Conversation.main().copy(draft = "B's saved draft").also { dao.save(it) }
        session.open(a.id)
        val vm = chatViewModel()
        vm.updateDraft("typed in A")
        session.open(b.id)
        withTimeout(5_000) { while (vm.draft.value != "B's saved draft") delay(20) }
    }

    @Test fun deletedCharacterCannotTurnThePendingChatIntoAGlobalOne() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val shell = track(ShellViewModel(dao, prefs, ThemeRepository(ApplicationProvider.getApplicationContext(), prefs),
            session, engine, characters, notices, gate, appInfo, incognitoChats, updates,
            dev.flak.ai.domain.background.AppVisibility(), ApplicationProvider.getApplicationContext()))
        shell.newChat(ShellViewModel.Target.Character("deleted-character"))
        withTimeout(5_000) { while (session.target() != Session.Target.Unavailable) delay(20) }
        val before = dao.conversations().first().map { it.id }.toSet()
        val vm = chatViewModel()
        vm.draft.value = "do not send globally"
        withTimeout(5_000) { vm.send().join() }
        assertEquals(before, dao.conversations().first().map { it.id }.toSet())
        assertNull(session.current.value)
    }

    @Test fun delayedDraftSaveCannotWriteIntoANewlySelectedChat() = runBlocking {
        val a = Conversation.main().also { dao.save(it) }
        val b = Conversation.main().also { dao.save(it) }
        session.open(a.id)
        val vm = chatViewModel()
        vm.updateDraft("draft for A")
        session.open(b.id)
        delay(400)
        assertEquals("", dao.conversation(b.id)?.draft)
    }

    /**
     * Concurrency audit: rename wrote the whole row from the copy captured when its dialog opened, so
     * the memory-extraction cursor and the draft written since came back old. Pin and chat settings
     * had the same read-then-write-whole-row shape. Each now writes its own column only.
     */
    @Test
    fun renamePinAndSettingsNeverUndoWhatWasWrittenMeanwhile() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val c = Conversation(title = "Стара назва").also { dao.save(it) }
        val stale = dao.conversation(c.id)!!
        dao.memoryConfig(c.id, "{\"lastExtraction\":7}")
        dao.draftAttachments(c.id, "[{\"name\":\"a.png\"}]")
        val shell = track(ShellViewModel(dao, prefs, ThemeRepository(ApplicationProvider.getApplicationContext(), prefs), session, engine, characters, notices, gate, appInfo, incognitoChats, updates, dev.flak.ai.domain.background.AppVisibility(), ApplicationProvider.getApplicationContext()))
        shell.rename(stale, "Нова назва").join()
        shell.togglePin(stale).join()
        session.open(c.id)
        chatViewModel().updateConfig { it.copy(reasoning = "high") }.join()
        val now = dao.conversation(c.id)!!
        assertEquals("Нова назва", now.title)
        assertTrue(now.pinned)
        assertEquals("high", now.config.reasoning)
        assertEquals("the extraction cursor written meanwhile stays", "{\"lastExtraction\":7}", now.memoryConfig)
        assertEquals("the draft written meanwhile stays", "[{\"name\":\"a.png\"}]", now.draftAttachments)
    }
}
