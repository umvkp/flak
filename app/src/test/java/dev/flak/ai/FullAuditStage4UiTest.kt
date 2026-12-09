package dev.flak.ai

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.connectors.DriveFile
import dev.flak.ai.domain.connectors.GoogleApiClient
import dev.flak.ai.domain.connectors.GoogleAuth
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.components.LocalNotices
import dev.flak.ai.ui.connectors.DrivePickerKind
import dev.flak.ai.ui.connectors.DrivePickerScreen
import dev.flak.ai.ui.connectors.DrivePickerViewModel
import dev.flak.ai.ui.connectors.PickerState
import dev.flak.ai.ui.images.ImageViewerRoute
import dev.flak.ai.ui.images.ImagesViewModel
import dev.flak.ai.ui.settings.providerPresets
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h923dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FullAuditStage4UiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var drafts: ImageDraftStore
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var imageService: ImageService
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var notices: Notices
    @Inject lateinit var session: Session
    @Inject lateinit var studioRuns: dev.flak.ai.ui.images.StudioGenerations
    @Inject lateinit var visualEngine: VisualEngine
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var creator: ConversationCreator
    @Inject lateinit var googleAuth: GoogleAuth

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val noticeTexts = CopyOnWriteArrayList<String>()
    private val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        noticeScope.launch { notices.events.collect { noticeTexts += it.text } }
        runBlocking { session.awaitRestored() }
    }

    @After
    fun tearDown() {
        noticeScope.cancel()
    }

    private fun waitUntilLooper(
        timeoutMs: Long = 5_000,
        detail: () -> String = { "" },
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition timed out after ${timeoutMs}ms: ${detail()}", condition())
    }

    private fun fakeJpegBytes(): ByteArray =
        byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00, 0x01,
        )

    @Test
    fun drivePickerLoadsPageHasMoreAndShowsLocalizedHint() {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(
                MockResponse().setBody(
                    """{"nextPageToken":"next-2","files":[{"id":"f1","name":"Quarterly.csv","mimeType":"text/csv"}]}"""
                )
            )
            server.enqueue(
                MockResponse().setBody(
                    """{"files":[{"id":"f2","name":"Filtered.csv","mimeType":"text/csv"}]}"""
                )
            )
            val base = "http://127.0.0.1:${server.port}"
            val api = GoogleApiClient(
                OkHttpClient(),
                { "test-token" },
                "$base/v4/spreadsheets",
                "$base/v1/documents",
                "$base/drive/v3/files",
            )
            val vm = DrivePickerViewModel(api, googleAuth)
            vm.load(DrivePickerKind.Drive)
            waitUntilLooper { vm.state.value is PickerState.Loaded }

            assertEquals(PickerState.Loaded(hasMore = true), vm.state.value)
            assertEquals(listOf("f1"), vm.files.value.map { it.id })
            val firstReq = server.takeRequest()
            assertTrue("Expected nextPageToken field in query: ${firstReq.path}", firstReq.path!!.contains("nextPageToken"))

            var screenState by mutableStateOf<PickerState>(PickerState.Loaded(hasMore = true))
            var screenFiles by mutableStateOf(listOf(DriveFile("f1", "Quarterly.csv", "text/csv", null, 0L, null)))
            compose.setContent {
                FlakTheme {
                    DrivePickerScreen(
                        kind = DrivePickerKind.Drive,
                        state = screenState,
                        files = screenFiles,
                        query = "",
                        onBack = {},
                        onQueryChange = {},
                        onSubmit = {},
                        onPick = {},
                    )
                }
            }
            compose.onNodeWithTag("drive-picker-more-hint").assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.connectors_picker_more_hint)).assertIsDisplayed()

            vm.setQuery("Filtered")
            vm.search(DrivePickerKind.Drive)
            waitUntilLooper { vm.files.value.map { it.id } == listOf("f2") }
            assertEquals(PickerState.Loaded(hasMore = false), vm.state.value)

            compose.runOnIdle {
                screenFiles = vm.files.value
                screenState = vm.state.value
            }
            assertTrue(compose.onAllNodesWithTag("drive-picker-more-hint").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun drivePickerSearchCancelsInFlightRequestSoStaleResponseOrErrorDoesNotOverwrite() {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val slowEntered = CountDownLatch(1)
            val allowSlowToFinish = CountDownLatch(1)
            val observedPaths = CopyOnWriteArrayList<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    observedPaths += path
                    return if (path.contains("slow")) {
                        slowEntered.countDown()
                        allowSlowToFinish.await(3, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(500).setBody("""{"error":"stale"}""")
                    } else {
                        MockResponse().setBody("""{"files":[{"id":"fast-1","name":"FastDoc","mimeType":"text/plain"}]}""")
                    }
                }
            }
            val base = "http://127.0.0.1:${server.port}"
            val api = GoogleApiClient(
                OkHttpClient(),
                { "test-token" },
                "$base/v4/spreadsheets",
                "$base/v1/documents",
                "$base/drive/v3/files",
            )
            val vm = DrivePickerViewModel(api, googleAuth)

            vm.setQuery("slow")
            vm.search(DrivePickerKind.Drive)
            assertTrue(slowEntered.await(3, TimeUnit.SECONDS))

            vm.setQuery("fast")
            vm.search(DrivePickerKind.Drive)
            waitUntilLooper(
                detail = { "state=${vm.state.value}, files=${vm.files.value.map { it.id }}, paths=$observedPaths" },
            ) {
                vm.state.value == PickerState.Loaded(hasMore = false) && vm.files.value.any { it.id == "fast-1" }
            }

            allowSlowToFinish.countDown()
            Thread.sleep(150)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(PickerState.Loaded(hasMore = false), vm.state.value)
            assertEquals(listOf("fast-1"), vm.files.value.map { it.id })
        }
    }

    @Test
    fun imagesViewModelUsePathInChatSniffsMimeOffMainAndSelectsReferent() {
        runBlocking {
            val c = Conversation(id = "conv-stage4-mime-${uid()}", title = "Images Stage 4")
            dao.save(c)
            session.open(c.id)

            // Intentionally use .bin extension so only byte sniffing produces image/jpeg.
            val file = File(app.filesDir, "media/${uid()}-sniff.bin").apply {
                parentFile?.mkdirs()
                writeBytes(fakeJpegBytes())
            }
            val image = GeneratedImage(path = file.absolutePath, prompt = "portrait", model = "test-image", metadata = "{}", created = 1L)
            dao.save(image)
            val ask = Message(conversationId = c.id, role = "user", text = "draw", created = 1L)
            val answer = Message(
                conversationId = c.id,
                role = "assistant",
                images = JSONArray().put("image/jpeg|${file.absolutePath}").toString(),
                status = "Completed",
                created = 2L,
            )
            dao.save(ask)
            dao.save(answer)
            visual.save(
                VisualSnapshot(
                    conversationId = c.id,
                    messageId = answer.id,
                    requestMessageId = ask.id,
                    intent = "GENERATE_IMAGE",
                    subject = "portrait",
                    context = JSONObject().put("subject", "portrait").toString(),
                    images = JSONArray().put(image.id).toString(),
                    created = 1L,
                )
            )

            val imagesVm = ImagesViewModel(dao, drafts, models, imageService, prefs, notices, session, visualEngine, app, creator, studioRuns)
            val expectedNotice = AppLanguageSettings.text(app, R.string.images_active_for_edits)
            noticeTexts.clear()
            imagesVm.usePathInChat(file.absolutePath, declaredMime = null)

            waitUntilLooper(
                detail = { "active=${runBlocking { visual.state(c.id)?.activeImage }}, notices=$noticeTexts, expected=$expectedNotice" },
            ) {
                runBlocking { visual.state(c.id)?.activeImage == "image/jpeg|${file.absolutePath}" } &&
                    noticeTexts.contains(expectedNotice)
            }
            assertTrue(noticeTexts.contains(expectedNotice))
        }
    }

    @Test
    fun imageViewerRouteSurvivesShrinkingConversationImageListWithoutIndexCrash() {
        val c = Conversation(id = "conv-stage4-shrink-${uid()}", title = "Shrink Viewer")
        val f1 = File(app.filesDir, "media/${uid()}-one.jpg").apply { parentFile?.mkdirs(); writeBytes(fakeJpegBytes()) }
        val f2 = File(app.filesDir, "media/${uid()}-two.jpg").apply { parentFile?.mkdirs(); writeBytes(fakeJpegBytes()) }
        val m1 = Message(conversationId = c.id, role = "assistant", images = JSONArray().put("image/jpeg|${f1.absolutePath}").toString(), status = "Completed", created = 1L)
        val m2 = Message(conversationId = c.id, role = "assistant", images = JSONArray().put("image/jpeg|${f2.absolutePath}").toString(), status = "Completed", created = 2L)
        runBlocking {
            dao.save(c)
            dao.save(m1)
            dao.save(m2)
        }

        val imagesVm = ImagesViewModel(dao, drafts, models, imageService, prefs, notices, session, visualEngine, app, creator, studioRuns)
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalNotices provides notices) {
                    ImageViewerRoute(path = f2.absolutePath, conversationId = c.id, onBack = {}, vm = imagesVm)
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("viewer-pager").fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { dao.delete(m2) }
        waitUntilLooper { true }
        compose.waitForIdle()
        compose.onNodeWithTag("viewer-pager").assertIsDisplayed()
    }

    @Test
    fun providerPresetsKeysCombineNameAndBaseUrlWithZeroDuplicates() {
        val keys = providerPresets.map { "${it.name}|${it.baseUrl}" }
        assertEquals(providerPresets.size, keys.distinct().size)
        assertTrue(keys.contains("OpenAI-compatible|https://"))
        assertTrue(keys.contains("Custom Provider|https://"))
    }
}
