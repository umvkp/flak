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
import dev.flak.ai.network.VideoInput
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
 * VIDEO-01 (the user, 2026-10-22: a video could not be picked or sent in a chat or to a character). A video the user picks is
 * recognised by its bytes, kept as a file of its own, and reaches a model that reads video as a `video_url` part; a model that
 * does not read video gets nothing in its place and the user is told which model it is.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk")
class VideoAttachmentTest {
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

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val inbox by lazy { File(app.cacheDir, "picked-video").apply { mkdirs() } }
    private val media get() = File(app.filesDir, "media")
    private val posted = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var chat: Conversation
    private lateinit var vm: ChatViewModel
    private val gemini = "or|google/gemini-video-test"

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Бачу відео."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        noticeScope.launch { notices.events.collect { posted += it.text } }
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            // A model whose catalog entry lists video among its input modalities, as Gemini's does on OpenRouter.
            val raw = JSONObject(Fixtures.openRouterModels().first { it.getString("id") == "deepseek/deepseek-v4.1-flash" }.toString())
                .put("id", "google/gemini-video-test").put("name", "Google: Gemini (video test)")
                .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text", "image", "video"))).put("output_modalities", JSONArray(listOf("text"))))
            dao.saveModels(listOf(ModelEntity("or", "google/gemini-video-test", "Google: Gemini (video test)", raw.toString(), false)))
            session.awaitRestored()
            chat = Conversation(title = "Відео").also { dao.save(it) }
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

