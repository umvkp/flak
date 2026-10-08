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

    fun normalize(text: String, minorPossible: Boolean = dev.flak.ai.domain.visual.Signals.of(text).minorPossible): NormalizedPrompt {
        val analysis = AdultContextClassifier.analyze(text)
        return NormalizedPrompt(text, analysis, minorPossible && (analysis.sexualContent || analysis.explicitIntent))
    }
}
