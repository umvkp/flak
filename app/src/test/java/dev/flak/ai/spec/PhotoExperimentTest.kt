package dev.flak.ai.spec

import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoExperiment
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Refactor stage 3.2 (RFC 5.3.4): the photo A/B arms change only the eval's prompt; the app stays on the current one. */
class PhotoExperimentTest {
    @After fun reset() { PhotoExperiment.variant = PhotoExperiment.Variant.CURRENT }

    private fun spec(freckles: Boolean) = PhotoShotSpec(
        name = "Character 3",
        identity = VisualIdentity(face = "oval face", hair = "dark-blonde hair", eyes = "grey-green eyes", body = "slim",
            skin = if (freckles) "fair skin with light freckles" else ""),
        scene = VisualScene(location = "kitchen", clothing = "grey sweater", lighting = "window light", action = "drinking coffee",
            posture = "leaning on the counter", nearbyObjects = "mug", hair = "loose hair", heldObjects = "mug", physical = ""),
        request = PhotoRequest("SELFIE", "", "", null, null, true),
        currentRequest = "",
        referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
        freshScene = true,
        natural = true,
        compact = true,
        cast = PhotoCast(others = "", takenBy = "SELF", person = "a 23-year-old woman"),
        age = 23,
    )

    @Test fun theAppRunsTheCurrentPhotoText() {
        assertEquals(PhotoExperiment.Variant.CURRENT, PhotoExperiment.variant)
        val prompt = PhotoPromptAssembler.render(spec(false))
        assertTrue(prompt, prompt.contains(PhotoPromptAssembler.SEEDREAM_SKIN))
        assertTrue(prompt, prompt.contains(PhotoPromptAssembler.CORE_SKIN))
        assertTrue(prompt, prompt.contains("subtle iPhone JPEG grain"))
        assertFalse(prompt, prompt.contains("freckle-free"))
        assertFalse(prompt, prompt.contains("even skin tone"))
        for (freckles in listOf(false, true)) {
            val shot = spec(freckles)
            PhotoExperiment.variant = PhotoExperiment.Variant.CURRENT
            val current = PhotoPromptAssembler.render(shot)
            PhotoExperiment.variant = PhotoExperiment.Variant.ORIGINAL
            val original = PhotoPromptAssembler.render(shot)
            assertFalse("CURRENT and ORIGINAL captions must differ", current == original)
            val activeSkin = if (freckles) PhotoPromptAssembler.SEEDREAM_SKIN_FRECKLED else PhotoPromptAssembler.SEEDREAM_SKIN
            val legacySkin = if (freckles) PhotoPromptAssembler.ORIGINAL_SKIN_FRECKLED else PhotoPromptAssembler.ORIGINAL_SKIN
            assertEquals(current.replace(activeSkin, legacySkin), original)
        }
    }

    @Test fun originalRetainsLegacySkinAndPhoneCamera() {
        PhotoExperiment.variant = PhotoExperiment.Variant.ORIGINAL
        val text = PhotoPromptAssembler.render(spec(false))
        assertTrue(text.contains(PhotoPromptAssembler.ORIGINAL_SKIN))
        assertTrue(text.contains(PhotoPromptAssembler.ORIGINAL_CAMERA))
        assertTrue(text.contains("subtle iPhone JPEG grain"))
        assertFalse(text.contains("crisp subject detail"))
    }

    @Test fun theCoreArmSendsTheNewSkinAndKeepsHerFreckles() {
        PhotoExperiment.variant = PhotoExperiment.Variant.CORE
        val plain = PhotoPromptAssembler.render(spec(false))
        assertTrue(plain, plain.contains(PhotoPromptAssembler.CORE_SKIN))
        assertFalse(plain, plain.contains("freckle-free"))
        assertFalse(plain, plain.contains("even skin tone"))
        assertTrue(plain, plain.contains(PhotoPromptAssembler.SEEDREAM_CAMERA))
        val freckled = PhotoPromptAssembler.render(spec(true))
        assertTrue(freckled, freckled.contains(PhotoPromptAssembler.CORE_SKIN_FRECKLED))
    }
}
