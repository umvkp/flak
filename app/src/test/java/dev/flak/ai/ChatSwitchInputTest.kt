package dev.flak.ai

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ImageService
import androidx.lifecycle.viewModelScope
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.voice.VoiceFormat
import dev.flak.ai.domain.voice.VoiceRecording
import dev.flak.ai.domain.voice.VoiceTranscription
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import dev.flak.ai.ui.chat.ChatUiState
import dev.flak.ai.ui.chat.Composer
import dev.flak.ai.ui.chat.ComposerActions
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
 * What is written or said in one chat never reaches another (audit 9.5.0, CVM-01…03). One view model serves every chat, and the chat was
 * read again after each wait: a line for one character was left in the field of another, and a voice message went to whoever was open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk")
class ChatSwitchInputTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()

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

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val posted = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var chat: Conversation
    private lateinit var vm: ChatViewModel
    private lateinit var other: Conversation
    /** The speech recognizer answers once this is completed. */
    private val recognized = kotlinx.coroutines.CompletableDeferred<Unit>()
    @Volatile private var heard: String? = "Привіт, як минув твій день?"

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Чую."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        VoiceTranscription.transcriber = { _, _ -> recognized.await(); heard }
        noticeScope.launch { notices.events.collect { posted += it.text } }
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            session.awaitRestored()
            chat = Conversation(title = "A").also { dao.save(it) }
            other = Conversation(title = "B").also { dao.save(it) }
            session.open(chat.id)
        }
        vm = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver,
            modelResolver, research, visual, jobDao, deviceActions, continuity, app, speech, ConversationCreator(session, dao))
        vm.viewModelScope.launch { vm.state.collect {} }
    }

    @After
    fun tearDown() {
        noticeScope.cancel()
        vm.viewModelScope.cancel()
        runBlocking {
            withTimeoutOrNull(5_000) { engine.background.first { it == 0 } }
            listOf("textModel", "imageModel", ImageRoutingMode.KEY, "currentConversation").forEach { prefs.set(it, "") }
            session.open(null)
        }
        Dispatchers.resetMain()
    }

    /** A second of 16 kHz sound, kept as the recorder keeps it. */
    private fun recording(): VoiceRecording {
        val pcm = File(app.cacheDir, "switch-test-${System.nanoTime()}.pcm").apply { writeBytes(ByteArray(VoiceFormat.BYTES_PER_SECOND) { (it % 97).toByte() }) }
        val wav = File(app.filesDir, "media/switch-test-${System.nanoTime()}.wav")
        VoiceFormat.writeWav(pcm, wav)
        return VoiceRecording(wav, pcm, VoiceFormat.durationMs(pcm))
    }

    private fun users(c: Conversation) = runBlocking { dao.history(c.id).filter { it.role == "user" }.map { it.text } }

    private suspend fun until(what: String, condition: suspend () -> Boolean) {
        if (withTimeoutOrNull(10_000) { while (!condition()) delay(20); true } == null) fail(what)
    }

    /** The field ignores a draft it has held before as a late echo; a field emptied once while typing took the next chat's empty draft for one. */
    private fun typedTextLeavesWithItsChat(stateField: Boolean) {
        val actions = ComposerActions(vm::updateDraft, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        compose.setContent {
            val draft by vm.draft.collectAsState()
            val generation by vm.draftGeneration.collectAsState()
            FlakTheme { Composer(ChatUiState(), draft, generation, actions, stateField = stateField) }
        }
        val field = compose.onNodeWithContentDescription(app.getString(R.string.chat_message_field))
        field.performClick()
        field.performTextInput("а")
        compose.waitForIdle()
        field.performTextClearance()
        compose.waitForIdle()
        field.performTextInput("Люблю тебе")
        compose.waitForIdle()
        runBlocking { session.open(other.id) }
        compose.waitUntil(10_000) { vm.draft.value.isEmpty() }
        compose.waitForIdle()
        field.assertTextEquals("")
        runBlocking { until("the draft stays in its own chat") { dao.conversation(chat.id)!!.draft == "Люблю тебе" } }
        runBlocking { session.open(chat.id) }
        compose.waitUntil(10_000) { vm.draft.value == "Люблю тебе" }
        compose.waitForIdle()
        field.assertTextEquals("Люблю тебе")
    }

    @Test fun textTypedInOneChatIsNotLeftInTheFieldOfAnother() = typedTextLeavesWithItsChat(stateField = false)

    @Test fun textTypedInOneChatIsNotLeftInTheSmoothFieldOfAnother() = typedTextLeavesWithItsChat(stateField = true)

    @Test fun aVoiceMessageGoesToTheChatItWasRecordedIn() = runBlocking {
        until("the model is there") { vm.state.value.model != null }
        val sending = vm.sendVoice(recording())
        session.open(other.id)
        until("the other chat is open") { vm.state.value.conversation?.id == other.id }
        recognized.complete(Unit)
        withTimeout(20_000) { sending.join() }
        assertEquals(listOf("Привіт, як минув твій день?"), users(chat))
        assertEquals(emptyList<String>(), users(other))
    }

    @Test fun aMessageSentWhileAVoiceIsRecognizedNeverTakesAnotherChatsDraft() = runBlocking {
        until("the model is there") { vm.state.value.model != null }
        dao.draft(other.id, "недописане")
        val voice = vm.sendVoice(recording())
        vm.updateDraft("Вже вийшов")
        val text = vm.send()
        session.open(other.id)
        until("the other chat's draft is shown") { vm.draft.value == "недописане" }
        recognized.complete(Unit)
        withTimeout(20_000) { voice.join(); text.join() }
        assertEquals(setOf("Вже вийшов", "Привіт, як минув твій день?"), users(chat).toSet())
        assertEquals("nothing is sent from the chat the user only opened", emptyList<String>(), users(other))
        assertEquals("недописане", vm.draft.value)
    }

    @Test fun aMessageThatCouldNotBeSentReturnsToItsOwnChat() = runBlocking {
        recognized.complete(Unit)
        // A chat whose model the user still has to choose: Send saves nothing and gives the text back.
        dao.chatConfigAndModel(chat.id, ChatConfig(chooseModel = true).toJson(), "")
        until("the chat asks for a model") { vm.state.value.conversation?.config?.chooseModel == true }
        vm.updateDraft("Тільки для тебе")
        val sending = vm.send()
        session.open(other.id)
        withTimeout(20_000) { sending.join() }
        until("the text is kept in its chat") { dao.conversation(chat.id)!!.draft == "Тільки для тебе" }
        assertEquals("", vm.draft.value)
        assertEquals("", dao.conversation(other.id)!!.draft)
    }

    /** The chat to reopen may be gone (deleted elsewhere, an old session): the message starts a new one, it is never dropped. */
    @Test fun aMessageInAChatThatNoLongerExistsStartsANewOne() = runBlocking {
        recognized.complete(Unit)
        session.open("a chat with no row")
        until("the model is there") { vm.state.value.conversation == null && vm.state.value.model != null }
        vm.updateDraft("Перше повідомлення")
        withTimeout(20_000) { vm.send().join() }
        val made = dao.conversation(session.current.value!!)
        assertNotNull(made)
        assertEquals(listOf("Перше повідомлення"), users(made!!))
    }

    /** CVM-08: the model was asked for after the recording, and what had been said was deleted. */
    @Test fun aChatThatNeedsAModelAsksForItBeforeRecording() = runBlocking {
        recognized.complete(Unit)
        dao.chatConfigAndModel(chat.id, ChatConfig(chooseModel = true).toJson(), "")
        until("the chat asks for a model") { vm.state.value.conversation?.config?.chooseModel == true }
        posted.clear()
        vm.startVoice()
        assertNull("nothing is recorded", vm.recordingMs.value)
        until("the user is asked to choose a model: $posted") { posted.contains(app.getString(R.string.chat_vm_choose_model_first)) }
    }
}
