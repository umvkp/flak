package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.CharacterReferenceStore
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end wire integration verification for Wave 1 photo pipeline P0/P1 fixes:
 * - Venice multi-edit (`seedream-v5-5-edit`): dressed rear-view excludes ANATOMY/BODY, includes positive realism, disables SELFIE
 * - Running-water shower + identity overflow: keeps canonical 3 faces + OUTFIT, excludes 4th+ FACE-only ref, keeps WATER_MATERIALS
 * - OpenRouter chatImages (`google/gemini-3-pro-image`): positive natural constraints + no overflow FACE-only ref
 * - Rework / Alternative wire replay (`ReplaySnapshot.edited`): dressed rewrite drops `IDENTITY_BODY` from wire references
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class PhotoPipelineWireIntegrationTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var referenceStore: CharacterReferenceStore

    private lateinit var openRouterProvider: ProviderEntity
    private lateinit var veniceProvider: ProviderEntity
    private lateinit var chatModel: ModelEntity
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()

    @Volatile private var refuseImages = false
    @Volatile private var briefJson = """{"photo_type":"PORTRAIT","location":"apartment room","clothing":"grey sweater and jeans","composition":"chest-up portrait at eye level","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
    @Volatile private var reworkPrompt: String? = null

    private val openRouterSeedream = JSONObject(
        """{"id":"bytedance-seed/seedream-5.5","name":"Seedream 5.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","4:3","9:16"]},"resolution":{"type":"enum","values":["1K","2K"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":10}},
           "supports_streaming":false,"_api":"images"}"""
    )

    private val geminiChatImage = JSONObject(
        """{"id":"google/gemini-3-pro-image","name":"Gemini 3 Pro Image","architecture":{"input_modalities":["text","image"],"output_modalities":["image","text"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","4:3"]},"image_size":{"type":"enum","values":["1K","2K"]}},
           "supports_streaming":false,"_api":"chat"}"""
    )

    private val veniceEditEntry by lazy {
        VeniceCatalog.entry(
            JSONObject()
                .put("id", "seedream-v5-5-edit")
                .put("type", "inpaint")
                .put(
                    "model_spec",
                    JSONObject()
                        .put("name", "Seedream 5.5 Edit")
                        .put("offline", false)
                        .put(
                            "constraints",
                            JSONObject()
                                .put("aspectRatios", JSONArray(listOf("1:1", "3:4", "4:3", "9:16")))
                                .put("resolutions", JSONArray(listOf("1K", "2K")))
                                .put("maxInputImages", 8),
                        )
                        .put("pricing", JSONObject().put("resolutions", JSONObject().put("2K", JSONObject().put("usd", 0.035)))),
                ),
        )!!
    }

    private fun solidPng(size: Int, color: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString(),
    )

    @Before
    fun setUp() {
        hilt.inject()
        dev.flak.ai.domain.visual.EnglishLook.forget()
        TestServer.reset()
        TestServer.semanticFixture = false
        requests.clear()
        val pngBytes = solidPng(4, android.graphics.Color.WHITE)
        val b64 = java.util.Base64.getEncoder().encodeToString(pngBytes)
        TestServer.handler = { r ->
            val path = r.path!!
            val body = r.body.clone().readUtf8()
            requests += path to body
            when {
                path.contains("/image/multi-edit") ->
                    MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(pngBytes))
                path.contains("/images") ->
                    if (refuseImages) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"The request failed because the input text may contain sensitive information.","code":"InputTextSensitiveContentDetected"}}""")
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("FLAK_PHOTO_CHECK") -> plain("{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(briefJson)
                body.contains("CHARACTER_TURN_DECISION") -> plain(
                    JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)).toString(),
                )
                body.contains("An image provider refused") -> plain(reworkPrompt ?: body)
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                path.endsWith("/chat/completions") -> {
                    val reqJson = runCatching { JSONObject(body) }.getOrNull()
                    if (reqJson?.optString("model") == "google/gemini-3-pro-image") {
                        MockResponse().setBody("""{"choices":[{"message":{"images":[{"image_url":{"url":"data:image/png;base64,$b64"}}]}}]}""")
                    } else {
                        TestServer.sse(Fixtures.chunk("Гаразд."), Fixtures.finish(), "[DONE]")
                    }
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        runBlocking {
            openRouterProvider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            credentials.put(openRouterProvider.id, "or-test-key")
            dao.saveModels(
                listOf(
                    ModelEntity(openRouterProvider.id, openRouterSeedream.getString("id"), openRouterSeedream.getString("name"), openRouterSeedream.toString(), true),
                    ModelEntity(openRouterProvider.id, geminiChatImage.getString("id"), geminiChatImage.getString("name"), geminiChatImage.toString(), true),
                ),
            )
            veniceProvider = ProviderEntity(
                id = "venice-wire",
                name = "Venice",
                baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST),
            )
            dao.save(veniceProvider)
            credentials.put(veniceProvider.id, "venice-test-key")
            dao.saveModels(
                listOf(
                    ModelEntity(veniceProvider.id, "seedream-v5-5-edit", "Seedream 5.5 Edit", veniceEditEntry.toString(), true),
                ),
            )
            chatModel = dao.catalog(openRouterProvider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "lera", name = "Character 4", memoryMode = "OFF", description = "Character 4, 22 роки."))
        }
    }

    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, openRouterProvider, chatModel, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    @Test
    fun veniceEditDressedRearViewExcludesAnatomyRefUsesPositiveRealismAndDisablesSelfie() = runBlocking {
        referenceStore.add("lera", "face1.png", solidPng(9, android.graphics.Color.RED), "image/png", tags = listOf(ReferenceTag.FACE))
        referenceStore.add("lera", "anatomy7062.png", solidPng(13, android.graphics.Color.BLUE), "image/png", tags = listOf(ReferenceTag.BODY, ReferenceTag.ANATOMY))
        referenceStore.add("lera", "outfit1.png", solidPng(15, android.graphics.Color.GREEN), "image/png", tags = listOf(ReferenceTag.OUTFIT))

        briefJson = """{"photo_type":"SELFIE","location":"apartment hallway","clothing":"soft light-grey long-sleeve top and dark casual trousers","activity":"glancing back over her shoulder","posture":"turned away from the camera with her back and hips visible","composition":"slightly behind and to her left; she has turned her back and hips visible and looks back over her shoulder","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""

        val c = Conversation.character(characters.character("lera")!!).copy(
            chatConfig = ChatConfig(imageModel = "${veniceProvider.id}|seedream-v5-5-edit").toJson(),
        ).also { dao.save(it) }

        val msg = send(c, "Покажи себе зі спини в штанах")
        assertEquals(msg.diagnostics, "Completed", msg.status)

        val veniceReq = requests.last { it.first.contains("/image/multi-edit") }.second.let(::JSONObject)
        assertEquals("seedream-v5-5-edit", veniceReq.getString("modelId"))
        assertFalse("Venice Edit does not support negative_prompt", veniceReq.has("negative_prompt"))

        // Positive anti-plastic constraints live inside prompt itself
        val sentPrompt = veniceReq.getString("prompt")
        assertTrue(sentPrompt, sentPrompt.contains("candid handheld camera photograph of a live moment"))
        assertTrue(sentPrompt, sentPrompt.contains("natural unretouched living skin with subtle fine texture and gentle natural tonal variation matching her age"))
        assertTrue(sentPrompt, sentPrompt.contains("real white balance"))
        assertTrue(sentPrompt, sentPrompt.contains("Rear-view clothing orientation"))
        assertFalse("Dressed rear view must not keep Capture: SELFIE:\n$sentPrompt", sentPrompt.contains("Capture: SELFIE"))
        assertFalse("Legend must omit body proportions ref:\n$sentPrompt",
            sentPrompt.lines().first { it.startsWith("Reference images") }.contains("body proportions"))

        // Only 2 character refs (face + outfit), NO anatomy7062 ref
        assertEquals("Expected face + outfit only (ANATOMY excluded): $veniceReq", 2, veniceReq.getJSONArray("images").length())
    }

    @Test
    fun showerRunningWaterAndIdentityOverflowExclude4thFaceAndKeepWaterMaterials() = runBlocking {
        // 4 FACE-only refs (MAX_FACES = 3) + 1 OUTFIT ref
        repeat(4) { i ->
            referenceStore.add("lera", "face$i.png", solidPng(9 + i, android.graphics.Color.RED), "image/png", tags = listOf(ReferenceTag.FACE))
        }
        referenceStore.add("lera", "outfit.png", solidPng(20, android.graphics.Color.GREEN), "image/png", tags = listOf(ReferenceTag.OUTFIT))

        briefJson = """{"photo_type":"PORTRAIT","location":"steamy bathroom shower enclosure","clothing":"wet bikini","activity":"standing under the warm running shower spray","posture":"head tilted slightly back, eyes half closed","lighting":"warm ceiling light in steamy bathroom","composition":"chest-up medium portrait through the shower door","face_in_frame":true,"running_water":true,"taken_by":"USER","person":"a young adult woman"}"""

        val c = Conversation.character(characters.character("lera")!!).copy(
            chatConfig = ChatConfig(imageModel = "${openRouterProvider.id}|${openRouterSeedream.getString("id")}").toJson(),
        ).also { dao.save(it) }

        val msg = send(c, "Покажи як ти стоїш під душем")
        assertEquals(msg.diagnostics, "Completed", msg.status)

        val imgReq = requests.last { it.first.contains("/images") }.second.let(::JSONObject)
        // Canonical 3 faces + 1 OUTFIT = 4 (4th FACE-only overflow dropped)
        assertEquals(4, imgReq.getJSONArray("input_references").length())
        val prompt = imgReq.getString("prompt")
        assertTrue(prompt, prompt.contains(CharacterImagePromptCompiler.WATER_MATERIALS))
        assertTrue(prompt, prompt.contains(CharacterImagePromptCompiler.NATURAL_STYLE))
        assertTrue(prompt, prompt.contains(CharacterImagePromptCompiler.NATURAL_SKIN))
        assertFalse("4th overflow face must not appear in legend:\n$prompt", prompt.contains("5:"))
        assertFalse("Contradictory face legend absent:\n$prompt", prompt.contains("face reference for") && prompt.contains("never take the face"))
    }

    @Test
    fun openRouterChatImagesReceivesPositiveRealismWithoutOverflowFaceRef() = runBlocking {
        repeat(4) { i ->
            referenceStore.add("lera", "face$i.png", solidPng(9 + i, android.graphics.Color.BLUE), "image/png", tags = listOf(ReferenceTag.FACE))
        }
        briefJson = """{"photo_type":"SELFIE","location":"sunlit kitchen","clothing":"white cotton t-shirt","activity":"drinking tea","composition":"chest-up front-camera selfie at eye level","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""

        val c = Conversation.character(characters.character("lera")!!).copy(
            chatConfig = ChatConfig(imageModel = "${openRouterProvider.id}|${geminiChatImage.getString("id")}").toJson(),
        ).also { dao.save(it) }

        val msg = send(c, "Селфі на кухні")
        assertEquals(msg.diagnostics, "Completed", msg.status)

        val chatImgReq = requests.mapNotNull { runCatching { JSONObject(it.second) }.getOrNull() }
            .last { it.optString("model") == "google/gemini-3-pro-image" }
        assertEquals("3:4", chatImgReq.getJSONObject("image_config").optString("aspect_ratio"))
        val contentArr = chatImgReq.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        val textPart = (0 until contentArr.length())
            .map { contentArr.getJSONObject(it) }
            .first { it.optString("type") == "text" }
            .getString("text")
        val imagePartsCount = (0 until contentArr.length()).count { contentArr.getJSONObject(it).optString("type") == "image_url" }
        assertEquals("Only canonical 3 face refs sent to chatImages", 3, imagePartsCount)
        assertTrue(textPart, textPart.contains("candid handheld camera photograph of a live moment"))
        assertTrue(textPart, textPart.contains("natural unretouched living skin with subtle fine texture and gentle natural tonal variation matching her age"))
    }

    @Test
    fun reworkAlternativeWireReplayDropsBodyRefWhenRewrittenDressed() = runBlocking {
        referenceStore.add("lera", "face1.png", solidPng(9, android.graphics.Color.RED), "image/png", tags = listOf(ReferenceTag.FACE))
        referenceStore.add("lera", "body_anatomy.png", solidPng(14, android.graphics.Color.BLUE), "image/png", tags = listOf(ReferenceTag.BODY, ReferenceTag.ANATOMY))

        // First attempt: undressed -> includes face + body refs (2 total), refused by content policy
        refuseImages = true
        briefJson = """{"photo_type":"PORTRAIT","location":"bedroom","clothing":"undressed, bare breasts visible","composition":"waist-up portrait on the bed","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val c = Conversation.character(characters.character("lera")!!).copy(
            chatConfig = ChatConfig(imageModel = "${openRouterProvider.id}|${openRouterSeedream.getString("id")}").toJson(),
        ).also { dao.save(it) }

        val refused = send(c, "Покажи фото без одягу")
        assertEquals("Failed", refused.status)
        val firstWire = requests.last { it.first.contains("/images") }.second.let(::JSONObject)
        assertEquals(2, firstWire.getJSONArray("input_references").length())

        // Alternative / Rework rewrite changes clothing to dressed trousers & sweater
        refuseImages = false
        reworkPrompt = """
            Subject: Lera, a 22-year-old woman — her face exactly as in the face references.
            Reference images, in order: 1: Lera's face — the identity to keep exactly, not its clothes; 2: Lera's body proportions (identity), not its clothes.
            Clothing: soft crewneck sweater and dark casual trousers.
            Style: ${CharacterImagePromptCompiler.NATURAL_STYLE}
        """.trimIndent()

        // Run rework decision on turn
        TestServer.handler = { r ->
            val path = r.path!!
            val body = r.body.clone().readUtf8()
            requests += path to body
            when {
                path.contains("/images") -> MockResponse().setBody(
                    JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", java.util.Base64.getEncoder().encodeToString(solidPng(4, android.graphics.Color.WHITE))))).toString(),
                )
                body.contains("CHARACTER_TURN_DECISION") -> plain(
                    JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "Перероби в одязі").put("rework", true).toString(),
                )
                body.contains("An image provider refused") -> plain(reworkPrompt!!)
                body.contains("FLAK_PHOTO_CHECK") -> plain("{}")
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                path.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Ось в одязі."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }

        val retried = send(c, "Перероби в одязі")
        assertEquals(retried.diagnostics, "Completed", retried.status)
        val retryWire = requests.last { it.first.contains("/images") }.second.let(::JSONObject)
        assertEquals("Dressed rework replay must drop IDENTITY_BODY from wire input_references", 1, retryWire.getJSONArray("input_references").length())
        val retryPrompt = retryWire.getString("prompt")
        assertFalse("Renumbered legend removes body proportions:\n$retryPrompt", retryPrompt.contains("body proportions"))
        assertTrue(retryPrompt, retryPrompt.contains("Reference images, in order: 1: Lera's face — the identity to keep exactly, not its clothes."))
    }
}
