package dev.flak.ai

import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.visual.AnatomyConsistency
import dev.flak.ai.domain.visual.PhotoCheck
import org.junit.Assert.*
import org.junit.Test

/**
 * Verifies anatomical consistency rules:
 * - stretched selfie-arm / wide-angle distortion cleanup on front-camera selfies while keeping valid free-hand actions;
 * - deduplicating arm clauses echoed from Action into Held;
 * - posture-aware second-arm anchoring on non-selfie lone-arm poses;
 * - `PhotoCheck` awareness of stretched selfie arms and physics defects.
 */
class PhotoAnatomyConsistencyTest {
    @Test
    fun frontSelfieStripsStretchedArmAndWideAngleWhileKeepingNaturalFreeHandAction() {
        val result = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.SELFIE,
                mirror = false,
                requested = "",
                composition = "outstretched arm holding phone toward camera, chest-up selfie, wide-angle lens distortion",
                action = "smiling gently, reaching hand to tuck her hair",
                posture = "",
                heldObjects = "",
            )
        )
        assertFalse("stretched camera arm stripped: ${result.composition}",
            result.composition.contains("outstretched arm"))
        assertFalse("wide-angle distortion stripped: ${result.composition}",
            result.composition.contains("wide-angle"))
        assertTrue("valid chest-up composition kept: ${result.composition}",
            result.composition.contains("chest-up selfie"))
        assertTrue("valid free-hand hair tuck kept: ${result.action}",
            result.action.contains("reaching hand to tuck her hair"))
        assertEquals(1, result.freeArmBudget)
        assertEquals(1, result.allocatedArms)
    }

    @Test
    fun heldArmClauseEchoedFromActionIsDroppedWhileObjectNameStaysClean() {
        val duplicateArm = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                requested = "",
                composition = "waist-up portrait",
                action = "standing by the window, right hand holding a ceramic cup",
                posture = "",
                heldObjects = "right hand holding a ceramic cup",
            )
        )
        assertEquals("duplicate arm clause in Held dropped", "", duplicateArm.heldObjects)
        assertTrue("Action retains the right hand grip cleanly", duplicateArm.action.contains("right hand holding a ceramic cup"))

        val pureObject = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                requested = "",
                composition = "waist-up portrait",
                action = "sitting by the window sipping tea",
                posture = "",
                heldObjects = "a ceramic teacup",
            )
        )
        assertEquals("pure non-arm held object preserved", "a ceramic teacup", pureObject.heldObjects)
    }

    @Test
    fun loneNonSelfieArmAnchorsSecondArmNaturallyByPosture() {
        val lying = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                requested = "",
                composition = "close portrait from her side",
                action = "resting her chin in one hand",
                posture = "lying on her stomach on the bed",
                heldObjects = "",
            )
        )
        val lyingCombined = "${lying.action} ${lying.posture}"
        assertTrue("lying posture anchors second arm on the surface beside her: $lyingCombined",
            lyingCombined.contains("on the surface beside her"))

        val sitting = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                requested = "",
                composition = "chest-up portrait",
                action = "brushing her hair back with one hand",
                posture = "sitting in a black salon chair",
                heldObjects = "",
            )
        )
        val sittingCombined = "${sitting.action} ${sitting.posture}"
        assertTrue("sitting posture anchors second arm at her side or lap: $sittingCombined",
            sittingCombined.contains("at her side or lap"))

        val standing = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                requested = "",
                composition = "waist-up portrait",
                action = "standing by the counter, one hand lifted to her collar",
                posture = "",
                heldObjects = "",
            )
        )
        assertTrue("standing pose anchors second arm at her side: ${standing.action}",
            standing.action.contains("at her side"))
    }

    @Test
    fun photoCheckPromptAndParserCoverStretchedSelfieArmAndPhysicsDefects() {
        val prompt = PhotoCheck.prompt("Composition: front-camera selfie")
        assertTrue(prompt.contains("stretched/elongated selfie arm"))
        assertTrue(prompt.contains("limbs clipping into furniture/bed/chair"))
        assertTrue(prompt.contains("mirror reflection that cannot physically match the scene"))

        val stretched = PhotoCheck.parse("""{"same_person": 8, "limbs": ["Unnaturally stretched selfie arm reaching toward lens near edge of frame"], "physics": "ok"}""")!!
        assertTrue("stretched arm reported as hardDefect", stretched.hardDefect)

        val clippingPhysics = PhotoCheck.parse("""{"same_person": 9, "limbs": "ok", "physics": ["Her forearm clips through the mattress surface"]}""")!!
        assertTrue("clipping physics reported as hardDefect", clippingPhysics.hardDefect)
    }

    @Test
    fun singleArmInHeldObjectsStillAnchorsSecondArmInPosture() {
        val result = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                requested = "",
                composition = "waist-up portrait",
                action = "standing by the window",
                posture = "weight on her right leg",
                heldObjects = "a mug in her right hand",
            )
        )
        assertTrue("second arm must be anchored even when first arm is in heldObjects: ${result.posture}",
            result.posture.contains("her other arm resting naturally"))
    }
}
