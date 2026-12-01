package dev.flak.ai

import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.character.withoutFaceReferenceTraits
import dev.flak.ai.domain.visual.EnglishLook
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.network.VeniceCatalog
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What made her photos better after Antigravity's work, measured on the 236 photos of the phone backup of 2026-11-20 11:04
 * (face found by Vision, the face scaled to 400 px, variance of the Laplacian; docs/PHOTO_AB_ANTIGRAVITY_CLAUDE.md):
 * - Venice Seedream 5.5 edit, same prompt text: 864×1152 (no resolution sent) face 171 px wide, sharpness 22 (n=30);
 *   1776×2368 (2K, 9ca921a5) face 395 px, sharpness 121 (n=50). FlaK sent 2K only to `seedream-v5-pro` before.
 * - OpenRouter Seedream 4.5 at 4K, faces of the same size (550–850 px): 8.6.20's skin and style lines («the faint freckles and small
 *   marks real skin has, a natural slightly uneven tone», «a natural slightly wide perspective», a selfie «at arm's length»)
 *   sharpness 96 (n=15); Antigravity's (3441757a, 81c5252f, 59e56b37) 186 (n=10). Selfie faces 898 → 1044 px.
 * Which of the lines did it is not separated (no A/B of each); they are kept together. Never bring 8.6.20's lines back.
 */
@RunWith(RobolectricTestRunner::class)
class PhotoQualityGuardTest {
    private val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
    private val seedream55 by lazy {
        val data = JSONObject(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText()).getJSONArray("data")
        VeniceCatalog.entries(data, now).first { it.optString("id") == "seedream-v5-5" }
    }
    private fun venice(id: String) = ModelInfo.parse(JSONObject(seedream55.toString()).put("id", id), true)
    private fun openRouterSeedream(id: String) = ModelInfo.parse(
        JSONObject()
            .put("id", id)
            .put("_api", "images")
            .put("supported_parameters", JSONObject()
                .put("aspect_ratio", JSONObject().put("type", "enum").put("values", JSONArray(listOf("3:4", "1:1"))))
                .put("resolution", JSONObject().put("type", "enum").put("values", JSONArray(listOf("1K", "1.5K", "2K"))))),
        false,
    )

    @Test fun everySeedream5OnVeniceIsAskedFor2K() {
        listOf("seedream-v5-5", "seedream-v5-5-edit", "seedream-v5-pro", "seedream-v5-pro-edit").forEach { id ->
            assertEquals("$id: 2K, never Venice's 864×1152 default", "2K", CharacterImagePromptCompiler.defaultResolution(venice(id), listOf("1K", "2K", "4K")))
        }
    }

