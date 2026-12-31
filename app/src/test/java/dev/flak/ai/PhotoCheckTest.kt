package dev.flak.ai

import dev.flak.ai.data.Character
import dev.flak.ai.data.hasOwnModels
import dev.flak.ai.data.photoBriefModel
import dev.flak.ai.data.photoCheckModel
import dev.flak.ai.data.withInheritedModels
import dev.flak.ai.data.withPhotoCheckModel
import dev.flak.ai.domain.visual.AnatomyConsistency
import dev.flak.ai.domain.visual.PhotoCheck
import org.junit.Assert.*
import org.junit.Test

/** PHOTO-QC-01: what a check model answers, read as it was measured on 2026-11-14 (GPT-6.1 Terra, Claude Haiku 5.5, Qwen). */
class PhotoCheckTest {
    @Test fun similarFramesPreferIdentityAndSceneAndDoNotCertifyMissingEvidence() {
        val clear = dev.flak.ai.domain.visual.PhotoVerdict(9, emptyList(), emptyList(), 9, "natural", "")
        assertTrue(clear.confirmed(true))
        assertFalse(clear.copy(skin = "").confirmed(true))
        val incomplete = PhotoCheck.parse("""{"same_person":9,"scene":9,"skin":"natural"}""")!!
        assertFalse(incomplete.confirmed(true))
        assertFalse(PhotoCheck.isBetterOrEqual(incomplete, clear))
        assertTrue(PhotoCheck.parse("""{"same_person":9,"scene":9,"skin":"natural","limbs":"ok","physics":[],"out_of_frame":[]}""")!!.confirmed(true))
        assertFalse(clear.copy(samePerson = null).confirmed(true))
        assertTrue(clear.copy(samePerson = null).confirmed(false))
        assertFalse(clear.copy(scene = null).confirmed(false))
        assertFalse(clear.copy(skin = "plastic").confirmed(true))
        assertFalse(PhotoCheck.isBetterOrEqual(clear.copy(samePerson = 6), clear))
        assertFalse(PhotoCheck.isBetterOrEqual(clear.copy(scene = 5), clear))
        assertFalse(PhotoCheck.isBetterOrEqual(clear.copy(skin = "blurred"), clear))
        assertTrue(PhotoCheck.isBetterOrEqual(clear, clear.copy(physics = listOf("floating mug"))))
    }

    @Test fun aNamedDefectIsHardAVagueDoubtIsNot() {
        // Terra on 13.11 23:22: an arm across her chest belonging to no shoulder.
        val arm = PhotoCheck.parse("""{"same_person": 7, "limbs": ["An extra arm and hands appear across her chest, disconnected from her shoulders."], "physics": "ok", "scene": 7, "skin": "natural", "regenerate": true, "reason": "x"}""")!!
        assertTrue(arm.hardDefect); assertEquals(1, arm.limbs.size)
        // Terra on 23:12: water out of the ceiling lamp.
        assertTrue(PhotoCheck.parse("""```json
{"same_person": 8, "limbs": "ok", "physics": ["Water appears to come out of a ceiling light."], "scene": 8, "skin": "natural"}
```""")!!.hardDefect)
        assertTrue("another face", PhotoCheck.parse("""{"same_person": 3, "limbs": "ok", "physics": "ok"}""")!!.hardDefect)
        // Its own «regenerate» with nothing named is no defect: a vague doubt costs a paid photo for nothing.
        assertFalse(PhotoCheck.parse("""{"same_person": 7, "limbs": "ok", "physics": "none", "scene": 5, "regenerate": true, "reason": "pose differs"}""")!!.hardDefect)
        assertFalse(PhotoCheck.parse("""{"same_person": null, "limbs": [], "physics": ["ok"]}""")!!.hardDefect)
    }

    @Test fun noVerdictIsNull() {
        assertNull(PhotoCheck.parse(null))
        assertNull(PhotoCheck.parse(""))
        assertNull("a refusal", PhotoCheck.parse("I can't help with this. The request is to check a nude image."))
        assertNull("JSON that answers something else", PhotoCheck.parse("""{"answer": "fine"}"""))
    }

    @Test fun theCheckReadsOnlyTheRequestLinesAndNeverHerLook() {
        val prompt = "Subject: Aniusha — her face exactly as in the face references.\nAppearance: eyes: green.\nRequested for this photo: a selfie\nComposition: waist-up\nScene continuity: place: bed\nStyle: real."
        assertEquals("Requested for this photo: a selfie\nComposition: waist-up\nScene continuity: place: bed", PhotoCheck.requestOf(prompt))
        assertTrue(PhotoCheck.prompt("x").contains("Image 1 is the face reference"))
        assertFalse(PhotoCheck.prompt("x", face = false).contains("Image 1 is the face reference"))
        assertTrue(PhotoCheck.prompt("x").contains("Nudity in the photo is expected and not a defect"))
    }

