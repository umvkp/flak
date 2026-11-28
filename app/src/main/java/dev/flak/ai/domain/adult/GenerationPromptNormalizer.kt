package dev.flak.ai.domain.adult

/**
 * The guard before PHOTO/VIDEO generation. FlaK does not reword, soften or censor a request
 * (docs/CONTENT_POLICY.md): the prompt reaches the provider as typed, and the provider's own policy
 * decides. The one local refusal is child safety: sexual or nude content where a minor may be
 * involved is [NormalizedPrompt.forbidden] and never reaches a provider.
 */
object GenerationPromptNormalizer {
    data class NormalizedPrompt(
        val text: String,
        val analysis: AdultAnalysis,
        val forbidden: Boolean,
    )

    /**
     * [userWords]: the user's own words the prompt was made from. The prompt a generator gets is English (IMG-105), so the minor
     * guard reads the words as written too: «гола школярка» rendered or left out of the English must stop as before.
     */
    fun normalize(text: String, minorPossible: Boolean = dev.flak.ai.domain.visual.Signals.of(text).minorPossible, userWords: String = ""): NormalizedPrompt {
        val analysis = AdultContextClassifier.analyze(text)
        val sexual = analysis.sexualContent || analysis.explicitIntent ||
            userWords.isNotBlank() && AdultContextClassifier.analyze(userWords).let { it.sexualContent || it.explicitIntent }
        return NormalizedPrompt(text, analysis, minorPossible && sexual)
    }
}
