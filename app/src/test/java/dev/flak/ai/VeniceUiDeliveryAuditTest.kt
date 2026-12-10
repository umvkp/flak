package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Dimension
import coil.size.Size
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.visual.ReplaySnapshot
import dev.flak.ai.domain.visual.RouteRejections
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.ChatViewModel
import dev.flak.ai.ui.chat.GeneratedGrid
import dev.flak.ai.ui.images.ViewerDecode
import dev.flak.ai.ui.images.ZoomableImage
import dev.flak.ai.ui.theme.FlakTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Focused UI & ViewModel delivery audit for Venice-generated photos: original file preservation across
 * chat grid and zoomable viewer, screen-switch / reveal-latency watchdog resilience, double-tap retry
 * deduplication, and Room persistence across ViewModel recreation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h923dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VeniceUiDeliveryAuditTest {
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
    @Inject lateinit var client: ProviderClient
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private class RecordingInterceptor(
        private val gate: CompletableDeferred<Unit>? = null,
    ) : Interceptor {
        val data = CopyOnWriteArrayList<Any>()
        val sizes = CopyOnWriteArrayList<Size>()
        val placeholders = CopyOnWriteArrayList<MemoryCache.Key?>()

        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            data += chain.request.data
            sizes += chain.size
            placeholders += chain.request.placeholderMemoryCacheKey
            gate?.await()
            return SuccessResult(
                ColorDrawable(Color.GRAY),
                chain.request,
                DataSource.DISK,
                memoryCacheKey = MemoryCache.Key("decode-${sizes.size}"),
            )
        }
    }

    private fun pngBytes(width: Int, height: Int, seed: Int = 7): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                bitmap.setPixel(x, y, Color.rgb((x + seed) % 255, (y + seed) % 255, ((x + y) + seed) % 255))
            }
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun writeMediaPng(name: String, width: Int, height: Int): File {
        val mediaDir = File(app.filesDir, "media").apply { mkdirs() }
        return File(mediaDir, name).apply { writeBytes(pngBytes(width, height)) }
    }

    private fun newChatViewModel(): ChatViewModel = ChatViewModel(
        dao,
        prefs,
        models,
        engine,
        session,
        notices,
        images,
        credentials,
        characters,
        memory,
        resolver,
        modelResolver,
        research,
        visual,
        jobDao,
        deviceActions,
        continuity,
        app,
        speech,
        ConversationCreator(session, dao),
    )

    private fun veniceFixtureModels(providerId: String): List<ModelEntity> {
        val data = JSONObject(Fixtures.resource("venice/models_all.json")).getJSONArray("data")
        val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
        return VeniceCatalog.entries(data, now).map { raw ->
            ModelEntity(providerId, raw.getString("id"), raw.getString("name"), raw.toString(), raw.optString("_api") == "images")
        }
    }

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        TestServer.reset()
        RouteRejections.clear()
        client.imagePollDelayMs = 10L
        client.imagePollMaxAttempts = 3
        images.networkRetryDelays = emptyList()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        File(app.filesDir, "media").deleteRecursively()
    }

    @After
    fun tearDown() {
        Coil.reset()
        TestServer.reset()
        runBlocking {
            withTimeoutOrNull(5_000) { engine.background.first { it == 0 } }
            session.open(null)
        }
        Dispatchers.resetMain()
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
        File(app.filesDir, "media").deleteRecursively()
    }

    @Test
    fun generatedGridAndZoomableImagePreserveOriginalFileWithoutRecompression() {
        val file = writeMediaPng("audit-960x1280.png", 960, 1280)
        val originalBytes = file.readBytes()
        val originalLength = file.length()
        val initialBitmap = BitmapFactory.decodeFile(file.absolutePath)!!
        assertEquals(960, initialBitmap.width)
        assertEquals(1280, initialBitmap.height)

        val recorder = RecordingInterceptor()
        Coil.setImageLoader(ImageLoader.Builder(app).components { add(recorder) }.build())

        var showViewer by mutableStateOf(false)
        compose.setContent {
            FlakTheme {
                if (!showViewer) {
                    GeneratedGrid(images = listOf("image/png|${file.absolutePath}"), onOpen = {})
                } else {
                    ZoomableImage(file, "photo", Modifier.fillMaxSize().testTag("viewer"))
                }
            }
        }

        compose.waitUntil(5_000) { recorder.data.isNotEmpty() }
        assertEquals(file, recorder.data.first())
        assertEquals(listOf(file), file.parentFile?.listFiles()?.toList())
        assertEquals(originalLength, file.length())
        assertArrayEquals(originalBytes, file.readBytes())
        val afterGridBitmap = BitmapFactory.decodeFile(file.absolutePath)!!
        assertEquals(960, afterGridBitmap.width)
        assertEquals(1280, afterGridBitmap.height)

        assertNull(ViewerDecode.size(zoomed = false))
        assertEquals(Size(ViewerDecode.MAX_SIDE, ViewerDecode.MAX_SIDE), ViewerDecode.size(zoomed = true))

        // Fullscreen viewer fitted-screen decode and zoom full decode are covered in ImageViewerResolutionTest;
        // verify Grid -> Viewer state flip leaves the saved original untouched on disk.
        showViewer = true
        compose.waitForIdle()

        assertEquals(listOf(file), file.parentFile?.listFiles()?.toList())
        assertEquals(originalLength, file.length())
        assertArrayEquals(originalBytes, file.readBytes())
        val afterViewerBitmap = BitmapFactory.decodeFile(file.absolutePath)!!
        assertEquals(960, afterViewerBitmap.width)
        assertEquals(1280, afterViewerBitmap.height)
    }

    @Test
    fun screenSwitchOrRevealLatencyNeverLeavesCanvasMaskingDeliveredPhoto() {
        val file = writeMediaPng("delivered-reveal.png", 960, 1280)
        val coilGate = CompletableDeferred<Unit>()
        Coil.setImageLoader(ImageLoader.Builder(app).components { add(RecordingInterceptor(gate = coilGate)) }.build())

        try {
            val restorationTester = StateRestorationTester(compose)
            var message by mutableStateOf(
                Message(
                    id = "msg-reveal-1",
                    conversationId = "c-reveal",
                    role = "assistant",
                    text = "",
                    status = GenerationState.Connecting.name,
                    images = "[]",
                    meta = JSONObject().put("mode", "image").toString(),
                    created = 1_000L,
                ),
            )

            restorationTester.setContent {
                FlakTheme {
                    AssistantMessage(
                        item = ChatItem.Assistant(message, emptyList(), true),
                        running = true,
                        onRetry = {},
                        onContinue = {},
                        onBranch = {},
                        onOpenImage = {},
                        onDelete = {},
                    )
                }
            }

            compose.waitForIdle()
            compose.onNodeWithTag("generation-canvas").assertIsDisplayed()

            message = message.copy(
                status = GenerationState.Completed.name,
                images = JSONArray().put("image/png|${file.absolutePath}").toString(),
            )
            restorationTester.emulateSavedInstanceStateRestore()
            compose.waitForIdle()

            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(1_400L)
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(600L)
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()

            assertTrue(
                "generation-canvas must disappear once the safety watchdog unblocks reveal",
                compose.onAllNodesWithTag("generation-canvas").fetchSemanticsNodes().isEmpty(),
            )
            compose.onNodeWithContentDescription(app.getString(R.string.chat_generated_image)).assertIsDisplayed()
        } finally {
            coilGate.complete(Unit)
        }
    }

    @Test
    fun doubleTapRetryPhotoNeverIssuesDuplicateProviderRequests() = runBlocking {
        val defaultPng = pngBytes(16, 24)
        val defaultB64 = Base64.getEncoder().encodeToString(defaultPng)
        val firstRequestStarted = CountDownLatch(1)
        val releaseFirstResponse = CountDownLatch(1)
        val imageHits = AtomicInteger(0)

        TestServer.handler = { r ->
            val path = r.path.orEmpty()
            if (path.contains("/v1/image/generate")) {
                imageHits.incrementAndGet()
                firstRequestStarted.countDown()
                releaseFirstResponse.await(5, TimeUnit.SECONDS)
                MockResponse().setBody(
                    JSONObject()
                        .put("id", "ven-retry-1")
                        .put("images", JSONArray().put(defaultB64))
                        .toString(),
                )
            } else {
                MockResponse().setResponseCode(404)
            }
        }

        val venice = ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
        dao.save(venice)
        credentials.put(venice.id, "venice-secret-key")
        dao.saveModels(veniceFixtureModels(venice.id))

        val chat = Conversation(
            title = "Retry Audit",
            chatConfig = ChatConfig(
                imageModel = "${venice.id}|qwen-image-3",
                imageRoutingMode = ImageRoutingMode.SEPARATE_GENERATOR.name,
            ).toJson(),
        ).also { dao.save(it) }
        session.open(chat.id)

        val user = Message(conversationId = chat.id, role = "user", text = "draw a red fox", created = 1_000L)
        val payload = JSONObject()
            .put("providerId", venice.id)
            .put("modelId", "qwen-image-3")
            .put("prompt", "red fox in studio light")
            .put("parameters", JSONObject().put("aspect_ratio", "3:4").put("resolution", "2K"))
        val replayRequest = JSONObject()
            .put(ReplaySnapshot.DELIVERY, "NOT_SENT")
            .put(ReplaySnapshot.REQUEST_WORDS, user.text)
            .put("providerPayload", payload)
        val failure = JSONObject()
            .put("kind", "ProviderError")
            .put("message", "busy")
            .put("intent", "GENERATE_IMAGE")
            .put("imageProviderId", venice.id)
            .put("imageModel", "qwen-image-3")
            .put("remoteRequestState", "NOT_SENT")
            .put("userMessageId", user.id)
            .put("request", replayRequest)
        val failedCard = Message(
            conversationId = chat.id,
            role = "assistant",
            text = "",
            status = GenerationState.Failed.name,
            created = 2_000L,
            meta = JSONObject().put("mode", "image").put("imageFailure", failure).toString(),
        )
        dao.save(user)
        dao.save(failedCard)

        val vm = newChatViewModel()
        try {
            vm.retryPhoto(failedCard)
            vm.retryPhoto(failedCard)

            assertTrue("first retry HTTP request must start", firstRequestStarted.await(5, TimeUnit.SECONDS))
            vm.retryPhoto(failedCard)
            releaseFirstResponse.countDown()

            withTimeout(10_000) { engine.background.first { it == 0 } }
            withTimeout(10_000) { while (dao.message(failedCard.id)?.status != GenerationState.Completed.name) delay(20) }
            assertEquals(1, imageHits.get())
            assertEquals(1, TestServer.requests.count { it.path.orEmpty().contains("/v1/image/generate") })

            val updated = dao.message(failedCard.id)!!
            assertEquals(GenerationState.Completed.name, updated.status)
            assertEquals(1, JSONArray(updated.images).length())
            assertNull(JSONObject(updated.meta).optJSONObject("imageFailure"))
        } finally {
            releaseFirstResponse.countDown()
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun recreatedViewModelRetainsPersistedPhotoAfterProcessRestart() = runBlocking {
        val file = writeMediaPng("persisted-venice.png", 960, 1280)
        val imageValue = "image/png|${file.absolutePath}"

        val conv = Conversation(title = "Process Restart").also { dao.save(it) }
        val user = Message(conversationId = conv.id, role = "user", text = "portrait", created = 1_000L)
        val assistant = Message(
            conversationId = conv.id,
            role = "assistant",
            text = "",
            status = GenerationState.Completed.name,
            images = JSONArray().put(imageValue).toString(),
            meta = JSONObject()
                .put("mode", "image")
                .put("imageProvider", "Venice")
                .put("imageModel", "qwen-image-3")
                .toString(),
            created = 2_000L,
        )
        dao.save(user)
        dao.save(assistant)
        dao.save(
            GeneratedImage(
                path = file.absolutePath,
                prompt = "portrait in studio light",
                model = "qwen-image-3",
                metadata = JSONObject().put("turnId", assistant.id).toString(),
                providerId = "venice",
                mime = "image/png",
                width = 960,
                height = 1280,
            ),
        )

        session.open(conv.id)
        val recreatedVm = newChatViewModel()
        try {
            val state = withTimeout(5_000) {
                recreatedVm.state.first { s ->
                    s.conversation?.id == conv.id && s.messages.any { it.id == assistant.id }
                }
            }
            val restoredMessage = state.messages.first { it.id == assistant.id }
            assertEquals(GenerationState.Completed.name, restoredMessage.status)
            assertEquals(imageValue, JSONArray(restoredMessage.images).getString(0))
            assertTrue(File(JSONArray(restoredMessage.images).getString(0).substringAfter('|')).isFile)

            val persistedRow = dao.imagesForTurn(assistant.id).single()
            assertEquals(file.absolutePath, persistedRow.path)
            assertEquals("image/png", persistedRow.mime)
            assertEquals(960, persistedRow.width)
            assertEquals(1280, persistedRow.height)
        } finally {
            recreatedVm.viewModelScope.cancel()
        }
    }

    /**
     * A job the provider accepted but whose answer FlaK never saw is asked again only by GET at its own status address: a status
     * address that is still busy or failing leaves the card and its record exactly as they were (so the next tap asks again and
     * never pays a second POST), «Альтернатива» never fetches the original in place of the edited picture, and a finished job
     * arrives on the same reply.
     */
    @Test
    fun retryOfAnAcceptedJobRecoversByGetOnlyAndKeepsItsRecordUntilItSucceeds() = runBlocking {
        val png = Base64.getEncoder().encodeToString(pngBytes(48, 64))
        val posts = AtomicInteger(0)
        val gets = AtomicInteger(0)
        val ready = java.util.concurrent.atomic.AtomicBoolean(false)
        val status = "/v1/image/status/accepted-1"
        TestServer.handler = { r ->
            val path = r.path.orEmpty()
            when {
                r.method == "POST" -> { posts.incrementAndGet(); MockResponse().setResponseCode(500) }
                r.method == "GET" && path == status -> {
                    gets.incrementAndGet()
                    if (ready.get()) MockResponse().setBody(JSONObject().put("status", "completed").put("images", JSONArray().put(png)).toString())
                    else MockResponse().setResponseCode(503).setBody("""{"error":"busy"}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val venice = ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
        dao.save(venice)
        credentials.put(venice.id, "venice-secret-key")
        dao.saveModels(veniceFixtureModels(venice.id))
        val chat = Conversation(title = "Accepted job").also { dao.save(it) }
        val user = Message(conversationId = chat.id, role = "user", text = "draw a red fox", created = 1_000L)
        val payload = JSONObject().put("providerId", venice.id).put("modelId", "qwen-image-3").put("prompt", "red fox in studio light")
            .put("parameters", JSONObject().put("aspect_ratio", "3:4"))
        val failure = JSONObject().put("kind", "RecoveryRequired").put("message", "unknown").put("intent", "GENERATE_IMAGE")
            .put("imageProviderId", venice.id).put("imageModel", "qwen-image-3").put("remoteRequestState", "UNKNOWN")
            .put("providerStatusUrl", status).put("imageFormat", "png").put("userMessageId", user.id)
            .put("request", JSONObject().put(ReplaySnapshot.DELIVERY, "UNKNOWN").put(ReplaySnapshot.REQUEST_WORDS, user.text).put("providerPayload", payload))
        val card = Message(conversationId = chat.id, role = "assistant", text = "", status = GenerationState.Failed.name, created = 2_000L,
            meta = JSONObject().put("mode", "image").put("imageFailure", failure).toString())
        dao.save(user)
        dao.save(card)

        // Still busy: nothing is re-sent and the card keeps its record.
        val busy = engine.retryImage(card.id)
        assertEquals(AppLanguageSettings.text(app, R.string.retry_maybe_accepted), busy)
        assertEquals(0, posts.get())
        assertTrue(gets.get() >= 1)
        val kept = dao.message(card.id)!!
        assertEquals(GenerationState.Failed.name, kept.status)
        assertEquals(card.meta, kept.meta)
        assertEquals("[]", kept.images)

        // «Альтернатива» never fetches the accepted original in place of its edited prompt.
        val getsBefore = gets.get()
        assertEquals(AppLanguageSettings.text(app, R.string.retry_maybe_accepted), engine.retryImage(card.id, editedPrompt = "red fox in a meadow"))
        assertEquals(getsBefore, gets.get())
        assertEquals(0, posts.get())

        // Finished: the same reply gets the picture, still with one POST in all (none).
        ready.set(true)
        assertNull(engine.retryImage(card.id))
        val done = dao.message(card.id)!!
        assertEquals(GenerationState.Completed.name, done.status)
        assertEquals(1, JSONArray(done.images).length())
        assertNull(JSONObject(done.meta).optJSONObject("imageFailure"))
        assertEquals("recovered", JSONObject(done.meta).getJSONArray("photoAttempts").getJSONObject(0).getString("then"))
        assertEquals(0, posts.get())
    }

    @Test
    fun recoverPendingImagePersistsCharacterIdAndCharacterPhotoRow() = runBlocking {
        val png = Base64.getEncoder().encodeToString(pngBytes(64, 80))
        val status = "/v1/image/status/char-recover-1"
        TestServer.handler = { r ->
            if (r.method == "GET" && r.path == status) {
                MockResponse().setBody(JSONObject().put("status", "completed").put("images", JSONArray().put(png)).toString())
            } else MockResponse().setResponseCode(404)
        }
        val venice = ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
        dao.save(venice)
        credentials.put(venice.id, "venice-secret-key")
        dao.saveModels(veniceFixtureModels(venice.id))
        val model = dao.catalog(venice.id).first { it.id == "qwen-image-3" }
        val ch = Character(id = "char-recover-b29", name = "Аріна").also { characters.save(it) }
        val chat = Conversation.character(ch).also { dao.save(it) }
        val user = Message(conversationId = chat.id, role = "user", text = "photo", created = 1_000L).also { dao.save(it) }
        val answer = Message(conversationId = chat.id, role = "assistant", text = "", status = GenerationState.Failed.name, created = 2_000L).also { dao.save(it) }
        val scope = resolver.resolve(chat) as dev.flak.ai.domain.context.ConversationScope.CharacterChat

        val outcome = visual.recoverPendingImage(
            scope = scope,
            provider = venice,
            model = model,
            answerId = answer.id,
            userId = user.id,
            statusUrl = status,
            format = "png",
            prompt = "studio portrait",
            requestId = "req-b29",
            parameters = JSONObject(),
            referenceLabels = listOf("face"),
            intentName = "CHARACTER_PHOTO",
            request = JSONObject().put("photoType", "SELFIE").put("scene", JSONObject().put("location", "a rooftop cafe at sunset").put("clothing", "a red summer dress")),
        )
        assertEquals(1, outcome.images.size)
        val snap = visualDao.snapshotFor(answer.id)
        assertEquals(ch.id, snap?.characterId)
        // PHO-14 (audit 9.5.0): the recovered photo's scene is the chat's now, as a delivered one's is.
        assertTrue(snap!!.context, snap.context.contains("a rooftop cafe at sunset"))
        val saved = dev.flak.ai.domain.character.VisualScene.parse(visualDao.state(chat.id)!!.scene)
        assertEquals("a red summer dress", saved.clothing)
        val photos = characters.recentPhotos(ch.id, 10)
        assertEquals(1, photos.size)
        assertEquals(dao.imagesForTurn(answer.id).single().id, photos.single().imageId)
        assertEquals(chat.id, photos.single().conversationId)
    }
}
