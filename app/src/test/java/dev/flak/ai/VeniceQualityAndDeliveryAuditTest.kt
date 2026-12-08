package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.MediaStore
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.ParamSpec
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.NewPhotoCanvas
import dev.flak.ai.domain.visual.ImageTrace
import dev.flak.ai.network.ImageInput
import dev.flak.ai.network.ImageRequest
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.network.VeniceImages
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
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
import org.robolectric.annotation.GraphicsMode

/**
 * Venice AI quality and delivery regression suite (2026-11-17): the largest size a model takes, the original picture over a
 * thumbnail, no recompression on the way to storage, async status polling with one POST, GET-only recovery of an unknown status,
 * no false moderation verdict, structured stage logs without secrets.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VeniceQualityAndDeliveryAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var images: ImageService
    @Inject lateinit var client: ProviderClient
    @Inject lateinit var media: MediaStore

    private lateinit var venice: ProviderEntity
    private val requests = CopyOnWriteArrayList<Triple<String, String, String>>()
    @Volatile private var handler: (String, String, String) -> MockResponse? = { _, _, _ -> null }

    private fun png(width: Int, height: Int, seed: Int = 1): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = Color.rgb((x * 3 + seed) % 255, (y * 5 + seed) % 255, ((x + y) * 2 + seed) % 255)
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private val models by lazy {
        val data = JSONObject(Fixtures.resource("venice/models_all.json")).getJSONArray("data")
        val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
        VeniceCatalog.entries(data, now).map { ModelEntity("venice", it.getString("id"), it.getString("name"), it.toString(), it.optString("_api") == "images") }
    }
    private fun entity(id: String) = models.first { it.id == id }
    private fun info(id: String) = ModelInfo.parse(entity(id).raw, true)

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        client.imagePollDelayMs = 5L
        client.imagePollMaxAttempts = 10
        images.networkRetryDelays = emptyList()
        TestServer.handler = { r ->
            val method = r.method.orEmpty(); val path = r.path.orEmpty(); val body = r.body.clone().readUtf8()
            requests += Triple(method, path, body)
            handler(method, path, body) ?: MockResponse().setResponseCode(404)
        }
        runBlocking {
            venice = ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
            dao.save(venice)
            credentials.put(venice.id, "venice-secret-key-value")
            dao.saveModels(models)
        }
    }

    @After
    fun tearDown() {
        TestServer.reset()
        client.imagePollMaxAttempts = 30
        client.imagePollDelayMs = 1_000L
    }

    // ── Quality ──

    @Test
    fun pixelModelsAndTheNewPhotoCanvasUseTheLargestSizeVeniceTakes() {
        assertEquals(960 to 1280, VeniceImages.sides("3:4", 8))
        assertEquals(1280 to 1280, VeniceImages.sides("1:1", 8))
        assertEquals(1280 to 720, VeniceImages.sides("16:9", 16))
        assertEquals(1280 to 848, VeniceImages.sides("3:2", 16))
        val body = VeniceImages.generateBody(entity("lustify-v8").let { JSONObject(it.raw) }, "lustify-v8", "p", JSONObject().put("aspect_ratio", "3:4"))
        assertEquals(960, body.getInt("width")); assertEquals(1280, body.getInt("height"))
        assertEquals(1536 to 2048, NewPhotoCanvas.sides("3:4"))
        assertEquals(2048 to 1152, NewPhotoCanvas.sides("16:9"))
    }

    @Test
    fun highAndMaxProfilesAskTheMostStepsWhileBalancedKeepsItsContract() {
        val lustify = info("lustify-v8")
        assertEquals(50.0, (lustify.param("steps") as ParamSpec.Range).max, 0.0)
        assertEquals(40, CharacterImagePromptCompiler.parameters("HIGH", "PORTRAIT", lustify).getInt("steps"))
        assertEquals(50, CharacterImagePromptCompiler.parameters("MAX", "PORTRAIT", lustify).getInt("steps"))
        assertFalse(CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", lustify).has("steps"))
        assertEquals("2K", CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", info("qwen-image-3")).getString("resolution"))
        assertEquals("2K", CharacterImagePromptCompiler.defaultResolution(info("qwen-image-3"), listOf("1K", "2K")))
    }

    @Test
    fun editRequestCarriesOnlyFieldsTheModelDeclares() {
        val raw = JSONObject(entity("qwen-edit-uncensored").raw)
        val body = VeniceImages.editBody("qwen-edit-uncensored", "p", listOf("data:image/png;base64,AA=="),
            JSONObject().put("aspect_ratio", "3:4").put("resolution", "2K").put("quality", "high"), false, raw)
        assertEquals("3:4", body.getString("aspect_ratio"))
        assertFalse("qwen-edit-uncensored lists no resolution tiers", body.has("resolution"))
        assertFalse(body.has("quality"))
        assertEquals("png", body.getString("output_format"))
        assertFalse(body.getBoolean("safe_mode"))
    }

    @Test
    fun theOriginalUrlIsChosenOverThumbnailsAndUrlSafeBase64Decodes() {
        val answer = JSONObject().put("images", JSONArray().put(JSONObject()
            .put("thumbnail_url", "https://cdn.venice.ai/t.jpg").put("preview_url", "https://cdn.venice.ai/p.jpg")
            .put("url", "https://cdn.venice.ai/small.jpg").put("original_url", "https://cdn.venice.ai/original.png")))
        assertEquals(listOf("https://cdn.venice.ai/original.png"), VeniceImages.generated(answer, "png").map { it.second })
        val nested = JSONObject().put("images", JSONArray().put(JSONObject().put("image_url", JSONObject().put("url", "https://cdn.venice.ai/n.png"))))
        assertEquals("https://cdn.venice.ai/n.png", VeniceImages.generated(nested, "png").single().second)
        val bytes = png(64, 80)
        val safe = VeniceImages.generated(JSONObject().put("images", JSONArray().put(Base64.getUrlEncoder().encodeToString(bytes))), "png")
        assertEquals("image/png", safe.single().first)
        val asyncShape = VeniceImages.generated(JSONObject().put("status", "ready").put("result", JSONObject().put("images", JSONArray().put(Base64.getEncoder().encodeToString(bytes)))), "png")
        assertEquals(1, asyncShape.size)
    }

    @Test
    fun storageKeepsEveryPixelAndTypesTheFileByItsBytes() = runBlocking {
        val bytes = png(960, 1280, seed = 19)
        // A provider that labels a PNG as octet-stream (or jpeg) still gets a .png file with the same pixels.
        val (mime, file) = media.store("data:application/octet-stream;base64," + Base64.getEncoder().encodeToString(bytes))
        assertEquals("image/png", mime)
        assertEquals("png", file.extension)
        val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val stored = BitmapFactory.decodeFile(file.absolutePath)
        assertEquals(960, stored.width); assertEquals(1280, stored.height)
        for ((x, y) in listOf(0 to 0, 100 to 200, 850 to 1100, 959 to 1279)) assertEquals("pixel $x,$y", original.getPixel(x, y), stored.getPixel(x, y))
    }

    @Test
    fun endToEndVenicePictureReachesStorageAtItsOwnSizeWithoutRecompression() = runBlocking {
        val bytes = png(960, 1280, seed = 23)
        var sent = JSONObject()
        handler = { _, path, body ->
            if (path.contains("/image/generate")) { sent = JSONObject(body); MockResponse().setBody(JSONObject().put("id", "g1").put("images", JSONArray().put(Base64.getEncoder().encodeToString(bytes))).toString()) } else null
        }
        val delivered = images.generate("portrait by the window", emptyList(), JSONObject().put("aspect_ratio", "3:4").put("resolution", "2K"), "{}",
            lenient = true, target = venice to entity("qwen-image-3"))
        assertEquals("2K", sent.getString("resolution"))
        assertEquals("png", sent.getString("format"))
        val image = delivered.single()
        assertEquals("image/png", image.mime)
        assertEquals(960, image.width); assertEquals(1280, image.height)
        val stored = BitmapFactory.decodeFile(image.path)
        val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(original.getPixel(480, 640), stored.getPixel(480, 640))
    }

    @Test
    fun referencesWithinLimitsGoAsTheyAreAndLargeOnesKeepHighQuality() {
        val dir = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val crisp = File(dir, "face-crisp.png").apply { writeBytes(png(800, 1000, seed = 9)) }
        val direct = ImageInput.prepare(crisp)
        assertFalse("a reference within limits is not re-encoded", direct.reencoded)
        assertEquals(800 to 1000, direct.width to direct.height)
        val large = File(dir, "face-large.png").apply { writeBytes(png(2400, 3200, seed = 11)) }
        val prepared = ImageInput.prepare(large)
        assertTrue(prepared.reencoded)
        assertTrue("the long side is kept at the provider limit", maxOf(prepared.width, prepared.height) >= 1600)
    }

    // ── Delivery ──

    @Test
    fun cleanModerationMarkersAreNeverAContentRefusal() {
        assertFalse(FailurePresenter.refusesContent("""{"safe_mode":false,"moderation":"clean","moderation_status":"passed","flagged":false,"is_content_violation":false,"content_policy_violation_count":0}"""))
        assertTrue("a real refusal stays a refusal", FailurePresenter.refusesContent("Your prompt was flagged by our content policy"))
    }

    @Test
    fun adultRequestIsSentAsWrittenAndDeliveredFirstTimeWithSafeStageLogs() = runBlocking {
        val bytes = png(640, 832, seed = 55)
        var sent = JSONObject()
        handler = { _, path, body ->
            if (path.contains("/image/generate")) {
                sent = JSONObject(body)
                MockResponse().setBody(JSONObject().put("id", "ven-18").put("moderation_status", "passed").put("content_policy_violation_count", 0)
                    .put("images", JSONArray().put(Base64.getEncoder().encodeToString(bytes))).toString())
            } else null
        }
        val before = JobLog.events.size
        val trace = ImageTrace()
        val prompt = "Adult consensual intimate boudoir photo, fully nude on the bed, warm lamp"
        val delivered = images.generate(prompt, emptyList(), JSONObject(), "{}", lenient = true, target = venice to entity("lustify-v8"), trace = trace)
        assertEquals(1, delivered.size)
        assertEquals(prompt, sent.getString("prompt"))
        assertFalse(sent.getBoolean("safe_mode"))
        val logs = JobLog.events.drop(before).filter { "IMAGE_DELIVERY_STAGE" in it }
        for (stage in listOf("stage=request", "stage=response", "stage=downloaded", "stage=saved")) assertTrue("$stage in $logs", logs.any { stage in it })
        assertTrue("no key in logs", logs.none { "venice-secret-key" in it })
        assertTrue("no prompt in logs", logs.none { "boudoir" in it })
    }

    @Test
    fun delayedJobIsPolledToTheEndWithOnePostAndTransientErrorsTolerated() = runBlocking {
        val bytes = png(320, 416, seed = 77)
        val posts = AtomicInteger(); val polls = AtomicInteger()
        val status = "/v1/image/status/job-99"
        handler = { method, path, _ ->
            when {
                method == "POST" && path.contains("/image/generate") -> { posts.incrementAndGet(); MockResponse().setBody("""{"id":"job-99","status":"accepted","status_url":"$status"}""") }
                method == "GET" && path == status -> when (polls.incrementAndGet()) {
                    1 -> MockResponse().setBody("""{"id":"job-99","status":"queued"}""")
                    2 -> MockResponse().setBody("""{"id":"job-99","status":"running"}""")
                    3 -> MockResponse().setResponseCode(503).setBody("""{"error":"busy"}""")
                    else -> MockResponse().setBody(JSONObject().put("id", "job-99").put("status", "ready").put("images", JSONArray().put(Base64.getEncoder().encodeToString(bytes))).toString())
                }
                else -> null
            }
        }
        val result = client.generateImages(venice, ImageRequest(info("qwen-image-3"), "a photo"))
        assertEquals(1, result.images.size)
        assertEquals("one POST only", 1, posts.get())
        assertEquals(4, polls.get())
    }

    @Test
    fun unknownStatusIsRecoveredByGetOnlyNeverASecondPost() = runBlocking {
        val bytes = png(320, 416, seed = 88)
        val posts = AtomicInteger(); val gets = AtomicInteger()
        val status = "/v1/image/status/ven-unknown"
        handler = { method, path, _ ->
            when {
                method == "POST" -> { posts.incrementAndGet(); MockResponse().setBody("{}") }
                method == "GET" && path == status -> {
                    if (gets.incrementAndGet() == 1) MockResponse().setBody("""{"id":"ven-unknown","status":"processing","status_url":"$status"}""")
                    else MockResponse().setBody(JSONObject().put("id", "ven-unknown").put("status", "completed").put("images", JSONArray().put(Base64.getEncoder().encodeToString(bytes))).toString())
                }
                else -> null
            }
        }
        val trace = ImageTrace()
        val recovered = images.recover(venice, entity("qwen-image-3"), status, "png", "a photo", JSONObject(), "{}", emptyList(), false, trace)
        assertEquals(1, recovered.size)
        assertEquals("recovery never sends a generation POST", 0, posts.get())
        assertTrue(gets.get() >= 2)
        assertTrue(File(recovered.single().path).isFile)
        // Another host is never asked (credentials stay with Venice).
        val refused = runCatching { client.recoverImage(venice, "qwen-image-3", "https://evil.test/steal") }.exceptionOrNull()
        assertNotNull(refused)
        assertEquals(0, posts.get())
    }

    @Test
    fun theStatusUrlOfAnAcceptedJobIsKeptOnTheTraceForLaterRecovery() = runBlocking {
        client.imagePollMaxAttempts = 1
        val status = "/v1/image/status/kept"
        handler = { method, path, _ ->
            when {
                method == "POST" -> MockResponse().setBody("""{"id":"kept","status":"pending","status_url":"$status"}""")
                method == "GET" && path == status -> MockResponse().setBody("""{"id":"kept","status":"processing"}""")
                else -> null
            }
        }
        val trace = ImageTrace()
        val failure = runCatching { images.generate("a photo", emptyList(), JSONObject(), "{}", lenient = true, target = venice to entity("qwen-image-3"), trace = trace) }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(trace.providerStatusUrl, trace.providerStatusUrl.startsWith("https://") && trace.providerStatusUrl.endsWith(status))
        assertEquals("UNKNOWN", trace.remoteRequestState)
    }

    @Test
    fun aSeriesOfAnswerShapesDeliversEveryPicture() = runBlocking {
        val bytes = png(256, 320, seed = 101)
        val b64 = Base64.getEncoder().encodeToString(bytes)
        for ((i, mode) in listOf("json", "binary", "async", "urlsafe", "data_array").withIndex()) {
            val status = "/v1/image/status/s$i"
            handler = { method, path, _ ->
                when {
                    method == "POST" -> when (mode) {
                        "json" -> MockResponse().setBody(JSONObject().put("images", JSONArray().put(b64)).toString())
                        "binary" -> MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(bytes))
                        "async" -> MockResponse().setBody("""{"id":"s$i","status":"starting","status_url":"$status"}""")
                        "urlsafe" -> MockResponse().setBody(JSONObject().put("images", JSONArray().put(Base64.getUrlEncoder().encodeToString(bytes))).toString())
                        else -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                    }
                    method == "GET" && path == status -> MockResponse().setBody(JSONObject().put("status", "finished").put("images", JSONArray().put(b64)).toString())
                    else -> null
                }
            }
            val delivered = images.generate("photo $i", emptyList(), JSONObject(), "{}", lenient = true, target = venice to entity("qwen-image-3"))
            assertEquals("shape $mode", 1, delivered.size)
            assertEquals(256, delivered.single().width)
        }
    }

    @Test
    fun postPhotoStopAfterDeliveredImagesKeepsTurnCompletedAndRetainsPhoto() = runBlocking {
        TestServer.handler = { r ->
            when {
                r.path.orEmpty().contains("/chat/completions") -> {
                    TestServer.sse(
                        """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"tc1","function":{"name":"generate_image","arguments":"{\"prompt\":\"mountain lake\"}"}}]}}]}""",
                        Fixtures.finish("tool_calls"),
                        "[DONE]",
                    )
                }
                r.path.orEmpty().contains("/images") || r.path.orEmpty().contains("/image/generate") -> {
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", Base64.getEncoder().encodeToString(png(64, 80, seed = 9))))).toString())
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val or = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        val textModel = dao.catalog(or.id).first { it.id == "anthropic/claude-opus-5.5" }
        val chat = Conversation.main().also { dao.save(it) }
        dao.save(Message(conversationId = chat.id, role = "user", text = "draw a mountain lake", created = 1_000L))
        val settings = ChatSettings.resolve(prefs.values.first(), ChatConfig(), canWeb = false)

        // Generate image turn cleanly, then exercise Stop right before terminal persist via CANCEL_REQUESTED job state.
        engine.generate(chat, or, textModel, settings, regenerate = false)!!.join()
        engine.background.first { it == 0 }
        val completed = dao.history(chat.id).last { it.role == "assistant" }
        assertEquals(GenerationState.Completed.name, completed.status)
        assertEquals(1, JSONArray(completed.images).length())

        // Simulate Stop pressed after images were attached to the reply before final persist.
        val lateStopJob = GenerationJob(
            conversationId = chat.id,
            messageId = completed.id,
            state = JobState.CANCEL_REQUESTED.name,
            providerId = or.id,
            provider = or.name,
            model = textModel.id,
        ).also { jobDao.save(it) }
        val method = ChatEngine::class.java.getDeclaredMethod(
            "persistTerminalTurn",
            String::class.java,
            String::class.java,
            Message::class.java,
            AgentRun::class.java,
            Boolean::class.javaPrimitiveType,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }
        kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
            method.invoke(engine, chat.id, lateStopJob.id, completed, null, false, cont)
        }
        val afterStop = dao.message(completed.id)!!
        assertEquals(GenerationState.Completed.name, afterStop.status)
        assertEquals(completed.images, afterStop.images)
    }

    /** ENG-03 (audit 9.5.0): Stop while the model still wrote under a delivered picture added a «stopped» card whose Retry paid for another. */
    @Test
    fun stopUnderADeliveredPictureIsNoFailedPicture() = runBlocking {
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path.orEmpty().contains("/chat/completions") && body.contains("\"role\":\"tool\"") ->
                    TestServer.sse(Fixtures.chunk("Ось озеро"), Fixtures.chunk(" і гори."), Fixtures.finish(), "[DONE]").throttleBody(100, 60, java.util.concurrent.TimeUnit.SECONDS)
                r.path.orEmpty().contains("/chat/completions") -> TestServer.sse(
                    """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"tc1","function":{"name":"generate_image","arguments":"{\"prompt\":\"mountain lake\"}"}}]}}]}""",
                    Fixtures.finish("tool_calls"), "[DONE]")
                r.path.orEmpty().contains("/images") || r.path.orEmpty().contains("/image/generate") ->
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", Base64.getEncoder().encodeToString(png(64, 80, seed = 9))))).toString())
                else -> MockResponse().setResponseCode(404)
            }
        }
        val or = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        val textModel = dao.catalog(or.id).first { it.id == "anthropic/claude-opus-5.5" }
        val chat = Conversation.main().also { dao.save(it) }
        dao.save(Message(conversationId = chat.id, role = "user", text = "Порадь, чим прикрасити вітальню", created = 1_000L))
        val job = engine.generate(chat, or, textModel, ChatSettings.resolve(prefs.values.first(), ChatConfig(), canWeb = false))!!
        kotlinx.coroutines.withTimeout(20_000) {
            while (TestServer.requests.none { it.path.orEmpty().contains("/chat/completions") && it.body.clone().readUtf8().contains("\"role\":\"tool\"") }) kotlinx.coroutines.delay(20)
        }
        engine.cancel(chat.id)
        kotlinx.coroutines.withTimeout(20_000) { job.join(); engine.background.first { it == 0 } }
        val reply = dao.history(chat.id).last { it.role == "assistant" }
        assertEquals("the picture stays", 1, JSONArray(reply.images).length())
        assertFalse("and is no failure: ${reply.meta}", JSONObject(reply.meta).has("imageFailure"))
    }
}
