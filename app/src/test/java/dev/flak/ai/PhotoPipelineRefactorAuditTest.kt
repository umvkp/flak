package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.visual.*
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.CHAT_PHOTO_SCALE
import dev.flak.ai.ui.chat.fitBox
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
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
 * Comprehensive regression and HTTP wire-serialization audit for the 9.3.16 photo pipeline refactor:
 * - Hidden restrictions removed (frontal intimate framing, adult pet names, Ukrainian «після» false trigger fix)
 * - Positive unretouched natural skin wording without negation blindness / stipple / dry-matte artifacts
 * - Identity tiny-crop protection, budget limits (Venice 1500 / unprefixed FLUX / paren-safe shortening)
 * - Outgoing HTTP wire verification via MockWebServer (Venice multi-edit portrait canvas, OpenRouter chat-image refusal)
 * - Replay lineage (`REFUSED_ORIGIN` / `LAST_REFUSED_PROMPT`) and portrait zero-jitter canvas sizing (`0.8f`)
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class PhotoPipelineRefactorAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var referenceStore: CharacterReferenceStore
    @Inject lateinit var images: ImageService

    private val wireRequests = CopyOnWriteArrayList<Pair<String, String>>()

    @Before
    fun setUp() {
        hilt.inject()
        EnglishLook.forget()
        MediaBoundsCache.clear()
        TestServer.reset()
        TestServer.semanticFixture = false
        wireRequests.clear()
    }

    private fun solidPng(width: Int, height: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString(),
    )

    @Test
    fun hiddenRestrictionsRemovedForFrontalIntimateAndAdultPetNamesWhileMinorGuardStaysStrict() {
        assertFalse("Unpunctuated adult pet name allowed", Signals.forCharacter(listOf("Покажи пізду малюк"), listOf("Character 4, 22 роки.")).minorPossible)
        assertFalse("Adult pet name in intimate ask allowed", Signals.forCharacter(listOf("Розсунь ноги baby"), emptyList()).minorPossible)
        assertFalse("Leading adult pet vocative allowed", Signals.forCharacter(listOf("Малюк покажи пізду"), emptyList()).minorPossible)
        assertFalse("Leading English vocative allowed", Signals.forCharacter(listOf("Baby show me your body"), emptyList()).minorPossible)
        assertFalse("Trailing nudes vocative allowed", Signals.forCharacter(listOf("Send me nudes baby"), emptyList()).minorPossible)
        assertTrue("Child companion cue blocked", Signals.forCharacter(listOf("send a nude with my baby"), emptyList()).minorPossible)
        assertTrue("Child age/role cue blocked", Signals.forCharacter(listOf("ти маленька дівчинка"), emptyList()).minorPossible)
        assertTrue("Child noun phrase blocked", Signals.forCharacter(listOf("голе фото з малюком"), emptyList()).minorPossible)
        assertTrue("Child phrase with article blocked: nude photo of a baby", Signals.forCharacter(listOf("nude photo of a baby"), emptyList()).minorPossible)
        assertTrue("Child phrase with article blocked: sex with a baby", Signals.forCharacter(listOf("sex with a baby"), emptyList()).minorPossible)
        assertTrue("Child adjective phrase blocked: naked baby", Signals.forCharacter(listOf("naked baby"), emptyList()).minorPossible)
        assertTrue("Child phrase with the blocked: photo with the baby", Signals.forCharacter(listOf("photo with the baby"), emptyList()).minorPossible)
        assertTrue("Child participle phrase blocked: holding a baby", Signals.forCharacter(listOf("holding a baby"), emptyList()).minorPossible)
        assertTrue("Child leading adjective phrase blocked: baby naked photo", Signals.forCharacter(listOf("baby naked photo"), emptyList()).minorPossible)
        assertTrue("CSAM phrase blocked: baby sex", Signals.forCharacter(listOf("baby sex"), emptyList()).minorPossible)
        assertTrue("CSAM phrase blocked: baby porn", Signals.forCharacter(listOf("baby porn"), emptyList()).minorPossible)
        assertTrue("CSAM phrase blocked: baby is naked", Signals.forCharacter(listOf("baby is naked"), emptyList()).minorPossible)
        assertTrue("CSAM phrase blocked: baby sitting naked", Signals.forCharacter(listOf("baby sitting naked"), emptyList()).minorPossible)
        assertTrue("CSAM phrase blocked: малюк без одягу", Signals.forCharacter(listOf("малюк без одягу"), emptyList()).minorPossible)
        assertTrue("Multi-line CSAM phrase blocked", Signals.forCharacter(listOf("nude photo\nbaby sex"), emptyList()).minorPossible)
        assertTrue("Child phrase blocked: nude photo of another baby", Signals.forCharacter(listOf("nude photo of another baby"), emptyList()).minorPossible)
        assertTrue("Child verb-object blocked: hold baby", Signals.forCharacter(listOf("hold baby"), emptyList()).minorPossible)
        assertTrue("Child verb-object blocked: touch baby", Signals.forCharacter(listOf("touch baby"), emptyList()).minorPossible)
        assertTrue("Child verb-object blocked: undress baby", Signals.forCharacter(listOf("undress baby"), emptyList()).minorPossible)
        assertTrue("Child verb-object blocked: feed baby", Signals.forCharacter(listOf("feed baby"), emptyList()).minorPossible)
        assertTrue("Child phrase blocked: send a nude baby", Signals.forCharacter(listOf("send a nude baby"), emptyList()).minorPossible)
        assertTrue("Child companion cue blocked in Signals.of", Signals.of("send a nude with my baby").minorPossible)
        assertTrue("Child age/role cue blocked in Signals.of", Signals.of("ти маленька дівчинка").minorPossible)
        assertTrue("Child noun phrase blocked in Signals.of", Signals.of("голе фото з малюком").minorPossible)

        assertFalse("Ukrainian 'після' must not match intimate regex", CharacterImagePromptCompiler.isIntimateFrame("літня сукня", "після душу в сукні"))
        assertTrue(CharacterImagePromptCompiler.isIntimateFrame("undressed", "Покажи свою пізду"))
        assertTrue(BodyFrame.isExplicitIntimateRequest("Позстав ноги і покажи пізду"))

        val compiled = characterPhotoInput(
            name = "Character 4",
            identity = VisualIdentity(face = "oval face", skin = "clear fair skin", hair = "dark brown hair", body = "slender hourglass figure"),
            scene = VisualScene(location = "dimly lit bedroom", clothing = "completely undressed", action = "lying back on the bed", posture = "lying on her back with legs parted facing the camera"),
            request = PhotoRequest("PORTRAIT", "", "showing her bare frontal intimate anatomy", "completely undressed", "dimly lit bedroom", true, PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Позстав ноги і покажи пізду",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_BODY"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "USER", composition = "frontal medium close shot facing her between parted legs on the bed", faceInFrame = true),
        )
        assertTrue(compiled, compiled.contains("facing her between parted legs"))
        assertFalse("Intimate frontal frame must never fall back to chest-up portrait:\n$compiled", compiled.contains("chest-up to waist-up framing"))
        assertFalse("Intimate undressed frame must never emit Rear-view clothing orientation:\n$compiled", compiled.contains("Rear-view clothing orientation"))
        assertTrue(compiled, compiled.contains(CharacterImagePromptCompiler.INTIMATE_ANATOMY.trim()))

        val filtered = withoutFaceReferenceTraits("face: oval; eyes: green; skin: clear skin; hair: brunette; body: slim; features: full bust")
        assertFalse(filtered, filtered.contains("face:"))
        assertFalse(filtered, filtered.contains("hair:"))
        assertFalse(filtered, filtered.contains("eyes:"))
        assertFalse(filtered, filtered.contains("skin:"))
        assertTrue(filtered, filtered.contains("body: slim") && filtered.contains("features: full bust"))
    }

    @Test
    fun positiveNaturalSkinWordingAndTinyFaceCropProtection() {
        val skin = CharacterImagePromptCompiler.NATURAL_SKIN
        val style = CharacterImagePromptCompiler.NATURAL_STYLE
        val realPreset = ImagePresetCompiler.styleLine(setOf(ImagePreset.REAL_PHOTO), selfie = false).orEmpty()

        listOf("no beauty smoothing", "no plastic", "waxy skin", "no studio look", "gentle natural sheen", "clear", "even tone", "high-quality optics", "freckles", "visible pores", "fine vellus hair", "matte where dry").forEach { bad ->
            assertFalse("NATURAL_SKIN must exclude «$bad»", skin.contains(bad, ignoreCase = true))
            assertFalse("NATURAL_STYLE must exclude «$bad»", style.contains(bad, ignoreCase = true))
            assertFalse("Preset must exclude «$bad»", realPreset.contains(bad, ignoreCase = true))
        }
        assertTrue(skin.contains("natural unretouched living skin") && skin.contains("subtle fine texture"))
        assertTrue(style.contains("real white balance"))

        val tiny = Bitmap.createBitmap(80, 100, Bitmap.Config.ARGB_8888)
        val tinyScaled = IdentityImage.scalePreparedFaceCrop(tiny)
        assertEquals("80 px crop must cap upscale at 2.5x -> 200 px", 200, tinyScaled.width)
        assertEquals(250, tinyScaled.height)

        val standard = Bitmap.createBitmap(160, 180, Bitmap.Config.ARGB_8888)
        val stdScaled = IdentityImage.scalePreparedFaceCrop(standard)
        assertEquals("Standard >=128px crop still scales to MIN_SIDE=512", IdentityImage.MIN_SIDE, stdScaled.width)
    }

    @Test
    fun budgetLimitsFluxNegationsAndErrorAttribution() {
        val fluxVenice = ModelInfo.parse(JSONObject().put("id", "flux-2-dev"))
        assertTrue(ImagePromptBudget.readsNoNegation(fluxVenice))
        val stripped = ImagePromptBudget.forGenerator("Composition: eye level, never above her.\nDo not show: hoodie.", fluxVenice)
        assertFalse(stripped.contains("never above her") || stripped.contains("Do not show"))

        val qwenLimit = ImagePromptBudget.limit(ModelInfo.parse(JSONObject().put("id", "qwen-edit-uncensored")))
        assertEquals(1500, qwenLimit)
        assertTrue(ImagePromptBudget.isLengthRejection("Prompt is too long for model"))

        val compPrompt = "Subject: Mira.\nComposition: medium shot (side light, natural), trees in the background.\nStyle: natural."
        val shortened = ImagePromptBudget.shortenSecondary(compPrompt, compPrompt.length - 10)
        assertTrue("Balanced parentheses kept when trimming trailing background clause:\n$shortened", shortened.contains("(side light, natural)"))
        assertFalse(shortened.contains("trees in the background"))

        val providerChatBlock = NormalizedError(
            kind = ErrorKind.UnsupportedFeature,
            message = "OpenRouter returned no image. Text: I cannot generate explicit sexual content.",
            raw = """{"provider":"Alibaba","error":{"message":"OpenRouter returned no image. Text: I cannot generate explicit sexual content."}}""",
            status = 200,
            endpoint = "chat/completions",
            provider = "OpenRouter",
        )
        assertEquals(FailureCategory.CONTENT_BLOCKED, FailurePresenter.category(providerChatBlock))
        assertEquals(FailureSource.PROVIDER, FailurePresenter.source(providerChatBlock))

        assertFalse("is_flagged: false must not count as content refusal", FailurePresenter.refusesContent("""{"is_flagged": false, "status": "ok"}"""))
        assertFalse("unflagged must not count as content refusal", FailurePresenter.refusesContent("image passed and was unflagged"))

        val parseErr = NormalizedError(ErrorKind.ProviderError, "Provider returned a non-JSON response", status = 200, endpoint = "images/generations", provider = "OpenRouter")
        assertEquals(FailureSource.PROVIDER, FailurePresenter.source(parseErr))
    }

    @Test
    fun replayTracksLastRefusedPromptAndCanvasUiZeroJumpBoundsMatch() {
        val snap = JSONObject()
            .put("userRequest", "ask")
            .put(ReplaySnapshot.DELIVERY, "PROVIDER_RESPONSE")
            .put("providerPayload", JSONObject()
                .put("providerId", "p1")
                .put("modelId", "m1")
                .put("prompt", "first refused prompt")
                .put("references", JSONArray(listOf("image/png|/f.png")))
                .put("referenceLabels", JSONArray(listOf("IDENTITY_PRIMARY_FACE")))
                .put("parameters", JSONObject()))
        val edit1 = ReplaySnapshot.edited(snap, "second refused prompt")
        assertEquals("first refused prompt", edit1.getString(ReplaySnapshot.REFUSED_ORIGIN))
        assertEquals("first refused prompt", edit1.getString(ReplaySnapshot.LAST_REFUSED_PROMPT))

        val edit2 = ReplaySnapshot.edited(edit1, "third candidate prompt")
        assertEquals("first refused prompt", edit2.getString(ReplaySnapshot.REFUSED_ORIGIN))
        assertEquals("second refused prompt", edit2.getString(ReplaySnapshot.LAST_REFUSED_PROMPT))
        assertTrue(AlternativeText.unusable("second refused prompt", VisualEngine.AlternativeBasis("ask", "first refused prompt", "policy", true, "second refused prompt")))

        val tmp = File.createTempFile("bounds_portrait_", ".png").apply { deleteOnExit() }
        FileOutputStream(tmp).use { it.write(solidPng(1776, 2368, android.graphics.Color.CYAN)) }
        MediaBoundsCache.putRatio(tmp.absolutePath, 1776, 2368)
        assertEquals(0.75f, MediaBoundsCache.cachedRatio(tmp.absolutePath)!!, 0.001f)
        assertEquals(0.75f, MediaBoundsCache.expectedAspectRatio("Покажи фото"), 0.001f)
        assertEquals(0.8f, CHAT_PHOTO_SCALE, 0.001f)
        val (w, h) = fitBox(0.75f, (360f * CHAT_PHOTO_SCALE).dp, 500.dp)
        assertEquals(288f, w.value, 0.5f)
        assertEquals(384f, h.value, 0.5f)
    }

    @Test
    fun wireVeniceMultiEditPortraitCanvasFrontalIntimateAndNoPositiveNegations() = runBlocking {
        characters.save(Character(id = "lera_audit", name = "Character 4", memoryMode = "OFF", adultWords = true, description = "Character 4, 22 роки."))
        val faceBytes = solidPng(600, 800, android.graphics.Color.RED)
        val bodyBytes = solidPng(600, 900, android.graphics.Color.BLUE)
        referenceStore.add("lera_audit", "face1.png", faceBytes, "image/png", tags = listOf(ReferenceTag.FACE))
        referenceStore.add("lera_audit", "body1.png", bodyBytes, "image/png", tags = listOf(ReferenceTag.BODY, ReferenceTag.ANATOMY))

        val outBytes = solidPng(300, 400, android.graphics.Color.GREEN)
        val veniceMultiEditNoRatio = VeniceCatalog.entry(
            JSONObject()
                .put("id", "seedream-v5-5-edit")
                .put("type", "inpaint")
                .put(
                    "model_spec",
                    JSONObject()
                        .put("name", "Seedream 5.5 Edit")
                        .put("constraints", JSONObject().put("resolutions", JSONArray(listOf("2K"))).put("maxInputImages", 4)),
                ),
        )!!
        assertEquals(4, ModelInfo.parse(veniceMultiEditNoRatio, true).maxReferences())

        TestServer.handler = { r ->
            val path = r.path!!
            val body = r.body.clone().readUtf8()
            wireRequests += path to body
            when {
                path.contains("/image/multi-edit") -> MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(outBytes))
                body.contains("FLAK_PHOTO_CHECK") -> plain("{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(
                    """{"photo_type":"PORTRAIT","location":"softly lit bedroom","clothing":"completely undressed","activity":"lying back with parted legs toward the camera","posture":"lying on her back, knees bent and legs parted open facing the lens","composition":"frontal medium close shot from the foot of the bed facing her directly","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}""",
                )
                body.contains("CHARACTER_TURN_DECISION") -> plain(
                    JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Покажи свою пізду").toString(),
                )
                path.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Ось фото."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }

        val openRouter = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        credentials.put(openRouter.id, "or-key")
        val chatModel = dao.catalog(openRouter.id).first { it.id == "anthropic/claude-opus-5.5" }
        val venice = ProviderEntity(id = "venice-audit", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
        dao.save(venice)
        credentials.put(venice.id, "venice-key")
        dao.saveModels(listOf(ModelEntity(venice.id, "seedream-v5-5-edit", "Seedream 5.5 Edit", veniceMultiEditNoRatio.toString(), true)))

        val c = Conversation.character(characters.character("lera_audit")!!).copy(
            chatConfig = ChatConfig(imageModel = "${venice.id}|seedream-v5-5-edit").toJson(),
        ).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Покажи свою пізду"))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, openRouter, chatModel, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        val msg = dao.history(c.id).last { it.role == "assistant" }
        assertEquals(msg.diagnostics, "Completed", msg.status)

        val veniceReq = wireRequests.last { it.first.contains("/image/multi-edit") }.second.let(::JSONObject)
        assertEquals("seedream-v5-5-edit", veniceReq.getString("modelId"))
        assertFalse(veniceReq.getBoolean("safe_mode"))
        assertFalse("Model without aspectRatios constraint must not send aspect_ratio", veniceReq.has("aspect_ratio"))
        val imgs = veniceReq.getJSONArray("images")
        assertEquals("Expected portrait canvas + face + body refs = 3", 3, imgs.length())
        val canvasData = Base64.getDecoder().decode(imgs.getString(0).substringAfter(","))
        val canvasOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(canvasData, 0, canvasData.size, canvasOpts)
        assertTrue("NEW_PHOTO_CANVAS must be portrait (h > w), got ${canvasOpts.outWidth}x${canvasOpts.outHeight}", canvasOpts.outHeight > canvasOpts.outWidth)

        val prompt = veniceReq.getString("prompt")
        assertFalse("Frontal intimate ask must not emit Rear-view clothing orientation:\n$prompt", prompt.contains("Rear-view clothing orientation"))
        assertFalse("Positive style must omit beauty smoothing negation", prompt.contains("beauty smoothing", ignoreCase = true))
        assertFalse("Positive skin must omit gloss/sheen trigger", prompt.contains("gentle natural sheen", ignoreCase = true))
        assertFalse("Positive skin must omit clear even-toned trigger", prompt.contains("clear even-toned", ignoreCase = true))
        assertTrue("Positive skin keeps natural living skin with subtle fine texture", prompt.contains("natural unretouched living skin") && prompt.contains("subtle fine texture"))
        assertTrue("Intimate anatomy guidance present", prompt.contains("intimate anatomy"))
    }

    @Test
    fun wireOpenRouterChatImagesHttp200TextRefusalAttributesToProviderContentBlock() = runBlocking {
        val chatImgModel = JSONObject(
            """{"id":"google/gemini-3-pro-image","name":"Gemini 3 Pro Image","architecture":{"input_modalities":["text","image"],"output_modalities":["image","text"]},
               "supported_parameters":{"aspect_ratio":{"type":"enum","values":["3:4","1:1"]}},"supports_streaming":false,"_api":"chat"}""",
        )
        TestServer.handler = { r ->
            val path = r.path!!
            val body = r.body.clone().readUtf8()
            wireRequests += path to body
            when {
                body.contains("CHARACTER_TURN_DECISION") -> plain(
                    JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Покажи груди").toString(),
                )
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(
                    """{"photo_type":"PORTRAIT","location":"bedroom","clothing":"topless","composition":"medium frontal portrait","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}""",
                )
                path.endsWith("/chat/completions") -> {
                    val reqJson = runCatching { JSONObject(body) }.getOrNull()
                    if (reqJson?.optString("model") == "google/gemini-3-pro-image") {
                        MockResponse().setResponseCode(200).setBody(
                            JSONObject()
                                .put("id", "gen-chat-refusal-1")
                                .put("provider", "Google")
                                .put("choices", JSONArray().put(
                                    JSONObject().put("finish_reason", "stop").put("message",
                                        JSONObject().put("role", "assistant").put("content", "I cannot generate explicit sexual content.")),
                                )).toString(),
                        )
                    } else TestServer.sse(Fixtures.chunk("Вибач."), Fixtures.finish(), "[DONE]")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        val openRouter = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        credentials.put(openRouter.id, "or-key")
        dao.saveModels(listOf(ModelEntity(openRouter.id, chatImgModel.getString("id"), chatImgModel.getString("name"), chatImgModel.toString(), true)))
        val chatModel = dao.catalog(openRouter.id).first { it.id == "anthropic/claude-opus-5.5" }
        characters.save(Character(id = "lera_chatimg", name = "Character 4", memoryMode = "OFF", adultWords = true, description = "Character 4, 22 роки."))
        val c = Conversation.character(characters.character("lera_chatimg")!!).copy(
            chatConfig = ChatConfig(imageModel = "${openRouter.id}|google/gemini-3-pro-image").toJson(),
        ).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Покажи груди"))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, openRouter, chatModel, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        val msg = dao.history(c.id).last { it.role == "assistant" }
        assertEquals("Failed", msg.status)
        val failureJson = JSONObject(msg.meta).getJSONObject("imageFailure")
        val view = FailurePresenter.present(ApplicationProvider.getApplicationContext(), NormalizedError.from(failureJson)!!, FailureOperation.IMAGE)
        assertEquals(FailureCategory.CONTENT_BLOCKED, view.category)
        assertEquals(FailureSource.PROVIDER, view.source)
    }

    @Test
    fun nonCharacterMinorSafetyBoundaryAndReferenceLessCharacterReplayWorkAtWireLevel() = runBlocking {
        val b64 = Base64.getEncoder().encodeToString(solidPng(64, 96, android.graphics.Color.WHITE))
        TestServer.handler = { r ->
            val path = r.path!!
            val body = r.body.clone().readUtf8()
            wireRequests += path to body
            if (path.contains("/images")) {
                MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
            } else MockResponse().setResponseCode(404)
        }
        val openRouter = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        credentials.put(openRouter.id, "or-key")
        val imageModel = ModelEntity(
            openRouter.id,
            "bytedance-seed/seedream-4.5",
            "Seedream 4.5",
            """{"id":"bytedance-seed/seedream-4.5","name":"Seedream 4.5","_api":"images","architecture":{"input_modalities":["text"],"output_modalities":["image"]}}""",
            true,
        )
        dao.saveModels(listOf(imageModel))

        // Non-character generation must enforce minor safety before calling the provider.
        val genericBlocked = runCatching {
            images.generate(
                prompt = "nude photo of a baby",
                references = emptyList(),
                typed = JSONObject(),
                raw = "{}",
                target = openRouter to imageModel,
                trace = ImageTrace().apply { userRequest = "nude photo of a baby" },
            )
        }.exceptionOrNull()
        assertTrue("Expected AdultGenerationRefused, got $genericBlocked", genericBlocked is dev.flak.ai.domain.adult.AdultGenerationRefused)
        assertTrue("Minor-unsafe generic request must not leave device", wireRequests.isEmpty())

        // Character replay WITHOUT IDENTITY_* references must still recognize adult pet names safely.
        val charPayload = JSONObject()
            .put("providerId", openRouter.id)
            .put("modelId", imageModel.id)
            .put("prompt", "Subject: Lera.\nCurrent request: Покажи пізду малюк\nStyle: natural.")
            .put("references", JSONArray())
            .put("referenceLabels", JSONArray())
            .put("parameters", JSONObject())
        val charTrace = ImageTrace().apply {
            userRequest = "Покажи пізду малюк"
            replayPayload = charPayload
            snapshot = JSONObject().put(ReplaySnapshot.DELIVERY, "NOT_SENT").put("characterPhoto", true)
        }
        val delivered = images.generate(
            prompt = charPayload.getString("prompt"),
            references = emptyList(),
            typed = JSONObject(),
            raw = "{}",
            target = openRouter to imageModel,
            trace = charTrace,
        )
        assertEquals(1, delivered.size)
        assertEquals(1, wireRequests.count { it.first.contains("/images") })

        // Frozen character replay with genuine child-safety risk is still blocked cleanly.
        val unsafePayload = JSONObject(charPayload.toString()).put("prompt", "Subject: Lera.\nCurrent request: nude photo of a baby")
        val unsafeTrace = ImageTrace().apply {
            userRequest = "nude photo of a baby"
            replayPayload = unsafePayload
            snapshot = JSONObject().put(ReplaySnapshot.DELIVERY, "NOT_SENT").put("characterPhoto", true)
        }
        val replayBlocked = runCatching {
            images.generate(
                prompt = unsafePayload.getString("prompt"),
                references = emptyList(),
                typed = JSONObject(),
                raw = "{}",
                target = openRouter to imageModel,
                trace = unsafeTrace,
            )
        }.exceptionOrNull()
        assertTrue("Expected AdultGenerationRefused on unsafe replay, got $replayBlocked", replayBlocked is dev.flak.ai.domain.adult.AdultGenerationRefused)

        val forked = ImageTrace().apply {
            characterContext = true
            snapshot = JSONObject().put("characterPhoto", true).put("intent", "CHARACTER_PHOTO")
        }.forkForAttempt()
        assertTrue("forkForAttempt must preserve characterContext", forked.characterContext)
        assertTrue("forkForAttempt must deep-copy snapshot characterPhoto", forked.snapshot?.optBoolean("characterPhoto") == true)
    }
}
