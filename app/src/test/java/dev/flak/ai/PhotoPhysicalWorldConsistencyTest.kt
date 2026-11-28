package dev.flak.ai

import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.visual.PhysicalSceneInput
import dev.flak.ai.domain.visual.PhysicalWorldConsistency
import dev.flak.ai.domain.visual.ShotRelation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Verifies physical-world consistency normalization across standalone unit cases and end-to-end `characterPhotoInput`.
 */
@RunWith(RobolectricTestRunner::class)
class PhotoPhysicalWorldConsistencyTest {
    @Test
    fun conflictingLocomotionIsRemovedWhenPostureIsLyingOrSitting() {
        val lying = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                action = "walking across the bedroom, resting her head on a pillow",
                posture = "lying on her stomach across the bed",
            )
        )
        assertFalse("walking contradicts lying posture: ${lying.action}", lying.action.contains("walking"))
        assertTrue("compatible action kept: ${lying.action}", lying.action.contains("resting her head on a pillow"))

        val sitting = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                action = "jogging down the corridor, smiling softly",
                posture = "sitting relaxed on the armchair",
            )
        )
        assertFalse("jogging contradicts sitting posture: ${sitting.action}", sitting.action.contains("jogging"))
        assertTrue("compatible action kept: ${sitting.action}", sitting.action.contains("smiling softly"))
    }

    @Test
    fun bothHandsOccupiedClearsUnrelatedStaleHeldObjectWhilePreservingActiveTwoHandHold() {
        val unrelated = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                action = "typing with both hands on the keyboard",
                posture = "seated at her desk",
                heldObjects = "cold coffee cup",
            )
        )
        assertEquals("unrelated stale held object cleared when both hands busy elsewhere", "", unrelated.heldObjects)

        val sameHeldObject = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                action = "holding a warm mug in both hands",
                posture = "seated on the sofa",
                heldObjects = "a ceramic mug",
            )
        )
        assertEquals("same object held in both hands must stay", "a ceramic mug", sameHeldObject.heldObjects)
    }

    @Test
    fun heldVsNearbyDedupRemovesDuplicateItemWithoutBreakingCompoundFurnitureNames() {
        val dup = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                heldObjects = "ceramic mug",
                nearbyObjects = "mug, warm bedside lamp",
            )
        )
        assertEquals("bedside item matching held noun should be deduplicated", "warm bedside lamp", dup.nearbyObjects)

        val compound = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                heldObjects = "phone",
                nearbyObjects = "phone charger, table lamp",
            )
        )
        assertTrue("holding phone must NOT strip phone charger: ${compound.nearbyObjects}",
            compound.nearbyObjects.contains("phone charger"))

        val coffeeTable = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                mirror = false,
                heldObjects = "coffee",
                nearbyObjects = "coffee table, notebook",
            )
        )
        assertTrue("holding coffee must NOT strip coffee table: ${coffeeTable.nearbyObjects}",
            coffeeTable.nearbyObjects.contains("coffee table"))
    }

    @Test
    fun mirrorVsNonMirrorContradictionsAreCleanedAcrossCaptureModes() {
        val nonMirror = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.SELFIE,
                mirror = false,
                composition = "mirror selfie in bathroom, chest-up front-camera portrait",
                action = "holding phone up to the mirror, smiling at the lens",
            )
        )
        assertFalse(nonMirror.composition.contains("mirror selfie"))
        assertFalse(nonMirror.action.contains("to the mirror"))
        assertTrue(nonMirror.composition.contains("chest-up front-camera portrait"))

        val mirror = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = PhotoCapture.SELFIE,
                mirror = true,
                composition = "without a mirror, waist-up reflection in full-length mirror",
            )
        )
        assertFalse(mirror.composition.contains("without a mirror"))
        assertTrue(mirror.composition.contains("waist-up reflection in full-length mirror"))
    }

    @Test
    fun characterPhotoInputAppliesPhysicalWorldNormalizationToScenePrompt() {
        val prompt = characterPhotoInput(
            name = "Character 6",
            identity = VisualIdentity(eyes = "green"),
            scene = VisualScene(
                location = "cozy bedroom",
                clothing = "oversized sweater",
                action = "walking across the hall, relaxing with her head on the pillow",
                posture = "lying on her side across the bed, both hands behind her head",
                heldObjects = "ceramic mug",
                nearbyObjects = "bedside lamp, phone charger",
            ),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Покажи фото в спальні",
            referenceLabels = listOf("IDENTITY_PRIMARY"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            cast = PhotoCast(others = "", composition = "chest-up portrait on the bed", takenBy = "USER"),
        )
        assertFalse("walking contradicting lying must not reach final prompt:\n$prompt", prompt.contains("walking"))
        assertTrue("compatible action stays:\n$prompt", prompt.contains("relaxing with her head on the pillow"))
        assertFalse("stale held mug cleared when both hands are occupied behind her head:\n$prompt", prompt.contains("props: ceramic mug"))
    }
}
