package dev.flak.ai

import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.ShotRelation
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Verifies close/medium framing preservation (`PoseWords`), default close portrait/selfie
 * fallback in `characterPhotoInput`, and budget protection of `Composition` / `Point of view` / `Skin and anatomy`.
 */
@RunWith(RobolectricTestRunner::class)
class PhotoCompositionDistanceTest {
    @Test
    fun poseWordsKeepsOrdinaryPortraitAndSelfieCloseUpsWhileStrippingBodyPartCrops() {
        val kept = listOf(
            "chest-up close-up portrait at close range, her face and shoulders clear",
            "front-camera selfie close-up at eye level, her face large in the frame",
            "head-and-shoulders close-up by the window",
            "waist-up portrait framing at close range",
        )
        kept.forEach { comp ->
            val out = PoseWords.unasked(JSONObject().put("composition", comp), "Скинь фото")
            assertEquals("portrait/selfie close-up «$comp» must be preserved", comp, out.optString("composition"))
        }

        val preserved = listOf(
            "close-up of her bottom",
            "close-up of her breasts, head outside the frame",
            "waist-to-thigh framing at close range",
            "from the shoulders down, torso and hips only",
        )
        preserved.forEach { comp ->
            val out = PoseWords.unasked(JSONObject().put("composition", comp), "Покажи фото")
            assertEquals("9.3.16 must preserve requested/brief composition «$comp» without hidden stripping", comp, out.optString("composition"))
        }
    }

    @Test
    fun omittedCompositionFallsBackToCloseOrMediumFramingUnlessFullBodyAsked() {
        val portrait = characterPhotoInput(
            name = "Character 6",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "living room", clothing = "a cream knit sweater", action = "sitting on the sofa"),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Скинь фото",
            referenceLabels = listOf("IDENTITY_PRIMARY"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", composition = "", takenBy = "UNSEEN"),
        )
        assertTrue("PORTRAIT without brief composition defaults to close-to-medium framing:\n$portrait",
            portrait.contains("Composition: close-to-medium eye-level portrait a step away from her"))

        val selfie = characterPhotoInput(
            name = "Character 6",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "living room", clothing = "a cream knit sweater"),
            request = PhotoRequest("SELFIE", "", "", null, null, true, PhotoCapture.SELFIE),
            currentRequest = "Зроби селфі",
            referenceLabels = listOf("IDENTITY_PRIMARY"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", composition = "", takenBy = "SELF"),
        )
        assertTrue("SELFIE without brief composition defaults to front-camera chest-up:\n$selfie",
            selfie.contains("Composition: front-camera selfie close in front of her at her eye level"))

        val fullBody = characterPhotoInput(
            name = "Character 6",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(location = "living room", clothing = "a long coat"),
            request = PhotoRequest("FULL_BODY", "", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Покажи фото в повний зріст",
            referenceLabels = listOf("IDENTITY_PRIMARY"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", composition = "", takenBy = "USER"),
        )
        assertFalse("FULL_BODY request must not receive chest-up fallback:\n$fullBody",
            fullBody.contains("chest-up to waist-up framing"))
    }

    @Test
    fun imagePromptBudgetPreservesCompositionPointOfViewAndSkinAndAnatomyAt1500Limit() {
        val longPrompt = listOf(
            "Subject: Ksyusha, a 23-year-old woman — her face exactly as in the face references (shape, features, eye colour, skin tone, age); expression, gaze, head angle and light are this photo's.",
            "Appearance: eyes: green; hair: long wavy ash-brown; body: natural feminine build; extra details repeated only if no reference image is available right here for her face and hair color across the scene.",
            "Reference images, in order: 1: Ksyusha's face — the identity to keep exactly, not its clothes.",
            "Composition: chest-up three-quarter portrait a step away from her at eye level (this framing comes first).",
            "Current scene: place: a sunlit salon corner with a chair and window; action: sitting relaxed after finishing a client; outfit: a white top and black apron; pose: relaxed shoulders, gentle smile; props: a ceramic mug on the counter beside the lamp; mood: warm and easy; time: afternoon.",
            "Point of view: an unseen photographer; nobody in the frame holds a camera.",
            "Camera height: her eye level or lower, never above her.",
            "Style: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.NATURAL_STYLE,
            "Skin and anatomy: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.body(false),
        ).joinToString("\n")
        val model1500 = ModelInfo.parse(
            JSONObject().put("id", "vendor/edit-1500").put("_api", "images").put("max_prompt_length", 1500)
                .put("input_modalities", JSONArray().put("text").put("image"))
                .put("output_modalities", JSONArray().put("image"))
        )
        val fitted = ImagePromptBudget.prepare(longPrompt, model1500, identityReferenceAvailable = true)
        assertTrue(fitted.length <= 1425)
        assertTrue("Composition preserved under budget:\n$fitted", fitted.contains("Composition: chest-up three-quarter portrait"))
        assertTrue("Point of view preserved under budget:\n$fitted", fitted.contains("Point of view: an unseen photographer"))
        assertTrue("Skin and anatomy preserved under budget:\n$fitted", fitted.contains("Skin and anatomy:"))
    }
}
