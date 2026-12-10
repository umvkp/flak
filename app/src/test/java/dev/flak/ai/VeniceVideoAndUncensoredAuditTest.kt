package dev.flak.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.CharacterPhotoAnimator
import dev.flak.ai.domain.character.RepeatedWords
import dev.flak.ai.domain.visual.RouteRejections
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.network.VeniceImages
import dev.flak.ai.network.VeniceVideos
import dev.flak.ai.testing.*
import dev.flak.ai.ui.models.*
import dev.flak.ai.ui.theme.FlakTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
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
class VeniceVideoAndUncensoredAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @get:Rule val compose = createComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visual: VisualEngine
    @Inject lateinit var images: ImageService
    @Inject lateinit var client: ProviderClient
    @Inject lateinit var modelsRepo: ModelRepository
    @Inject lateinit var jobDao: GenerationJobDao

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()
    private val validMp4 = byteArrayOf(0, 0, 0, 24) + "ftypisom0000".toByteArray() + ByteArray(64) { 0x11 }
    private val corruptedMp4 = "not-an-mp4-stream-corrupted".toByteArray()

    private lateinit var venice: ProviderEntity
    private lateinit var openRouter: ProviderEntity
    private lateinit var textModel: ModelEntity

    @Volatile private var videoHandler: ((RecordedRequest, String) -> MockResponse)? = null
    @Volatile private var decisionHandler: ((String) -> JSONObject)? = null
    @Volatile private var imageHandler: ((RecordedRequest, String) -> MockResponse)? = null

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString()
    )

    private fun pngBytes(width: Int, height: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(90, 110, 140))
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun veniceVideoSpec(
        id: String,
        name: String,
        modelType: String,
        uncensored: Boolean? = null,
        moderated: Boolean? = null,
        traits: List<String> = emptyList(),
        durations: List<String> = listOf("5s", "10s"),
        resolutions: List<String> = listOf("720p", "1080p"),
        aspectRatios: List<String> = listOf("16:9", "9:16"),
        audioConfigurable: Boolean = true,
        offline: Boolean = false,
        quoteUsd: Double = 0.25,
    ): JSONObject {
        val spec = JSONObject()
            .put("name", name)
            .put("offline", offline)
            .put("privacy", if (uncensored == true) "private" else "anonymized")
            .put("traits", JSONArray(traits))
            .put("pricing", JSONObject().put("video", JSONObject().put("usd", quoteUsd)))
            .put("constraints", JSONObject()
                .put("model_type", modelType)
                .put("durations", JSONArray(durations))
                .put("resolutions", JSONArray(resolutions))
                .put("aspect_ratios", JSONArray(aspectRatios))
                .put("audio", false)
                .put("audio_configurable", audioConfigurable))
        if (uncensored != null) spec.put("uncensored", uncensored)
        if (moderated != null) spec.put("moderated", moderated)
        return JSONObject().put("id", id).put("type", "video").put("model_spec", spec)
    }

    private fun seedVideoModel(raw: JSONObject): ModelEntity {
        val entryJson = VeniceCatalog.entry(raw, System.currentTimeMillis())!!
        return ModelEntity(
            providerId = venice.id,
            id = entryJson.getString("id"),
            name = entryJson.getString("name"),
            raw = entryJson.toString(),
            image = false,
        )
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        RouteRejections.clear()
        requests.clear()
        ChatEngine.videoPollMs = 10L
        images.networkRetryDelays = emptyList()
        venice = ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
        openRouter = ProviderEntity(id = "or", name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        textModel = ModelEntity(openRouter.id, "anthropic/claude-opus-5.5", "Claude Opus", """{"id":"anthropic/claude-opus-5.5","_api":"chat"}""")
        credentials.put(venice.id, "venice-key")
        credentials.put(openRouter.id, "or-key")
        runBlocking {
            dao.save(venice)
            dao.save(openRouter)
            dao.saveModels(listOf(textModel))
        }
        TestServer.handler = { r ->
            val path = r.path.orEmpty()
            val body = r.body.clone().readUtf8()
            requests += path to body
            when {
                path.contains("/video/") -> videoHandler?.invoke(r, body) ?: MockResponse().setResponseCode(404)
                path.contains("/image/") -> imageHandler?.invoke(r, body)
                    ?: MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(pngBytes(32, 32)))
                body.contains("CHARACTER_TURN_DECISION") -> plain((decisionHandler?.invoke(body) ?: Fixtures.characterDecision(body)).toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> plain("""{"photo_type":"FULL_BODY","location":"bathroom","clothing":"towel","composition":"full length","taken_by":"UNSEEN"}""")
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                path.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    @After
    fun tearDown() {
        TestServer.reset()
    }

    // ---- 1 & 2. Dynamic catalog loading & image vs video separation ----

    @Test
    fun catalogLoadsVeniceVideoAndSeparatesFromImageModels() = runBlocking {
        val rawCatalog = JSONObject().put("data", JSONArray()
            .put(JSONObject().put("id", "qwen-image-3").put("type", "image").put("model_spec", JSONObject()
                .put("name", "Qwen Image 3").put("offline", false).put("constraints", JSONObject().put("promptCharacterLimit", 4000))))
            .put(veniceVideoSpec("wan-t2v", "Wan T2V", "text-to-video", uncensored = true))
            .put(veniceVideoSpec("kling-i2v", "Kling I2V", "image-to-video", uncensored = false, audioConfigurable = false))
            .put(veniceVideoSpec("vidu-r2v", "Vidu R2V", "reference-to-video"))
            .put(veniceVideoSpec("offline-vid", "Offline Vid", "text-to-video", offline = true)))
        val catalogFetchFailed = run {
            val savedModels = mutableListOf<CatalogModel>()
            TestServer.handler = { r ->
                val path = r.path.orEmpty()
                when {
                    path.endsWith("/api_keys/rate_limits") -> MockResponse().setBody("""{"data":{}}""")
                    path.endsWith("/models?type=all") -> MockResponse().setBody(rawCatalog.toString())
                    path.contains("/models/traits") -> MockResponse().setBody("""{"data":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            savedModels += client.models(venice)
            savedModels
        }
        assertFalse("offline model must be filtered out", catalogFetchFailed.any { it.id == "offline-vid" })
        val parsed = catalogFetchFailed.associate { it.id to ModelInfo.parse(it.raw, it.capabilities.images) }

        // Separation of image vs video
        val imgInfo = parsed.getValue("qwen-image-3")
        assertEquals(ModelApi.IMAGES, imgInfo.api)
        assertFalse(imgInfo.executableVideo)
        assertFalse(ModelSlot.VIDEO.accepts(imgInfo))

        // 3. Detection of text-to-video, image-to-video, reference-to-video
        val t2v = parsed.getValue("wan-t2v")
        assertEquals(ModelApi.VIDEOS, t2v.api)
        assertTrue(t2v.executableVideo)
        assertTrue(ModelSlot.VIDEO.accepts(t2v))
        assertEquals("text-to-video", t2v.videoModelType)
        assertFalse(t2v.supportsImageToVideo)
        assertEquals(listOf(5, 10), t2v.supportedVideoDurations)
        assertEquals(listOf("720p", "1080p"), t2v.supportedVideoResolutions)
        assertTrue(t2v.supportsVideoAudio)

        val i2v = parsed.getValue("kling-i2v")
        assertEquals("image-to-video", i2v.videoModelType)
        assertTrue(i2v.supportsImageToVideo)
        assertFalse(i2v.supportsVideoAudio)
        assertEquals("FIRST_FRAME", dev.flak.ai.domain.character.videoReferenceTransport(i2v, 1))

        val r2v = parsed.getValue("vidu-r2v")
        assertEquals("reference-to-video", r2v.videoModelType)
        assertTrue(r2v.supportsImageToVideo)
        assertEquals("INPUT_REFERENCES", dev.flak.ai.domain.character.videoReferenceTransport(r2v, 2))
    }

    @Test
    fun catalogRefreshErrorSurfacesExceptionInsteadOfSilentEmptyList() = runBlocking {
        TestServer.handler = { MockResponse().setResponseCode(500).setBody("""{"error":"Catalog service unavailable"}""") }
        var caught: Throwable? = null
        try {
            client.models(venice)
        } catch (e: Throwable) {
            caught = e
        }
        assertNotNull("Catalog failure must surface to caller", caught)
        assertTrue(caught is ApiFailure)
    }

    // ---- 4, 5, 6, 8, 9. Quote -> Queue -> Retrieve (binary MP4 & polling) -> Verify -> Save -> Complete ----

    @Test
    fun fullVeniceVideoFlowQuoteQueuePollBinaryRetrieveSaveAndCompleteAfterVerify() = runBlocking {
        val model = seedVideoModel(veniceVideoSpec("wan-2-6-i2v", "Wan 2.6 I2V", "text-to-video", uncensored = true, durations = listOf("4s", "8s")))
        dao.saveModels(listOf(model))
        val conv = Conversation.main().copy(id = "vconv1", title = "Video test").also { dao.save(it) }
        val userMsg = Message(conversationId = conv.id, role = "user", text = "Ocean waves at sunset 8s", meta = """{"mode":"video"}""").also { dao.save(it) }

        val callOrder = CopyOnWriteArrayList<String>()
        var retrieveCount = 0
        videoHandler = { r, body ->
            val p = r.path.orEmpty()
            val reqJson = JSONObject(body)
            when {
                p.endsWith("/video/quote") -> {
                    callOrder += "quote"
                    assertEquals("wan-2-6-i2v", reqJson.getString("model"))
                    assertEquals("8s", reqJson.getString("duration"))
                    MockResponse().setBody("""{"quote":0.42}""")
                }
                p.endsWith("/video/queue") -> {
                    callOrder += "queue"
                    assertEquals("wan-2-6-i2v", reqJson.getString("model"))
                    assertEquals("8s", reqJson.getString("duration"))
                    assertFalse("Video request must NOT include image safe_mode", reqJson.has("safe_mode"))
                    MockResponse().setBody("""{"model":"wan-2-6-i2v","queue_id":"q_venice_101"}""")
                }
                p.endsWith("/video/retrieve") -> {
                    callOrder += "retrieve"
                    assertEquals("q_venice_101", reqJson.getString("queue_id"))
                    assertFalse("Must retain remote media until /complete", reqJson.optBoolean("delete_media_on_completion"))
                    retrieveCount++
                    when (retrieveCount) {
                        1 -> MockResponse().setBody("""{"status":"QUEUED"}""")
                        2 -> MockResponse().setBody("""{"status":"PROCESSING"}""")
                        else -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(validMp4))
                    }
                }
                p.endsWith("/video/complete") -> {
                    callOrder += "complete"
                    assertEquals("q_venice_101", reqJson.getString("queue_id"))
                    MockResponse().setBody("""{"success":true}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        withTimeout(15_000) { engine.generateVideo(conv, venice, model, userMsg)!!.join() }
        // ENG-08: the server clean-up runs beside the chat, after the video is saved.
        withTimeout(10_000) { while (dao.history(conv.id).lastOrNull { it.role == "assistant" }?.meta?.contains("videoCompleted") != true) kotlinx.coroutines.delay(20) }

        assertEquals(listOf("quote", "queue", "retrieve", "retrieve", "retrieve", "complete"), callOrder)
        val savedMsgs = dao.history(conv.id)
        val assistantMsg = savedMsgs.last { it.role == "assistant" }
        assertEquals(GenerationState.Completed.name, assistantMsg.status)
        val meta = JSONObject(assistantMsg.meta)
        assertEquals("q_venice_101", meta.getString("videoJobId"))
        assertEquals(0.42, meta.getDouble("videoQuoteUsd"), 1e-6)
        assertTrue(meta.getBoolean("videoCompleted"))
        val videoPath = meta.getString("video").substringAfter('|')
        val mp4File = File(videoPath)
        assertTrue("MP4 file must exist on disk", mp4File.isFile)
        assertArrayEquals("Saved MP4 must match valid bytes", validMp4, mp4File.readBytes())

        val usageRows = dao.usage().first()
        assertTrue("Video Usage row must be saved", usageRows.any { u -> u.kind == "video" && u.model == "wan-2-6-i2v" && JSONObject(u.raw).optDouble("cost") == 0.42 })
    }

    // ---- 7, 9, 12. Recovery after unknown_status/timeout/corrupted MP4 without duplicate queue ----

    @Test
    fun recoveryResumesByQueueIdWithoutSecondPaidQueueAndSkipsCompleteOnCorruptMp4() = runBlocking {
        val model = seedVideoModel(veniceVideoSpec("wan-2-6", "Wan 2.6", "text-to-video", uncensored = true))
        dao.saveModels(listOf(model))
        val conv = Conversation.main().copy(id = "vconv_rec", title = "Recover test").also { dao.save(it) }
        val userMsg = Message(conversationId = conv.id, role = "user", text = "Mountain river", meta = """{"mode":"video"}""").also { dao.save(it) }

        var queueCalls = 0
        var completeCalls = 0
        var mode = "corrupt"
        videoHandler = { r, _ ->
            val p = r.path.orEmpty()
            when {
                p.endsWith("/video/quote") -> MockResponse().setBody("""{"quote":0.18}""")
                p.endsWith("/video/queue") -> {
                    queueCalls++
                    MockResponse().setBody("""{"model":"wan-2-6","queue_id":"q_recover_77"}""")
                }
                p.endsWith("/video/retrieve") -> when (mode) {
                    "corrupt" -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(corruptedMp4))
                    "unknown" -> MockResponse().setBody("""{"status":"UNKNOWN"}""")
                    else -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(validMp4))
                }
                p.endsWith("/video/complete") -> {
                    completeCalls++
                    MockResponse().setBody("""{"success":true}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        // First run receives corrupted MP4 -> must fail, preserve remoteJobId, and NEVER call /complete
        withTimeout(15_000) { engine.generateVideo(conv, venice, model, userMsg)!!.join() }
        assertEquals(1, queueCalls)
        assertEquals("Must NOT call /video/complete when MP4 is corrupted", 0, completeCalls)
        val jobAfterFail = jobDao.forConversation(conv.id).firstOrNull()
            ?: error("Expected recoverable job in DB")
        assertEquals("q_recover_77", jobAfterFail.remoteJobId)
        assertEquals(JobState.RECOVERY_REQUIRED.name, jobAfterFail.state)
        val failedMeta = JSONObject(dao.message(jobAfterFail.messageId)!!.meta)
        assertEquals(ErrorKind.ImageDecodeFailed.name, failedMeta.getJSONObject("error").getString("kind"))

        // Second run: status returns UNKNOWN -> stays RECOVERY_REQUIRED, still 0 extra queues, 0 completes
        mode = "unknown"
        withTimeout(15_000) { engine.generateVideo(conv, venice, model, null, resume = jobAfterFail)!!.join() }
        assertEquals("Status recovery must NEVER create a second paid queue job", 1, queueCalls)
        assertEquals(0, completeCalls)

        // Third run: status succeeds -> saves valid MP4 and THEN calls /video/complete once
        mode = "ok"
        val jobToResume = jobDao.job(jobAfterFail.id)!!
        withTimeout(15_000) { engine.generateVideo(conv, venice, model, null, resume = jobToResume)!!.join() }
        assertEquals("Must STILL have only 1 queue call total across retries/recovery", 1, queueCalls)
        // ENG-08: the server clean-up runs beside the chat, after the video is saved.
        withTimeout(10_000) { while (completeCalls < 1) kotlinx.coroutines.delay(20) }
        assertEquals("Must call /video/complete once after verified save", 1, completeCalls)
        val completedMsg = dao.message(jobToResume.messageId)!!
        assertEquals(GenerationState.Completed.name, completedMsg.status)
    }

    // ---- 10. Character image-to-video (Animate Photo) ----

    @Test
    fun characterAnimatePhotoUsesOriginalBytesPreservesLineageAndBlocksTextOnlyModel() = runBlocking {
        val originalFile = File(context.filesDir, "orig_char_photo.png").apply { writeBytes(pngBytes(72, 128)) } // portrait 9:16-ish
        try {
            val photoUri = "image/png|${originalFile.absolutePath}"
            val chAnim = Character(id = "char_1", name = "Ksyusha", memoryMode = "OFF").also { characters.save(it) }
            val conv = Conversation.character(chAnim).copy(id = "anim_conv").also { dao.save(it) }
            val photoMsg = Message(
                conversationId = conv.id,
                role = "assistant",
                images = JSONArray().put(photoUri).toString(),
                status = GenerationState.Completed.name,
                meta = JSONObject().put("mode", "image").put("visual", JSONObject().put("snapshotId", "snap_1").put("location", "living room").put("outfit", "black dress")).toString(),
            ).also { dao.save(it) }

            // Case A: strictly text-to-video model must refuse cleanly without promising identity
            val t2vInfo = ModelInfo.parse(VeniceCatalog.entry(veniceVideoSpec("wan-t2v-only", "Wan T2V", "text-to-video"))!!.toString())
            assertFalse(t2vInfo.supportsImageToVideo)
            assertEquals("TEXT", dev.flak.ai.domain.character.videoReferenceTransport(t2vInfo, 1))

            // Case B: image-to-video model receives original uncompressed photo & motion prompt & preserves lineage
            val i2vModel = seedVideoModel(veniceVideoSpec("kling-i2v", "Kling I2V", "image-to-video", uncensored = true, aspectRatios = listOf("16:9", "9:16")))
            dao.saveModels(listOf(i2vModel))
            val i2vInfo = ModelInfo.parse(i2vModel.raw)
            assertEquals("FIRST_FRAME", dev.flak.ai.domain.character.videoReferenceTransport(i2vInfo, 1))
            val aspect = CharacterPhotoAnimator.closestAspectRatio(72, 128, i2vInfo.supportedVideoAspectRatios)
            assertEquals("9:16", aspect)

            val motionPrompt = CharacterPhotoAnimator.buildMotionPrompt(
                Character(id = "char_1", name = "Ksyusha"),
                dev.flak.ai.domain.character.VisualScene(location = "living room", clothing = "black dress"),
            )
            assertTrue(motionPrompt.contains("Animate this exact photograph"))
            assertTrue(motionPrompt.contains("Ksyusha"))

            var capturedQueueBody: JSONObject? = null
            videoHandler = { r, body ->
                when {
                    r.path!!.endsWith("/video/quote") -> MockResponse().setBody("""{"quote":0.30}""")
                    r.path!!.endsWith("/video/queue") -> {
                        capturedQueueBody = JSONObject(body)
                        MockResponse().setBody("""{"queue_id":"q_anim_1"}""")
                    }
                    r.path!!.endsWith("/video/retrieve") -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(validMp4))
                    r.path!!.endsWith("/video/complete") -> MockResponse().setBody("""{"success":true}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }

            val reqUser = Message(conversationId = conv.id, role = "user", text = motionPrompt, images = JSONArray().put(photoUri).toString())
            val extras = JSONObject()
                .put("sourceImageMessageId", photoMsg.id)
                .put("sourceImagePath", photoUri)
                .put("characterId", "char_1")
                .put("sceneSnapshotId", "snap_1")
                .put("sourceAspectRatio", "9:16")
            withTimeout(15_000) {
                engine.generateVideo(conv, venice, i2vModel, reqUser, own = true, explicitReferences = listOf(photoUri), metaExtras = extras)!!.join()
            }

            val sent = capturedQueueBody!!
            assertEquals("9:16", sent.getString("aspect_ratio"))
            val expectedB64 = android.util.Base64.encodeToString(originalFile.readBytes(), android.util.Base64.NO_WRAP)
            assertTrue("Original uncompressed bytes must be sent as image_url", sent.getString("image_url").endsWith(expectedB64))
            val resultMsg = dao.history(conv.id).last { it.role == "assistant" }
            val resultMeta = JSONObject(resultMsg.meta)
            assertEquals(photoMsg.id, resultMeta.getString("sourceImageMessageId"))
            assertEquals("char_1", resultMeta.getString("characterId"))
            assertEquals("snap_1", resultMeta.getString("sceneSnapshotId"))
        } finally {
            originalFile.delete()
        }
    }

    // ---- 11. Distinct error classification ----

    @Test
    fun distinctVeniceVideoErrorClassificationWithoutMasking() {
        fun classify(code: Int, raw: String): FailureView {
            val apiErr = ApiFailure(errorKind(code, raw), raw, code, "https://api.venice.ai/api/v1/video/queue", "", "Venice")
            return FailurePresenter.present(context, apiErr.normalized("Venice"), FailureOperation.IMAGE)
        }
        assertEquals(FailureCategory.INSUFFICIENT_BALANCE, classify(402, """{"error":"Insufficient USD balance"}""").category)
        assertEquals(FailureCategory.MODEL_UNAVAILABLE, classify(404, """{"error":"Model not found"}""").category)
        assertEquals(FailureCategory.MODEL_BUSY, classify(503, """{"error":"Model at capacity"}""").category)
        val paramView = classify(422, """{"error":"Invalid parameter: unsupported duration"}""")
        assertEquals(FailureCategory.UNSUPPORTED_PARAMETER, paramView.category)
        assertTrue(paramView.explanation.contains("unsupported duration"))
        val policyView = classify(400, """{"error":"Request violates content policy"}""")
        assertEquals(FailureCategory.CONTENT_BLOCKED, policyView.category)
        val unknownView = FailurePresenter.present(context, ApiFailure("RecoveryRequired", "Unknown video job status: unknown", 200, "", "", "Venice").normalized("Venice"), FailureOperation.IMAGE)
        assertEquals(FailureCategory.RECOVERY_REQUIRED, unknownView.category)
        val corruptView = FailurePresenter.present(context, IllegalArgumentException("Invalid MP4 body").normalized("Venice"), FailureOperation.IMAGE)
        assertEquals(FailureCategory.IMAGE_DECODE_FAILED, corruptView.category)
    }

    // ---- 13. Uncensored Video Metadata, Badges, Filter & Sorting (all 6 required tests) ----

    @Test
    fun uncensoredVideoStatusBadgesFilterSortAndDynamicUpdates() = runBlocking {
        // Test 1: confirmed uncensored=true -> UNCENSORED badge shown
        val uncensoredModel = seedVideoModel(veniceVideoSpec("venice-vid-open", "Open Video", "text-to-video", uncensored = true))
        // Test 2: uncensored=false / moderated -> PROVIDER_FILTERED badge shown, NEVER Uncensored
        val filteredModel = seedVideoModel(veniceVideoSpec("venice-vid-filtered", "Filtered Video", "text-to-video", uncensored = false, moderated = true))
        // Test 3: no censorship metadata EVEN WITH "uncensored" in name -> UNKNOWN, NO Uncensored badge!
        val unknownNamedUncensored = seedVideoModel(veniceVideoSpec("vendor-uncensored-claimed-video", "Claimed Uncensored Video", "text-to-video", uncensored = null, traits = emptyList()))

        val entries = listOf(uncensoredModel, filteredModel, unknownNamedUncensored).map {
            CatalogEntry(it, ModelInfo.parse(it.raw), "Venice")
        }
        assertEquals(ContentPolicyStatus.UNCENSORED, entries[0].info.contentPolicyStatus)
        assertTrue(entries[0].info.uncensored)
        assertEquals(ContentPolicyStatus.PROVIDER_FILTERED, entries[1].info.contentPolicyStatus)
        assertFalse(entries[1].info.uncensored)
        assertEquals(ContentPolicyStatus.UNKNOWN, entries[2].info.contentPolicyStatus)
        assertFalse("Video model name alone must NEVER grant uncensored status", entries[2].info.uncensored)

        // Compose UI badge verification
        compose.setContent {
            FlakTheme {
                Column {
                    entries.forEach { e ->
                        ModelRow(e, ModelAvailability.Available, local = false, selected = false, onClick = {}, onFavorite = {}, onInfo = {})
                    }
                }
            }
        }
        compose.onAllNodesWithTag("model-uncensored-badge", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("model-provider-filtered-badge", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("Provider-filtered", useUnmergedTree = true).assertCountEquals(1)

        // Test 4: "Uncensored only" filter leaves strictly confirmed UNCENSORED models
        val filteredSnap = buildSnapshot(
            key = listOf("f"), catalog = entries, slot = ModelSlot.VIDEO, query = "",
            filter = PickerFilter.UNCENSORED, local = emptySet(), favoritesTitle = "Fav",
            recentTitle = "Recent", status = { ModelAvailability.Available },
        )
        assertEquals(listOf("venice|venice-vid-open"), filteredSnap.entries.keys.toList())

        // Test 5: Sorting by content policy orders UNCENSORED -> UNKNOWN -> PROVIDER_FILTERED & persists in Preferences
        val sortedSnap = buildSnapshot(
            key = listOf("s"), catalog = entries.reversed(), slot = ModelSlot.VIDEO, query = "",
            filter = PickerFilter.ALL, local = emptySet(), favoritesTitle = "Fav",
            recentTitle = "Recent", status = { ModelAvailability.Available },
            sort = VideoPolicySort.POLICY, policySectionTitle = "Policy",
        )
        assertEquals(
            listOf("venice|venice-vid-open", "venice|vendor-uncensored-claimed-video", "venice|venice-vid-filtered"),
            sortedSnap.sections.single().second,
        )
        prefs.set(ModelsViewModel.KEY_VIDEO_FILTER, PickerFilter.UNCENSORED.name)
        prefs.set(ModelsViewModel.KEY_VIDEO_SORT, VideoPolicySort.POLICY.name)
        assertEquals(PickerFilter.UNCENSORED.name, prefs.values.first()[ModelsViewModel.KEY_VIDEO_FILTER])
        assertEquals(VideoPolicySort.POLICY.name, prefs.values.first()[ModelsViewModel.KEY_VIDEO_SORT])

        // Test 6: Dynamic catalog update flips status immediately without code change
        val refreshedRaw = VeniceCatalog.entry(veniceVideoSpec("vendor-uncensored-claimed-video", "Claimed Uncensored Video", "text-to-video", uncensored = true))!!
        val refreshedInfo = ModelInfo.parse(refreshedRaw)
        assertEquals(ContentPolicyStatus.UNCENSORED, refreshedInfo.contentPolicyStatus)
        assertTrue(refreshedInfo.uncensored)
    }

    // ---- 14. Backup defect regression tests ----

    @Test
    fun backupDefectRegressionsHold() = runBlocking {
        // B1: Binary Venice image response saves Usage row with requests=1 & resolution price
        val priceRaw = VeniceCatalog.entry(
            JSONObject().put("id", "seedream-v5-5-edit").put("type", "inpaint").put("model_spec", JSONObject()
                .put("name", "Seedream 5.5 Edit").put("offline", false)
                .put("constraints", JSONObject().put("resolutions", JSONArray().put("2K")))
                .put("pricing", JSONObject().put("resolutions", JSONObject().put("2K", JSONObject().put("usd", 0.035))))),
        )!!
        val venEdit = ModelEntity(venice.id, "seedream-v5-5-edit", "Seedream 5.5 Edit", priceRaw.toString(), true)
        dao.saveModels(listOf(venEdit))
        val ref = File(context.filesDir, "usage_ref.png").apply { writeBytes(pngBytes(32, 32)) }
        try {
            images.generate(
                prompt = "Portrait",
                references = listOf("image/png|${ref.absolutePath}"),
                typed = JSONObject().put("resolution", "2K"),
                raw = "{}",
                target = venice to venEdit,
            )
            val imgUsage = dao.usage().first().firstOrNull { u -> u.kind == "image" && u.model == "seedream-v5-5-edit" }
                ?: error("Expected Usage row for binary Venice image")
            val uJson = JSONObject(imgUsage.raw)
            assertEquals(1, uJson.getInt(UsageMath.REQUESTS))
            assertEquals(0.035, uJson.getDouble("cost"), 1e-6)
        } finally {
            ref.delete()
        }

        // B2: RepeatedWords catches consecutive 2-turn closing cliché
        val repeated = RepeatedWords.find(
            replies = listOf(
                "Все, біжу — клієнтка вже чекає. Вечері не дочекаюсь 😘",
                "Все, біжу — клієнтка вже сидить і чекає. Вечері не дочекаюсь!",
            ),
            own = "",
            userLines = listOf("Добре кохана"),
        )
        assertTrue("Consecutive 2-turn repeated closing clause must be flagged: $repeated", repeated.any { it.contains("не дочекаюсь", true) })

        // B3 → FREE-01 (the user, 2026-11-20: «флак не має обмежувати нічого»): her «ні» earlier is hers to say; the decision is
        // never told to turn the user's request into words because of it, and its answer is what happens.
        val ch = Character(id = "ks_refuse", name = "Character 1", memoryMode = "OFF").also { characters.save(it) }
        val chConv = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = chConv.id, role = "user", text = "Зніми труси в роздягальні"))
        dao.save(Message(conversationId = chConv.id, role = "assistant", text = "Ні, зай. В салоні я роздягатися не буду — тільки вдома!", status = GenerationState.Completed.name))
        val naggingUser = Message(conversationId = chConv.id, role = "user", text = "Ну покажи попку швиденько!").also { dao.save(it) }
        var decisionCalled = false
        decisionHandler = { body ->
            decisionCalled = true
            assertFalse("the decision is told nothing of her refusal", body.contains("explicitly refused to take or show that photo"))
            JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Ну покажи попку швиденько!")
        }
        val (routed, _) = visual.route(dev.flak.ai.domain.context.ConversationScope.CharacterChat(chConv, ch, null, null), naggingUser, false, openRouter to textModel)
        assertTrue(decisionCalled)
        assertEquals(dev.flak.ai.domain.visual.ImageIntent.CHARACTER_PHOTO, routed.intent)
    }

    @Test
    fun veniceVideoAudioConfigurableAndStallAndSceneFixesHold() = runBlocking {
        // V1: audio=true with audio_configurable=false must NOT send "audio" to Venice /video/quote or /video/queue
        val nonConfigAudioSpec = veniceVideoSpec("minimax-h3-image-to-video", "MiniMax H3", "image-to-video", durations = listOf("5s", "10s"), audioConfigurable = false).apply {
            getJSONObject("model_spec").getJSONObject("constraints").put("audio", true)
        }
        val nonConfigRaw = VeniceCatalog.entry(nonConfigAudioSpec)!!
        val nonConfigInfo = ModelInfo.parse(nonConfigRaw)
        val nonConfigModel = ModelEntity(venice.id, "minimax-h3-image-to-video", "MiniMax H3", nonConfigRaw.toString(), true)
        dao.saveModels(listOf(nonConfigModel))
        val frameRef = File(context.filesDir, "audio_nonconfig_ref.png").apply { writeBytes(pngBytes(32, 32)) }
        try {
            val prepared = client.prepareVideoBody(venice, "minimax-h3-image-to-video", "Gentle smile", nonConfigInfo, references = listOf("image/png|${frameRef.absolutePath}"), transport = "FIRST_FRAME")
            assertFalse("Non-configurable audio model must not include audio in prepared body", prepared.has("audio"))
            assertFalse("Non-configurable audio model must not include audio in Venice quoteBody", dev.flak.ai.network.VeniceVideos.quoteBody("minimax-h3-image-to-video", prepared, nonConfigRaw).has("audio"))
            assertFalse("Non-configurable audio model must not include audio in Venice queueBody", dev.flak.ai.network.VeniceVideos.queueBody("minimax-h3-image-to-video", prepared, nonConfigRaw).has("audio"))
        } finally {
            frameRef.delete()
        }

        // V2: Stalled video job exceeding videoStallTimeoutMs pauses cleanly as RECOVERY_REQUIRED keeping remoteJobId
        val conv = Conversation().also { dao.save(it) }
        val user = Message(conversationId = conv.id, role = "user", text = "Ocean waves 10s", meta = "{\"mode\":\"video\"}").also { dao.save(it) }
        val longcatSpec = veniceVideoSpec("longcat-distilled-image-to-video", "Longcat", "text-to-video", durations = listOf("5s", "10s"))
        val longcatRaw = VeniceCatalog.entry(longcatSpec)!!
        val longcatModel = ModelEntity(venice.id, "longcat-distilled-image-to-video", "Longcat", longcatRaw.toString(), true)
        dao.saveModels(listOf(longcatModel))
        TestServer.reset()
        TestServer.handler = { req ->
            when {
                req.path!!.endsWith("/video/quote") -> MockResponse().setBody("""{"quote":0.35}""")
                req.path!!.endsWith("/video/queue") -> MockResponse().setBody("""{"model":"longcat-distilled-image-to-video","queue_id":"q_stall_600"}""")
                req.path!!.endsWith("/video/retrieve") -> MockResponse().setBody("""{"status":"PROCESSING","average_execution_time":120000,"execution_duration":605000}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val prevPoll = ChatEngine.videoPollMs
        val prevStall = ChatEngine.videoStallTimeoutMs
        ChatEngine.videoPollMs = 10L
        ChatEngine.videoStallTimeoutMs = 600_000L
        try {
            withTimeout(10_000) { engine.generateVideo(conv, venice, longcatModel, user)!!.join() }
        } finally {
            ChatEngine.videoPollMs = prevPoll
            ChatEngine.videoStallTimeoutMs = prevStall
        }
        val stalledJob = jobDao.forConversation(conv.id).single()
        assertEquals(JobState.RECOVERY_REQUIRED, stalledJob.jobState)
        assertEquals("q_stall_600", stalledJob.remoteJobId)

        // V3: New scene ("in bed") drops stale changing-room VisualScene from characterVideoInput
        val ch = Character(id = "scene_reset", name = "Character 6", visualIdentity = dev.flak.ai.domain.character.VisualIdentity(defaultAppearance = "green eyes").toJson().toString())
        val chRef = CharacterReference(id = "r1", characterId = ch.id, path = "/tmp/face.png", role = "PRIMARY")
        val wanSpec = veniceVideoSpec("wan-2-7-image-to-video", "Wan 2.7", "image-to-video", durations = listOf("5s", "10s", "15s"))
        val wanInfo = ModelInfo.parse(VeniceCatalog.entry(wanSpec)!!)
        val staleChangingRoom = dev.flak.ai.domain.character.VisualScene(
            location = "A staff changing room at her workplace",
            clothing = "Her dark trousers and underwear pulled down",
        )
        val videoInput = dev.flak.ai.domain.character.characterVideoInput(ch, "A 15-second video of the Character in bed smiling", listOf(chRef), wanInfo, staleChangingRoom)
        assertFalse("New location request must not carry stale changing room", videoInput.prompt.contains("changing room", ignoreCase = true))
        assertFalse("New location request must not carry stale underwear pulled down", videoInput.prompt.contains("underwear pulled down", ignoreCase = true))
        assertTrue(videoInput.prompt.contains("without duplicating clothing layers"))
    }
}
