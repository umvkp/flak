package dev.flak.ai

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
        assertThrows(ReferenceNotSupported::class.java) {
            ImagePresetCompiler.compile("portrait", custom(ImagePreset.PRESERVE_FRAME), false, model("a"), listOf("source"), JSONObject())
        }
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

    @Test fun editWithPhotoPresetKeepsSourceComposition() {
        val result = ImagePresetCompiler.compile("Make this photo more natural", custom(ImagePreset.RAW_PHONE), true,
            model("vendor/a"), listOf("source"), JSONObject())
        assertTrue(result.prompt.contains("retain the source composition"))
        assertFalse(result.prompt.contains("Render as an ordinary"))
    }
}
