package dev.flak.ai

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.*
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.CharacterVideoSettings
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.testing.*
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Character video: settings, direct requests, scene/references, duration, gating and autonomy. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterVideoTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var session: Session
    @Inject lateinit var notices: Notices
    @Inject lateinit var images: dev.flak.ai.domain.ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: dev.flak.ai.domain.context.ConversationResolver
    @Inject lateinit var modelResolver: dev.flak.ai.domain.context.ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visualEngine: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var jobDao: GenerationJobDao

    /** Wan 3.0 as OpenRouter's `/videos/models` lists it. */
    private val wanRaw = """{"id":"alibaba/wan-3.0","name":"Alibaba: Wan 3.0","_api":"videos","supported_resolutions":["480p","720p","1080p"],"supported_aspect_ratios":["16:9","4:3","1:1","3:4","9:16"],"supported_durations":[2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30],"supported_frame_images":["first_frame"]}"""
    private val videoProvider get() = ProviderEntity(id = "video", name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
    private val wan get() = ModelEntity(id = "alibaba/wan-3.0", providerId = videoProvider.id, name = "Alibaba: Wan 3.0", raw = wanRaw)
    private lateinit var refFile: java.io.File

    /** Text answers for the character's own turn; null = default plain reply. */
    @Volatile private var chatAnswer: (String) -> MockResponse? = { null }
    @Volatile private var decisionAnswer: (String) -> JSONObject = { Fixtures.characterDecision(it) }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    /** Answers for successive POST /videos calls; when empty, the job is accepted. */
    private val postAnswers = java.util.concurrent.ConcurrentLinkedQueue<MockResponse>()

    private fun video(r: RecordedRequest): MockResponse = when {
        r.method == "POST" -> postAnswers.poll() ?: MockResponse().setResponseCode(202).setBody("""{"id":"job_char","status":"pending"}""")
        r.path!!.contains("/content") -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(okio.Buffer().write(byteArrayOf(0, 0, 0, 24) + "ftypisom0000".toByteArray()))
        else -> MockResponse().setBody("""{"status":"$videoStatus"}""")
    }

    /** What polling a video job reports; "in_progress" keeps it rendering. */
    @Volatile private var videoStatus = "completed"

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        credentials.put(videoProvider.id, "test-video-key")
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/videos") -> video(r)
                body.contains("CHARACTER_TURN_DECISION") -> plain(decisionAnswer(body).toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                r.path!!.endsWith("/chat/completions") -> chatAnswer(body) ?: TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        refFile = java.io.File(ctx.filesDir, "char-video-face.png")
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).apply {
            refFile.outputStream().use { compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            recycle()
        }
    }

    @After fun cleanup() { TestServer.reset(); refFile.delete() }

    private suspend fun character(settings: CharacterVideoSettings = CharacterVideoSettings(), photoAutonomy: String = "OFF"): Pair<Character, Conversation> {
        val character = Character(id = "lia", name = "Character 11", memoryMode = "OFF", description = "PRIVATE_BIO", photoAutonomy = photoAutonomy,
            videoModel = "${videoProvider.id}|${wan.id}", videoConfig = settings.toJson(),
            visualIdentity = VisualIdentity(defaultAppearance = "short silver hair and green eyes").toJson().toString())
        characters.save(character)
        characters.save(CharacterReference(id = "lia-face", characterId = character.id, path = refFile.absolutePath, role = "PRIMARY"))
        dao.save(videoProvider); dao.saveModels(listOf(wan))
        val c = Conversation.character(character).also { dao.save(it) }
        visual.save(VisualState(conversationId = c.id, characterId = character.id,
            scene = VisualScene(location = "rooftop garden", clothing = "yellow raincoat").toJson().toString()))
        return character to c
    }

    /** A direct request through the video path; returns the POST /videos body, or null when none was sent. */
    private suspend fun direct(c: Conversation, text: String): JSONObject? {
        dao.save(Message(conversationId = c.id, role = "user", text = "PRIVATE_HISTORY_ZQ7"))
        val user = Message(conversationId = c.id, role = "user", text = text, meta = "{\"mode\":\"video\"}").also { dao.save(it) }
        withTimeout(15_000) { engine.generateVideo(c, videoProvider, wan, user)!!.join() }
        return TestServer.requests.lastOrNull { it.method == "POST" && it.path!!.endsWith("/videos") }?.let { JSONObject(it.body.clone().readUtf8()) }
    }

    // ---- settings and persistence ----

    @Test fun settingsDefaultsKeepMigratedCharactersWorkingAndRoundTrip() = runBlocking {
        val defaults = CharacterVideoSettings.parse("{}")
        assertTrue(defaults.enabled); assertTrue(defaults.useReferences); assertFalse(defaults.autonomous)
        assertNull(defaults.defaultDuration)
        val custom = CharacterVideoSettings(enabled = false, defaultDuration = 12, resolution = "1080p", aspectRatio = "9:16", useReferences = false, autonomous = true)
        assertEquals(custom, CharacterVideoSettings.parse(custom.toJson()))
        characters.save(Character(id = "saved", name = "S", videoConfig = custom.toJson(), videoModel = "video|alibaba/wan-3.0"))
        val loaded = characters.character("saved")!!
        assertEquals(custom, CharacterVideoSettings.of(loaded))
        assertEquals("video|alibaba/wan-3.0", loaded.videoModel)
    }

    // ---- direct requests ----

    @Test fun directVideoCarriesIdentitySceneAndReferencesButNoChat() = runBlocking {
        val (_, c) = character()
        val body = direct(c, "Зроби відео 20 секунд, як ти танцюєш")!!
        val prompt = body.getString("prompt")
        assertTrue(prompt.contains("Character 11"))
        assertTrue(prompt.contains("short silver hair and green eyes"))
        assertTrue(prompt.contains("як ти танцюєш"))
        assertTrue("current scene", prompt.contains("rooftop garden") && prompt.contains("yellow raincoat"))
        assertFalse("never the conversation or private profile", body.toString().contains("PRIVATE_"))
        assertEquals(20, body.getInt("duration"))
        val frame = body.getJSONArray("frame_images").getJSONObject(0)
        assertEquals(dev.flak.ai.network.ImageInput.dataUrl("image/png|${refFile.absolutePath}"), frame.getJSONObject("image_url").getString("url"))
    }

    @Test fun explicitLengthWinsOverTheProfileDefaultWhichWinsOverTheShortest() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(defaultDuration = 12))
        assertEquals(12, direct(c, "Зроби відео, як ти йдеш дахом")!!.getInt("duration"))
        assertEquals(20, direct(c, "Зроби відео на 20 сек")!!.getInt("duration"))
    }

    @Test fun qualityPreferencesAreSentOnlyWhenTheModelSupportsThem() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(resolution = "1080p", aspectRatio = "9:16"))
        val body = direct(c, "скинь відео")!!
        assertEquals("1080p", body.getString("resolution"))
        assertEquals("9:16", body.getString("aspect_ratio"))
        val (character, c2) = character(CharacterVideoSettings(resolution = "8K", aspectRatio = "21:9"))
        val fallback = direct(c2, "скинь відео")!!
        assertEquals("catalog default when the preference is unsupported", "720p", fallback.getString("resolution"))
        assertEquals("16:9", fallback.getString("aspect_ratio"))
        assertNotNull(character)
    }

    @Test fun referencesAreLeftOutWhenTheProfileSaysSo() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(useReferences = false))
        val body = direct(c, "зроби відео")!!
        assertFalse(body.has("frame_images")); assertFalse(body.has("input_references"))
        assertTrue("the appearance text still keeps the identity", body.getString("prompt").contains("short silver hair"))
    }

    @Test fun videoTurnedOffForTheCharacterNeverReachesTheProvider() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(enabled = false))
        assertNull(direct(c, "зроби відео"))
        val answer = dao.history(c.id).last { it.role == "assistant" }
        assertEquals(GenerationState.Failed.name, answer.status)
    }

    @Test fun directVideoWordingsAreRecognisedWithoutCatchingMentions() {
        listOf("зроби відео", "скинь відео", "надішли відео", "відео на 20 секунд", "сделай видео", "send me a video", "20-секундне відео", "Зроби відео про кота на 10 секунд", "Make a 5 second video of a cat")
            .forEach { assertTrue(it, CharacterIntentDecisionPolicy.requestsVideoGeneration(it)) }
        // RTE-08 (audit 9.5.0): a script, advice or somebody else's video is words, never a paid generation.
        listOf("я вчора дивився відео", "що на тому відео?", "скинь фото", "Напиши сценарій для відео на 30 секунд", "Як обрізати відео до 15 секунд?",
            "Порадь музику до відео на 20 секунд", "Покажи відео про котів на YouTube", "Show me a video about black holes", "Write a script for a 30 second video")
            .forEach { assertFalse(it, CharacterIntentDecisionPolicy.requestsVideoGeneration(it)) }
    }

    /**
     * Regression: asking for a video in a character chat («Зніми коротке відео, як ти посміхаєшся») must NOT be short-circuited
     * as locallyFinal TEXT_RESPONSE in Visual.route when PHOTO module is enabled — it must reach CHARACTER_TURN_DECISION and run video generation.
     */
    @Test fun aVideoRequestInACharacterChatReachesDecisionAndGeneratesVideo() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(), photoAutonomy = "NATURAL")
        decisionAnswer = {
            JSONObject().put("action", "GENERATE_VIDEO").put("depicts", "CHARACTER")
                .put("user_quote", "Зніми коротке відео, як ти посміхаєшся")
                .put("video_request", "smiling warmly toward the camera on the rooftop garden")
        }
        textTurn(c, "Зніми коротке відео, як ти посміхаєшся")
        withTimeout(15_000) { while (TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") }) delay(20) }
        withTimeout(15_000) { while (engine.active.value.isNotEmpty()) delay(20) }
        val videoReq = JSONObject(TestServer.requests.single { it.method == "POST" && it.path!!.endsWith("/videos") }.body.clone().readUtf8())
        assertTrue(videoReq.getString("prompt").contains("smiling warmly toward the camera"))
        val history = dao.history(c.id)
        val completed = history.last { it.role == "assistant" }
        assertEquals("Completed", completed.status)
        assertTrue(JSONObject(completed.meta).optString("video").startsWith("video/mp4|"))
    }

    // ---- the character's own initiative ----

    private fun toolCall(scene: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls",
            JSONArray().put(JSONObject().put("index", 0).put("id", "call_v").put("function",
                JSONObject().put("name", ToolRegistry.CHARACTER_VIDEO_TOOL).put("arguments", JSONObject().put("scene_intent", scene).toString()))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    private suspend fun textTurn(c: Conversation, text: String) {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join() }
    }

    @Test fun anAllowedCharacterStartsItsOwnVideoAsASeparateMessage() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(autonomous = true), photoAutonomy = "NATURAL")
        var offered = false
        chatAnswer = { body ->
            if (body.contains("\"role\":\"tool\"")) TestServer.sse(Fixtures.chunk("Хочеш, зніму відео з даху?"), Fixtures.finish(), "[DONE]")
            else if (body.contains(ToolRegistry.CHARACTER_VIDEO_TOOL) && !offered) { offered = true; toolCall("waves from the rooftop garden in the rain") }
            else null
        }
        textTurn(c, "розкажи, що ти зараз робиш")
        assertTrue("the tool was offered", offered)
        // IMG-10 (user 2026-10-14): initiative now offers; only explicit consent starts video.
        assertTrue(TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") })
        decisionAnswer = { JSONObject().put("action", "GENERATE_VIDEO").put("depicts", "CHARACTER")
            .put("video_request", "waves from the rooftop garden in the rain") }
        textTurn(c, "Давай")
        withTimeout(15_000) { while (TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") }) delay(20) }
        withTimeout(15_000) { while (engine.active.value.isNotEmpty()) delay(20) }
        val body = JSONObject(TestServer.requests.single { it.method == "POST" && it.path!!.endsWith("/videos") }.body.clone().readUtf8())
        assertTrue(body.getString("prompt").contains("waves from the rooftop garden"))
        assertTrue(body.getString("prompt").contains("short silver hair"))
        val history = dao.history(c.id)
        assertEquals("the request and explicit consent, no synthetic user message", 2, history.count { it.role == "user" })
        val video = history.last { it.role == "assistant" }
        assertEquals(GenerationState.Completed.name, video.status)
        assertTrue(JSONObject(video.meta).has("video"))
    }

    /**
     * X4b: the character's own video renders for up to 30 minutes beside the chat. The user's next
     * message used to stop it as «the previous request» (one registry entry per conversation).
     */
    @Test fun theCharactersOwnVideoKeepsRenderingWhenTheUserWritesNext() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(autonomous = true), photoAutonomy = "NATURAL")
        videoStatus = "in_progress"
        // Preserve X4b's independent-job invariant without restoring unsolicited generation.
        val request = Message(conversationId = c.id, role = "user", text = "Зніми відео, як махаєш з даху").also { dao.save(it) }
        engine.generateVideo(c, videoProvider, wan, request, own = true)!!
        val own = dev.flak.ai.domain.ChatEngine.ownVideoKey(c.id)
        withTimeout(15_000) { while (own !in engine.active.value) delay(20) }
        // ChatViewModel stops «the previous request» only when the chat itself is busy.
        assertFalse("the chat is free for the next message", c.id in engine.active.value)

        textTurn(c, "а що ще плануєш на вечір?")
        assertTrue("the next message left the video rendering", own in engine.active.value)

        // The reply's Stop leaves the video alone, in the registry and in the job table.
        engine.cancel(c.id)
        delay(200)
        assertTrue(own in engine.active.value)
        val row = jobDao.unfinished().single { it.kind == GenerationJob.KIND_VIDEO }
        assertTrue(GenerationJob.isOwnVideo(row))
        assertNotEquals(JobState.CANCEL_REQUESTED.name, row.state)

        // Its own Stop ends it.
        engine.cancel(own)
        withTimeout(15_000) { while (own in engine.active.value) delay(20) }
        val video = dao.history(c.id).last { runCatching { JSONObject(it.meta).optBoolean("ownVideo") }.getOrDefault(false) }
        assertNotEquals(GenerationState.Completed.name, video.status)
        videoStatus = "completed"
    }

    /** Audit X4: the reply catches its own failure and completes as a job; the video started anyway. */
    @Test fun aFailedReplyNeverStartsTheCharactersVideo() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(autonomous = true), photoAutonomy = "NATURAL")
        engine.networkRetryDelays = emptyList()
        var offered = false
        chatAnswer = { body ->
            when {
                body.contains(ToolRegistry.CHARACTER_VIDEO_TOOL) && !offered -> { offered = true; toolCall("waves from the rooftop garden in the rain") }
                body.contains("\"role\":\"tool\"") -> MockResponse().setResponseCode(500).setBody("""{"error":{"message":"upstream failed"}}""")
                else -> null
            }
        }
        textTurn(c, "розкажи, що ти зараз робиш")
        assertTrue(offered)
        withTimeout(15_000) { while (engine.active.value.isNotEmpty()) delay(20) }
        delay(500)
        assertEquals(GenerationState.Failed.name, dao.history(c.id).last { it.role == "assistant" }.status)
        assertTrue("no video for a reply that failed", TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") })
    }

    /**
     * Contract IMG-10 (video). With the own-initiative switch on, the character's video tool starts nothing: the video is
     * made when the user agrees to her offer, from the scene she offered.
     */
    @Test fun theCharactersOwnVideoIsAnOfferNotAStartedVideo() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(autonomous = true), photoAutonomy = "NATURAL")
        var offered = false
        chatAnswer = { body ->
            if (body.contains(ToolRegistry.CHARACTER_VIDEO_TOOL) && !body.contains("\"role\":\"tool\"") && !offered) { offered = true; toolCall("waves from the rooftop garden in the rain") }
            else if (body.contains("\"role\":\"tool\"")) TestServer.sse(Fixtures.chunk("Хочеш, зніму відео, як я махаю тобі з даху?"), Fixtures.finish(), "[DONE]")
            else null
        }
        textTurn(c, "розкажи, що ти зараз робиш")
        assertTrue("the tool is still offered: she may offer a video", offered)
        withTimeout(15_000) { while (engine.active.value.isNotEmpty()) delay(20) }
        delay(500)
        assertTrue("no video before the user agrees", TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") })
        val reply = dao.history(c.id).last { it.role == "assistant" }
        assertEquals(GenerationState.Completed.name, reply.status)
        assertEquals("the offered scene is kept with her line", "waves from the rooftop garden in the rain", JSONObject(reply.meta).optString("videoOffer"))
    }

    @Test fun consentingToTheVideoOfferMakesOneVideoNotAPhoto() = runBlocking { assertVideoConsent() }

    /**
     * In a character chat a video asked for in words is the character's turn: the semantic decision says it is a video and
     * describes it from the scene; the user's own words keep the length (docs/CHARACTER_ENGINE.md § 4.4).
     */
    @Test fun aVideoAskedForInWordsIsDecidedByTheTurnAndKeepsItsLength() = runBlocking {
        val (_, c) = character(photoAutonomy = "OFF")
        decisionAnswer = { JSONObject().put("action", "GENERATE_VIDEO").put("depicts", "CHARACTER").put("user_quote", "Зніми відео")
            .put("video_request", "waves from the rooftop garden in the rain") }
        textTurn(c, "Зніми відео на 10 секунд, як ти махаєш мені з даху")
        val sent = TestServer.requests.filter { it.method == "POST" && it.path!!.endsWith("/videos") }
        assertEquals("one video", 1, sent.size)
        val body = JSONObject(sent.single().body.clone().readUtf8())
        assertTrue(body.getString("prompt"), body.getString("prompt").contains("waves from the rooftop garden"))
        assertEquals("the length the user asked for", 10, body.optInt("duration"))
        assertTrue("no image generator", TestServer.requests.none { it.path!!.contains("/images") })
    }

    /** Who is in the scene (CHR-09): what the user says about themselves never moves her video's scene. */
    @Test fun theUsersWordsAboutThemselvesNeverMoveHerVideoScene() = runBlocking {
        val (_, c) = character(photoAutonomy = "OFF")
        dao.save(Message(conversationId = c.id, role = "user", text = "Я на кухні варю каву, у червоній сорочці"))
        dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text = "А я ще в ліжку під ковдрою, чекаю тебе"))
        decisionAnswer = { JSONObject().put("action", "GENERATE_VIDEO").put("depicts", "CHARACTER").put("user_quote", "Зніми відео")
            .put("video_request", "she stretches lazily") }
        textTurn(c, "Зніми відео, як ти потягуєшся")
        val body = JSONObject(TestServer.requests.single { it.method == "POST" && it.path!!.endsWith("/videos") }.body.clone().readUtf8())
        val prompt = body.getString("prompt")
        assertFalse("the user's kitchen is not her place: $prompt", prompt.contains("kitchen"))
        assertFalse("the user's shirt is not her clothes: $prompt", prompt.contains("red shirt"))
    }

    /** A video named in talk («покажи відео, яке ти бачила») starts nothing: the words alone never buy a video. */
    @Test fun aVideoMentionedInTalkStartsNoVideo() = runBlocking {
        val (_, c) = character(photoAutonomy = "OFF")
        decisionAnswer = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        textTurn(c, "Покажи відео, яке ти бачила вчора")
        assertTrue("no video", TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") })
        assertEquals(GenerationState.Completed.name, dao.history(c.id).last { it.role == "assistant" }.status)
    }

    @Test fun videoConsentDoesNotRequireThePhotoModule() = runBlocking {
        val previous = prefs.values.first()[MediaModule.PHOTO.key]
        try {
            prefs.set(MediaModule.PHOTO.key, "false")
            assertVideoConsent()
        } finally { prefs.set(MediaModule.PHOTO.key, previous ?: "true") }
    }

    private suspend fun assertVideoConsent() {
        val (_, c) = character(photoAutonomy = "OFF")
        dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed",
            text = "Хочеш, зніму відео, як махаю тобі з даху?",
            meta = JSONObject().put("videoOffer", "waves from the rooftop garden in the rain").toString()))
        decisionAnswer = { body ->
            assertTrue("the offer reaches the semantic model", body.contains("Хочеш, зніму відео"))
            JSONObject().put("action", "GENERATE_VIDEO").put("depicts", "CHARACTER")
                .put("video_request", "waves from the rooftop garden in the rain")
        }
        textTurn(c, "Давай")
        val sent = TestServer.requests.filter { it.method == "POST" && it.path!!.endsWith("/videos") }
        assertEquals("one request on consent", 1, sent.size)
        val body = JSONObject(sent.single().body.clone().readUtf8())
        assertEquals(wan.id, body.getString("model"))
        assertTrue(body.getString("prompt"), body.getString("prompt").contains("waves from the rooftop garden"))
        assertTrue("no image generator", TestServer.requests.none { it.path!!.contains("/images") })
        val history = dao.history(c.id)
        assertEquals("the user's words stay unchanged", "Давай", history.single { it.role == "user" }.text)
        assertEquals("one answer, no abandoned Preparing row", 2, history.count { it.role == "assistant" })
        assertTrue(JSONObject(history.last().meta).has("video"))
    }

    /**
     * «Лише на прохання» is a hard rule for every media pipeline: with it the character never starts
     * a video itself, even when its own-initiative video switch is on, and even when the model calls
     * the video tool without being offered it.
     */
    @Test fun onRequestOnlyNeverStartsTheCharactersOwnVideo() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(autonomous = true), photoAutonomy = "OFF")
        val bodies = mutableListOf<String>()
        var forced = 0
        chatAnswer = { body ->
            bodies += body
            // A model that calls the tool anyway (from earlier turns or its own reasoning).
            if (!body.contains("\"role\":\"tool\"") && !body.contains("Automatic photos and videos are disabled") && forced++ == 0) toolCall("waves from the rooftop garden in the rain") else null
        }
        textTurn(c, "розкажи, що ти зараз робиш")
        withTimeout(15_000) { while (engine.active.value.isNotEmpty()) delay(20) }
        delay(500)
        assertTrue("the tool is not offered", bodies.none { it.contains("\"name\":\"${ToolRegistry.CHARACTER_VIDEO_TOOL}\"") })
        assertEquals("the model did call it", 1, forced)
        assertTrue("no video reaches the provider", TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") })
        assertEquals(GenerationState.Completed.name, dao.history(c.id).last { it.role == "assistant" }.status)
    }

    /** A user's own video request still works on «Лише на прохання». */
    @Test fun onRequestOnlyStillMakesTheVideoTheUserAskedFor() = runBlocking {
        val (_, c) = character(photoAutonomy = "OFF")
        assertNotNull(direct(c, "Надішли мені відео, як ти махаєш рукою"))
    }

    @Test fun withoutPermissionTheCharacterIsNeverOfferedTheVideoTool() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(autonomous = false))
        val bodies = mutableListOf<String>()
        chatAnswer = { body -> bodies += body; null }
        textTurn(c, "розкажи, що ти зараз робиш")
        assertTrue(bodies.isNotEmpty())
        assertTrue(bodies.none { it.contains(ToolRegistry.CHARACTER_VIDEO_TOOL) })
        assertTrue(TestServer.requests.none { it.method == "POST" && it.path!!.endsWith("/videos") })
    }

    /**
     * Pixel 10 RC11: the model chosen in the profile's «Відео» tab must reach the chat composer.
     * "Надішли мені відео на 5 секунд" answered «Оберіть модель відео» because the character's
     * owner overrides carried only text and image models.
     */
    @Test
    fun theProfileVideoModelIsTheCharacterChatsVideoChoice() = runBlocking {
        val (character, c) = character()
        val owner = dev.flak.ai.ui.chat.OwnerInfo.of(c, emptyList(), emptyList(), listOf(character))
        assertEquals(character.videoModel, owner.overrides[ModelSlot.VIDEO])
    }

    // ---- Adult Words: video prompt normalisation and the one moderation correction ----------

    private fun posts() = TestServer.requests.filter { it.method == "POST" && it.path!!.endsWith("/videos") }.map { JSONObject(it.body.clone().readUtf8()).getString("prompt") }

    private fun block(message: String) = MockResponse().setResponseCode(400).setBody(JSONObject().put("error", JSONObject().put("message", message)).toString())

    /** docs/CONTENT_POLICY.md: the user's words reach the video provider as typed. */
    @Test fun crudeWordingReachesTheVideoProviderAsTyped() = runBlocking {
        val (_, c) = character()
        val prompt = direct(c, "Зроби охуенне відео, бля, як ти танцюєш")!!.getString("prompt")
        assertTrue(prompt, prompt.contains("Зроби охуенне відео, бля, як ти танцюєш"))
    }

    /** A provider's moderation block is the provider's decision: no softer second request. */
    @Test fun aModerationBlockIsShownAndNeverRewordedIntoASecondRequest() = runBlocking {
        val (_, c) = character()
        postAnswers += block("Your request was rejected by content moderation.")
        direct(c, "Зроби відео, як ти танцюєш у дощ, ти така гаряча")
        assertEquals("exactly one request", 1, posts().size)
        assertFalse(posts().single().contains("non-explicit"))
    }

    @Test fun categoricalOrAdultIntentBlocksAreFinal() = runBlocking {
        val (_, c) = character()
        postAnswers += block("Blocked: content involving minors is prohibited.")
        direct(c, "Зроби відео, як ти танцюєш")
        assertEquals("categorical: no retry", 1, posts().size)
        TestServer.requests.clear()
        postAnswers += block("Blocked by content moderation: sexual content.")
        direct(c, "Зроби відео, як ти роздягаєшся")
        assertEquals("the user's own adult request: no retry", 1, posts().size)
    }

    @Test fun sexualVideoWhereAMinorMayBeInvolvedNeverReachesTheProvider() = runBlocking {
        val (_, c) = character()
        direct(c, "Зроби відео, де оголена школярка")
        assertTrue(posts().isEmpty())
    }

    /** ENG-01 (audit 9.5.0): editing the message before her video removed its row, the paid job went on, and the row came back. */
    @Test fun editingTheMessageBeforeHerVideoStopsIt() = runBlocking {
        val (_, c) = character(CharacterVideoSettings(autonomous = true), photoAutonomy = "NATURAL")
        Fixtures.seedProvider(dao, prefs)
        videoStatus = "in_progress"
        val request = Message(conversationId = c.id, role = "user", text = "Зніми відео, як махаєш з даху").also { dao.save(it) }
        engine.generateVideo(c, videoProvider, wan, request, own = true)!!
        val own = dev.flak.ai.domain.ChatEngine.ownVideoKey(c.id)
        withTimeout(15_000) { while (own !in engine.active.value) delay(20) }
        kotlinx.coroutines.Dispatchers.setMain(kotlinx.coroutines.test.UnconfinedTestDispatcher())
        session.awaitRestored(); session.open(c.id)
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = dev.flak.ai.ui.chat.ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver,
            modelResolver, research, visualEngine, jobDao, deviceActions, continuity, app, speech, ConversationCreator(session, dao))
        try {
            withTimeout(15_000) { vm.edit(request, "Краще розкажи словами").join() }
            withTimeout(15_000) { while (engine.active.value.isNotEmpty()) delay(20) }
            assertTrue("no row of the video is left", dao.history(c.id).none { runCatching { JSONObject(it.meta).optBoolean("ownVideo") }.getOrDefault(false) })
            assertEquals(listOf("Краще розкажи словами"), dao.history(c.id).filter { it.role == "user" }.map { it.text })
        } finally {
            videoStatus = "completed"
            vm.viewModelScope.cancel()
            session.open(null)
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }
}
