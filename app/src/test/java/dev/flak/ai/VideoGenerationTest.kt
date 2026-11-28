package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.*
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.ui.models.declaresAdultContent
import dev.flak.ai.testing.*
import javax.inject.Inject
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class VideoGenerationTest {
    @Test fun disabledMediaModulesHideTheirModelCategories() {
        val settings = mapOf(MediaModule.VIDEO.key to "false", MediaModule.PHOTO.key to "false", MediaModule.AUDIO.key to "false")
        assertFalse(ModelSlot.VIDEO.enabled(settings))
        assertFalse(ModelSlot.IMAGE.enabled(settings))
        assertTrue(ModelSlot.TEXT.enabled(settings))
        assertTrue(ModelSlot.RESEARCH.enabled(settings))
        assertTrue(ModelSlot.VIDEO.enabled(emptyMap()))
    }
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var client: ProviderClient
    private val raw = """{"id":"google/veo-3.1-lite","name":"Google: Veo 3.1 Lite","_api":"videos","supported_durations":[8,4,6],"supported_resolutions":["720p","1080p"],"supported_aspect_ratios":["16:9","9:16"]}"""
    private val provider get() = ProviderEntity(id = "video", name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
    private val model get() = ModelEntity(id = "google/veo-3.1-lite", providerId = provider.id, name = "Google: Veo 3.1 Lite", raw = raw)
    @Before fun setup() { hilt.inject(); TestServer.reset(); credentials.put(provider.id, "test-video-key") }
    @After fun cleanup() { TestServer.reset() }
    private suspend fun seed(): Pair<Conversation, Message> {
        dao.save(provider); dao.saveModels(listOf(model))
        val c = Conversation()
        dao.save(c)
        val user = Message(conversationId = c.id, role = "user", text = "A paper boat floating on calm water", meta = "{\"mode\":\"video\"}")
        dao.save(user)
        return c to user
    }
    private fun complete() {
        TestServer.handler = { r -> when {
            r.method == "POST" -> MockResponse().setResponseCode(202).setBody("""{"id":"job_123","status":"pending","polling_url":"https://evil.test/steal"}""")
            r.path!!.contains("/content") -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(okio.Buffer().write(byteArrayOf(0,0,0,24) + "ftypisom0000".toByteArray()))
            else -> MockResponse().setBody("""{"status":"completed","unsigned_urls":["https://evil.test/steal"]}""")
        } }
    }
    @Test fun catalogVideoIsNotVideoInputOrAnImageHint() = runBlocking {
        TestServer.handler = { r -> MockResponse().setBody(if (r.path!!.endsWith("videos/models")) """{"data":[$raw]}""" else """{"data":[]}""") }
        val info = ModelInfo.parse(client.models(provider).single().raw)
        assertEquals(ModelApi.VIDEOS, info.api)
        assertTrue(ModelSlot.VIDEO.accepts(info)); assertFalse(ModelSlot.TEXT.accepts(info)); assertFalse(ModelSlot.IMAGE.accepts(info))
        assertEquals(Support.SUPPORTED, info.capabilityMatrix()[Capability.VIDEO_GENERATION])
        assertFalse(ModelSlot.VIDEO.accepts(ModelInfo.parse("""{"id":"vision","architecture":{"input_modalities":["video"],"output_modalities":["text"]}}""")))
        val topLevel = ModelInfo.parse("""{"id":"generator","input_modalities":["text"],"output_modalities":["video"],"content_rating":"18+"}""")
        assertFalse(ModelSlot.VIDEO.accepts(topLevel)) // Metadata alone cannot use the dedicated videos API.
        assertEquals(Support.SUPPORTED, topLevel.capabilityMatrix()[Capability.VIDEO_GENERATION])
        assertTrue(topLevel.declaresAdultContent())
        assertFalse(ModelSlot.VIDEO.accepts(ModelInfo.parse("""{"id":"chat-video","_api":"videos","supported_durations":[]}""")))
    }
    @Test fun submitPollDownloadPersistsOneResultAndNeverUsesUntrustedUrls(): Unit = runBlocking {
        val (c, user) = seed(); complete()
        withTimeout(15_000) { engine.generateVideo(c, provider, model, user)!!.join() }
        val answer = dao.history(c.id).last()
        assertEquals(GenerationState.Completed.name, answer.status)
        val file = java.io.File(JSONObject(answer.meta).getString("video").substringAfter('|'))
        assertTrue(file.isFile)
        assertEquals("job_123", jobs.forMessage(answer.id)!!.remoteJobId)
        assertEquals(LibraryKind.VIDEO, dao.libraryItemsForConversation(c.id).single().kind)
        assertEquals(1, TestServer.requests.count { it.method == "POST" })
        val payload = JSONObject(TestServer.requests.first { it.method == "POST" }.body.clone().readUtf8())
        assertEquals(4, payload.getInt("duration")); assertEquals("720p", payload.getString("resolution"))
        assertTrue(TestServer.requests.mapNotNull { it.path }.all { it.startsWith("/v1/videos") })
        assertTrue(engine.active.value.isEmpty()); file.delete()
    }
    /** VIDEO-04: a busy answer while the provider makes the video is waited out; the video is still delivered, charged once. */
    @Test fun aBusyStatusOrDownloadIsWaitedOutNotTheEndOfAPaidVideo(): Unit = runBlocking {
        val (c, user) = seed()
        dev.flak.ai.domain.ChatEngine.videoPollMs = 20
        var statuses = 0; var downloads = 0
        TestServer.handler = { r -> when {
            r.method == "POST" -> MockResponse().setResponseCode(202).setBody("""{"id":"job_429","status":"pending"}""")
            r.path!!.contains("/content") -> if (++downloads == 1) MockResponse().setResponseCode(429).setBody("rate limited")
                else MockResponse().setHeader("Content-Type", "video/mp4").setBody(okio.Buffer().write(byteArrayOf(0,0,0,24) + "ftypisom0000".toByteArray()))
            else -> when (++statuses) {
                1 -> MockResponse().setResponseCode(429).setBody("""{"error":{"code":429,"message":"Rate limit exceeded"}}""")
                2 -> MockResponse().setResponseCode(502).setBody("bad gateway")
                else -> MockResponse().setBody("""{"status":"completed"}""")
            }
        } }
        try { withTimeout(15_000) { engine.generateVideo(c, provider, model, user)!!.join() } }
        finally { dev.flak.ai.domain.ChatEngine.videoPollMs = 30_000L }
        val answer = dao.history(c.id).last()
        assertEquals(GenerationState.Completed.name, answer.status)
        assertEquals(1, TestServer.requests.count { it.method == "POST" })
        assertEquals(3, statuses); assertEquals(2, downloads)
        java.io.File(JSONObject(answer.meta).getString("video").substringAfter('|')).delete()
    }

    @Test fun aRefusedStatusStillEndsTheVideo(): Unit = runBlocking {
        val (c, user) = seed()
        TestServer.handler = { r -> if (r.method == "POST") MockResponse().setResponseCode(202).setBody("""{"id":"job_401","status":"pending"}""")
            else MockResponse().setResponseCode(401).setBody("bad key") }
        withTimeout(15_000) { engine.generateVideo(c, provider, model, user)!!.join() }
        assertEquals(GenerationState.Failed.name, dao.history(c.id).last().status)
        assertEquals(1, TestServer.requests.count { it.method == "GET" && it.path!!.contains("job_401") })
    }

    @Test fun ambiguousSubmitIsNeverAutomaticallyReplayed() = runBlocking {
        val (c, user) = seed()
        TestServer.handler = { MockResponse().setResponseCode(503).setBody("service unavailable") }
        withTimeout(15_000) { engine.generateVideo(c, provider, model, user)!!.join() }
        assertEquals(1, TestServer.requests.size)
        assertEquals(JobState.RECOVERY_REQUIRED, jobs.forConversation(c.id).single().jobState)
        assertEquals(GenerationState.Failed.name, dao.history(c.id).last().status)
        assertTrue(engine.active.value.isEmpty())
    }
    @Test fun invalidLocalReferenceFailsBeforeSendingAndNeedsNoRecovery() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = java.io.File(ctx.filesDir, "invalid-video-reference.png")
        file.writeText("not an image")
        try {
            val character = Character(id = "invalid-video-character", name = "Character 2")
            characters.save(character)
            characters.save(CharacterReference(id = "invalid-video-face", characterId = character.id,
                path = file.absolutePath, role = "PRIMARY"))
            val c = Conversation.character(character)
            dao.save(c); dao.save(provider)
            val imageVideo = model.copy(raw = JSONObject(raw).put("architecture",
                JSONObject().put("input_modalities", org.json.JSONArray().put("text").put("image"))
                    .put("output_modalities", org.json.JSONArray().put("video"))).toString())
            dao.saveModels(listOf(imageVideo))
            val user = Message(conversationId = c.id, role = "user", text = "Зніми відео", meta = "{\"mode\":\"video\"}")
            dao.save(user)
            withTimeout(15_000) { engine.generateVideo(c, provider, imageVideo, user)!!.join() }
            assertEquals(JobState.FAILED, jobs.forConversation(c.id).single().jobState)
            assertEquals(GenerationState.Failed.name, dao.history(c.id).last().status)
            assertTrue(TestServer.requests.none { it.method == "POST" })
        } finally { file.delete() }
    }
    @Test fun stopPersistsRemoteIdAndResumeOnlyPollsWithoutAnotherCharge(): Unit = runBlocking {
        val (c, user) = seed()
        TestServer.handler = { r -> MockResponse().setBody(if (r.method == "POST") """{"id":"job_123","status":"pending"}""" else """{"status":"in_progress"}""") }
        val active = engine.generateVideo(c, provider, model, user)!!
        assertNull(engine.generateVideo(c, provider, model, user))
        withTimeout(15_000) { while (jobs.forConversation(c.id).firstOrNull()?.remoteJobId.isNullOrBlank()) delay(20) }
        engine.cancelAndJoin(c.id); active.join()
        val stopped = jobs.forConversation(c.id).single()
        assertEquals(JobState.CANCELLED, stopped.jobState)
        assertEquals("job_123", stopped.remoteJobId)
        val posts = TestServer.requests.count { it.method == "POST" }
        complete()
        withTimeout(15_000) { engine.generateVideo(c, provider, model, null, stopped)!!.join() }
        assertEquals(posts, TestServer.requests.count { it.method == "POST" })
        val answer = dao.history(c.id).last()
        assertEquals(GenerationState.Completed.name, answer.status)
        java.io.File(JSONObject(answer.meta).getString("video").substringAfter('|')).delete()
    }
    @Test fun invalidDownloadIsNotPublishedAsVideo() = runBlocking {
        val (c, user) = seed()
        TestServer.handler = { r -> when {
            r.method == "POST" -> MockResponse().setBody("""{"id":"job_123"}""")
            r.path!!.contains("/content") -> MockResponse().setHeader("Content-Type", "video/mp4").setBody("not-a-real-video-content")
            else -> MockResponse().setBody("""{"status":"completed"}""")
        } }
        withTimeout(15_000) { engine.generateVideo(c, provider, model, user)!!.join() }
        val answer = dao.history(c.id).last()
        assertEquals(GenerationState.Failed.name, answer.status)
        assertFalse(JSONObject(answer.meta).has("video"))
        assertTrue(dao.libraryItemsForConversation(c.id).isEmpty())
    }
    @Test fun characterVideoPostCarriesAppearanceAndNativeReferenceBytes() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = java.io.File(ctx.filesDir, "character-video-ref.png")
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).apply {
            file.outputStream().use { compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            recycle()
        }
        try {
            val character = Character(id = "video-character", name = "Character 2",
                description = "PRIVATE_BIO", canon = "PRIVATE_CANON", instructions = "PRIVATE_INSTRUCTIONS",
                profile = """{"identity":"PRIVATE_PROFILE"}""",
                visualIdentity = dev.flak.ai.domain.character.VisualIdentity(defaultAppearance = "distinctive cheek freckles and auburn hair").toJson().toString())
            characters.save(character)
            characters.save(CharacterReference(id = "video-face", characterId = character.id, path = file.absolutePath, role = "PRIMARY"))
            val c = Conversation.character(character)
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "PRIVATE_HISTORY",
                images = """["image/png|/PRIVATE_UNRELATED_ATTACHMENT.png"]"""))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = character.id, content = "PRIVATE_MEMORY"))
            visual.save(VisualState(conversationId = c.id, characterId = character.id,
                scene = dev.flak.ai.domain.character.VisualScene(location = "garden", clothing = "blue shirt").toJson()
                    .put("private_note", "PRIVATE_SCENE_METADATA").toString(), context = """{"text":"PRIVATE_CONTEXT"}"""))
            val imageVideo = model.copy(raw = JSONObject(raw).put("architecture",
                JSONObject().put("input_modalities", org.json.JSONArray().put("text").put("image"))
                    .put("output_modalities", org.json.JSONArray().put("video"))).toString())
            dao.save(provider); dao.saveModels(listOf(imageVideo))
            val user = Message(conversationId = c.id, role = "user", text = "Character 2, зніми відео на вулиці", meta = "{\"mode\":\"video\"}")
            dao.save(user)
            TestServer.handler = { MockResponse().setResponseCode(503).setBody("service unavailable") }
            withTimeout(15_000) { engine.generateVideo(c, provider, imageVideo, user)!!.join() }
            assertTrue("No POST; answer=${dao.history(c.id).last()}; jobs=${jobs.forConversation(c.id)}; requests=${TestServer.requests.map { it.path }}",
                TestServer.requests.any { it.method == "POST" })
            val request = TestServer.requests.single { it.method == "POST" }
            val payload = JSONObject(request.body.clone().readUtf8())
            assertTrue(payload.getString("prompt").contains("distinctive cheek freckles and auburn hair"))
            assertTrue(payload.getString("prompt").contains(user.text))
            assertTrue(payload.getString("prompt").contains("place: garden"))
            assertTrue(payload.getString("prompt").contains("outfit: blue shirt"))
            assertFalse(payload.toString().contains("PRIVATE_"))
            assertFalse(payload.has("messages"))
            assertTrue(payload.getString("prompt").length < 1800)
            val refs = payload.getJSONArray("input_references")
            assertEquals(1, refs.length())
            assertTrue(refs.getJSONObject(0).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
            assertEquals(dev.flak.ai.network.ImageInput.dataUrl("image/png|${file.absolutePath}"),
                refs.getJSONObject(0).getJSONObject("image_url").getString("url"))
            val meta = JSONObject(dao.history(c.id).last().meta)
            assertEquals(payload.getString("prompt"), meta.getString("videoPrompt"))
            assertEquals(1, meta.getInt("videoReferenceCount"))
            assertEquals("INPUT_REFERENCES", meta.getString("videoTransport"))
        } finally { file.delete() }
    }

    /** Multimodal Scene Continuity: the dress she said she put on since the last photo is the video's outfit; her words are not sent. */
    @Test fun aCharacterVideoStartsFromWhatTheyJustTalkedAbout() = runBlocking {
        val character = Character(id = "video-dress", name = "Character 2")
        characters.save(character)
        val c = Conversation.character(character)
        dao.save(c)
        visual.save(VisualState(conversationId = c.id, characterId = character.id,
            scene = dev.flak.ai.domain.character.VisualScene(location = "garden", clothing = "blue shirt").toJson().toString()))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "PRIVATE_WORDS Я вже вдягла нову червону сукню", status = "Completed", created = 1_000))
        val imageVideo = model.copy(raw = JSONObject(raw).put("architecture",
            JSONObject().put("input_modalities", org.json.JSONArray().put("text")).put("output_modalities", org.json.JSONArray().put("video"))).toString())
        dao.save(provider); dao.saveModels(listOf(imageVideo))
        val user = Message(conversationId = c.id, role = "user", text = "Зніми відео, як ти крутишся", meta = "{\"mode\":\"video\"}", created = 2_000)
        dao.save(user)
        TestServer.handler = { MockResponse().setResponseCode(503).setBody("service unavailable") }
        withTimeout(15_000) { engine.generateVideo(c, provider, imageVideo, user)!!.join() }
        val prompt = JSONObject(TestServer.requests.single { it.method == "POST" }.body.clone().readUtf8()).getString("prompt")
        assertTrue(prompt, prompt.contains("dress"))
        assertFalse("the earlier outfit is replaced: $prompt", prompt.contains("blue shirt"))
        assertFalse("never her words: $prompt", prompt.contains("PRIVATE_WORDS"))
    }

    @Test fun firstFrameVideoPayloadUsesFrameImagesWithoutDroppingTheImage(): Unit = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = java.io.File(ctx.filesDir, "video-first-frame.png")
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).apply {
            file.outputStream().use { compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            recycle()
        }
        try {
            TestServer.handler = { MockResponse().setResponseCode(503).setBody("service unavailable") }
            runCatching { client.submitVideo(provider, model.id, "Character 2 йде вулицею", ModelInfo.parse(raw),
                listOf("image/png|${file.absolutePath}"), "FIRST_FRAME") }
            val body = JSONObject(TestServer.requests.single { it.method == "POST" }.body.clone().readUtf8())
            assertFalse(body.has("input_references"))
            val frames = body.getJSONArray("frame_images")
            assertEquals(1, frames.length())
            assertEquals("first_frame", frames.getJSONObject(0).getString("frame_type"))
            assertTrue(frames.getJSONObject(0).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
            assertEquals(dev.flak.ai.network.ImageInput.dataUrl("image/png|${file.absolutePath}"),
                frames.getJSONObject(0).getJSONObject("image_url").getString("url"))
            assertThrows(IllegalArgumentException::class.java) {
                client.prepareVideoBody(provider, model.id, "frame", ModelInfo.parse(raw),
                    List(2) { "image/png|${file.absolutePath}" }, "FIRST_FRAME")
            }
        } finally { file.delete() }
    }

    @Test fun imageToVideoExportsOnlyTheCurrentTurnsAttachment() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = java.io.File(ctx.filesDir, "current-video-frame.png")
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).apply {
            file.outputStream().use { compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; recycle()
        }
        try {
            val (c, original) = seed()
            dao.save(Message(conversationId = c.id, role = "user", text = "PRIVATE_HISTORY",
                images = """["image/png|/PRIVATE_UNRELATED_ATTACHMENT.png"]"""))
            val user = original.copy(images = org.json.JSONArray().put("image/png|${file.absolutePath}").toString())
            dao.save(user)
            val frameModel = model.copy(raw = JSONObject(raw).put("supported_frame_images", org.json.JSONArray().put("first_frame")).toString())
            TestServer.handler = { MockResponse().setResponseCode(503) }
            withTimeout(15_000) { engine.generateVideo(c, provider, frameModel, user)!!.join() }
            val body = JSONObject(TestServer.requests.single { it.method == "POST" }.body.clone().readUtf8())
            assertEquals(user.text, body.getString("prompt"))
            assertFalse(body.toString().contains("PRIVATE_"))
            assertEquals(dev.flak.ai.network.ImageInput.dataUrl("image/png|${file.absolutePath}"),
                body.getJSONArray("frame_images").getJSONObject(0).getJSONObject("image_url").getString("url"))
        } finally { file.delete() }
    }

    /** Wan 3.0 as OpenRouter's `/videos/models` actually lists it (durations 2–30 s). */
    private val wan = """{"id":"alibaba/wan-3.0","name":"Alibaba: Wan 3.0","supported_resolutions":["480p","720p","1080p"],"supported_aspect_ratios":["16:9","4:3","1:1","3:4","9:16"],"supported_durations":[2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30],"supported_frame_images":["first_frame"]}"""

    /** Capabilities come from the catalog request, then the asked length goes out as `duration`. */
    private suspend fun wanDurationSent(text: String): Int {
        TestServer.handler = { r -> MockResponse().setBody(if (r.path!!.endsWith("videos/models")) """{"data":[$wan]}""" else """{"data":[]}""") }
        val listed = client.models(provider).single { it.id == "alibaba/wan-3.0" }
        val wanModel = ModelEntity(id = listed.id, providerId = provider.id, name = listed.name, raw = listed.raw)
        dao.save(provider); dao.saveModels(listOf(wanModel))
        val c = Conversation().also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = text, meta = "{\"mode\":\"video\"}").also { dao.save(it) }
        TestServer.requests.clear()
        complete()
        withTimeout(15_000) { engine.generateVideo(c, provider, wanModel, user)!!.join() }
        val post = TestServer.requests.single { it.method == "POST" && it.path!!.endsWith("/videos") }
        return JSONObject(post.body.clone().readUtf8()).getInt("duration")
    }

    @Test fun requestedVideoLengthIsSentAsTheDurationParameter(): Unit = runBlocking {
        assertEquals(20, wanDurationSent("Зроби відео 20 секунд"))
    }

    @Test fun requestedLengthOutsideTheCatalogRangeUsesTheClosestSupportedDuration(): Unit = runBlocking {
        assertEquals(30, wanDurationSent("Зроби відео на 45 секунд"))
    }

    @Test fun videoLengthIsParsedFromCommonWordings() {
        assertEquals(20, VideoDuration.requested("Зроби відео 20 секунд"))
        assertEquals(20, VideoDuration.requested("відео 20 сек про море"))
        assertEquals(20, VideoDuration.requested("зроби на 20с"))
        assertEquals(15, VideoDuration.requested("15-секундне відео"))
        assertEquals(12, VideoDuration.requested("a 12 seconds clip"))
        assertEquals(8, VideoDuration.requested("make it 8s"))
        assertNull(VideoDuration.requested("20 сторінок тексту"))
        assertNull(VideoDuration.requested("Кораблик на воді"))
        assertEquals(4, VideoDuration.pick(listOf(8, 4, 6), null))
        assertEquals(5, VideoDuration.pick(listOf(1, 3, 5, 10), null))
        assertEquals(6, VideoDuration.pick(listOf(8, 4, 6), 6))
        assertEquals(4, VideoDuration.pick(listOf(8, 4, 6), 5))
    }

    @Test fun veniceConfigurableAudioDefaultsOffUnlessSpeechOrSoundRequested() {
        val p = ProviderEntity(id = "v", name = "Venice", baseUrl = "https://api.venice.ai/api/v1")
        val info = ModelInfo.parse("""{"id":"wan-2.6","supported_durations":[5,10],"audio":true,"audio_configurable":true}""")
        val silent = client.prepareVideoBody(p, "wan-2.6", "A woman smiling softly in morning light", info)
        assertFalse(silent.getBoolean("audio"))
        val spoken = client.prepareVideoBody(p, "wan-2.6", "She speaks softly to the camera", info)
        assertTrue(spoken.getBoolean("audio"))
    }

    @Test @Config(qualifiers = "uk")
    fun unsupportedVideoLengthShowsANoticeAndASupportedOneDoesNot() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val wanInfo = ModelInfo.parse(wan)
        assertEquals("Модель підтримує максимум 30 с. Відео буде створено на 30 с.",
            dev.flak.ai.ui.chat.videoDurationNotice(context, wanInfo, "Зроби відео на 45 секунд"))
        assertEquals("Модель підтримує мінімум 2 с. Відео буде створено на 2 с.",
            dev.flak.ai.ui.chat.videoDurationNotice(context, wanInfo, "відео на 1 сек"))
        assertNull(dev.flak.ai.ui.chat.videoDurationNotice(context, wanInfo, "Зроби відео 20 секунд"))
        assertNull(dev.flak.ai.ui.chat.videoDurationNotice(context, wanInfo, "Кораблик на воді"))
        val gaps = ModelInfo.parse("""{"id":"alibaba/wan-2.6","supported_durations":[5,10]}""")
        assertEquals("Модель не підтримує 7 с. Відео буде створено на 5 с.",
            dev.flak.ai.ui.chat.videoDurationNotice(context, gaps, "відео 7 секунд"))
    }
}
