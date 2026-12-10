package dev.flak.ai

import dev.flak.ai.data.ChatConfig
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.visual.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImagePresetTest {
    private fun model(id: String, api: String = "images", acceptsReferences: Boolean = true): ModelInfo =
        ModelInfo.parse(JSONObject().put("id", id).put("_api", api)
            .put("architecture", JSONObject().put("input_modalities", JSONArray(if (acceptsReferences) listOf("text", "image") else listOf("text"))))
            .put("supported_parameters", JSONObject().put("negative_prompt", JSONObject().put("type", "string"))))

    private fun custom(vararg values: ImagePreset) = ImagePresetState(PresetMode.CUSTOM, values.toSet())

    @Test fun scopeResolutionAndPersistenceAreExplicit() {
        val global = custom(ImagePreset.REAL_PHOTO)
        val chat = ImagePresetState.SYSTEM
        val request = custom(ImagePreset.CANDID)
        assertEquals(request, ImagePresetState.resolve(global, chat, request))
        assertEquals(chat, ImagePresetState.resolve(global, chat, ImagePresetState.INHERIT))
        assertEquals(global, ImagePresetState.resolve(global, ImagePresetState.INHERIT, ImagePresetState.INHERIT))
        assertEquals(ImagePresetState.SYSTEM, ImagePresetState.resolve(ImagePresetState.INHERIT, ImagePresetState.INHERIT, ImagePresetState.INHERIT))
        assertEquals(request, ImagePresetState.parse(request.encode()))
    }

    @Test fun stickySelectionIsStoredSeparatelyFromEachRequestSnapshot() {
        val selected = custom(ImagePreset.RAW_PHONE)
        val config = ChatConfig(selectedImagePreset = selected.encode())
        val reopened = ChatConfig.parse(config.toJson())
        assertEquals(selected, ImagePresetState.selected(reopened.selectedImagePreset, reopened.imagePreset, null))
        val firstRequest = ImagePresetState.selected(reopened.selectedImagePreset, reopened.imagePreset, null)
        val secondRequest = ImagePresetState.selected(reopened.selectedImagePreset, reopened.imagePreset, null)
        assertEquals(selected, firstRequest)
        assertEquals(selected, secondRequest)
        assertEquals(ImagePresetState.SYSTEM, ImagePresetState.selected(ImagePresetState.SYSTEM.encode(), null, null))
        assertEquals(ImagePresetState.AUTO, ImagePresetState.selected(null, null, null))
        assertEquals(ImagePresetState.AUTO, ImagePresetState.selected(null, null, ""))
        assertEquals(ImagePresetState.INHERIT, ImagePresetState.selected(null, selected.encode(), null))
    }

    @Test fun automaticModeResolvesPerRequestWithoutReplacingSelectedMode() {
        val selected = ImagePresetState.AUTO
        val phone = ImagePresetCompiler.resolveAutomatic(selected, "зроби звичайне випадкове фото з телефона")
        val candid = ImagePresetCompiler.resolveAutomatic(selected, "ніби випадково сфотографували")
        val preserved = ImagePresetCompiler.resolveAutomatic(selected, "збережи все як на цьому фото, тільки зміни одяг", referenceRoles = listOf("EDIT_SOURCE"), edit = true, hasReferences = true)
        assertEquals(custom(ImagePreset.RAW_PHONE), phone)
        assertEquals(custom(ImagePreset.CANDID), candid)
        assertEquals(custom(ImagePreset.PRESERVE_FRAME), preserved)
        assertEquals(ImagePresetState.AUTO, selected)
        assertEquals(ImagePresetState.AUTO, ImagePresetState.parse(selected.encode()))
    }

    @Test fun automaticModeRespectsExplicitStyleAndManualSelection() {
        assertEquals(ImagePresetState.SYSTEM,
            ImagePresetCompiler.resolveAutomatic(ImagePresetState.AUTO, "Зроби студійний портрет, ніби випадкове фото"))
        val manual = custom(ImagePreset.REAL_PHOTO)
        assertEquals(manual, ImagePresetCompiler.resolveAutomatic(manual, "зроби фото з телефона"))
        assertEquals(ImagePresetState.SYSTEM, ImagePresetCompiler.resolveAutomatic(ImagePresetState.SYSTEM, "зроби фото з телефона"))
        assertEquals(ImagePresetState.INHERIT, ImagePresetCompiler.resolveAutomatic(ImagePresetState.INHERIT, "зроби фото з телефона"))
    }

    @Test fun systemAddsNoVisualLayer() {
        val original = "A person by a window"
        val result = ImagePresetCompiler.compile(original, ImagePresetState.SYSTEM, false, model("a"), emptyList(), JSONObject())
        assertEquals(original, result.prompt)
        assertEquals(0, result.parameters.length())
    }

    @Test fun combinedPresetsMergeOnceWithoutSyntheticDefectsOrCinematicStyling() {
        val result = ImagePresetCompiler.compile("Person walking outdoors", custom(ImagePreset.REAL_PHOTO, ImagePreset.RAW_PHONE, ImagePreset.CANDID, ImagePreset.MINIMAL_PROCESSING),
            false, model("a"), emptyList(), JSONObject())
        assertEquals(CaptureStyle.PHONE_CAMERA, result.intent.captureStyle)
        assertEquals(1, Regex("ordinary unprocessed phone camera capture").findAll(result.prompt).count())
        assertFalse(result.prompt.contains("film grain", true))
        assertFalse(result.prompt.contains("cinematic", true))
        assertFalse(result.prompt.contains("blur", true))
        assertTrue(result.prompt.contains("posture and gaze"))
    }

    @Test fun explicitUserStylingWinsAndEditDoesNotRestageComposition() {
        val explicit = "Studio photo with cinematic grading; change only the jacket"
        val result = ImagePresetCompiler.compile(explicit, custom(ImagePreset.RAW_PHONE, ImagePreset.CANDID, ImagePreset.MINIMAL_PROCESSING, ImagePreset.PRESERVE_FRAME),
            true, model("a"), listOf("EDIT_SOURCE"), JSONObject(), explicit)
        assertTrue(result.prompt.startsWith(explicit))
        assertTrue(result.prompt.contains("preserve identity, pose, framing"))
        assertFalse(result.prompt.contains("ordinary unprocessed phone"))
        assertFalse(result.prompt.contains("posture and gaze"))
    }

    @Test fun preserveFrameRequiresRealReferenceCapability() {
        // Z4-07 (audit 9.5.0): kept for the studio, it never fails a new picture; it is simply not applied there.
        ImagePresetCompiler.compile("portrait", custom(ImagePreset.PRESERVE_FRAME), false, model("a"), listOf("source"), JSONObject())
        assertThrows(ReferenceNotSupported::class.java) {
            ImagePresetCompiler.compile("change shirt", custom(ImagePreset.PRESERVE_FRAME), true, model("a"), emptyList(), JSONObject())
        }
        assertThrows(ReferenceNotSupported::class.java) {
            ImagePresetCompiler.compile("change shirt", custom(ImagePreset.PRESERVE_FRAME), true, model("a", acceptsReferences = false), listOf("EDIT_SOURCE"), JSONObject())
        }
    }

    @Test fun providerSyntaxMayChangeButMeaningDoesNot() {
        val selected = custom(ImagePreset.REAL_PHOTO, ImagePreset.MINIMAL_PROCESSING)
        val images = ImagePresetCompiler.compile("Portrait", selected, false, model("vendor/a"), emptyList(), JSONObject())
        val chat = ImagePresetCompiler.compile("Portrait", selected, false, model("other/b", "chat"), emptyList(), JSONObject())
        assertEquals(images.intent, chat.intent)
        assertEquals(images.applied, chat.applied)
        assertNotEquals(images.adapter, chat.adapter)
        assertNotEquals(images.prompt, chat.prompt)
    }

    /**
     * IMG-57 (the user, 2026-10-22: «Перевір, чи не суперечать новим інструкціям загальні пресети ракурсу, кадрування або пози.
     * Усунь конфлікти для селфі, не змінюючи поведінку інших типів фото»). «Not a phone snapshot» (REAL_PHOTO) and «gaze follows the
     * action, not arranged for the camera» (CANDID) describe someone else's camera; a selfie is her front camera's. Other frames keep
     * the IMG-56 lines word for word, CANDID with the words of a real photo.
     */
    @Test fun aSelfieSaysEveryPresetAsHerFrontCameraAndOtherFramesAsBefore() {
        val all = setOf(ImagePreset.REAL_PHOTO, ImagePreset.RAW_PHONE, ImagePreset.CANDID, ImagePreset.MINIMAL_PROCESSING)
        assertEquals("a real camera photograph in raw existing ambient light: authentic unretouched skin for her age, natural 28mm camera perspective, natural moderate depth of field, mild sensor noise and authentic ungraded white balance",
            ImagePresetCompiler.styleLine(setOf(ImagePreset.REAL_PHOTO)))
        // The user, 2026-10-22: «персонажі мають бути максимально подібними до реальних людей» — CANDID alone said no word of a real photo.
        assertEquals("a candid documentary photograph caught in the moment: posture and gaze follow what she is doing naturally, authentic unretouched skin for her age, separate natural hair strands, natural moderate depth of field and raw existing ambient light",
            ImagePresetCompiler.styleLine(setOf(ImagePreset.CANDID)))
        // Presets avoid positive-prompt negation phrases completely, and FLUX also strips any Do not show/negation tails.
        val fluxModel = model("black-forest-labs/flux-3-image")
        for (selfie in listOf(false, true)) {
            val line = ImagePresetCompiler.styleLine(setOf(ImagePreset.REAL_PHOTO, ImagePreset.RAW_PHONE), selfie)!!
            val stripped = ImagePromptBudget.forGenerator("Style: $line.", fluxModel)
            assertFalse("Presets and FLUX strip must never emit studio or beauty smoothing: $stripped",
                stripped.contains("studio") || stripped.contains("beauty smoothing"))
        }
        val selfie = ImagePresetCompiler.styleLine(all, selfie = true)!!
        assertFalse(selfie, selfie.contains("not a phone snapshot") || selfie.contains("not arranged for the camera") || selfie.contains("proper camera and lens"))
        assertTrue(selfie, selfie.contains("a natural true-to-life front-camera portrait") && selfie.contains("a spontaneous candid selfie"))
        assertEquals("RAW_PHONE and MINIMAL_PROCESSING already fit a selfie",
            ImagePresetCompiler.styleLine(setOf(ImagePreset.RAW_PHONE, ImagePreset.MINIMAL_PROCESSING)),
            ImagePresetCompiler.styleLine(setOf(ImagePreset.RAW_PHONE, ImagePreset.MINIMAL_PROCESSING), selfie = true))
        // Outside the style line (AUTO, the main chat) CANDID's cue says a selfie's gaze too.
        val asked = "Зроби невимушене селфі дівчини в кав'ярні"
        val cue = ImagePresetCompiler.compile(asked, custom(ImagePreset.CANDID), false, model("a"), emptyList(), JSONObject(), asked).prompt
        assertTrue(cue, cue.contains("an unposed selfie") && cue.contains("looking into the lens or at the screen"))
        assertFalse(cue, cue.contains("posture and gaze follow the action"))
        val portrait = ImagePresetCompiler.compile("Person walking outdoors", custom(ImagePreset.CANDID), false, model("a"), emptyList(), JSONObject()).prompt
        assertTrue("another frame keeps its cue", portrait.contains("Let posture and gaze follow the action"))
    }

    @Test fun editWithPhotoPresetKeepsSourceComposition() {
        val result = ImagePresetCompiler.compile("Make this photo more natural", custom(ImagePreset.RAW_PHONE), true,
            model("vendor/a"), listOf("source"), JSONObject())
        assertTrue(result.prompt.contains("retain the source composition"))
        assertFalse(result.prompt.contains("Render as an ordinary"))
    }
}
