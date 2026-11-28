package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoGeneratorAdapter
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoRealismProfile
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.visual.FidelityMode
import dev.flak.ai.domain.visual.ImagePreset
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.WardrobeRelation
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoCoreTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val savedDetector = IdentityImage.detector

    @After
    fun restoreDetector() {
        IdentityImage.detector = savedDetector
    }

    @Test
    fun realismProfileUsesMattePoresAndPhysicalLightWithoutPlasticOrNegationTriggers() {
        val skin = PhotoRealismProfile.NATURAL_SKIN
        assertTrue("Expected natural skin micro-texture: $skin",
            skin.contains("real human skin with visible pores, fine vellus hair and natural skin texture, matte where dry"))
        listOf("gentle natural sheen", "clear", "even tone", "even-toned", "soft", "freckles").forEach { bad ->
            assertFalse("NATURAL_SKIN must not contain «$bad»: $skin", skin.contains(bad, ignoreCase = true))
        }

        val freckledSkin = PhotoRealismProfile.skinFor(freckles = true, materials = PhotoRealismProfile.MATERIALS, photographic = true)
        assertTrue(freckledSkin, freckledSkin.contains("visible pores, fine vellus hair, natural skin texture and her own freckles, matte where dry"))

        val style = PhotoRealismProfile.NATURAL_STYLE
        assertTrue(style, style.contains("RAW-like unedited real photograph of a live moment"))
        assertTrue(style, style.contains("sharp optical focus and crisp micro-contrast"))
        assertTrue(style, style.contains("crisp background detail"))
        assertTrue(style, style.contains("true neutral colours and the place's real white balance"))
        listOf("no beauty smoothing", "no plastic or waxy skin", "no studio look", "high-quality optics", "clear even-toned", "human skin", "pores", "to the room behind her").forEach { bad ->
            assertFalse("NATURAL_STYLE must not contain «$bad»: $style", style.contains(bad, ignoreCase = true))
        }

        val intimateAnatomy = PhotoRealismProfile.INTIMATE_ANATOMY
        assertTrue("INTIMATE_ANATOMY should stay concise (<= 140 chars), was ${intimateAnatomy.length}", intimateAnatomy.length <= 140)
        assertTrue(intimateAnatomy, intimateAnatomy.contains("intimate anatomy"))
    }

    @Test
    fun negativePromptDropsSd15SkinBuzzwordsAndPresetsMatchNaturalSkinStandard() {
        val dressedNeg = PhotoRealismProfile.defaultNegativePrompt(freckles = false, intimate = false)
        listOf("plastic skin", "airbrushed skin", "beauty smoothing", "studio look", "stippled skin", "waxy skin", "porcelain skin", "oversharpened").forEach { sd15 ->
            assertFalse("Negative prompt must not contain SD1.5 buzzword «$sd15»: $dressedNeg", dressedNeg.contains(sd15, ignoreCase = true))
        }
        listOf("blurry", "CGI", "3D render", "deformed anatomy", "extra limbs", "clipped limbs", "freckles", "sunspots").forEach { guard ->
            assertTrue("Missing structural guard «$guard»: $dressedNeg", dressedNeg.contains(guard, ignoreCase = true))
        }

        for (selfie in listOf(false, true)) {
            for (preset in listOf(ImagePreset.REAL_PHOTO, ImagePreset.RAW_PHONE, ImagePreset.CANDID, ImagePreset.MINIMAL_PROCESSING)) {
                val line = PhotoRealismProfile.presetStyleLine(setOf(preset), selfie).orEmpty()
                assertTrue("Preset $preset (selfie=$selfie) must include visible pores and matte where dry: $line",
                    line.contains("visible pores") && line.contains("matte where dry"))
                listOf("high-quality optics", "clear even-toned", "no beauty smoothing", "no studio look").forEach { bad ->
                    assertFalse("Preset $preset must not contain «$bad»: $line", line.contains(bad, ignoreCase = true))
                }
            }
        }
    }

    @Test
    fun shotAssemblerRendersNonOverlappingSectionsAndNoDoubleSkinText() {
        val spec = PhotoShotSpec(
            name = "Mira",
            identity = VisualIdentity(eyes = "green", skin = "natural"),
            scene = VisualScene(location = "quiet sunlit bedroom", action = "sitting on the edge of the bed", clothing = "white cotton t-shirt", posture = "relaxed, hands resting on her lap"),
            request = PhotoRequest(type = "PORTRAIT", purpose = "", scene = "sitting on the bed", outfit = null, location = null, userRequested = true, capture = PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Зроби фото",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            moved = false,
            shotRelation = ShotRelation.UNSPECIFIED,
            wardrobeRelation = WardrobeRelation.FLEXIBLE,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            legend = "Reference images, in order: 1: Mira's face — the identity to keep exactly, not its clothes.",
            change = "",
            framing = "",
            expression = "calm, natural eyes looking at the lens",
            expressionLocked = false,
            fidelity = FidelityMode.BALANCED,
            sourceGuide = "",
            requestSuppliesScene = true,
            cast = PhotoCast(others = "", takenBy = "USER", takenByWho = "", composition = "close-to-medium portrait, camera at her eye level", faceInFrame = true, person = "a 22-year-old woman"),
            presetStyle = null,
            age = 22,
            aspectRatio = "3:4",
        )
        val rendered = PhotoPromptAssembler.render(spec)
        val styleLine = rendered.lines().first { it.startsWith("Style:") }
        val skinLine = rendered.lines().first { it.startsWith("Skin and anatomy:") }
        assertFalse("Style line must not duplicate skin/pores description: $styleLine", styleLine.contains("skin", ignoreCase = true) || styleLine.contains("pores", ignoreCase = true))
        assertTrue("Skin and anatomy must own visible pores and matte skin: $skinLine", skinLine.contains("visible pores") && skinLine.contains("matte where dry"))
    }

    @Test
    fun generatorAdapterDetectsUnderscoreFluxModelsAndPreservesMattePoresInCompact() {
        val fluxUnderscore = ModelInfo.parse(JSONObject().put("id", "flux_dev").put("_api", "images")
            .put("supported_parameters", JSONObject().put("negative_prompt", JSONObject().put("type", "string"))))
        assertTrue(ImagePromptBudget.readsNoNegation(fluxUnderscore))
        assertFalse("Negation-blind FLUX underscore model must never get negative_prompt",
            PhotoGeneratorAdapter.shouldSendNegativePrompt(fluxUnderscore))

        val qwen = ModelInfo.parse(JSONObject().put("id", "qwen-edit-uncensored").put("_api", "images").put("max_prompt_length", 1500)
            .put("input_modalities", JSONArray().put("text").put("image")).put("output_modalities", JSONArray().put("image")))
        val compactSkin = CharacterImagePromptCompiler.compact(PhotoRealismProfile.NATURAL_SKIN)
        assertTrue("Compact skin must keep visible pores and matte where dry: $compactSkin",
            compactSkin.contains("visible pores") && compactSkin.contains("matte where dry"))
        assertTrue("Compact must shorten NATURAL_STYLE", CharacterImagePromptCompiler.compact(PhotoRealismProfile.NATURAL_STYLE).length < PhotoRealismProfile.NATURAL_STYLE.length)
        assertTrue(PhotoGeneratorAdapter.shouldKeepRealismOn(qwen))
    }

    @Test
    fun identityFaceCropWritesLosslessPng() {
        val bmp = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(Color.DKGRAY)
            val paint = android.graphics.Paint().apply { color = Color.WHITE }
            drawRect(150f, 100f, 450f, 400f, paint)
        }
        val src = File(context.cacheDir, "ref_png_test.jpg")
        src.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bmp.recycle()

        IdentityImage.detector = { b -> IdentityImage.Face(b.width / 2f, b.height * 0.3f, b.width * 0.14f) }
        val cacheDir = File(context.cacheDir, "faces_png").apply { deleteRecursively() }
        val out = IdentityImage.forFace("image/jpeg|${src.absolutePath}", cacheDir)
        assertTrue("Face crop must return image/png mime: $out", out.startsWith("image/png|"))
        val outPath = out.substringAfter('|')
        assertTrue("Face crop file must have .png extension: $outPath", outPath.endsWith(".png"))
        val head = File(outPath).inputStream().use { ByteArray(4).also { arr -> it.read(arr) } }
        assertEquals(0x89.toByte(), head[0])
        assertEquals('P'.code.toByte(), head[1])
        assertEquals('N'.code.toByte(), head[2])
        assertEquals('G'.code.toByte(), head[3])
    }

    @Test
    fun customPresetDoesNotDuplicateSkinPoresOrHairStrandsAcrossStyleAndAnatomy() {
        for (preset in listOf(ImagePreset.REAL_PHOTO, ImagePreset.RAW_PHONE, ImagePreset.CANDID, ImagePreset.MINIMAL_PROCESSING)) {
            val presetLine = PhotoRealismProfile.presetStyleLine(setOf(preset), selfie = false)!!
            val rendered = PhotoPromptAssembler.render(
                PhotoShotSpec(
                    name = "Mira",
                    identity = VisualIdentity(eyes = "green", skin = "natural"),
                    scene = VisualScene(location = "quiet sunlit bedroom", action = "sitting on the edge of the bed", clothing = "white cotton t-shirt", posture = "relaxed, hands resting on her lap"),
                    request = PhotoRequest(type = "PORTRAIT", purpose = "", scene = "sitting on the bed", outfit = null, location = null, userRequested = true, capture = PhotoCapture.PHOTO_OF_CHARACTER),
                    currentRequest = "Зроби фото",
                    referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
                    freshScene = true,
                    moved = false,
                    shotRelation = ShotRelation.UNSPECIFIED,
                    wardrobeRelation = WardrobeRelation.FLEXIBLE,
                    style = "RAW_PHONE",
                    natural = true,
                    avoid = emptyList(),
                    legend = "Reference images, in order: 1: Mira's face — the identity to keep exactly, not its clothes.",
                    change = "",
                    framing = "",
                    expression = "calm, natural eyes",
                    expressionLocked = false,
                    fidelity = FidelityMode.BALANCED,
                    sourceGuide = "",
                    requestSuppliesScene = true,
                    cast = PhotoCast(others = "", takenBy = "USER", takenByWho = "", composition = "close-to-medium portrait, camera at her eye level", faceInFrame = true, person = "a 22-year-old woman"),
                    presetStyle = presetLine,
                    age = 22,
                    aspectRatio = "3:4",
                )
            )
            val styleLine = rendered.lines().first { it.startsWith("Style:") }
            val skinLine = rendered.lines().first { it.startsWith("Skin and anatomy:") }
            assertTrue("Style should retain visible pores & matte skin for $preset: $styleLine",
                styleLine.contains("visible pores") && styleLine.contains("matte where dry"))
            assertFalse("Skin and anatomy must not repeat visible pores when presetStyle owns it ($preset): $skinLine",
                skinLine.contains("visible pores", ignoreCase = true) || skinLine.contains("matte where dry", ignoreCase = true))
            if (styleLine.contains("hair strands", ignoreCase = true)) {
                assertFalse("Skin and anatomy must not repeat hair strands when presetStyle owns it ($preset): $skinLine",
                    skinLine.contains("hair strands", ignoreCase = true) || skinLine.contains("hair in separate strands", ignoreCase = true))
            }
            assertTrue("Skin and anatomy must retain fine vellus hair & anatomy ($preset): $skinLine",
                skinLine.contains("fine vellus hair") && skinLine.contains("correct human anatomy"))
        }

        val fluxUnderscore = ModelInfo.parse(JSONObject().put("id", "flux_dev").put("_api", "images")
            .put("supported_parameters", JSONObject().put("negative_prompt", JSONObject().put("type", "string"))))
        val presetResult = dev.flak.ai.domain.visual.ImagePresetCompiler.compile(
            prompt = "A natural portrait",
            selection = dev.flak.ai.domain.visual.ImagePresetState(dev.flak.ai.domain.visual.PresetMode.CUSTOM, setOf(ImagePreset.REAL_PHOTO)),
            edit = false,
            info = fluxUnderscore,
            references = emptyList(),
            parameters = JSONObject(),
        )
        assertFalse("ImagePresetCompiler must not emit negative_prompt for negation-blind FLUX model",
            presetResult.parameters.has("negative_prompt"))
    }
}
