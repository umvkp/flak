package dev.flak.ai.spec

import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoRealismProfile
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.photo.QualityCore
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.PromptTooLong
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/** RFC 5.3.1 (RR-01): the approved skin and camera text reaches the generator word for word, whatever a length budget cuts. */
@RunWith(RobolectricTestRunner::class)
class QualityCoreTest {
    private val words = listOf("velvet", "lamp", "kitchen", "window", "rain", "warm", "linen", "sofa", "mug", "city", "evening", "soft", "blanket", "wooden")
    private fun filler(r: Random, n: Int) = (0 until n).joinToString(" ") { words[r.nextInt(words.size)] }

    private fun seedream(r: Random, freckles: Boolean) = PhotoPromptAssembler.render(PhotoShotSpec(
        name = "Ann",
        identity = VisualIdentity(face = if (freckles) "oval face with freckles" else "oval face", hair = "long dark hair"),
        scene = VisualScene(location = filler(r, 30), clothing = filler(r, 40), posture = "sitting " + filler(r, 20), action = filler(r, 30),
            lighting = filler(r, 20), nearbyObjects = filler(r, 20)),
        request = PhotoRequest("PORTRAIT", filler(r, 20), "", null, null, true),
        currentRequest = filler(r, 30),
        referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
        freshScene = true, natural = true, compact = true,
        expression = filler(r, 15),
        cast = PhotoCast(others = "", takenBy = "UNSEEN", composition = filler(r, 30), faceInFrame = true),
        age = 24,
    ))

    @Test fun theSeedreamCoreIsInEveryCaptionAndSurvivesAnyBudget() {
        val r = Random(42)
        repeat(400) { i ->
            val prompt = seedream(r, freckles = i % 3 == 0)
            val cores = QualityCore.protect(prompt).second
            assertTrue("a caption carries its skin and camera: $prompt", cores.size >= 2)
            val limit = 300 + r.nextInt(1200)
            val info = ModelInfo.parse(JSONObject().put("id", "vendor/seedream-test").put("max_prompt_length", limit))
            val sent = runCatching { ImagePromptBudget.prepare(prompt, info, identityReferenceAvailable = true) }
            sent.exceptionOrNull()?.let { assertTrue("only a refusal, never a cut core: $it", it is PromptTooLong); return@repeat }
            val text = sent.getOrThrow()
            assertTrue("core kept word for word at limit $limit: $text", QualityCore.kept(prompt, text))
        }
    }

    /** The labelled layout keeps its skin line, at least in its approved short form (IMG-133), whatever the budget. */
    @Test fun theLabelledSkinLineIsNeverRewrittenShorter() {
        val skin = PhotoRealismProfile.skinFor(freckles = false)
        val prompt = "Subject: Ann.\nCurrent request: a photo at home.\nSkin and anatomy: $skin\nLight: " + "soft generic realism commentary ".repeat(80)
        val sent = ImagePromptBudget.prepare(prompt, ModelInfo.parse(JSONObject().put("id", "vendor/model").put("max_prompt_length", 900)))
        assertTrue(sent, sent.contains("authentic unretouched skin for her age with real fine pores"))
        assertTrue(sent, sent.length <= 900)
    }

    @Test fun tightPortraitBudgetKeepsThePersonFramingAndRequestedExpressionTogether() {
        val prompt = "${PhotoPromptAssembler.REFERENCE_BINDING} Candid iPhone front-camera selfie of Ann, blue sweater; " +
            "unedited iPhone front-camera shot at arm's length, phone just outside the frame, " +
            "${PhotoPromptAssembler.SEEDREAM_SKIN}; ${PhotoPromptAssembler.FACE_CAMERA}.\n" +
            "Framing: slightly from above.\nAsked for: side light from a window.\nExpression: small smile."
        val info = ModelInfo.parse(JSONObject().put("id", "vendor/seedream-test"))
        val sent = ImagePromptBudget.prepare(prompt, info, ceilingOverride = prompt.length - 10, identityReferenceAvailable = true)
        for (detail in listOf("same person", "blue sweater", "slightly from above", "side light from a window", "small smile",
            "natural close-focus on the eyes", "natural unretouched freckle-free skin")) assertTrue(sent, sent.contains(detail))
        assertTrue(QualityCore.kept(prompt, sent))
        val failed = runCatching { ImagePromptBudget.prepare(prompt, info, ceilingOverride = 600, identityReferenceAvailable = true) }
        assertTrue(failed.exceptionOrNull() is PromptTooLong)
    }

    @Test fun aPromptThatFitsIsSentAsItIs() {
        val prompt = seedream(Random(1), freckles = false)
        assertEquals(prompt, ImagePromptBudget.prepare(prompt, ModelInfo.parse(JSONObject().put("id", "vendor/model").put("max_prompt_length", 20000))))
    }

    @Test fun aCutCoreComesBackAtTheEnd() {
        val (text, cores) = QualityCore.protect("A photo, ${PhotoPromptAssembler.SEEDREAM_SKIN}; ${PhotoPromptAssembler.SEEDREAM_CAMERA}.")
        assertEquals(2, cores.size)
        val restored = QualityCore.restore(text.substringBefore(";"), cores)
        assertTrue(restored.contains(PhotoPromptAssembler.SEEDREAM_SKIN))
        assertTrue(restored.endsWith(PhotoPromptAssembler.SEEDREAM_CAMERA + "."))
    }

    @Test fun seedreamHighQualityStaysAt2KToAvoidOversmoothing() {
        val params = JSONObject().put("id", "bytedance-seed/seedream-5.5")
            .put("supported_parameters", JSONObject().put("resolution", JSONObject().put("type", "enum").put("values", org.json.JSONArray(listOf("1K", "2K", "4K")))))
        val info = ModelInfo.parse(params)
        val high = dev.flak.ai.domain.character.CharacterImagePromptCompiler.parameters("HIGH", "SELFIE", info)
        assertEquals("2K", high.getString("resolution"))
        val other = ModelInfo.parse(JSONObject(params.toString()).put("id", "vendor/other-image-model"))
        assertEquals("4K", dev.flak.ai.domain.character.CharacterImagePromptCompiler.parameters("HIGH", "SELFIE", other).getString("resolution"))
    }
}