    /** The first bytes of an MP4 (`ftyp` box, brand `isom`) and some payload. */
    private fun mp4(payload: Int = 4096): ByteArray =
        byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()) +
            ByteArray(payload) { (it % 251).toByte() }

    private fun attach(file: File) = runBlocking { withTimeout(30_000) { vm.attach(Uri.fromFile(file)).join() } }

    /** CVM-18 (audit 9.5.0): the camera's own file stayed beside FlaK's copy, also after a temporary chat was closed. */
    @Test fun whatTheCameraTookIsKeptOnce() {
        val taken = File(app.cacheDir, "camera/shot.mp4").apply { parentFile!!.mkdirs(); writeBytes(mp4()) }
        val chosen = File(app.cacheDir, "chosen.mp4").apply { writeBytes(mp4()) }
        attach(taken)
        attach(chosen)
        assertEquals(2, draft().size)
        assertFalse("the camera's file is gone, the attachment is the copy", taken.exists())
        assertTrue("a file the user chose is never deleted", chosen.exists())
    }

    private fun draft(): List<JSONObject> = runBlocking {
        JSONArray(dao.conversation(chat.id)!!.draftAttachments.ifBlank { "[]" }).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    }

    private fun chatRequests() = TestServer.requests.filter { it.path!!.endsWith("/chat/completions") }

    @Test
    fun aVideoIsKnownByItsBytesNotByAnImageBrandOrAName() {
        assertEquals("video/mp4", VideoInput.sniff(mp4().copyOf(16)))
        val mov = mp4().copyOf(16).also { "qt  ".toByteArray().copyInto(it, 8) }
        assertEquals("video/quicktime", VideoInput.sniff(mov))
        assertEquals("video/webm", VideoInput.sniff(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(12)))
        val heic = mp4().copyOf(16).also { "heic".toByteArray().copyInto(it, 8) }
        assertNull("a HEIC photo shares the box, it is no video", VideoInput.sniff(heic))
        assertNull("an audio-only M4A is no video", VideoInput.sniff(mp4().copyOf(16).also { "M4A ".toByteArray().copyInto(it, 8) }))
        assertNull(VideoInput.sniff(ByteArray(16)))
    }

    @Test
    fun aPickedVideoReachesAModelThatReadsVideoAsAVideoPart() = runBlocking {
        prefs.set(ModelSlot.TEXT.key, gemini)
        withTimeout(5_000) { while (vm.state.value.model?.ref != gemini) delay(20) }
        // A real recording (with the GPS, author and dates a phone writes): «Очищати відео» sends it without them (METADATA.md).
        val bytes = javaClass.getResourceAsStream("/fixtures/metadata/video_gps.mp4")!!.readBytes()
        attach(File(inbox, "кіт.mp4").apply { writeBytes(bytes) })
        val stored = draft().single()
        assertEquals("video/mp4", stored.getString("value").substringBefore('|'))
        assertArrayEquals("kept as the file itself", bytes, File(stored.getString("value").substringAfter('|')).readBytes())
        vm.updateDraft("Що на відео?")
        withTimeout(20_000) { vm.send().join() }
        withTimeout(20_000) { while (chatRequests().isEmpty() || chat.id in engine.active.value) delay(20) }
        val body = JSONObject(chatRequests().last().body.readUtf8())
        val messages = body.getJSONArray("messages")
        val parts = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
        val types = (0 until parts.length()).map { parts.getJSONObject(it).getString("type") }
        assertEquals(listOf("video_url", "text"), types)
        val sent = android.util.Base64.decode(parts.getJSONObject(0).getJSONObject("video_url").getString("url").removePrefix("data:video/mp4;base64,"), android.util.Base64.DEFAULT)
        assertArrayEquals("the whole video, without its metadata", dev.flak.ai.domain.privacy.MetadataSanitizer.cleanBytes(bytes, "кіт.mp4").bytes, sent)
        assertEquals(bytes.size, sent.size)
        assertFalse(String(sent, Charsets.ISO_8859_1).contains("Ivan Petrenko"))
        // The turn keeps it as a video of its own, never among the images the photo pipeline reads.
        val user = dao.history(chat.id).single { it.role == "user" }
        assertEquals("[]", user.images)
        assertEquals(1, JSONObject(user.meta).getJSONArray("videos").length())
        assertTrue("the Library has it as a video", dao.libraryItems().first().any { it.kind == LibraryKind.VIDEO && it.displayName == "кіт.mp4" })
    }

    /**
     * VIDEO-02 (the user's request of 2026-10-22: «Якщо прямої підтримки немає — передбач обробку ключових кадрів, таймкодів … чесно
     * повідомляй про обмеження»): a model that sees images but not video gets six frames evenly through the video with their times
     * and FlaK's note that the sound and what happens between them are not given; never a video part it cannot read.
     */
    @Test
    fun aModelThatSeesImagesButNotVideoGetsItsFramesWithTheirTimes() = runBlocking {
        // The seeded default (Claude Opus 5.5 in the fixture catalog) sees images and lists no video input.
        withTimeout(5_000) { while (vm.state.value.model == null) delay(20) }
        val caps = vm.state.value.model!!.info.capabilities
        assertTrue(caps.vision && !caps.videoInput)
        posted.clear()
        attach(File(inbox, "clip.mp4").apply { writeBytes(mp4()) })
        assertTrue("the user is told it goes as frames: $posted", posted.any { "надішле кілька кадрів" in it })
        val path = draft().single().getString("value").substringAfter('|')
        val source = org.robolectric.shadows.util.DataSource.toDataSource(path)
        org.robolectric.shadows.ShadowMediaMetadataRetriever.addMetadata(source, android.media.MediaMetadataRetriever.METADATA_KEY_DURATION, "30000")
        listOf(2_500L, 7_500L, 12_500L, 17_500L, 22_500L, 27_500L).forEach { ms ->
            org.robolectric.shadows.ShadowMediaMetadataRetriever.addFrame(source, ms * 1000, android.graphics.Bitmap.createBitmap(1280, 720, android.graphics.Bitmap.Config.ARGB_8888))
        }
        vm.updateDraft("Що на відео?")
        withTimeout(20_000) { vm.send().join() }
        withTimeout(20_000) { while (chatRequests().isEmpty() || chat.id in engine.active.value) delay(20) }
        val messages = JSONObject(chatRequests().last().body.readUtf8()).getJSONArray("messages")
        val parts = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
        val types = (0 until parts.length()).map { parts.getJSONObject(it).getString("type") }
        assertEquals("six frames and the words: $types", 6, types.count { it == "image_url" })
        assertFalse("no video part a model cannot read", "video_url" in types)
        val text = (0 until parts.length()).map { parts.getJSONObject(it) }.first { it.getString("type") == "text" }.getString("text")
        assertTrue(text, text.startsWith("Що на відео?"))
        assertTrue(text, text.contains("given as 6 frames taken at 0:02, 0:07, 0:12, 0:17, 0:22, 0:27"))
        assertTrue(text, text.contains("Its sound and what happens between the frames are not given"))
        val frame = (0 until parts.length()).map { parts.getJSONObject(it) }.first { it.getString("type") == "image_url" }.getJSONObject("image_url").getString("url")
        assertTrue("a small JPEG frame", frame.startsWith("data:image/jpeg;base64,"))
    }

    /** VIDEO-01 still: a model that sees neither video nor images is named and nothing is sent. */
    @Test
    fun aModelThatSeesNeitherVideoNorImagesIsNamedAndNothingIsSent() = runBlocking {
        val textOnly = "or|text/only-test"
        val raw = JSONObject(Fixtures.openRouterModels().first { it.getString("id") == "deepseek/deepseek-v4.1-flash" }.toString())
            .put("id", "text/only-test").put("name", "Text only")
            .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text"))).put("output_modalities", JSONArray(listOf("text"))))
        dao.saveModels(listOf(ModelEntity("or", "text/only-test", "Text only", raw.toString(), false)))
        prefs.set(ModelSlot.TEXT.key, textOnly)
        withTimeout(5_000) { while (vm.state.value.model?.ref != textOnly) delay(20) }
        assertFalse(vm.state.value.model!!.info.capabilities.vision)
        attach(File(inbox, "clip.mp4").apply { writeBytes(mp4()) })
        posted.clear()
        vm.updateDraft("Що на відео?")
        withTimeout(20_000) { vm.send().join() }
        withTimeoutOrNull(5_000) { while (posted.none { "не читає відео" in it }) delay(20) }
        assertTrue("the user is told which model cannot read it: $posted", posted.any { "не читає відео" in it })
        delay(300)
        assertTrue("nothing went to the model: ${chatRequests().size}", chatRequests().isEmpty())
    }

    @Test
    fun aVideoOverWhatAModelReadsIsRefusedWithoutAStrayFile() {
        val before = media.listFiles()?.map { it.name }?.toSet().orEmpty()
        val big = File(inbox, "long.mp4")
        big.outputStream().use { out -> out.write(mp4(0)); val chunk = ByteArray(1024 * 1024); repeat(21) { out.write(chunk) } }
        try {
            posted.clear()
            attach(big)
            runBlocking { withTimeoutOrNull(5_000) { while (posted.none { "20 МБ" in it }) delay(20) } }
            assertTrue("the limit is in the notice: $posted", posted.any { "20 МБ" in it })
            assertTrue("nothing attached", draft().isEmpty())
            assertEquals("no stray file in media", before, media.listFiles()?.map { it.name }?.toSet().orEmpty())
        } finally { big.delete() }
    }
}
