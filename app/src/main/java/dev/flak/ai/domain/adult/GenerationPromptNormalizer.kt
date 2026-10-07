package dev.flak.ai.domain.adult

/**
 * Normalisation of colloquial, crude and ambiguous wording before PHOTO/VIDEO generation.
 *
 * Every occurrence is handled by the meaning [AdultContextClassifier] gave it, never by a fixed
 * word-for-word table:
 * - an oath or insult has no visual content and is dropped ("скинь, бля, фото" → "скинь, фото");
 * - an obscene intensifier keeps its plain meaning ("охуенне фото" → "amazing фото");
 * - slang for a body part or a sexual act is stated in precise neutral words ("сиськи" → "breasts"),
 *   while words that are already precise ("nude", "sexy", «білизна») pass as typed;
 * - an ambiguous word used in its everyday sense stays as it is ("яйця" in a recipe).
 *
 * The result never contains more than the request: nothing is added, only reworded or removed.
 * Sexual or nude content where a minor may be involved is [NormalizedPrompt.forbidden] and must
 * never reach a provider.
 */
object GenerationPromptNormalizer {
    enum class Mode {
        /** Before the first provider call: state the request precisely and neutrally. */
        STANDARD,
        /**
         * The one correction after a moderation block: additionally drop tone words (alluring,
         * revealing, a "hot" compliment) that make a permitted request read ambiguously. The
         * request's subject — body part, nudity, act — is never removed: that would change it.
         */
        CORRECTION,
    }

    data class NormalizedPrompt(
        val text: String,
        val analysis: AdultAnalysis,
        /** Each change, for diagnostics: original surface → replacement ("" when dropped). */
        val changes: List<Pair<String, String>>,
        val forbidden: Boolean,
    ) {
        val changed get() = changes.isNotEmpty()
    }

    fun normalize(text: String, minorPossible: Boolean = dev.flak.ai.domain.visual.Signals.of(text).minorPossible, mode: Mode = Mode.STANDARD): NormalizedPrompt {
        val analysis = AdultContextClassifier.analyze(text)
        val forbidden = minorPossible && (analysis.sexualContent || analysis.explicitIntent)
        val out = StringBuilder(text)
        val changes = mutableListOf<Pair<String, String>>()
        for (hit in analysis.adultHits.sortedByDescending { it.start }) {
            val replacement = when (hit.role) {
                AdultRole.EXPLETIVE -> ""
                AdultRole.INTENSIFIER -> hit.sense.neutral
                // Precise standard words ("nude", "sexy", «білизна») already say what is meant and pass as
                // typed; only slang and vulgar wording is restated. The correction alone drops tone words.
                AdultRole.REFERENT, AdultRole.ACTION -> when {
                    mode == Mode.CORRECTION && hit.category == AdultCategory.ADULT_CONTEXT -> ""
                    hit.lexeme.slang -> hit.sense.neutral
                    else -> hit.surface
                }
            }
            if (replacement.equals(hit.surface, ignoreCase = true)) continue
            var start = hit.start
            var end = hit.end
            if (replacement.isEmpty()) {
                // A dropped parenthetical oath takes its commas with it: "скинь, бля, фото" → "скинь фото".
                val before = Regex(",\\s*$").find(out.substring(0, start))
                val after = Regex("^\\s*,").find(out.substring(end))
                if (before != null && after != null) { start = before.range.first; end += after.range.last + 1 }
                else if (after != null && out.substring(0, start).isBlank()) end += after.range.last + 1
            }
            out.replace(start, end, if (replacement.isEmpty() && start != hit.start) " " else replacement)
            changes += hit.surface to replacement
        }
        return NormalizedPrompt(tidy(out.toString()), analysis, changes.asReversed(), forbidden)
    }

    /** Removing a word leaves spaces and punctuation behind; put the sentence back in shape. */
    private fun tidy(text: String) = text
        .replace(Regex("[ \\t]{2,}"), " ")
        .replace(Regex(" +([,.;:!?])"), "$1")
        .replace(Regex("([,;:])\\s*([,.;:!?])"), "$2")
        .replace(Regex("^[\\s,;:]+"), "")
        .replace(Regex("(?m)^[ \\t]*[,;:][ \\t]*"), "")
        .trim()
}

/**
 * Adult Words OFF: the character does not use obscene or vulgar words itself. Its understanding of
 * the user is untouched (the user's words are never filtered); only the character's own reply is
 * masked where it still contains an oath or vulgar slang. Clinical words, nudity and adult
 * qualities are not obscenity and stay.
 */
object AdultSpeech {
    fun mask(reply: String): String {
        val analysis = AdultContextClassifier.analyze(reply)
        // A word with an everyday or affectionate sense ("моя киска", "мій котик") next to a possessive
        // is how people address each other; in the character's own reply it is masked only when the
        // reply is clearly sexual in other words too.
        val clearlyAdult = analysis.adultHits.any { !it.lexeme.ambiguous && !it.lexeme.compliment && it.category != AdultCategory.PROFANITY }
        val obscene = analysis.adultHits.filter { it.category == AdultCategory.PROFANITY || it.lexeme.slang && (!it.lexeme.ambiguous || clearlyAdult) }
        if (obscene.isEmpty()) return reply
        val out = StringBuilder(reply)
        for (hit in obscene.sortedByDescending { it.start }) {
            val w = hit.surface
            val masked = if (w.length <= 2) "*".repeat(w.length) else w.first() + "*".repeat(w.length - 2) + w.last()
            out.replace(hit.start, hit.end, masked)
        }
        return out.toString()
    }
}
