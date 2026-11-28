package dev.flak.ai.domain.photo

import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.network.VeniceImages

/**
 * Model-aware adaptation helpers coordinating prompt budgeting, negation-blind model guards
 * (e.g. FLUX / underscore variants), and transport classification.
 */
object PhotoGeneratorAdapter {
    fun readsNoNegation(info: ModelInfo): Boolean =
        info.id.startsWith("black-forest-labs/", ignoreCase = true) ||
            info.id.startsWith("flux-", ignoreCase = true) ||
            info.id.startsWith("flux_", ignoreCase = true) ||
            info.id.equals("flux", ignoreCase = true)

    fun shouldSendNegativePrompt(info: ModelInfo): Boolean =
        info.param("negative_prompt") != null && !readsNoNegation(info)

    fun shouldKeepRealismOn(info: ModelInfo): Boolean {
        val tail = info.id.substringAfterLast('/').lowercase()
        return tail == "qwen-edit-uncensored" || tail == "firered-image-edit" || ImagePromptBudget.limit(info) != null
    }

    fun transportLabel(referencesEmpty: Boolean, isChatApi: Boolean, baseUrl: String): String = when {
        referencesEmpty -> "none"
        isChatApi -> "image_url"
        VeniceImages.isVenice(baseUrl) -> "venice_multi_edit"
        baseUrl.contains("openrouter.ai") -> "input_references"
        else -> "multipart"
    }
}
