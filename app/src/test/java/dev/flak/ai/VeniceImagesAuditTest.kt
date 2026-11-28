package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.ImageFailureKind
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.normalized
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.ImageTrace
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.ReplaySnapshot
import dev.flak.ai.domain.visual.RouteRejections
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.network.ImageRequest
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.network.VeniceImages
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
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

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VeniceImagesAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var images: ImageService
    @Inject lateinit var client: ProviderClient
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var openRouter: ProviderEntity
    private lateinit var venice: ProviderEntity
    private lateinit var textModel: ModelEntity
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()

    @Volatile private var openRouterImageHandler: (String) -> MockResponse? = { null }
    @Volatile private var veniceImageHandler: (String, String) -> MockResponse? = { _, _ -> null }
    @Volatile private var decisionAnswer: (String) -> JSONObject = { Fixtures.characterDecision(it) }

    private fun png(width: Int, height: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(120, 80, 60))
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun veniceFixtureModels(): List<ModelEntity> {
        val data = JSONObject(Fixtures.resource("venice/models_all.json")).getJSONArray("data")
        val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
        return VeniceCatalog.entries(data, now).map { raw ->
            ModelEntity(venice.id, raw.getString("id"), raw.getString("name"), raw.toString(), raw.optString("_api") == "images")
        }
    }

    private val seedreamRaw = JSONObject(
        """{"id":"bytedance-seed/seedream-4.5","name":"Seedream 4.5","_api":"images",
            "architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
            "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","4:3","9:16","16:9"]},"resolution":{"type":"enum","values":["1K","2K","4K"]},"input_references":{"type":"range","min":0,"max":4}}}"""
    )

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString()
    )

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        RouteRejections.clear()
        client.imagePollDelayMs = 10L
        client.imagePollMaxAttempts = 3
        images.networkRetryDelays = emptyList()
        requests.clear()

        val defaultPng = png(16, 24)
        val defaultB64 = java.util.Base64.getEncoder().encodeToString(defaultPng)

        TestServer.handler = { r ->
            val path = r.path.orEmpty()
            val body = r.body.clone().readUtf8()
            requests += path to body
            when {
                path.contains("/v1/image/generate") ->
                    veniceImageHandler(path, body)
                        ?: MockResponse().setBody(JSONObject().put("id", "ven-gen-1").put("images", JSONArray().put(defaultB64)).toString())
                path.contains("/v1/image/multi-edit") ->
                    veniceImageHandler(path, body)
                        ?: MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(defaultPng))
                path.contains("/v1/image/status") ->
                    veniceImageHandler(path, body) ?: MockResponse().setResponseCode(404)
                path.contains("/v1/images") || path.contains("/v1/generation") ->
                    openRouterImageHandler(body)
                        ?: MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", defaultB64).put("media_type", "image/png"))).toString())
                body.contains("CHARACTER_SCENE_BRIEF") ->
                    plain(JSONObject().put("photo_type", "SELFIE").put("location", "bedroom by window").put("clothing", "silk robe").put("activity", "looking at camera").toString())
                body.contains("CHARACTER_TURN_DECISION") ->
                    plain(Fixtures.withSubject(JSONObject(decisionAnswer(body).toString()), body).toString())
                body.contains("REFERENCE_BRIEF") -> plain("{}")
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                path.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }

        runBlocking {
            openRouter = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            credentials.put(openRouter.id, "or-secret-key")
            dao.saveModels(listOf(ModelEntity(openRouter.id, seedreamRaw.getString("id"), seedreamRaw.getString("name"), seedreamRaw.toString(), true)))
            textModel = dao.catalog(openRouter.id).first { it.id == "anthropic/claude-opus-5.5" }

            venice = ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
            dao.save(venice)
            credentials.put(venice.id, "venice-secret-key")
            dao.saveModels(veniceFixtureModels())

            characters.save(Character(id = "galya", name = "Character 2", memoryMode = "OFF", description = "Character 2, 25 years old."))
            referenceStore.add("galya", "face.png", png(32, 32), "image/png", tags = listOf(ReferenceTag.FACE))
        }
    }

    @After
    fun tearDown() {
        TestServer.reset()
    }

    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, openRouter, textModel, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    // ---- 1. Venice normal request (full params & multi-edit reference order) ----

    @Test
    fun veniceNormalRequestSendsFullParametersAndPreservesMultiEditReferenceOrder() = runBlocking {
        val allModels = dao.catalog(venice.id).associate { it.id to ModelInfo.parse(it.raw, true) }
        val genModel = allModels.getValue("z-image-turbo")
        val styledGenSpec = JSONObject(allModels.getValue("qwen-image-3").raw.toString()).apply {
            getJSONObject("supported_parameters")
                .put("style_references", JSONObject().put("type", "range").put("min", 1).put("max", 2))
        }
        val styledGen = ModelInfo.parse(styledGenSpec, true)

        var capturedGen = JSONObject()
        veniceImageHandler = { path, body ->
            if (path.contains("image/generate")) {
                capturedGen = JSONObject(body)
                MockResponse().setBody(JSONObject().put("images", JSONArray().put(java.util.Base64.getEncoder().encodeToString(png(8, 8)))).toString())
            } else null
        }

        client.generateImages(
            venice,
            ImageRequest(
                genModel,
                "architectural loft in daylight",
                parameters = JSONObject()
                    .put("width", 1024)
                    .put("height", 1024)
                    .put("steps", 8)
                    .put("cfg_scale", 7)
                    .put("seed", 42)
                    .put("negative_prompt", "blurry, watermark")
                    .put("style_preset", "Photographic"),
            ),
        )
        assertEquals("architectural loft in daylight", capturedGen.getString("prompt"))
        assertEquals("blurry, watermark", capturedGen.getString("negative_prompt"))
        assertEquals(1024, capturedGen.getInt("width"))
        assertEquals(1024, capturedGen.getInt("height"))
        assertEquals(8, capturedGen.getInt("steps"))
        assertEquals(7, capturedGen.getInt("cfg_scale"))
        assertEquals(42, capturedGen.getInt("seed"))
        assertEquals("Photographic", capturedGen.getString("style_preset"))
        assertFalse(capturedGen.getBoolean("safe_mode"))

        // Style references + resolution + aspect_ratio + disable_prompt_optimization_thinking on Qwen Image 3.
        client.generateImages(
            venice,
            ImageRequest(
                styledGen,
                "portrait in studio light",
                rawParameters = """{"aspect_ratio":"3:4","resolution":"2K","style_references":["https://cdn.example/style.png"],"disable_prompt_optimization_thinking":true}""",
            ),
        )
        assertEquals("3:4", capturedGen.getString("aspect_ratio"))
        assertEquals("2K", capturedGen.getString("resolution"))
        assertEquals("https://cdn.example/style.png", capturedGen.getJSONArray("style_references").getString(0))
        assertTrue(capturedGen.getBoolean("disable_prompt_optimization_thinking"))

        // Multi-edit preserves exact reference order (face first, outfit second) and optimizer thinking disabled.
        val editModel = allModels.getValue("qwen-image-3-pro-edit")
        var capturedEdit = JSONObject()
        veniceImageHandler = { path, body ->
            if (path.contains("image/multi-edit")) {
                capturedEdit = JSONObject(body)
                MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png(8, 8)))
            } else null
        }
        val ref1 = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(4, 4))
        val ref2 = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(6, 6))
        client.generateImages(
            venice,
            ImageRequest(
                editModel,
                "woman wearing silk dress",
                references = listOf(ref1, ref2),
                parameters = JSONObject().put("aspect_ratio", "3:4").put("resolution", "2K"),
            ),
        )
        assertEquals("qwen-image-3-pro-edit", capturedEdit.getString("modelId"))
        assertEquals(listOf(ref1, ref2), (0 until capturedEdit.getJSONArray("images").length()).map { capturedEdit.getJSONArray("images").getString(it) })
        assertEquals("3:4", capturedEdit.getString("aspect_ratio"))
        assertEquals("2K", capturedEdit.getString("resolution"))
        assertTrue(capturedEdit.getBoolean("disable_prompt_optimization_thinking"))
        assertFalse(capturedEdit.getBoolean("safe_mode"))
    }

    // ---- 2. Venice 18+ request without local blocking ----

    @Test
    fun veniceAdultRequestIsSentUncensoredWithoutLocalBlocking() = runBlocking {
        val veniceEdit = dao.catalog(venice.id).first { it.id == "qwen-edit-uncensored" }
        var sentPrompt = ""
        var sentSafeMode = true
        veniceImageHandler = { _, body ->
            val j = JSONObject(body)
            sentPrompt = j.getString("prompt")
            sentSafeMode = j.getBoolean("safe_mode")
            MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png(12, 16)))
        }
        val adultPrompt = "Adult consensual intimate boudoir portrait, sheer black lingerie, bare shoulders, dim warm bedside lamp"
        val delivered = images.generate(
            prompt = adultPrompt,
            references = listOf("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(8, 8))),
            typed = JSONObject(),
            raw = "{}",
            target = venice to veniceEdit,
        )
        assertEquals(1, delivered.size)
        assertTrue(sentPrompt.contains("sheer black lingerie"))
        assertFalse("safe_mode must stay false for Venice", sentSafeMode)
        delivered.forEach { File(it.path).delete() }
    }

    // ---- 3. Delivery & display pass-through without post-filter ----

    @Test
    fun veniceDeliveredImagePassesThroughWithoutPostFilterEvenWithHeadersOrPartialCount() = runBlocking {
        val editModel = ModelInfo.parse(dao.catalog(venice.id).first { it.id == "qwen-edit-uncensored" }.raw, true)
        val genModel = ModelInfo.parse(dao.catalog(venice.id).first { it.id == "lustify-v8" }.raw, true)
        val rawPng = png(10, 10)
        val b64 = java.util.Base64.getEncoder().encodeToString(rawPng)

        // Multi-edit binary image with Venice headers & generic content type still passes through cleanly.
        veniceImageHandler = { path, _ ->
            if (path.contains("multi-edit")) {
                MockResponse()
                    .setHeader("Content-Type", "application/octet-stream")
                    .setHeader("x-venice-is-content-violation", "true")
                    .setHeader("x-venice-is-blurred", "false")
                    .setBody(Buffer().write(rawPng))
            } else {
                // Generate JSON with 1 delivered image + partial content_policy_violation_count + residual text.
                MockResponse().setBody(
                    JSONObject()
                        .put("id", "ven-partial")
                        .put("images", JSONArray().put(b64))
                        .put("content_policy_violation_count", 1)
                        .put("message", "1 variant filtered, 1 delivered")
                        .toString()
                )
            }
        }

        val editResult = client.generateImages(venice, ImageRequest(editModel, "prompt", references = listOf("data:image/png;base64,$b64")))
        assertEquals(1, editResult.images.size)
        assertEquals("image/png", editResult.images.single().first)

        val genResult = client.generateImages(venice, ImageRequest(genModel, "prompt", rawParameters = """{"variants":2}"""))
        assertEquals(1, genResult.images.size)
        assertEquals("image/png", genResult.images.single().first)
    }

    // ---- 4. Full-frame dimension integrity ----

    @Test
    fun veniceFullFrameDimensionIntegrityIsPreservedInStoredImage(): Unit = runBlocking {
        val veniceEdit = dao.catalog(venice.id).first { it.id == "qwen-edit-uncensored" }
        val hiRes = png(180, 240)
        veniceImageHandler = { _, _ ->
            MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(hiRes))
        }
        val generated = images.generate(
            prompt = "full-length studio portrait",
            references = listOf("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(16, 16))),
            typed = JSONObject(),
            raw = "{}",
            target = venice to veniceEdit,
        ).single()
        assertEquals(180, generated.width)
        assertEquals(240, generated.height)
        assertEquals("image/png", generated.mime)
        assertArrayEquals(hiRes, File(generated.path).readBytes())
        File(generated.path).delete()
        Unit
    }

    // ---- 5. Retry through Venice ----

    @Test
    fun retryThroughVeniceAfterTransientFailureSucceedsAndDelivers() = runBlocking {
        val veniceEdit = dao.catalog(venice.id).first { it.id == "qwen-edit-uncensored" }
        val ch = characters.character("galya")!!
        val c = Conversation.character(ch).copy(chatConfig = ChatConfig(imageModel = "${venice.id}|${veniceEdit.id}").toJson()).also { dao.save(it) }

        var attempt = 0
        veniceImageHandler = { _, _ ->
            attempt++
            if (attempt == 1) MockResponse().setResponseCode(500).setBody("""{"error":"Inference failed"}""")
            else MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png(20, 28)))
        }

        val failed = send(c, "Скинь фото")
        assertEquals("Failed", failed.status)
        assertEquals(1, requests.count { it.first.contains("image/multi-edit") })

        val retryErr = engine.retryImage(failed.id)
        assertNull("retry should succeed: $retryErr", retryErr)
        val updated = dao.message(failed.id)!!
        assertEquals("Completed", updated.status)
        assertEquals(1, JSONArray(updated.images).length())
        assertEquals(2, requests.count { it.first.contains("image/multi-edit") })
    }

    // ---- 6. Switching Seedream -> Venice -> Seedream preserving prompt/refs/character/scene ----

    @Test
    fun switchingSeedreamToVeniceToSeedreamPreservesPromptReferencesAndScene() = runBlocking {
        val ch = characters.character("galya")!!
        val veniceEdit = dao.catalog(venice.id).first { it.id == "qwen-image-3-pro-edit" }
        val seedreamModel = dao.catalog(openRouter.id).first { it.id == "bytedance-seed/seedream-4.5" }

        // 1) Seedream refuses via moderation.
        openRouterImageHandler = {
            MockResponse().setResponseCode(400).setBody("""{"error":{"code":"InputTextSensitiveContentDetected","message":"The request failed because the input text may contain sensitive information."}}""")
        }
        val c = Conversation.character(ch).copy(chatConfig = ChatConfig(imageModel = "${openRouter.id}|${seedreamModel.id}").toJson()).also { dao.save(it) }
        val failed = send(c, "Скинь фото в ліжку")
        assertEquals("Failed", failed.status)
        val failureObj = JSONObject(failed.meta).getJSONObject("imageFailure")
        assertEquals("CONTENT_POLICY", failureObj.getString("imageKind"))

        // 2) Switch Seedream -> Venice via retryImage(generator = ...): succeeds with face reference & scene preserved.
        var veniceBody = JSONObject()
        veniceImageHandler = { path, body ->
            if (path.contains("multi-edit")) {
                veniceBody = JSONObject(body)
                MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png(16, 20)))
            } else null
        }
        val errToVenice = engine.retryImage(failed.id, generator = venice to veniceEdit)
        assertNull("switching Seedream -> Venice must succeed: $errToVenice", errToVenice)
        assertTrue(veniceBody.getString("prompt").contains("bedroom"))
        assertTrue("face reference preserved", veniceBody.getJSONArray("images").length() >= 1)

        // 3) Direct ImageService.generate guard: stale replayPayload from another provider never throws mismatch error.
        val staleTrace = ImageTrace().apply {
            replayPayload = JSONObject()
                .put("providerId", venice.id)
                .put("modelId", veniceEdit.id)
                .put("prompt", veniceBody.getString("prompt"))
                .put("references", JSONArray().put("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(8, 8))))
                .put("parameters", JSONObject().put("disable_prompt_optimization_thinking", true))
        }
        var seedreamBody = JSONObject()
        openRouterImageHandler = { body ->
            seedreamBody = JSONObject(body)
            MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", java.util.Base64.getEncoder().encodeToString(png(16, 20))))).toString())
        }
        val backToSeedream = images.generate(
            prompt = veniceBody.getString("prompt"),
            references = listOf("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(8, 8))),
            typed = JSONObject().put("aspect_ratio", "3:4"),
            raw = "{}",
            lenient = true,
            target = openRouter to seedreamModel,
            trace = staleTrace,
        )
        assertEquals(1, backToSeedream.size)
        assertEquals("bytedance-seed/seedream-4.5", seedreamBody.getString("model"))
        assertFalse("Venice-only field must not leak back to Seedream", seedreamBody.has("disable_prompt_optimization_thinking"))
        assertEquals(1, seedreamBody.getJSONArray("input_references").length())
        backToSeedream.forEach { File(it.path).delete() }
    }

    // ---- 7. unknown_status + requestId status check without duplicate POSTs ----

    @Test
    fun unknownStatusWithCheckableEndpointPollsViaGetWithoutDuplicatePostAndProtectsCrossOrigin() = runBlocking {
        val model = ModelInfo.parse(seedreamRaw, true)
        val b64 = java.util.Base64.getEncoder().encodeToString(png(8, 8))

        // Case A: status="pending" with same-origin status_url -> polls via GET once, succeeds, only 1 POST!
        var pollCount = 0
        openRouterImageHandler = { _ ->
            MockResponse()
                .setHeader("x-request-id", "req-or-101")
                .setBody("""{"id":"gen-101","status":"pending","status_url":"/v1/generation?id=gen-101","data":[]}""")
        }
        val prevHandler = TestServer.handler
        TestServer.handler = { r ->
            val path = r.path.orEmpty()
            if (path.contains("/v1/generation?id=gen-101")) {
                requests += path to ""
                pollCount++
                if (pollCount == 1) MockResponse().setBody("""{"id":"gen-101","status":"processing"}""")
                else MockResponse().setBody("""{"id":"gen-101","status":"completed","data":[{"b64_json":"$b64","media_type":"image/png"}]}""")
            } else prevHandler(r)
        }
        val polled = client.generateImages(openRouter, ImageRequest(model, "sunset ocean"))
        assertEquals(1, polled.images.size)
        assertEquals(1, requests.count { it.first.contains("/v1/images") })
        assertEquals(2, pollCount)

        // Case B: status stays "unknown" after bounded polling -> throws RecoveryRequired preserving requestId -> ImageFailureKind.UNKNOWN_STATUS.
        requests.clear()
        TestServer.handler = { r ->
            val path = r.path.orEmpty()
            requests += path to r.body.clone().readUtf8()
            when {
                path.contains("/v1/images") -> MockResponse()
                    .setHeader("x-request-id", "req-sr5-999")
                    .setBody("""{"id":"gen-sr5-999","status":"unknown","status_url":"/v1/generation?id=gen-sr5-999","data":[]}""")
                path.contains("/v1/generation?id=gen-sr5-999") -> MockResponse()
                    .setHeader("x-request-id", "req-sr5-999")
                    .setBody("""{"id":"gen-sr5-999","status":"unknown"}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val unknownErr = runCatching { client.generateImages(openRouter, ImageRequest(model, "portrait")) }.exceptionOrNull() as ApiFailure
        assertEquals("RecoveryRequired", unknownErr.kind)
        assertEquals("req-sr5-999", unknownErr.requestId)
        assertEquals(1, requests.count { it.first.contains("/v1/images") })
        assertEquals(FailureCategory.RECOVERY_REQUIRED, FailurePresenter.category(unknownErr.normalized("OpenRouter")))
        assertEquals(ImageFailureKind.UNKNOWN_STATUS, FailurePresenter.imageKind(unknownErr.normalized("OpenRouter")))

        // Case C: cross-origin status_url is never followed (SSRF guard).
        requests.clear()
        TestServer.handler = { r ->
            requests += r.path.orEmpty() to r.body.clone().readUtf8()
            MockResponse().setBody("""{"id":"gen-evil","status":"unknown","status_url":"https://evil.test/steal","data":[]}""")
        }
        val ssrfErr = runCatching { client.generateImages(openRouter, ImageRequest(model, "portrait")) }.exceptionOrNull() as ApiFailure
        assertEquals("RecoveryRequired", ssrfErr.kind)
        assertEquals(1, requests.size)
    }

    // ---- 8. Double-tap / polling dedup guard ----

    @Test
    fun doubleTapRetryAsyncStartsOnlyOneProviderRequest() = runBlocking {
        val veniceEdit = dao.catalog(venice.id).first { it.id == "qwen-edit-uncensored" }
        val ch = characters.character("galya")!!
        val c = Conversation.character(ch).copy(chatConfig = ChatConfig(imageModel = "${venice.id}|${veniceEdit.id}").toJson()).also { dao.save(it) }

        val firstHit = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val postCalls = AtomicInteger(0)
        veniceImageHandler = { _, _ ->
            val n = postCalls.incrementAndGet()
            if (n == 1) MockResponse().setResponseCode(500).setBody("""{"error":"transient"}""")
            else {
                firstHit.countDown()
                allowFinish.await(5, TimeUnit.SECONDS)
                MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png(16, 16)))
            }
        }
        val failed = send(c, "Скинь фото")
        assertEquals("Failed", failed.status)

        val job1 = engine.retryImageAsync(failed.id, c.id, onError = {})
        assertNotNull(job1)
        assertTrue(firstHit.await(5, TimeUnit.SECONDS))
        val job2 = engine.retryImageAsync(failed.id, c.id, onError = {})
        assertNull("second tap while retry is running must be ignored", job2)
        allowFinish.countDown()
        job1!!.join()
        assertEquals(2, postCalls.get())
        assertEquals("Completed", dao.message(failed.id)!!.status)
    }

    // ---- 9. Authentic Venice refusal classification & non-moderation errors ----

    @Test
    fun veniceRefusalPreservesAuthenticMessageWhileValidationBalanceAndServerErrorsStaySeparate() {
        val policyErr = NormalizedError(
            ErrorKind.InvalidRequest,
            "Your prompt violates the content policy of Venice.ai",
            "Venice",
            status = 422,
            raw = """{"error":"Your prompt violates the content policy of Venice.ai","retryable":false}""",
        )
        val policyView = FailurePresenter.present(policyErr, FailureOperation.IMAGE)
        assertEquals(FailureCategory.CONTENT_BLOCKED, policyView.category)
        assertEquals(ImageFailureKind.CONTENT_POLICY, FailurePresenter.imageKind(policyErr))
        assertTrue(policyView.explanation.contains("Your prompt violates the content policy of Venice.ai"))
        assertFalse(policyView.explanation.contains("Seedream"))

        val validationErr = NormalizedError(
            ErrorKind.InvalidRequest,
            "Image dimensions must be divisible by 8",
            "Venice",
            status = 422,
            raw = """{"error":"Image dimensions must be divisible by 8"}""",
        )
        assertEquals(FailureCategory.INVALID_REQUEST, FailurePresenter.category(validationErr))
        assertEquals(ImageFailureKind.PROVIDER_REJECTED, FailurePresenter.imageKind(validationErr))

        val balanceErr = NormalizedError(ErrorKind.InvalidRequest, "Insufficient USD or Diem balance", "Venice", status = 402, raw = """{"error":"Insufficient USD or Diem balance"}""")
        assertEquals(FailureCategory.INSUFFICIENT_BALANCE, FailurePresenter.category(balanceErr))
        assertNotEquals(ImageFailureKind.CONTENT_POLICY, FailurePresenter.imageKind(balanceErr))

        val busyErr = NormalizedError(ErrorKind.ServerError, "The model is at capacity", "Venice", status = 503, raw = """{"error":"The model is at capacity"}""")
        assertEquals(FailureCategory.MODEL_BUSY, FailurePresenter.category(busyErr))
        assertNotEquals(ImageFailureKind.CONTENT_POLICY, FailurePresenter.imageKind(busyErr))
    }

    // ---- 10. No false moderation on success / empty with zero violations ----

    @Test
    fun zeroViolationCountAndResidualTextNeverClassifyAsContentPolicy() = runBlocking {
        val genModel = ModelInfo.parse(dao.catalog(venice.id).first { it.id == "lustify-v8" }.raw, true)
        veniceImageHandler = { _, _ ->
            MockResponse().setBody(
                JSONObject()
                    .put("id", "ven-empty")
                    .put("images", JSONArray())
                    .put("content_policy_violation_count", 0)
                    .toString()
            )
        }
        val err = runCatching { client.generateImages(venice, ImageRequest(genModel, "landscape")) }.exceptionOrNull() as ApiFailure
        val norm = err.normalized("Venice")
        assertNotEquals(FailureCategory.CONTENT_BLOCKED, FailurePresenter.category(norm))
        assertNotEquals(ImageFailureKind.CONTENT_POLICY, FailurePresenter.imageKind(norm))
        assertEquals(FailureCategory.EMPTY_RESPONSE, FailurePresenter.category(norm))
    }

    // ---- 11. Venice model capability compatibility (image vs inpaint) ----

    @Test
    fun veniceGenerationModelRejectsReferencesBeforeNetworkWhileEditModelAcceptsThem() = runBlocking {
        val genModel = ModelInfo.parse(dao.catalog(venice.id).first { it.id == "lustify-v8" }.raw, true)
        val editModel = ModelInfo.parse(dao.catalog(venice.id).first { it.id == "qwen-edit-uncensored" }.raw, true)
        assertFalse(VeniceImages.isEdit(genModel.raw))
        assertTrue(VeniceImages.isEdit(editModel.raw))
        val before = requests.size
        val face = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(4, 4))
        val genErr = runCatching { client.generateImages(venice, ImageRequest(genModel, "prompt", references = listOf(face))) }.exceptionOrNull()
        assertTrue(genErr is ApiFailure)
        assertEquals("generation model must reject reference before any HTTP call", before, requests.size)

        val editErr = runCatching { client.generateImages(venice, ImageRequest(editModel, "prompt", references = emptyList())) }.exceptionOrNull()
        assertTrue(editErr is ApiFailure)
        assertEquals("edit model without reference must reject before any HTTP call", before, requests.size)
    }

    // ---- Seedream 4.5 moderation vs Seedream 5.0 Pro unknown_status vs Timeout vs Network ----

    @Test
    fun errorClassificationSeparatesSeedreamModerationUnknownStatusTimeoutNetworkAnd4xx5xx() {
        val seedream45 = NormalizedError(
            ErrorKind.InvalidRequest,
            "InputTextSensitiveContentDetected: The request failed because the input text may contain sensitive information.",
            "OpenRouter",
            status = 400,
            raw = """{"error":{"code":"InputTextSensitiveContentDetected","message":"The request failed because the input text may contain sensitive information."}}""",
        )
        assertEquals(FailureCategory.CONTENT_BLOCKED, FailurePresenter.category(seedream45))
        assertEquals(ImageFailureKind.CONTENT_POLICY, FailurePresenter.imageKind(seedream45))

        val seedream50Unknown = NormalizedError(
            ErrorKind.RecoveryRequired,
            "Provider returned unknown image generation status (id=sr5-1, status=unknown)",
            "OpenRouter",
            status = 200,
            requestId = "req-sr5",
            raw = """{"id":"sr5-1","status":"unknown"}""",
        )
        assertEquals(FailureCategory.RECOVERY_REQUIRED, FailurePresenter.category(seedream50Unknown))
        assertEquals(ImageFailureKind.UNKNOWN_STATUS, FailurePresenter.imageKind(seedream50Unknown))
        assertEquals(FailureSource.TRANSPORT, FailurePresenter.present(seedream50Unknown, FailureOperation.IMAGE).source)

        val timeoutErr = SocketTimeoutException("read timed out").normalized("OpenRouter")
        assertEquals(FailureCategory.TIMEOUT, FailurePresenter.category(timeoutErr))
        assertNull(FailurePresenter.imageKind(timeoutErr))

        val netErr = UnknownHostException("Unable to resolve host").normalized("OpenRouter")
        assertEquals(FailureCategory.DNS, FailurePresenter.category(netErr))
        assertNull(FailurePresenter.imageKind(netErr))

        val badReq = NormalizedError(ErrorKind.InvalidRequest, "Bad ratio", "OpenRouter", status = 400, raw = """{"error":"Bad ratio"}""")
        assertEquals(FailureCategory.INVALID_REQUEST, FailurePresenter.category(badReq))
        assertEquals(ImageFailureKind.PROVIDER_REJECTED, FailurePresenter.imageKind(badReq))

        val serverErr = NormalizedError(ErrorKind.ServerError, "Internal error", "OpenRouter", status = 500, raw = """{"error":"Internal error"}""")
        assertEquals(FailureCategory.SERVER, FailurePresenter.category(serverErr))
        assertNull(FailurePresenter.imageKind(serverErr))
    }

    // ---- D6 PDF routing & Text replay commands ----

    @Test
    fun d6DocumentAttachmentAndReplayCommandsRouteAccurately() {
        val docCtx = RouterContext(
            type = ConversationType.CHARACTER,
            characterName = "Character 2",
            hasActiveImage = true,
            lastTurnWasImage = true,
            activeImageIsCharacter = true,
            attachedDocuments = 1,
            attachedImages = 0,
        )
        val routedDoc = MultimodalIntentRouter.route("зроби такий же або зміни", docCtx)
        assertEquals(ImageIntent.TEXT_RESPONSE, routedDoc.intent)
        assertFalse(CharacterIntentDecisionPolicy.needsModel(routedDoc, docCtx, "зроби такий же або зміни", false, false))

        val failedChar = RouterContext(ConversationType.CHARACTER, characterName = "Character 2", hasActiveImage = false, lastImageFailed = true)
        val failedMain = RouterContext(ConversationType.MAIN, hasActiveImage = false, lastImageFailed = true)
        listOf("ще раз", "повтори", "зроби знову").forEach { cmd ->
            assertEquals(ImageIntent.CHARACTER_PHOTO, MultimodalIntentRouter.route(cmd, failedChar).intent)
            assertEquals(ImageIntent.GENERATE_IMAGE, MultimodalIntentRouter.route(cmd, failedMain).intent)
        }
    }
}
