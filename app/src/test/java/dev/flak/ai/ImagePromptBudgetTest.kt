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

    /**
     * The trim kept Subject/Appearance-labelled chunks only by name; «Current request:» and the
     * reference legend had no label, were glued to Appearance and vanished with it when a face
     * reference was present. The user's words and the image roles are never trimmed away.
     */
    @Test fun aTrimNeverDropsTheUsersRequestTheImageRolesOrTheNamedStyle() {
        val identity = dev.flak.ai.domain.character.IdentitySet(null, emptyList(), emptyList())
        val legend = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend("Юлія", emptyList(), identity, 1, "pose", previous = false, editBase = true)
        val prompt = dev.flak.ai.domain.character.characterPhotoInput(
            name = "Юлія",
            identity = dev.flak.ai.domain.character.VisualIdentity(face = "oval face, green eyes " + "with a long canonical description ".repeat(30)),
            scene = dev.flak.ai.domain.character.VisualScene(location = "пляж", clothing = "бікіні", posture = "сидить на піску"),
            request = dev.flak.ai.domain.character.PhotoRequest("PORTRAIT", "", "selfie", null, null, true),
            currentRequest = "залиш позу, зміни купальник на червоний",
            referenceLabels = listOf("PREVIOUS_SHOT_TO_EDIT", "IDENTITY_PRIMARY_FACE", "USER_REFERENCE:POSE"),
            freshScene = false,
            shotRelation = dev.flak.ai.domain.visual.ShotRelation.EDIT,
            style = "AS_REQUESTED:аніме", natural = false, avoid = emptyList(),
            legend = legend,
        ) + "\nLight: " + "soft generic realism commentary ".repeat(200)
        assertTrue("the packet has an Appearance section to drop", prompt.contains("Appearance:"))
        val result = ImagePromptBudget.prepare(prompt, ModelInfo.parse(JSONObject().put("id", "vendor/model").put("max_prompt_length", 2500)), identityReferenceAvailable = true)
        assertTrue(result, result.length <= 2500)
        assertTrue(result, result.contains("Current request: залиш позу, зміни купальник на червоний"))
        assertTrue(result, result.contains("1: the photo being changed"))
        assertTrue(result, result.contains("аніме"))
        assertFalse("lower-case summary keys are not sections", ImagePromptBudget.sections("Scene continuity: place: пляж; pose: сидить. Latest request overrides these defaults.").contains("place"))
    }

    /** On an edit the photo being changed is image 1, so the face is image 2 — the legend numbers what is sent. */
    @Test fun theLegendNumbersImagesInTheOrderTheyAreSent() {
        val face = dev.flak.ai.data.CharacterReference(id = "f", characterId = "y", path = "/f.png", mime = "image/png", tags = "[\"FACE\"]")
        val identity = dev.flak.ai.domain.character.IdentitySet(face, emptyList(), emptyList())
        val edit = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend("Юлія", listOf(face), identity, 1, "pose", previous = false, editBase = true)
        assertTrue(edit, edit.contains("1: the photo being changed"))
        assertTrue(edit, edit.contains("2: Юлія's face"))
        assertTrue(edit, edit.contains("3: the user's reference photo"))
        val fresh = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend("Юлія", listOf(face), identity, 0, "", previous = false)
        assertTrue(fresh, fresh.contains("1: Юлія's face"))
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

    /**
     * The user, 2026-10-22: «оптимізуй промти кількість символів які йдуть генератору чи моделі». Backup 05:08, 21:28: «Current
     * visual request: taking a quick selfie while she waits at the checkout with her shopping» and «action: …» the same words twice,
     * «Point of view: Ксюша takes this photo herself.» under a selfie's own Capture line. Each said once; nothing of the scene lost.
     */
    @Test fun aPhotoPromptSaysEachThingOnce() {
        val activity = "taking a quick selfie while she waits at the checkout with her shopping"
        fun input(type: String, takenBy: String) = dev.flak.ai.domain.character.characterPhotoInput(
            name = "Ксюша",
            identity = dev.flak.ai.domain.character.VisualIdentity(),
            scene = dev.flak.ai.domain.character.VisualScene(location = "a small market, at the checkout", action = activity, heldObjects = "a jar of honey"),
            request = dev.flak.ai.domain.character.PhotoRequest(type, "", activity, null, null, false,
                if (type == "SELFIE") dev.flak.ai.domain.character.PhotoCapture.SELFIE else dev.flak.ai.domain.character.PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = false,
            shotRelation = dev.flak.ai.domain.visual.ShotRelation.ANOTHER_FRAME,
            style = "", natural = true, avoid = emptyList(),
            cast = dev.flak.ai.domain.character.PhotoCast("", takenBy, composition = "waist-up, at her eye level"),
        )
        val selfie = input("SELFIE", "SELF")
        assertEquals(selfie, 1, Regex(Regex.escape(activity)).findAll(selfie).count())
        assertFalse("the selfie's Capture line says whose camera it is: $selfie", selfie.contains("Point of view:"))
        assertTrue(selfie, selfie.contains("Capture: SELFIE") && selfie.contains("props: a jar of honey"))
        assertTrue(selfie, selfie.contains("Same place, a new moment."))
        val taken = input("PORTRAIT", "USER")
        assertTrue("someone else's photo keeps its point of view: $taken", taken.contains("Point of view: the user takes it"))
        assertEquals(taken, 1, Regex(Regex.escape(activity)).findAll(taken).count())
    }

    /**
     * IMG-69 (the user, 2026-10-24: «промпт під особливості генератора»): FLUX reads no negation — a «Do not show» line and a
     * «never …» or «no …» tail are words it draws. For it they are left out; every other line and generator keeps them.
     */
    @Test fun aGeneratorThatReadsNoNegationGetsOnlyWhatIsThere() {
        val prompt = listOf(
            "Subject: Ксюша, a young adult woman — her face exactly as in the face references.",
            "Current scene: place: bedroom; outfit: a grey t-shirt and light shorts.",
            "Point of view: an unseen photographer; nobody in the frame holds a camera.",
            "Camera height: her eye level or lower, never above her.",
            "Style: real phone snapshot in the place's own light, no retouching or studio look.",
            "Anatomy: two arms, two hands of five fingers and two legs per person; no extra or merged limbs.",
            "Do not show: sweater, hoodie, night.",
        ).joinToString("\n")
        val flux = ImagePromptBudget.forGenerator(prompt, ModelInfo.parse(JSONObject().put("id", "black-forest-labs/flux-3-image")))
        assertFalse(flux, flux.contains("Do not show") || flux.contains("hoodie"))
        listOf("never above her", "no retouching", "no extra or merged", "nobody in the frame").forEach { assertFalse("«$it» left out: $flux", flux.contains(it)) }
        listOf("Camera height: her eye level or lower.", "Style: real phone snapshot in the place's own light.", "Anatomy: two arms, two hands of five fingers and two legs per person.",
            "Point of view: an unseen photographer.", "outfit: a grey t-shirt and light shorts").forEach { assertTrue("«$it» kept: $flux", flux.contains(it)) }
        val seedream = ImagePromptBudget.forGenerator(prompt, ModelInfo.parse(JSONObject().put("id", "bytedance-seed/seedream-4.5")))
        assertEquals("a generator that reads instructions gets them all", prompt, seedream)
    }
}
