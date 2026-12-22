package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.CharacterPhotos
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.character.isMirrorShot
import dev.flak.ai.domain.character.oneFreeHand
import dev.flak.ai.domain.character.withoutHeldPhone
import dev.flak.ai.domain.visual.AnatomyConsistency
import dev.flak.ai.domain.visual.EnglishLook
import dev.flak.ai.domain.visual.PhotoCheck
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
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

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AnatomyAndFramingQaTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile private var decision: (String) -> JSONObject = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
    @Volatile private var refuse = false
    @Volatile private var briefAnswer = """{"photo_type":"PORTRAIT","location":"bedroom","clothing":"a grey t-shirt","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
    private val checkAnswers = ConcurrentLinkedQueue<String>()

    private val seedream = JSONObject(
        """{"id":"bytedance-seed/seededit-4.5","name":"ByteDance Seed: Seedream 4.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","9:16"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
           "supports_streaming":false,"_api":"images"}"""
    )

    private fun png(size: Int = 8): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString()
    )

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = false
        EnglishLook.forget()
        val b64 = java.util.Base64.getEncoder().encodeToString(png(8))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") ->
                    if (refuse) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Sensitive content refused","code":"InputTextSensitiveContentDetected"}}""")
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("FLAK_PHOTO_CHECK") -> plain(checkAnswers.poll() ?: "{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(briefAnswer)
                body.contains("CHARACTER_TURN_DECISION") -> plain(decision(body).toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            credentials.put(provider.id, "sk-test")
            dao.saveModels(listOf(ModelEntity(provider.id, seedream.getString("id"), seedream.getString("name"), seedream.toString(), true)))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "ksy", name = "Марина", memoryMode = "OFF", description = "Марина, 23 роки."))
            referenceStore.add("ksy", "face.png", png(10), "image/png", tags = listOf(ReferenceTag.FACE))
        }
    }

    private fun chat(): Conversation = runBlocking {
        Conversation.character(characters.character("ksy")!!).copy(chatConfig = ChatConfig(imageModel = "or|bytedance-seed/seededit-4.5").toJson()).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String, meta: String = "{}"): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text, meta = meta))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }.map { JSONObject(it.second) }

    @Test
    fun backgroundMirrorInSelfieDoesNotTriggerMirrorHijackOrThirdArm() {
        assertFalse(isMirrorShot("close front-camera selfie in the bathroom, a mirror just at the edge of the frame"))
        assertFalse(isMirrorShot("front-camera selfie, mirror behind her on the wall"))
        assertTrue(isMirrorShot("full-length mirror selfie, camera at hip height"))
        assertTrue(isMirrorShot("shot of her reflection in the mirror"))

        val prompt = characterPhotoInput(
            name = "Character 1",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "bathroom", posture = "one hand resting on the counter"),
            request = PhotoRequest("SELFIE", "", "", null, null, true, PhotoCapture.SELFIE),
            currentRequest = "Зроби селфі у ванній",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(
                others = "",
                takenBy = "SELF",
                composition = "front-camera selfie at eye level, mirror just at the edge of the frame",
                faceInFrame = true,
            ),
        )
        assertTrue(prompt, prompt.contains("Capture: SELFIE — eye-level front-camera selfie"))
        assertFalse("must not flip to MIRROR SELFIE: $prompt", prompt.contains("MIRROR SELFIE"))
        assertFalse("must not add phone-in-hand: $prompt", prompt.contains("phone in one hand held toward the mirror"))

        val mirrorPrompt = characterPhotoInput(
            name = "Character 1",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "bathroom", posture = "holding the phone toward the mirror, her other hand on her hip"),
            request = PhotoRequest("MIRROR", "", "", null, null, true, PhotoCapture.SELFIE),
            currentRequest = "Селфі в дзеркалі",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "SELF", composition = "mirror selfie, waist-up", faceInFrame = true),
        )
        assertTrue(mirrorPrompt, mirrorPrompt.contains("Capture: MIRROR SELFIE"))
    }

    @Test
    fun framingHerFromTheHipsUpIsPreservedWithoutTruncation() {
        val o = PoseWords.unasked(
            JSONObject()
                .put("composition", "framing her from the hips up, natural light from the window")
                .put("posture", "standing relaxed by the window"),
            "Покажи фото біля вікна",
        )
        assertEquals("framing her from the hips up, natural light from the window", o.getString("composition"))
        assertFalse(o.getString("composition").contains("from the,"))

        val unaskedPose = PoseWords.unasked(
            JSONObject().put("posture", "lying on her stomach, hips up, looking back"),
            "Покажи фото",
        )
        assertEquals("lying on her stomach, hips up, looking back", unaskedPose.getString("posture"))
    }

    @Test
    fun anatomyConsistencyAllocatesSingleOwnerArmsAndResolvesCrossSectionConflicts() {
        // Mirror selfie: phone arm is camera arm (does not consume the 1 free arm); extra arm is dropped.
        val mirrorNormalized = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.SELFIE,
                mirror = true,
                requested = "",
                composition = "mirror selfie, waist-up",
                action = "holding the phone in her right hand",
                posture = "left hand resting on her hip, right arm raised behind her head",
                heldObjects = "left hand holding a towel",
            )
        )
        assertEquals(1, mirrorNormalized.freeArmBudget)
        assertTrue(mirrorNormalized.action.contains("holding the phone"))
        assertEquals("left hand resting on her hip", mirrorNormalized.posture)
        assertEquals("", mirrorNormalized.heldObjects)

        // Front-camera selfie: 1 free arm total across Requested/Composition/Scene; valid single "the other hand" preserved when alone.
        val singleOtherHand = oneFreeHand(listOf("", "standing, the other hand on her hip", ""))
        assertEquals("standing, the other hand on her hip", singleOtherHand[1])

        // Extended A_HAND recognizes arm/forearm/elbow/wrist.
        val armLimited = oneFreeHand(listOf("left forearm resting on the table", "right elbow propped on the pillow", "left wrist near her chin"))
        assertEquals("left forearm resting on the table", armLimited[0])
        assertEquals("", armLimited[1])
        assertEquals("", armLimited[2])

        // PHOTO_OF_CHARACTER strips stale "holding the phone" without dropping scene prop "near the phone".
        assertEquals("standing by the counter", withoutHeldPhone("standing by the counter, holding the phone in one hand"))
        assertEquals("one hand resting on the table near the phone", withoutHeldPhone("one hand resting on the table near the phone"))
    }

    @Test
    fun selfieWiderCompositionAndActiveArmPoseAvoidContradictoryDefaults() {
        val wider = characterPhotoInput(
            name = "Character 1",
            identity = VisualIdentity(),
            scene = VisualScene(location = "bedroom", posture = "one hand raised to her hair"),
            request = PhotoRequest("SELFIE", "", "", null, null, true, PhotoCapture.SELFIE),
            currentRequest = "Зроби селфі в повний зріст",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "SELF", composition = "full-body front-camera selfie", faceInFrame = true),
        )
        assertFalse("wider selfie must not say chest-up portrait: $wider", wider.contains("chest-up portrait"))
        assertFalse("active arm pose must not say relaxed shoulders: $wider", wider.contains("relaxed shoulders"))
        assertTrue(wider, wider.contains("framing matching the requested composition"))
    }

    @Test
    fun keepSecondPreservesVerifiedOrBorderlineFrameOneWhenSecondCheckReturnsNull() {
        runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "${provider.id}|${model.id}") }
        try {
            // Frame 1 has 1 borderline limb defect (weight=1), Frame 2 check returns unparsable prose -> null.
            checkAnswers.clear()
            checkAnswers.add("""{"same_person": 8, "limbs": ["possible sixth finger"], "physics": "ok", "scene": 8, "skin": "natural"}""")
            checkAnswers.add("Sorry, I cannot evaluate this image.")
            val c = chat()
            decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)) }
            val answer = send(c, "Скинь фото")
            assertEquals("Completed", answer.status)
            assertEquals(2, imageBodies().size)
            val check = JSONObject(answer.meta).getJSONObject("visual").getJSONObject("photoCheck")
            assertTrue(check.getBoolean("regenerated"))
            assertEquals("unverified Frame 2 must not delete borderline Frame 1", 1, check.getInt("kept"))
        } finally {
            runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "") }
            checkAnswers.clear()
        }
    }

    @Test
    fun photoCheckOcclusionToleranceDoesNotRejectGoodPhotos() {
        runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "${provider.id}|${model.id}") }
        try {
            checkAnswers.clear()
            checkAnswers.add("""{"same_person": 9, "limbs": ["left hand hidden behind her hair", "feet cropped out by waist-up framing"], "out_of_frame": [], "physics": "ok", "scene": 9, "skin": "natural"}""")
            val c = chat()
            decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)) }
            val answer = send(c, "Скинь фото")
            assertEquals("Completed", answer.status)
            assertEquals("occluded/cropped limb must not trigger paid regeneration", 1, imageBodies().size)
            val visual = JSONObject(answer.meta).getJSONObject("visual")
            assertEquals(AnatomyConsistency.FRAMING_COMPLETE, visual.getString("framingStatus"))
        } finally {
            runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "") }
            checkAnswers.clear()
        }
    }

    @Test
    fun missingFramingEvidenceDoesNotBuyARetry() {
        runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "${provider.id}|${model.id}") }
        try {
            checkAnswers.clear()
            checkAnswers.add("""{"same_person": 9, "limbs": ["left hand hidden behind her hair", "feet cropped out by waist-up framing"], "physics": "ok", "scene": 9, "skin": "natural"}""")
            val c = chat()
            decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)) }
            val answer = send(c, "Скинь фото")
            assertEquals("Completed", answer.status)
            assertEquals("occluded/cropped limb must not trigger paid regeneration", 1, imageBodies().size)
            val visual = JSONObject(answer.meta).getJSONObject("visual")
            assertEquals(false, visual.getJSONObject("photoCheck").getBoolean("qualityConfirmed"))
            assertEquals(AnatomyConsistency.FRAMING_UNVERIFIED, visual.getString("framingStatus"))
        } finally {
            runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "") }
            checkAnswers.clear()
        }
    }

    @Test
    fun outOfFrameBodyPartsProduceCroppedAssessmentAndWiderRetryPreservesScene() {
        runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "${provider.id}|${model.id}") }
        try {
            checkAnswers.clear()
            checkAnswers.add("""{"same_person": 9, "limbs": "ok", "physics": "ok", "out_of_frame": ["chest", "breasts"], "scene": 5, "skin": "natural", "reason": "cropped too high"}""")
            checkAnswers.add("""{"same_person": 9, "limbs": "ok", "physics": "ok", "out_of_frame": [], "scene": 9, "skin": "natural", "reason": "everything visible"}""")
            val c = chat()
            decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)) }
            briefAnswer = """{"photo_type":"PORTRAIT","location":"living room by the window","clothing":"unbuttoned shirt","posture":"standing by the window","lighting":"daylight from the window","composition":"chest-up portrait","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
            val answer = send(c, "Скинь фото в кімнаті біля вікна")
            assertEquals("Completed", answer.status)
            assertEquals("cropped frame triggers wider retry", 2, imageBodies().size)
            val secondPrompt = imageBodies()[1].getString("prompt")
            assertTrue("wider framing instruction added: $secondPrompt", secondPrompt.contains("Framing adjustment:"))
            assertTrue("face/identity kept: $secondPrompt", secondPrompt.contains("Subject: Maryna"))
            assertTrue("place kept: $secondPrompt", secondPrompt.contains("living room by the window"))
            assertTrue("pose kept: $secondPrompt", secondPrompt.contains("standing by the window"))
            assertTrue("lighting kept: $secondPrompt", secondPrompt.contains("daylight from the window"))
            val visual = JSONObject(answer.meta).getJSONObject("visual")
            assertEquals(AnatomyConsistency.FRAMING_COMPLETE, visual.getString("framingStatus"))
            assertEquals(0, visual.getJSONArray("outOfFrame").length())

            // When both frames remain cropped, CROPPED + outOfFrame is recorded in meta["visual"].
            bodies.clear()
            checkAnswers.clear()
            checkAnswers.add("""{"same_person": 9, "limbs": "ok", "physics": "ok", "out_of_frame": ["lower body"]}""")
            checkAnswers.add("""{"same_person": 9, "limbs": "ok", "physics": "ok", "out_of_frame": ["lower body"]}""")
            val stillCropped = send(c, "Покажи фото в повний зріст")
            val croppedVisual = JSONObject(stillCropped.meta).getJSONObject("visual")
            assertEquals(AnatomyConsistency.FRAMING_CROPPED, croppedVisual.getString("framingStatus"))
            assertEquals("lower body", croppedVisual.getJSONArray("outOfFrame").getString(0))
        } finally {
            runBlocking { prefs.set(ModelSlot.PHOTO_CHECK.key, "") }
            checkAnswers.clear()
        }
    }

    @Test
    fun againAndShcheRazPreserveSceneAndOutfitWhileVaryingFramingNaturally() {
        val c = chat()
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen","clothing":"red summer dress","posture":"leaning by the counter","lighting":"morning sunlight","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val first = send(c, "Скинь фото на кухні в червоній сукні")
        assertEquals("Completed", first.status)
        val savedPhoto = runBlocking { characters.recentPhotos("ksy", 1).first() }
        assertEquals("CharacterPhoto.pose stores scene.posture", "leaning by the counter", savedPhoto.pose)

        // Next turn: bare "Ще раз" right after her photo -> natural frame variation (ANOTHER_FRAME, preserves outfit & place).
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"SAME_SHOT","wardrobe_relation":"FLEXIBLE","location":"kitchen","clothing":"red summer dress","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val repeat = send(c, "Ще раз")
        assertEquals("Completed", repeat.status)
        val repeatPrompt = imageBodies().last().getString("prompt")
        assertTrue(repeatPrompt, repeatPrompt.contains("place: kitchen"))
        assertTrue(repeatPrompt, repeatPrompt.contains("outfit: red summer dress"))
        assertTrue("allows natural framing/pose variation: $repeatPrompt", repeatPrompt.contains("Same place, a new moment"))
        assertFalse("must not lock exact previous shot pose/seed clone: $repeatPrompt", repeatPrompt.contains("Repeat the previous photographic moment"))

        // English "again" after a text turn also resolves to ANOTHER_FRAME variation without dropping scene/outfit.
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("shot_relation", "SAME_SHOT").put("user_quote", Fixtures.latestUserTurn(body)) }
        val again = send(c, "again")
        assertEquals("Completed", again.status)
        val againPrompt = imageBodies().last().getString("prompt")
        assertTrue(againPrompt, againPrompt.contains("place: kitchen"))
        assertTrue(againPrompt, againPrompt.contains("outfit: red summer dress"))
        assertFalse(againPrompt, againPrompt.contains("Repeat the previous photographic moment"))
    }

    @Test
    fun failedAndBlockedRetriesNeverOverwriteConfirmedSceneState() {
        val c = chat()
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"living room","clothing":"blue sweater","posture":"sitting on the sofa","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val confirmed = send(c, "Скинь фото у вітальні")
        assertEquals("Completed", confirmed.status)
        val confirmedScene = runBlocking { visualDao.state(c.id)!!.scene }
        assertTrue(confirmedScene, confirmedScene.contains("living room") && confirmedScene.contains("blue sweater"))

        // Failed/refused attempt in a different place/outfit must NOT corrupt the confirmed scene state.
        refuse = true
        briefAnswer = """{"photo_type":"PORTRAIT","location":"beach","clothing":"swimsuit","posture":"standing by the water","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val blocked = send(c, "Скинь фото на пляжі в купальнику")
        assertEquals("Failed", blocked.status)
        val afterBlockedScene = runBlocking { visualDao.state(c.id)!!.scene }
        assertEquals(confirmedScene, afterBlockedScene)
        assertFalse(afterBlockedScene.contains("beach"))
        assertFalse(afterBlockedScene.contains("swimsuit"))
    }

    @Test
    fun englishLookPersistsAcrossMemoryResetAndDocumentsRouteToDecision() {
        val tempFile = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "test-english-look.json")
        EnglishLook.configure(tempFile)
        val saved = "eyes: зелені; body: струнка"
        runBlocking {
            assertEquals("eyes: green; body: slim", EnglishLook.of(saved) { "eyes: green; body: slim" })
            EnglishLook.forgetMemoryOnly()
            var calls = 0
            assertEquals("eyes: green; body: slim", EnglishLook.of(saved) { calls++; "eyes: green; body: slender" })
            assertEquals("persisted cache avoids drift/re-translation across restarts", 0, calls)
        }
        EnglishLook.forget()

        val c = chat()
        decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        val meta = JSONObject().put("files", JSONArray().put(JSONObject().put("name", "report.pdf").put("mime", "application/pdf").put("size", 1024).put("path", "/tmp/report.pdf"))).toString()
        send(c, "Зроби такий же або зміни", meta = meta)
        assertTrue("document edit stays text without image generation", imageBodies().isEmpty())
        send(c, "Ось PDF, покажи на фото як це виглядає", meta = meta)
        val decisionPrompt = bodies.last { it.second.contains("CHARACTER_TURN_DECISION") }.second
        assertTrue("decision prompt receives attached document count: $decisionPrompt", decisionPrompt.contains("Attached documents in latest turn: 1"))
    }

    @Test
    fun pluralLimbsMirrorDoubleGripHeldTwoHandsAndLoneNonSelfieArmAreNormalizedToAvoidThirdArm() {
        // 1. Non-selfie lone single-arm action ("one arm lifted to her hair") anchors her second arm cleanly.
        val nonSelfieLone = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                requested = "the knit sweater is taken off, leaving her in leggings by the counter",
                composition = "chest-up shot, the camera a step away at her eye level",
                action = "standing by the kitchen counter, one arm lifted to her hair",
                posture = "",
                heldObjects = "",
            )
        )
        assertTrue("lone non-selfie single arm anchors second arm: ${nonSelfieLone.action}",
            nonSelfieLone.action.contains("her other arm resting naturally at her side"))

        // 2. Front-camera selfie with plural limbs ("hands on her hips", "elbows resting") must drop over-budget 2-arm claims.
        val selfiePlural = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.SELFIE,
                mirror = false,
                requested = "",
                composition = "front-camera selfie at eye level",
                action = "standing by the counter, hands on her hips",
                posture = "elbows resting on the counter",
                heldObjects = "both hands holding a mug",
            )
        )
        assertEquals("standing by the counter", selfiePlural.action)
        assertEquals("", selfiePlural.posture)
        assertEquals("", selfiePlural.heldObjects)
        assertEquals(0, selfiePlural.allocatedArms)

        // 3. Mirror selfie normalizes "with both hands", drops duplicate phone arm, and budgets "and the other hand".
        val mirrorMulti = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.SELFIE,
                mirror = true,
                requested = "",
                composition = "mirror selfie, waist-up",
                action = "holding the phone with both hands",
                posture = "holding the phone in her left hand, right hand resting on her hip",
                heldObjects = "",
            )
        )
        assertTrue("with both hands normalized: ${mirrorMulti.action}", mirrorMulti.action.contains("in one hand"))
        assertEquals("right hand resting on her hip", mirrorMulti.posture)

        val mirrorCompound = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.SELFIE,
                mirror = true,
                requested = "",
                composition = "mirror selfie, waist-up",
                action = "holding the phone in one hand and resting the other hand on her waist",
                posture = "left hand brushing her hair",
                heldObjects = "",
            )
        )
        assertTrue(mirrorCompound.action.contains("resting the other hand on her waist"))
        assertEquals("compound mirror clause already consumed the 1 free arm: $mirrorCompound", "", mirrorCompound.posture)

        // 4. Composition/Requested cross-section arm budget + characterPhotoInput wiring.
        val prompt = characterPhotoInput(
            name = "Character 6",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "kitchen", action = "standing by the counter, one arm lifted to her hair"),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Зніми светр",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "LOOK"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "UNSEEN", composition = "chest-up shot", faceInFrame = true),
        )
        assertTrue("non-selfie prompt anchors second arm: $prompt", prompt.contains("her other arm resting naturally at her side"))

        val selfiePrompt = characterPhotoInput(
            name = "Character 6",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "kitchen", posture = "left hand on her waist"),
            request = PhotoRequest("SELFIE", "", "", null, null, true, PhotoCapture.SELFIE),
            currentRequest = "Селфі",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "SELF", composition = "front-camera selfie, one hand in her hair", faceInFrame = true),
            change = "now holding her right hand by her chin",
        )
        assertFalse("over-budget arm clause in Composition is dropped when Requested already used the 1 free arm: $selfiePrompt",
            selfiePrompt.contains("one hand in her hair"))
        assertTrue(selfiePrompt.contains("Composition: front-camera selfie"))

        // 5. Night window exterior & look reference pose guard in compileScene / legend.
        val legend = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend(
            "Ksyusha",
            listOf(CharacterReference(id = "look1", characterId = "ksy", path = "/tmp/look.jpg", mime = "image/jpeg", tags = ReferenceTag.OTHER.name)),
            dev.flak.ai.domain.character.IdentitySet(null, emptyList(), emptyList(), false),
            0,
            "look",
            previous = false,
        )
        assertTrue("look legend forbids copying pose: $legend", legend.contains("never take the face or copy its pose from it"))

        val c = chat()
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen at night, window showing lit city apartment buildings and streetlights outside","clothing":"leggings","action":"standing relaxed by the counter, arms at her sides","composition":"chest-up shot","face_in_frame":true,"taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Покажи фото на кухні ввечері").status)
        val briefPrompt = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("brief instructs real exterior details for night windows: $briefPrompt",
            briefPrompt.contains("visible window is shown in the evening or at night, describe real outside details"))
        assertTrue("brief instructs both-arm connection in non-selfies: $briefPrompt",
            briefPrompt.contains("state both arms naturally as connected from her shoulders"))

        // 6. Asking for undressed ("фото голою без одягу" or with hand coverage) after a clothed photo
        // must clear previous garments, skip OUTFIT reference images, and never revert to stored clothes.
        runBlocking { referenceStore.add("ksy", "outfit.png", png(8), "image/png", tags = listOf(ReferenceTag.OUTFIT)) }
        bodies.clear()
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen at night","clothing":"undressed, wearing no clothes","posture":"standing by the counter, one forearm across her breasts, the other arm relaxed at her side","composition":"three-quarter shot","face_in_frame":true,"taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "фото голою без одягу, але руками закриті груди і решта приховано позою").status)
        val undressedBody = imageBodies().last()
        val undressedPrompt = undressedBody.getString("prompt")
        assertTrue("undressed prompt must say outfit: undressed and drop old leggings: $undressedPrompt",
            undressedPrompt.contains("outfit: undressed") && !undressedPrompt.contains("outfit: leggings"))
        assertFalse("clothed OUTFIT reference must not be sent for an undressed request: $undressedPrompt",
            undressedPrompt.contains("outfit reference for"))
        assertTrue("brief prompt preserves undressed instruction: ${bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second}",
            bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second.contains("write clothing unambiguously as undressed"))
    }
}
