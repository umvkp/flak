package dev.flak.ai.domain.context

/**
 * The language the user is actually writing in, read from their own recent turns.
 *
 * The reply language used to come from the app's interface language alone: on a device whose
 * interface resolves to English, a Ukrainian conversation was told to «respond in English», and a
 * model that answered in Ukrainian anyway translated in its head, with calques and broken
 * agreement (ERNIE 4.5 VL most visibly). The interface, the dialogue and the stored context are
 * separate: the reply follows the dialogue, and the interface language is only the fallback.
 *
 * Only Ukrainian and Russian are named, and only by letters that belong to one of them. A turn in
 * Latin script ends the search unnamed (English, Polish… is the model's own reading of «the
 * user's latest message»), so switching to English is never overruled by older Cyrillic turns.
 */
object ConversationLanguage {
    private val ukrainian = Regex("[іїєґІЇЄҐ]")
    private val russian = Regex("[ыэъёЫЭЪЁ]")
    private val cyrillic = Regex("\\p{IsCyrillic}")
    private val latin = Regex("\\p{IsLatin}")

    /** "Ukrainian", "Russian" or null when the user's recent turns do not name one. Newest turn first. */
    /** How many of the latest user turns [detect] reads. */
    const val TURNS_READ = 3

    fun detect(userTurnsNewestFirst: List<String>): String? {
        for (text in userTurnsNewestFirst.take(TURNS_READ)) {
            val uk = ukrainian.containsMatchIn(text)
            val ru = russian.containsMatchIn(text)
            if (uk && !ru) return "Ukrainian"
            if (ru && !uk) return "Russian"
            val cyrillicLetters = cyrillic.findAll(text).count()
            // Mostly Latin: the user writes in another language now; older Cyrillic turns do not count.
            if (latin.findAll(text).count() > cyrillicLetters) return null
            // A Cyrillic turn without distinctive letters, both kinds mixed, or no letters at all
            // (an emoji, a link) says nothing; look one turn back.
        }
        return null
    }

    /**
     * The language section, in place of the old «respond in the configured language». [configured]
     * is the app's resolved language name, used only when the dialogue shows none. A language set by
     * the owner's instructions or asked for by the user comes first.
     */
    fun instruction(detected: String?, configured: String, character: Boolean): String = buildString {
        append("Reply in the language of the user's latest message")
        if (detected != null) append(" (").append(detected).append(')')
        append("; if it shows none, keep the conversation's language, or else use ").append(configured).append(". ")
        append(if (character) "A language the character's saved instructions set, or one the user asks for, comes first. "
            else "A language the owner instructions set, or one the user asks for, comes first. ")
        append("Write it natively, not as a translation.")
        if (character) append(" Keep the character's saved voice and style.")
    }
}
