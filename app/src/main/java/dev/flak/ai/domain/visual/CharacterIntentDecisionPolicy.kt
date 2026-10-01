package dev.flak.ai.domain.visual

/**
 * Keeps ordinary Character prose off the paid image-action classifier. A contextual media turn,
 * short acceptance, pending operation or explicit physical-world update still gets the semantic
 * decision. This is a performance gate, never permission to execute an image action.
 */
object CharacterIntentDecisionPolicy {
    private val greeting = Regex("(?iu)^\\s*(привіт|вітаю|добр(ий|ого|а|ої)|hello|hi|hey)(?=$|[^\\p{L}])")
    private val contextualCue = Regex("(?iu)(?<![\\p{L}])(ще|давай|скинь|скидай|покажи|зроби|спробуй|тепер|інший|інше|такий|таку|same|again|another|show|send|make|try)(?![\\p{L}])")
    private val worldCue = Regex("(?iu)(?<![\\p{L}])(біля|поряд|вдома|додому|зараз я в|зараз я у|я в|я у|ми в|ми у|ти в|ти у|at home|inside|outside|near|we are in|i am in)(?![\\p{L}])")

    fun needsModel(base: RoutedIntent, context: RouterContext, text: String, pendingClarification: Boolean,
        unresolvedFailedModification: Boolean): Boolean {
        if (base.intent != ImageIntent.TEXT_RESPONSE || base.reason != "no image request") return true
        if (pendingClarification || unresolvedFailedModification || context.pendingCharacterPhoto || context.pendingImageCorrection || context.attachedImages > 0) return true
        if (contextualCue.containsMatchIn(text) || worldCue.containsMatchIn(text) || TurnConstraints.from(text).hasSceneChange) return true
        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        // After an image, a short fragment can be a pose/crop/wardrobe correction even without
        // image keywords. Keep the semantic route for these ambiguous follow-ups.
        if (context.hasActiveImage && words <= 6 && text.trim().lastOrNull() !in listOf('.', '?', '!') && !greeting.containsMatchIn(text)) return true
        return words <= 3 && !greeting.containsMatchIn(text)
    }
}
