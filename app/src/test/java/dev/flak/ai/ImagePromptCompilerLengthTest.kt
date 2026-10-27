package dev.flak.ai

import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.ImagePromptCompiler
import dev.flak.ai.domain.visual.VisualContext
import org.junit.Assert.*
import org.junit.Test

/**
 * IMG-76 (backup 2026-10-26, main chat 20:15 and 20:20): the model's 309-character subject reached Seedream as «…skin tone
 * wit....», each line cut at 200 characters and the whole at 2 000 — a limit no generator declared. What fits a model is
 * decided once, by its own limit (ImagePromptBudget); the compiler says the description whole.
 */
class ImagePromptCompilerLengthTest {
    @Test fun theModelsDescriptionIsCompiledWhole() {
        val subject = "the exact same young woman from the attached source photo: long dark-brown wavy hair of the same length, texture and parting, brown eyes, " +
            "identical face geometry, nose, lips, jawline, skin tone with her real freckles and moles, same apparent age; standing upright, wearing the same white lace-trimmed camisole"
        val scene = "warm candid: she stands upright at the corner of a small neighbourhood cafe by a big window, soft golden late-afternoon window light falling across her face, " +
            "a few real details behind her — chipped wooden counter, coffee cup, slightly wilted plant on the sill; head-to-mid-torso portrait framing"
        val style = "photorealistic candid snapshot taken by a friend on a phone, portrait orientation, natural light only, visible pores, small imperfections and natural skin shine, " +
            "no airbrushing, no studio lighting, no glamour retouch"
        val prompt = ImagePromptCompiler.compile(VisualContext(subject = subject, environment = scene, style = style), ImageIntent.GENERATE_IMAGE, "")
        assertTrue(prompt, prompt.contains(subject))
        assertTrue(prompt, prompt.contains(scene))
        assertTrue(prompt, prompt.contains(style))
        assertFalse(prompt, prompt.contains("...."))
    }

    @Test fun aLongEditKeepsEveryLine() {
        val long = List(30) { "detail $it of the scene" }.joinToString(", ")
        val prompt = ImagePromptCompiler.compile(VisualContext(subject = long, environment = long, action = long, clothing = long, lighting = long, style = "Realistic"),
            ImageIntent.GENERATE_IMAGE, "")
        assertTrue(prompt.length > 2000)
        assertTrue(prompt, prompt.endsWith("Style: Realistic."))
    }
}
