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
 * VOICE-01 (the user, 2026-10-24: «голосові повідомлення: запис у композиторі, надсилання моделі, що чує аудіо, або розпізнавання в
 * текст»). A voice message is the user's turn with its recording and its words as the speech recognizer heard them: a model that
 * hears audio gets the recording, any other gets the words with FlaK's note that they were spoken; with neither, nothing is sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk")
class VoiceRecordingTest {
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
    private val gemini = "or|google/gemini-3.8-flash"
    @Volatile private var heard: String? = "Привіт, як минув твій день?"

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Чую."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        VoiceTranscription.transcriber = { _, _ -> heard }
        noticeScope.launch { notices.events.collect { posted += it.text } }
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            session.awaitRestored()
            chat = Conversation(title = "Голос").also { dao.save(it) }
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
        val pcm = File(app.cacheDir, "voice-test-${System.nanoTime()}.pcm").apply { writeBytes(ByteArray(VoiceFormat.BYTES_PER_SECOND) { (it % 97).toByte() }) }
        val wav = File(app.filesDir, "media/voice-test-${System.nanoTime()}.wav")
        VoiceFormat.writeWav(pcm, wav)
        return VoiceRecording(wav, pcm, VoiceFormat.durationMs(pcm))
    }

    private fun chatRequests() = TestServer.requests.filter { it.path!!.endsWith("/chat/completions") }

    private fun lastUserContent(): Any {
        val messages = JSONObject(chatRequests().last().body.readUtf8()).getJSONArray("messages")
        return messages.getJSONObject(messages.length() - 1).get("content")
    }

    @Test
    fun aRecordingIsAPlayableWavOfItsLength() {
        val r = recording()
        val bytes = r.wav.readBytes()
        assertTrue(dev.flak.ai.domain.character.VoicePayload.wav(bytes))
        assertEquals(1000L, dev.flak.ai.domain.character.VoicePayload.wavDurationMs(bytes))
        assertEquals(1000L, r.durationMs)
        assertEquals(44 + VoiceFormat.BYTES_PER_SECOND, bytes.size)
    }

    @Test
    fun aModelThatHearsAudioGetsTheRecording() = runBlocking {
        prefs.set(ModelSlot.TEXT.key, gemini)
        withTimeout(5_000) { while (vm.state.value.model?.ref != gemini) delay(20) }
        assertTrue(vm.state.value.model!!.info.capabilities.audio)
        val r = recording()
        val wav = r.wav.readBytes()
        withTimeout(20_000) { vm.sendVoice(r).join() }
        withTimeout(20_000) { while (chatRequests().isEmpty() || chat.id in engine.active.value) delay(20) }
        val parts = lastUserContent() as JSONArray
        val audio = (0 until parts.length()).map { parts.getJSONObject(it) }.single { it.getString("type") == "input_audio" }.getJSONObject("input_audio")
        assertEquals("wav", audio.getString("format"))
        assertEquals(android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP), audio.getString("data"))
        val text = (0 until parts.length()).map { parts.getJSONObject(it) }.single { it.getString("type") == "text" }.getString("text")
        assertEquals("the recording is the message, not its words again", dev.flak.ai.domain.context.VOICE_HEARD_NOTE, text)
        val user = dao.history(chat.id).single { it.role == "user" }
        assertEquals("its words are kept for the history", "Привіт, як минув твій день?", user.text)
        assertEquals(r.wav.absolutePath, dev.flak.ai.domain.voice.userVoice(user.audio)!!.first)
        assertTrue("the recording stays", r.wav.isFile)
        assertFalse("the recognizer's copy goes", r.pcm.exists())
    }

    @Test
    fun aModelThatDoesNotHearAudioGetsTheWordsAsSpoken() = runBlocking {
        withTimeout(5_000) { while (vm.state.value.model == null) delay(20) }
        assertFalse("Claude Opus 5.5 in the fixture hears no audio", vm.state.value.model!!.info.capabilities.audio)
        withTimeout(20_000) { vm.sendVoice(recording()).join() }
        withTimeout(20_000) { while (chatRequests().isEmpty() || chat.id in engine.active.value) delay(20) }
        val content = lastUserContent()
        assertTrue("words only, no audio part: $content", content is String)
        assertEquals("Привіт, як минув твій день?\n" + dev.flak.ai.domain.context.VOICE_TRANSCRIPT_NOTE, content)
    }

    @Test
    fun withNoWordsAndNoModelToHearItNothingIsSent() = runBlocking {
        withTimeout(5_000) { while (vm.state.value.model == null) delay(20) }
        heard = null
        val r = recording()
        posted.clear()
        withTimeout(20_000) { vm.sendVoice(r).join() }
        withTimeoutOrNull(5_000) { while (posted.none { "не чує аудіо" in it }) delay(20) }
        assertTrue("the user is told which model cannot hear it: $posted", posted.any { "не чує аудіо" in it })
        delay(300)
        assertTrue(chatRequests().isEmpty())
        assertTrue("no turn is saved", dao.history(chat.id).isEmpty())
        assertFalse("nothing is left behind", r.wav.exists() || r.pcm.exists())
    }

    @Test
    fun theComposerIsItsRecordingRowWhileItRecords() {
        var cancelled = 0; var sent = 0; var started = 0
        var ms by androidx.compose.runtime.mutableStateOf<Long?>(null)
        val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {},
            onRecordStart = { started++; ms = 0L }, onRecordCancel = { cancelled++; ms = null }, onRecordSend = { sent++; ms = null })
        compose.setContent { FlakTheme { Composer(ChatUiState(), "", 0, actions, recordingMs = ms) } }
        compose.onNodeWithTag("composer-voice").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(1, started)
        ms = 12_000
        compose.waitForIdle()
        compose.onNodeWithTag("voice-recording").assertExists()
        compose.onNodeWithText("0:12").assertExists()
        compose.onNodeWithTag("voice-record-send").performClick()
        assertEquals(1, sent)
        compose.onNodeWithTag("voice-recording").assertDoesNotExist()
        compose.onNodeWithTag("composer-voice").performClick()
        compose.waitForIdle()
        assertEquals("without dictation a tap records too", 2, started)
        compose.onNodeWithTag("voice-record-cancel").performClick()
        assertEquals(1, cancelled)
    }

    /** CVM-07 (audit 9.5.0): a recording that cannot be written stops and says so; it threw on its own thread and ended FlaK. */
    @Test fun aRecordingThatCannotBeWrittenStopsWithoutThrowing() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = context.cacheDir
        val thrown = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> thrown.set(e) }
        assertTrue(cache.setWritable(false))
        try {
            val recorder = dev.flak.ai.domain.voice.VoiceRecorder(context)
            assertTrue("the microphone opens", recorder.start())
            runBlocking { withTimeout(5_000) { while (recorder.recording) delay(20) } }
            assertTrue("it says it failed", recorder.failed)
            assertNull("and nothing was thrown", thrown.get())
            recorder.cancel()
        } finally {
            cache.setWritable(true)
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }
}
