package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
 * `/clear` shows its divider only after the command has left the field. The draft used to be
 * cleared after the slower clean-up (visual state, four summary preferences), so text typed once the
 * divider was on screen was wiped (`AppUiTest.clearCommandResetsTheChatContextWithoutSendingIt`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ClearCommandDraftTest {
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

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun theDraftIsEmptyBeforeTheDividerAppears() = runBlocking {
        val chat = Conversation().also { dao.save(it) }
        dao.save(Message(conversationId = chat.id, role = "user", text = "старе", created = 1_000))
        dao.save(Message(conversationId = chat.id, role = "assistant", text = "стара відповідь", status = "Completed", created = 2_000))
        session.open(chat.id)
        val vm = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))
        val draftAtDivider = kotlinx.coroutines.CompletableDeferred<String>()
        val watch = launch(Dispatchers.Unconfined) {
            dao.messages(chat.id).first { list -> list.any { it.role == Message.CONTEXT_RESET } }
            draftAtDivider.complete(vm.draft.value)
        }
        vm.updateDraft("/clear")
        withTimeout(10_000) { vm.send().join() }
        assertEquals("the field is empty by the time the divider is shown", "", withTimeout(10_000) { draftAtDivider.await() })
        watch.cancel()
        assertTrue("nothing was sent to a model", TestServer.requests.isEmpty())
        // Text typed right after the divider stays.
        vm.updateDraft("Нове питання")
        assertEquals("Нове питання", vm.draft.value)
        assertEquals("", dao.conversation(chat.id)!!.draft)
    }

    /**
     * CHAT-01 (the user, 2026-10-22: «чи не губиться текст у полі введення під час … перемикання чатів»). The draft is written
     * 300 ms after the last key; a switch to another chat within them dropped that write, and the chat kept an older draft or none.
     * What was typed in a chat is that chat's draft the moment the user leaves it.
     */
    @Test
    fun whatWasTypedStaysWithItsChatWhenTheUserSwitchesAtOnce() = runBlocking {
        val first = Conversation(title = "Перший").also { dao.save(it) }
        val second = Conversation(title = "Другий").also { dao.save(it) }
        session.open(first.id)
        val vm = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))
        withTimeout(10_000) { while (vm.draft.value != "" || dao.conversation(first.id) == null) kotlinx.coroutines.delay(10) }
        vm.updateDraft("Купити молоко і хліб")
        session.open(second.id)
        withTimeout(10_000) { while (dao.conversation(first.id)!!.draft != "Купити молоко і хліб") kotlinx.coroutines.delay(20) }
        // The second chat's own (empty) draft is shown.
        withTimeout(10_000) { while (vm.draft.value != "") kotlinx.coroutines.delay(20) }
        assertEquals("nothing of the first chat went to the second", "", dao.conversation(second.id)!!.draft)
        session.open(first.id)
        withTimeout(10_000) { while (vm.draft.value != "Купити молоко і хліб") kotlinx.coroutines.delay(20) }
    }
}
