package dev.flak.ai

import dev.flak.ai.domain.ModelInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImageGeneratorEvalHarnessTest {
    private fun modelInfo(id: String) = ModelInfo.parse(
        JSONObject().put("id", id).put("name", id).put("_api", "images"),
        imageHint = true,
    )

    @Test
    fun allGeneratorsAndScenesProduceDistinctPromptsWithShorterPhoneNatural() {
        val gens = ImageGeneratorEvalPrompts.defaultGenerators()
        assertEquals(4, gens.size)
        assertTrue(gens.none { it.id == "qwen/qwen-image-3-pro" })
        assertEquals(3, ImageGeneratorEvalPrompts.SCENES.size)
        assertTrue(gens.any { it.id == "bytedance-seed/seedream-5-5" })

        for (gen in gens) {
            val info = modelInfo(gen.id)
            for (scene in ImageGeneratorEvalPrompts.SCENES) {
                val flak = ImageGeneratorEvalPrompts.buildPrompt(gen.id, scene, EvalPromptStyle.CURRENT_FLAK, info)
                val phone = ImageGeneratorEvalPrompts.buildPrompt(gen.id, scene, EvalPromptStyle.PHONE_NATURAL, info)
                assertTrue("${gen.id}/${scene.id}: current_flak blank", flak.isNotBlank())
                assertTrue("${gen.id}/${scene.id}: phone_natural blank", phone.isNotBlank())
                assertTrue(
                    "${gen.id}/${scene.id}: expected phone_natural (${phone.length}) shorter than current_flak (${flak.length})",
                    phone.length < flak.length,
                )
            }
        }
    }

    @Test
    fun fluxPhoneNaturalPromptsContainZeroNegations() {
        val negRx = Regex("(?i)\\b(no|not|never|without)\\b|Do not show")
        val fluxInfo = modelInfo("black-forest-labs/flux-3-image")
        for (scene in ImageGeneratorEvalPrompts.SCENES) {
            val prompt = ImageGeneratorEvalPrompts.buildPrompt(
                "black-forest-labs/flux-3-image",
                scene,
                EvalPromptStyle.PHONE_NATURAL,
                fluxInfo,
            )
            val m = negRx.find(prompt)
            assertNull("FLUX prompt must be positive-only (found '${m?.value}') in ${scene.id}: $prompt", m)
        }
    }

    @Test
    fun gptImage2PhoneNaturalPromptsUseFiveSectionTemplate() {
        val gptInfo = modelInfo("openai/gpt-image-2")
        for (scene in ImageGeneratorEvalPrompts.SCENES) {
            val prompt = ImageGeneratorEvalPrompts.buildPrompt(
                "openai/gpt-image-2",
                scene,
                EvalPromptStyle.PHONE_NATURAL,
                gptInfo,
            )
            listOf("Image 1:", "Scene:", "Subject:", "Important details:", "Use case:", "Constraints:").forEach { section ->
                assertTrue("Missing '$section' in GPT Image 2 prompt for ${scene.id}", prompt.contains(section))
            }
        }
    }

    @Test
    fun budgetGuardStopsBeforeExceedingFourDollarLimit() {
        val guard = EvalBudgetGuard(4.0)
        assertTrue(guard.canAfford(0.02))
        guard.record(3.95)
        assertEquals(0.05, guard.remainingUsd, 1e-6)
        assertFalse("Must block $0.10 step when only $0.05 left", guard.canAfford(0.10))
        assertTrue("Must allow $0.04 step within $4.00 cap", guard.canAfford(0.04))
    }
}
