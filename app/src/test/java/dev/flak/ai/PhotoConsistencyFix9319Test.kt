package dev.flak.ai

import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.visual.ExplicitAttributes
import dev.flak.ai.domain.visual.ShotCommands
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.TurnConstraints
import dev.flak.ai.domain.visual.WardrobeRelation
import dev.flak.ai.domain.visual.isPhotoRejection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression coverage for 9.3.19 (IMG-171) photo-generation consistency fixes. */
class PhotoConsistencyFix9319Test {
    @Test
    fun frontalIntimateCloseUpWithFaceOutOfFrameNeverEmitsSeenFromBehind() {
        val scene = VisualScene(
            location = "In a shower in an apartment bathroom",
            clothing = "Undressed — naked in the shower",
            action = "Standing under the running shower, taking a photo of herself with the front camera",
            posture = "Standing upright under the water, body front-on toward the lens, hips tilted forward so the crotch area is in view",
            physical = "Standing under the running water, bare wet breasts in frame",
        )
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Liera",
                identity = VisualIdentity(eyes = "hazel-green", skin = "clean even natural skin without freckles"),
                scene = scene,
                request = PhotoRequest("SELFIE", "user asked", scene.action, null, null, true, PhotoCapture.SELFIE),
                currentRequest = "А піся де))",
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE", "IDENTITY_BODY"),
                shotRelation = ShotRelation.ANOTHER_FRAME,
                natural = true,
                cast = PhotoCast(
                    others = "",
                    takenBy = "SELF",
                    composition = "close-up from about her breasts down to her upper thighs, frontal view in the shower",
                    faceInFrame = false,
                    person = "a young adult woman",
                    runningWater = true,
                ),
            )
        )
        assertFalse("Frontal faceInFrame=false shot must never say 'seen from behind':\n$prompt", prompt.contains("seen from behind", ignoreCase = true))
        assertFalse("Frontal faceInFrame=false shot must never say 'facing away from the camera':\n$prompt", prompt.contains("facing away from the camera", ignoreCase = true))
        assertTrue(prompt, prompt.contains("her body and proportions as Appearance says"))
    }

    @Test
    fun genuineRearShotWithFaceOutOfFrameStillEmitsSeenFromBehind() {
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Liera",
                identity = VisualIdentity(body = "slim, harmonious"),
                scene = VisualScene(location = "dim bedroom", clothing = "undressed", posture = "standing with her back to the camera"),
                request = PhotoRequest("PORTRAIT", "user asked", "standing turned away", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
                currentRequest = "покажи попку ззаду",
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_BODY"),
                cast = PhotoCast(
                    others = "",
                    takenBy = "UNSEEN",
                    composition = "three-quarter shot from behind her",
                    faceInFrame = false,
                ),
            )
        )
        assertTrue(prompt, prompt.contains("seen from behind, facing away from the camera"))
    }

    @Test
    fun rhetoricalAndCorrectiveClothingNegationsGoToAvoidNotOutfit() {
        val rejectedShorts = ExplicitAttributes.extract("Не так. На вулиці зима які шорти. І я за кермом а не ти.")
        assertTrue("Expected empty outfit but got ${rejectedShorts.outfit}", rejectedShorts.outfit.isEmpty())
        assertTrue("Expected 'shorts' in avoid but got ${rejectedShorts.avoid}", rejectedShorts.avoid.contains("shorts"))
        assertFalse(rejectedShorts.avoid.contains("trousers"))
        assertFalse(rejectedShorts.avoid.contains("long pants"))

        listOf("не шорти", "прибери шорти", "нащо шорти", "які ще шорти").forEach { phrase ->
            val found = ExplicitAttributes.extract(phrase)
            assertTrue("$phrase: $found", found.outfit.isEmpty())
            assertTrue("$phrase: $found", found.avoid.contains("shorts"))
        }

        // Positive cases must remain intact
        assertEquals(listOf("shorts"), ExplicitAttributes.extract("Скинь фото в шортах").outfit)
        assertEquals(listOf("dress"), ExplicitAttributes.extract("В якій сукні ти сьогодні?").outfit)
    }

    @Test
    fun seatingSideCorrectionDoesNotTriggerCameraAngleCommand() {
        assertNull(ShotCommands.relation("Зай ти сидиш завжди з іншої сторони."))
        assertFalse(ShotCommands.commands("Зай ти сидиш завжди з іншої сторони."))
        assertTrue(TurnConstraints.isCorrection("Зай ти сидиш завжди з іншої сторони."))
        assertTrue(TurnConstraints.isCorrection("Не так. На вулиці зима які шорти. І я за кермом а не ти."))

        assertTrue(isPhotoRejection("Не так. На вулиці зима які шорти. І я за кермом а не ти."))
        assertTrue(isPhotoRejection("Зай ти сидиш завжди з іншої сторони."))
        assertFalse(isPhotoRejection("повтори позу, але без окулярів"))
        assertFalse(isPhotoRejection("залиш позу, зміни одяг"))

        // Explicit camera angle commands remain ANOTHER_ANGLE
        listOf("інший ракурс", "з іншого боку", "під іншим кутом", "another angle", "from behind").forEach {
            assertEquals(it, ShotRelation.ANOTHER_ANGLE, ShotCommands.relation(it))
        }
    }

    @Test
    fun chestUpSelfieDropsBareLegsAndExtraPhysicalPhoneArmAndRespectsOutfitChange() {
        val scene = VisualScene(
            location = "In the passenger seat of a car driving through the city on a winter morning",
            clothing = "A casual top and skirt for the work shift, bare legs, a light jacket",
            action = "Taking a selfie in the car",
            posture = "Sitting in the passenger seat, right hand on the driver's knee",
            physical = "Sitting comfortably, left hand holding the phone, right hand on the driver's knee",
        )
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Liera",
                identity = VisualIdentity(eyes = "hazel-green"),
                scene = scene,
                request = PhotoRequest("SELFIE", "user asked", scene.action, null, null, true, PhotoCapture.SELFIE),
                currentRequest = "Покажи фото з машини",
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE"),
                shotRelation = ShotRelation.SAME_SHOT,
                wardrobeRelation = WardrobeRelation.CHANGE,
                legend = "Reference images, in order: 1: face; 3: previous — (place, pose only — its clothing is outdated, use the Clothing stated in this prompt).",
                cast = PhotoCast(
                    others = "",
                    takenBy = "SELF",
                    composition = "Chest-up selfie from the passenger seat",
                    faceInFrame = true,
                ),
            )
        )
        assertFalse("Chest-up selfie must omit 'skirt':\n$prompt", prompt.contains("skirt", ignoreCase = true))
        assertFalse("Chest-up selfie must omit 'bare legs':\n$prompt", prompt.contains("bare legs", ignoreCase = true))
        assertFalse("Front-camera selfie physical field must not repeat 'holding the phone':\n$prompt", prompt.contains("holding the phone", ignoreCase = true))
        assertFalse("Front-camera selfie physical field must not repeat second hand after posture claimed right hand:\n$prompt", prompt.contains("left hand", ignoreCase = true))
        assertFalse("Overridden outfit must not emit 'the same pose, outfit':\n$prompt", prompt.contains("the same pose, outfit"))
        assertTrue("Partial driver limb in scene must reconcile solo line:\n$prompt", prompt.contains("sole subject in focus (only the partial limb where her hand rests may appear at the edge of the frame)"))
    }
}
