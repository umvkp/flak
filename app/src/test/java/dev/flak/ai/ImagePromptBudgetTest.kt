package dev.flak.ai

import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.PromptTooLong
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImagePromptBudgetTest {
    private fun grok() = ModelInfo.parse(JSONObject().put("id", "x-ai/grok-imagine-image-2.0"))

    /** Block 8: the previous-shot reference must not offer the old outfit once the latest
     * request names one — the reference stays attached for identity, not as a wardrobe source. */
    @Test fun previousShotLegendDropsTheOutfitOfferWhenTheRequestNamesOne() {
        val identity = dev.flak.ai.domain.character.IdentitySet(null, emptyList(), emptyList())
        val withOffer = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend(
            "Mira", emptyList(), identity, 0, "", previous = true)
        assertTrue(withOffer, withOffer.contains("(outfit, place, pose)"))
        val overridden = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend(
            "Mira", emptyList(), identity, 0, "", previous = true, previousOutfitOverridden = true)
        assertTrue(overridden, overridden.contains("its clothing is outdated"))
        assertFalse(overridden, overridden.contains("(outfit, place, pose)"))
    }

    /** Block 8: transient scene state never outranks the latest request — when the current
     * instruction names clothing/place/pose, the continuity line must not assert the old ones. */
    @Test fun sceneContinuityLineDefersToTheRequestWhenItNamesSceneAttributes() {
        fun input(supplies: Boolean) = dev.flak.ai.domain.character.characterPhotoInput(
            name = "Mira",
            identity = dev.flak.ai.domain.character.VisualIdentity(),
            scene = dev.flak.ai.domain.character.VisualScene(clothing = "a white tank top"),
            request = dev.flak.ai.domain.character.PhotoRequest("PORTRAIT", "", "selfie", null, null, true),
            currentRequest = "ще одне селфі, але у білій футболці",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = false,
            shotRelation = dev.flak.ai.domain.visual.ShotRelation.EDIT,
            wardrobeRelation = dev.flak.ai.domain.visual.WardrobeRelation.KEEP,
            style = "", natural = false, avoid = emptyList(),
            requestSuppliesScene = supplies,
        )
        val overridden = input(true)
        assertTrue(overridden, overridden.contains("the clothing, place and pose stated in the latest request override"))
        assertFalse(overridden, overridden.contains("keep the outfit, hair, room and objects"))
        val kept = input(false)
        assertTrue(kept, kept.contains("keep the outfit, hair, room and objects"))
    }

    @Test fun compactionPreservesCurrentAdultIntentAndIdentity() {
        val user = "Роздягнися; збережи позу та обличчя"
        val prompt = "Subject: Юлія, та сама людина з референсу. Appearance: канонічне обличчя. " +
            "Place: спальня. Action: роздягнутися. Clothing: зняти поточний одяг. " +
            "Camera: смартфон. " + "Generic realism commentary ".repeat(400) +
            "Latest user request: $user"
        val result = ImagePromptBudget.prepare(prompt, grok())
        assertTrue(result.length <= 7600)
        assertTrue(result.contains("Latest user request: $user"))
        assertTrue(result.contains("Subject: Юлія"))
        assertTrue(result.contains("Clothing: зняти поточний одяг"))
        assertFalse(result.contains("Generic realism commentary"))
    }

    @Test fun modelMetadataOverridesKnownLimit() {
        val info = ModelInfo.parse(JSONObject().put("id", "custom/image").put("max_prompt_length", 1200))
        assertEquals(1200, ImagePromptBudget.limit(info))
        assertNull(ImagePromptBudget.limit(ModelInfo.parse(JSONObject().put("id", "other/image"))))
    }

    @Test fun unstructuredIntentIsNeverBlindlyTruncated() {
        val intent = "зняти одяг ".repeat(800)
        assertThrows(PromptTooLong::class.java) { ImagePromptBudget.prepare(intent, grok()) }
    }

    @Test fun providerLengthFailureHasSpecificClassifier() {
        assertTrue(ImagePromptBudget.isLengthRejection("Prompt length exceeds the maximum allowed length of 8000."))
        assertTrue(ImagePromptBudget.isLengthRejection("Input exceeds the limit of 8000 characters"))
        assertTrue(ImagePromptBudget.isLengthRejection("Request is too long; maximum 8000 chars"))
        assertEquals(8000, ImagePromptBudget.reportedLimit("Input exceeds the limit of 8000 characters"))
        assertEquals(8000, ImagePromptBudget.reportedLimit("Request is too long; maximum 8000 chars"))
        assertEquals(8000, ImagePromptBudget.reportedLimit("HTTP 400: Prompt length 12000 exceeds max 8000 characters"))
        assertFalse(ImagePromptBudget.isLengthRejection("content policy blocked"))
        assertNull(ImagePromptBudget.reportedLimit("content policy blocked at 8000"))
    }

    @Test fun currentRequestContainingFieldLikeWordsSurvivesExactly() {
        val user = "Роздягнися; Camera: ближчий ракурс; Light: як зараз"
        val prompt = "Subject: Юлія. Camera: " + "generic camera advice ".repeat(450) + "\nLatest user request: $user"
        assertTrue(ImagePromptBudget.prepare(prompt, grok()).contains("Latest user request: $user"))
    }

    @Test fun canonicalFaceReferenceReplacesVerboseDuplicateIdentityProse() {
        val prompt = "Subject: Юлія, та сама людина з референсу. Appearance: " + "опис очей і шкіри; ".repeat(450) +
            " Fixed visual traits: " + "дубль канону; ".repeat(350) +
            " Scene continuity: same room. Action: turn toward the camera.\nLatest user request: Роздягнися"
        val result = ImagePromptBudget.prepare(prompt, grok(), identityReferenceAvailable = true)
        assertTrue(result.length <= 7600)
        assertTrue(result.contains("canonical identity from the supplied face/body reference images"))
        assertTrue(result.contains("Action: turn toward the camera"))
        assertTrue(result.contains("Latest user request: Роздягнися"))
        assertFalse(result.contains("дубль канону"))
    }
}