    /** IMG-156: OpenRouter Seedream 5.x models (`seedream-5-5`, `seedream-5-0-pro`, etc.) also receive 2K instead of defaulting to 1.5K. */
    @Test fun everySeedream5OnOpenRouterIsAskedFor2K() {
        listOf("bytedance-seed/seedream-5-5", "bytedance-seed/seedream-5-0-pro", "bytedance-seed/seedream-5-0-flash").forEach { id ->
            val info = openRouterSeedream(id)
            assertEquals("$id: 2K resolution in defaultResolution", "2K", CharacterImagePromptCompiler.defaultResolution(info, listOf("1K", "1.5K", "2K")))
            assertEquals("$id: 2K in compiled parameters", "2K", CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", info).getString("resolution"))
        }
    }

    /**
     * IMG-156: every 2K-capable generator across Venice and OpenRouter (including Nano-Banana, Flux, Qwen, Grok, GPT Image, Krea,
     * MiniMax, Riverflow, Hunyuan, Gemini chat-image) gets `2K` + `3:4` in `BALANCED` mode, quality-tiered generators get `high`/`medium`,
     * and OpenRouter generators declaring PNG `output_format` are asked for lossless PNG.
     */
    @Test fun everyGeneratorAcrossVeniceAndOpenRouterGets2KHighQualityAndLosslessPng() {
        fun imageModel(id: String, resolutions: List<String> = emptyList(), qualities: List<String> = emptyList(), outputFormats: List<String> = emptyList()): ModelInfo {
            val sp = JSONObject().put("aspect_ratio", JSONObject().put("type", "enum").put("values", JSONArray(listOf("1:1", "3:4", "4:3"))))
            if (resolutions.isNotEmpty()) sp.put("resolution", JSONObject().put("type", "enum").put("values", JSONArray(resolutions)))
            if (qualities.isNotEmpty()) sp.put("quality", JSONObject().put("type", "enum").put("values", JSONArray(qualities)))
            if (outputFormats.isNotEmpty()) sp.put("output_format", JSONObject().put("type", "enum").put("values", JSONArray(outputFormats)))
            return ModelInfo.parse(JSONObject().put("id", id).put("_api", "images").put("supported_parameters", sp), true)
        }
        fun geminiChat(id: String): ModelInfo = ModelInfo.parse(
            JSONObject()
                .put("id", id)
                .put("_api", "chat")
                .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("image", "text"))).put("output_modalities", JSONArray(listOf("image", "text"))))
                .put("supported_parameters", JSONArray(listOf("max_tokens", "seed", "temperature"))),
            false,
        )

        val models2K = listOf(
            imageModel("nano-banana-2", resolutions = listOf("1K", "2K", "4K")),
            imageModel("nano-banana-pro-edit", resolutions = listOf("1K", "2K", "4K")),
            imageModel("flux-3-image", resolutions = listOf("1K", "2K", "4K")),
            imageModel("qwen-image-3-pro-edit", resolutions = listOf("1K", "2K")),
            imageModel("grok-imagine-image-2-0", resolutions = listOf("1K", "2K"), qualities = listOf("low", "medium")),
            imageModel("gpt-image-2-6-flare", resolutions = listOf("1K", "2K", "4K"), qualities = listOf("low", "medium", "high")),
            imageModel("krea-3", resolutions = listOf("1K", "2K", "4K"), qualities = listOf("medium", "high")),
            imageModel("mai-image-2-7", resolutions = listOf("1K", "2K")),
            imageModel("black-forest-labs/flux-3-image", resolutions = listOf("768", "1K", "1.5K", "2K", "4K")),
            imageModel("qwen/qwen-image-3-pro", resolutions = listOf("1K", "2K")),
            imageModel("x-ai/grok-imagine-image-2.0", resolutions = listOf("1K", "2K"), qualities = listOf("low", "medium", "auto")),
            imageModel("minimax/minimax-h3-image", resolutions = listOf("1K", "2K", "4K"), outputFormats = listOf("jpeg", "png", "webp")),
            imageModel("sourceful/riverflow-v2.6-pro", resolutions = listOf("1K", "2K", "4K"), outputFormats = listOf("png", "jpeg", "webp")),
            imageModel("tencent/hy-image-v3.5-preview", resolutions = listOf("1K", "1.5K", "2K", "4K")),
            geminiChat("google/gemini-3-pro-image"),
            geminiChat("google/gemini-3.1-flash-image"),
            geminiChat("google/gemini-nano-banana-2.1"),
        )
        models2K.forEach { info ->
            val params = CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", info)
            assertEquals("${info.id}: 2K in BALANCED", "2K", params.optString("resolution"))
            assertEquals("${info.id}: 3:4 in BALANCED", "3:4", params.optString("aspect_ratio"))
        }

        val flash25 = geminiChat("google/gemini-2.5-flash-image")
        val flashParams = CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", flash25)
        assertEquals("3:4", flashParams.optString("aspect_ratio"))
        assertFalse("2.5-flash has no 2K image_size tier", flashParams.has("resolution"))

        assertEquals("high", CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", imageModel("openai/gpt-image-1", qualities = listOf("auto", "low", "medium", "high"))).optString("quality"))
        assertEquals("high", CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", imageModel("openai/gpt-image-2", qualities = listOf("auto", "low", "medium", "high"), outputFormats = listOf("png", "jpeg", "webp"))).optString("quality"))
        assertEquals("high", CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", imageModel("gpt-image-2-6-flare", qualities = listOf("low", "medium", "high"))).optString("quality"))
        assertEquals("high", CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", imageModel("krea-3", qualities = listOf("medium", "high"))).optString("quality"))
        assertEquals("high", CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", imageModel("ideogram-v4-5", qualities = listOf("low", "medium", "high"))).optString("quality"))
        assertEquals("medium", CharacterImagePromptCompiler.parameters("BALANCED", "SELFIE", imageModel("grok-imagine-image-2-0", qualities = listOf("low", "medium"))).optString("quality"))
        assertEquals("medium", CharacterImagePromptCompiler.parameters("HIGH", "SELFIE", imageModel("grok-imagine-image-2-0", qualities = listOf("low", "medium"))).optString("quality"))

        assertTrue(dev.flak.ai.network.ImageInput.losslessFromOpenRouter(imageModel("minimax/minimax-h3-image", outputFormats = listOf("jpeg", "png", "webp"))))
        assertTrue(dev.flak.ai.network.ImageInput.losslessFromOpenRouter(imageModel("black-forest-labs/flux-3-image-klein", outputFormats = listOf("jpeg", "png"))))
        assertTrue(dev.flak.ai.network.ImageInput.losslessFromOpenRouter(imageModel("sourceful/riverflow-v2.6-pro", outputFormats = listOf("png", "jpeg", "webp"))))
        assertFalse(dev.flak.ai.network.ImageInput.losslessFromOpenRouter(imageModel("sourceful/riverflow-v2.5-fast", outputFormats = listOf("jpeg"))))
    }

    /**
     * IMG-156: when a face reference is attached and her face is in frame, `hair:` and `face:` from VisualIdentity / `cast.appearance`
     * must not reach `Appearance:` (on Seedream 5.0 Pro, `hair: long dark blonde hair` overrode her brunette face reference 3/3).
     * Without a face reference (or in a rear shot with `faceInFrame == false`), her hair description is preserved.
     */
    @Test fun faceReferenceSuppressesProfileHairAndFaceFromAppearanceLine() {
        val identity = VisualIdentity(
            face = "oval face",
            eyes = "expressive green eyes",
            skin = "natural living skin",
            body = "slim, tall (174 cm), balanced 90-60-90 figure",
            hair = "long dark blonde hair",
        )
        val withFaceRef = characterPhotoInput(
            name = "Персонаж 7",
            identity = identity,
            scene = VisualScene(location = "bedroom", clothing = "a plain t-shirt"),
            request = PhotoRequest("SELFIE", "", "taking a selfie", null, null, true),
            currentRequest = "Скинь селфі",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "SELF", faceInFrame = true,
                appearance = "face: oval face; eyes: expressive green eyes; skin: natural living skin; body: slim, tall (174 cm), balanced 90-60-90 figure; hair: long dark blonde hair"),
        )
        val appearanceWithRef = withFaceRef.lines().first { it.startsWith("Appearance: ") }
        assertTrue(appearanceWithRef, appearanceWithRef.contains("balanced 90-60-90 figure"))
        assertFalse("hair must not override face reference: $appearanceWithRef", appearanceWithRef.contains("dark blonde") || appearanceWithRef.contains("hair:"))
        assertFalse("face text must not override face reference: $appearanceWithRef", appearanceWithRef.contains("oval face") || appearanceWithRef.contains("face:"))
        assertFalse("eye text must not override face reference: $appearanceWithRef", appearanceWithRef.contains("green eyes") || appearanceWithRef.contains("eyes:"))
        assertFalse("skin text must not override face reference: $appearanceWithRef", appearanceWithRef.contains("living skin") || appearanceWithRef.contains("skin:"))

        val descriptionOnly = characterPhotoInput(
            name = "Персонаж 7",
            identity = identity,
            scene = VisualScene(location = "bedroom", clothing = "a plain t-shirt"),
            request = PhotoRequest("SELFIE", "", "taking a selfie", null, null, true),
            currentRequest = "Скинь селфі",
            referenceLabels = emptyList(),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
        )
        assertTrue("without face ref, hair stays: $descriptionOnly", descriptionOnly.contains("hair: long dark blonde hair"))

        val rearShotWithRef = characterPhotoInput(
            name = "Персонаж 7",
            identity = identity,
            scene = VisualScene(location = "bathroom", clothing = "a towel"),
            request = PhotoRequest("PORTRAIT", "", "seen from behind", null, null, true),
            currentRequest = "Фото ззаду",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "USER", composition = "shot from behind", faceInFrame = false),
        )
        assertTrue("rear shot without face in frame keeps hair trait: $rearShotWithRef", rearShotWithRef.contains("hair: long dark blonde hair"))
        assertEquals("body: slim; features: petite frame", withoutFaceReferenceTraits("hair: long dark blonde hair; eyes: green; skin: pale; face: oval; body: slim; features: petite frame"))
        assertEquals("body: curvy", withoutFaceReferenceTraits("eyes: dark brown; skin: tan; body: curvy; features: a small mole above her lip"))
        assertEquals("body: slender", withoutFaceReferenceTraits("eyes: gray-blue; skin: light; body: slender; features: barely noticeable freckles"))
        assertEquals("body: тендітна", withoutFaceReferenceTraits("очі: сірі; шкіра: світла; body: тендітна; особливості: ледь помітні веснянки"))
    }

    @Test fun explicitProfileAgeWinsOverSecondaryInstructionAgesWithoutWeakeningMinorGuard() {
        val withConflict = dev.flak.ai.data.Character(
            id = "age-conflict",
            name = "Анна",
            profile = dev.flak.ai.domain.character.CharacterProfile(age = "23").toJson().toString(),
            instructions = "Ти Анна, 23 роки. Тобі 28 років за сценарієм сестри.",
        )
        assertEquals(23, dev.flak.ai.domain.visual.Signals.savedAge(withConflict))

        val minorGuarded = dev.flak.ai.data.Character(
            id = "age-minor",
            name = "Анна",
            profile = dev.flak.ai.domain.character.CharacterProfile(age = "23").toJson().toString(),
            instructions = "Ти Анна, 16 років.",
        )
        assertNull(dev.flak.ai.domain.visual.Signals.savedAge(minorGuarded))
    }

    /**
     * IMG-156: when a front-camera SELFIE brief omits `composition` (or PoseWords clears it), `characterPhotoInput` still emits a close
     * chest-up selfie `Composition:` line so `"no phone in the shot"` does not yield a full-length third-person photographer frame (3/3).
     */
    @Test fun aFrontCameraSelfieWithoutABriefCompositionStillGetsACloseSelfieComposition() {
        val selfie = characterPhotoInput(
            name = "Персонаж 7",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "changing room", clothing = "a dark top and work trousers", posture = "standing"),
            request = PhotoRequest("SELFIE", "", "taking a quick selfie", null, null, true),
            currentRequest = "Скинь селфі",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "SELF", composition = "", faceInFrame = true),
        )
        assertTrue("default chest-up selfie composition emitted: $selfie",
            selfie.contains("Composition: front-camera selfie close in front of her at her eye level, chest-up framing with her face and shoulders clearly in view (this framing comes first)."))
    }

    /** IMG-156: Slavic «темно-русе» / «русе» hair translates to ash-brown, never «dark blonde» / «blonde». */
    @Test fun slavicTemnoRuseHairIsTranslatedAsDarkAshBrownNeverDarkBlonde() = runBlocking {
        EnglishLook.forget()
        val saved = "eyes: виразні зелені очі; hair: довге темно-русе волосся; body: струнка"
        assertEquals(
            "eyes: expressive green eyes; hair: long dark ash-brown hair; body: slim",
            EnglishLook.normalizeSlavicHair(saved, "eyes: expressive green eyes; hair: long dark blonde hair; body: slim"),
        )
        val resolved = EnglishLook.of(saved) { "eyes: expressive green eyes; hair: long dark blonde hair; body: slim" }
        assertTrue("of() normalizes dark blonde to dark ash-brown: $resolved", resolved!!.contains("long dark ash-brown hair"))
        EnglishLook.forget()
    }

    /** IMG-156: low-confidence detections and tiny <64px specks (like back-of-head 45px detections) are rejected as face references. */
    @Test fun tinyLowConfidenceFaceDetectionsAreRejected() {
        assertFalse(IdentityImage.isUsableDetection(confidence = 0.25f, eyesDistance = 120f, scale = 1f))
        assertFalse(IdentityImage.isUsableDetection(confidence = 0.45f, eyesDistance = 15f, scale = 1f))
        assertFalse("45px face on 2K image (eyes ~17px * scale 1 -> 44.2px) rejected", IdentityImage.isUsableDetection(0.45f, 8.5f, scale = 2f))
        assertTrue(IdentityImage.isUsableDetection(confidence = 0.45f, eyesDistance = 80f, scale = 2f))
    }

    @Test fun herSkinIsCleanAndTheCameraIsCloseNever8620sLines() {
        val skin = CharacterImagePromptCompiler.NATURAL_SKIN
        assertTrue(skin, skin.contains("natural unretouched living skin with subtle fine texture and gentle natural tonal variation matching her age"))
        listOf("gentle natural sheen", "clear", "even tone", "even-toned", "freckles", "waxy skin", "airbrushed", "uneven tone", "slightly uneven", "visible pores", "fine vellus hair", "matte where dry").forEach {
            assertFalse("skin line says «$it»", skin.contains(it, ignoreCase = true))
        }
        val style = CharacterImagePromptCompiler.NATURAL_STYLE
        assertTrue(style, style.startsWith("candid camera photograph of a live moment") &&
            style.contains("clean natural focus on her eyes and face") &&
            style.contains("gentle natural depth falloff") &&
            style.contains("the place's real white balance"))
        listOf("no beauty smoothing", "no plastic or waxy skin", "no studio look", "high-quality optics", "clear even-toned", "CGI", "oversharpened", "slightly wide", "wide-angle", "arm's length", "phone", "crisp micro-contrast", "crisp background detail", "RAW-like").forEach {
            assertFalse("style line says «$it»", style.contains(it, ignoreCase = true))
        }
        assertTrue(CharacterImagePromptCompiler.ANATOMY.contains("natural female body proportions"))
        assertTrue(CharacterImagePromptCompiler.isIntimateFrame("nude on the bed"))
        assertFalse(CharacterImagePromptCompiler.isIntimateFrame("black knit sweater and jeans", "smiling over morning coffee"))
        assertTrue(CharacterImagePromptCompiler.isFaceCloseUp("close-up from her shoulders up, the camera close to her face"))
        assertFalse(CharacterImagePromptCompiler.isFaceCloseUp("three-quarter shot in the bedroom"))
        val dressedBody = CharacterImagePromptCompiler.body(freckles = false, intimate = false)
        assertFalse(dressedBody.contains(CharacterImagePromptCompiler.INTIMATE_ANATOMY.trim()))
        val intimateBody = CharacterImagePromptCompiler.body(freckles = false, intimate = true)
        assertTrue(intimateBody.contains(CharacterImagePromptCompiler.INTIMATE_ANATOMY.trim()))
        val negDressed = CharacterImagePromptCompiler.defaultNegativePrompt(freckles = false, intimate = false)
        assertTrue(negDressed, negDressed.contains("freckles") && negDressed.contains("deformed anatomy") && !negDressed.contains("plastic skin") && !negDressed.contains("malformed genitals"))
        val negIntimate = CharacterImagePromptCompiler.defaultNegativePrompt(freckles = false, intimate = true)
        assertTrue(negIntimate, negIntimate.contains("freckles") && negIntimate.contains("distorted intimate anatomy") && negIntimate.contains("malformed genitals"))
    }

    @Test fun contextAwareOrientationDefaultsPortraitAndSelectsLandscapeOrSquareWhenFitting() {
        // Portrait remains the default across vertical captures
        listOf("SELFIE", "PORTRAIT", "MIRROR", "FULL_BODY", "OUTFIT").forEach { type ->
            assertEquals("$type defaults to portrait 3:4", "3:4", CharacterImagePromptCompiler.resolveAspectRatio(type, userText = "Скинь фото"))
        }
        assertEquals("face close-up stays portrait 3:4", "3:4",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Покажи лице", composition = "close-up from her shoulders up"))
        assertEquals("standing full-body stays portrait 3:4", "3:4",
            CharacterImagePromptCompiler.resolveAspectRatio("FULL_BODY", userText = "Фото в повний зріст біля вікна", posture = "standing by the window"))

        // Landscape when wide scene, reclining pose, interior/window view, group, or explicitly asked
        // IMG-162 (the user, 2026-11-24: «альбомна — виняткова»): lying down is landscape only with her whole length in the frame.
        assertEquals("reclining in a close frame stays portrait", "3:4",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Зроби фото як ти лежиш на животі на ліжку з котиком"))
        assertEquals("reclining at full length chooses landscape 4:3", "4:3",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Зроби фото як ти лежиш на животі на ліжку на весь зріст"))
        assertEquals("view from window chooses landscape 4:3", "4:3",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Покажи вид з вікна у твоїй кімнаті"))
        assertEquals("environment defaults to landscape 4:3", "4:3",
            CharacterImagePromptCompiler.resolveAspectRatio("ENVIRONMENT", userText = "Що там за вікном"))
        assertEquals("panorama asks 16:9", "16:9",
            CharacterImagePromptCompiler.resolveAspectRatio("ENVIRONMENT", userText = "Зроби широку панораму міста"))
        assertEquals("group photo chooses landscape 4:3", "4:3",
            CharacterImagePromptCompiler.resolveAspectRatio("SELFIE", userText = "Сфоткайся разом із подругою", others = "her friend Anna smiling beside her"))
        assertEquals("a brief's landscape hint alone stays portrait (IMG-162)", "3:4",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Покажи себе", orientationHint = "landscape"))
        assertEquals("a brief that composes a wide frame chooses landscape", "4:3",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Покажи себе", composition = "wide shot of the room with her by the window", orientationHint = "landscape"))
        assertEquals("explicit album/landscape request", "4:3",
            CharacterImagePromptCompiler.resolveAspectRatio("SELFIE", userText = "Зроби альбомне фото"))

        // Square only when appropriate/requested
        assertEquals("explicit square request", "1:1",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Зроби квадратне фото 1:1"))
        assertEquals("brief square hint", "1:1",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Симетричний кадр", orientationHint = "square"))

        // Retry / SAME_SHOT keeps original orientation
        assertEquals("keeps previous landscape aspect on retry/SAME_SHOT", "4:3",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Ще раз те саме", previousAspect = "4:3", keepsTheShot = true))
        // Explicit request overrides previous orientation
        assertEquals("explicit portrait overrides previous landscape on SAME_SHOT", "3:4",
            CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Перероби у вертикальному форматі", previousAspect = "4:3", keepsTheShot = true))
    }

    @Test fun adaptiveOrientationPropagatesAcrossRatioSizePixelAndCanvasGenerators() {
        // 1. Model declaring aspect_ratio choice (Seedream / Gemini / Venice edit)
        val seedream = openRouterSeedream("bytedance-seed/seedream-5-5") // has only 3:4, 1:1 -> portrait
        assertEquals("3:4", CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", seedream, "3:4").getString("aspect_ratio"))
        val multiAspect = ModelInfo.parse(
            JSONObject().put("id", "qwen-image-3-edit").put("_api", "images").put(
                "supported_parameters",
                JSONObject().put("aspect_ratio", JSONObject().put("type", "enum").put("values", JSONArray(listOf("1:1", "3:4", "4:3", "16:9")))),
            ),
            true,
        )
        assertEquals("4:3", CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", multiAspect, "4:3").getString("aspect_ratio"))
        assertEquals("16:9", CharacterImagePromptCompiler.parameters("BALANCED", "ENVIRONMENT", multiAspect, "16:9").getString("aspect_ratio"))

        // 2. OpenAI-style model declaring `size` instead of `aspect_ratio`
        val sizeModel = ModelInfo.parse(
            JSONObject().put("id", "openai/gpt-image-1.5").put("_api", "images").put(
                "supported_parameters",
                JSONObject().put("size", JSONObject().put("type", "enum").put("values", JSONArray(listOf("1024x1024", "1024x1536", "1536x1024")))),
            ),
            false,
        )
        assertEquals("1536x1024", CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", sizeModel, "4:3").getString("size"))
        assertEquals("1024x1536", CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", sizeModel, "3:4").getString("size"))
        assertEquals("1024x1024", CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", sizeModel, "1:1").getString("size"))

        // 3. Venice pixel model declaring width & height ranges
        val pixelModel = ModelInfo.parse(
            JSONObject().put("id", "venice-pixel").put("_api", "images").put(
                "supported_parameters",
                JSONObject()
                    .put("width", JSONObject().put("type", "range").put("min", 256).put("max", 1280))
                    .put("height", JSONObject().put("type", "range").put("min", 256).put("max", 1280)),
            ),
            true,
        )
        val landscapeParams = CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", pixelModel, "4:3")
        assertTrue("landscape width > height: $landscapeParams", landscapeParams.getInt("width") > landscapeParams.getInt("height"))
        val portraitParams = CharacterImagePromptCompiler.parameters("BALANCED", "PORTRAIT", pixelModel, "3:4")
        assertTrue("portrait height > width: $portraitParams", portraitParams.getInt("height") > portraitParams.getInt("width"))

        // 4. Venice NewPhotoCanvas adapts dimensions to resolved aspect ratio
        assertEquals(2048 to 1536, dev.flak.ai.domain.character.NewPhotoCanvas.sides("4:3"))
        assertEquals(2048 to 1152, dev.flak.ai.domain.character.NewPhotoCanvas.sides("16:9"))
        assertEquals(2048 to 2048, dev.flak.ai.domain.character.NewPhotoCanvas.sides("1:1"))
        assertEquals(1536 to 2048, dev.flak.ai.domain.character.NewPhotoCanvas.sides("3:4"))

        // 5. Landscape character prompt adapts framing to keep character close in foreground; portrait omits it
        val landscapePrompt = characterPhotoInput(
            name = "Персонаж 7",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "bedroom", clothing = "black lingerie", posture = "lying on her stomach on the bed"),
            request = PhotoRequest("PORTRAIT", "", "relaxing on the bed", null, null, true),
            currentRequest = "Зроби альбомне фото",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "USER", composition = "horizontal three-quarter view on the bed", faceInFrame = true),
            aspectRatio = "4:3",
        )
        assertTrue("landscape includes close-foreground framing: $landscapePrompt",
            landscapePrompt.contains("Horizontal composition: wide landscape frame keeping the camera close enough to her"))
        val portraitPrompt = characterPhotoInput(
            name = "Персонаж 7",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "bedroom", clothing = "black top", posture = "sitting"),
            request = PhotoRequest("PORTRAIT", "", "looking at camera", null, null, true),
            currentRequest = "Скинь фото",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "USER", composition = "chest-up portrait", faceInFrame = true),
            aspectRatio = "3:4",
        )
        assertFalse("portrait does not emit horizontal composition line", portraitPrompt.contains("Horizontal composition:"))
    }
}