    @Test fun herOwnCheckModelIsOneOfHerModelsAndIsResetWithThem() {
        // Verify of 8.6.14: «Скинути моделі» neither showed for nor cleared her check model, so a check chosen for her paid on
        // every photo with no way back.
        val checked = Character(id = "c", name = "c").withPhotoCheckModel("p|vision")
        assertTrue(checked.hasOwnModels)
        val reset = checked.withInheritedModels()
        assertEquals("", reset.photoCheckModel); assertEquals("", reset.photoBriefModel)
        assertEquals("", reset.textModel); assertEquals("", reset.imageModel)
        assertFalse(reset.hasOwnModels)
        assertFalse(Character(id = "c", name = "c").hasOwnModels)
    }

    @Test fun aCheckThatCannotBeAskedIsNoVerdictButStopStillStops() = kotlinx.coroutines.runBlocking {
        // Verify of 8.6.14: ImageInput.dataUrl threw outside the call's own catch and a delivered, paid photo became a failure.
        assertNull(PhotoCheck.verdictOrNone { require(false) { "the face crop is gone" }; null })
        assertNull(PhotoCheck.verdictOrNone { throw java.io.IOException("unreadable") })
        assertNotNull(PhotoCheck.verdictOrNone { PhotoCheck.parse("""{"same_person": 8, "limbs": "ok", "physics": "ok"}""") })
        try {
            PhotoCheck.verdictOrNone { throw kotlinx.coroutines.CancellationException("Stop") }
            fail("a Stop is never swallowed")
        } catch (_: kotlinx.coroutines.CancellationException) {}
    }

    @Test fun occludedOrUncertainLimbsAreToleratedWhileConcreteDefectsAreRejected() {
        val occluded = PhotoCheck.parse(
            """{"same_person": 8, "limbs": ["left hand hidden behind hair", "legs not visible due to waist-up framing", "uncertain if thumb is behind blanket"], "physics": "ok", "scene": 8, "skin": "natural"}"""
        )!!
        assertFalse("occluded/uncertain limbs must not reject a good photo", occluded.hardDefect)
        assertTrue(occluded.limbs.isEmpty())

        val real = PhotoCheck.parse(
            """{"same_person": 8, "limbs": ["neck twist >110 degrees", "hand hidden behind hair"], "physics": "ok", "scene": 7, "skin": "natural"}"""
        )!!
        assertTrue(real.hardDefect)
        assertEquals(listOf("neck twist >110 degrees"), real.limbs)

        val missingArm = PhotoCheck.parse(
            """{"same_person": 8, "limbs": ["missing left arm"], "physics": "ok", "scene": 7, "skin": "natural"}"""
        )!!
        assertTrue("missing arm must trigger retry", missingArm.hardDefect)
        assertEquals(listOf("missing left arm"), missingArm.limbs)

        val amputated = PhotoCheck.parse(
            """{"same_person": 8, "limbs": ["amputated arm merging into sweater"], "physics": "ok", "scene": 6, "skin": "natural"}"""
        )!!
        assertTrue("amputated arm must trigger retry", amputated.hardDefect)
    }

    @Test fun outOfFramePartsAreParsedIntoCroppedFramingStatus() {
        val prompt = PhotoCheck.prompt("Requested for this photo: chest")
        assertTrue(prompt.contains("out_of_frame"))
        assertTrue(prompt.contains("NOT missing"))

        val cropped = PhotoCheck.parse(
            """{"same_person": 9, "limbs": "ok", "physics": "ok", "out_of_frame": ["chest", "breasts"], "scene": 6, "skin": "natural", "reason": "cropped above chest"}"""
        )!!
        assertFalse(cropped.hardDefect)
        assertEquals(listOf("chest", "breasts"), cropped.outOfFrame)
        assertEquals(AnatomyConsistency.FRAMING_CROPPED, cropped.framingStatus)
        val assessment = AnatomyConsistency.assessFraming(cropped)
        assertEquals(AnatomyConsistency.FRAMING_CROPPED, assessment.framingStatus)
        assertEquals(listOf("chest", "breasts"), assessment.outOfFrame)
        assertTrue(assessment.shouldOfferWiderFraming)

        val unverified = AnatomyConsistency.assessFraming(null)
        assertEquals(AnatomyConsistency.FRAMING_UNVERIFIED, unverified.framingStatus)
        assertFalse(unverified.shouldOfferWiderFraming)
    }
}
