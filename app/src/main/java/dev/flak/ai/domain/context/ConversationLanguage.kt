package dev.flak.ai.domain.context

import dev.flak.ai.data.Character
import dev.flak.ai.domain.character.CharacterProfile

/**
 * The language the user is actually writing in, read from their own recent turns, paired with any
 * explicit language configured for a character.
 *
 * The interface, the dialogue and the stored context are separate: the reply follows the
 * character's explicit language or active dialogue, and the interface language is only the fallback.
 */
object ConversationLanguage {
    private val ukrainian = Regex("[іїєґІЇЄҐ]")
    private val russian = Regex("[ыэъёЫЭЪЁ]")
    private val cyrillic = Regex("\\p{IsCyrillic}")
    private val latin = Regex("\\p{IsLatin}")
    private val shortLatinAck = Regex("(?iu)^[\\s\\p{Punct}]*(ok|okay|k|kk|yes|no|ya|yo|hi|hey|lol|lmao|haha|hehe|omg|wtf|brb|thx|ty|pls|gn|gm|wow|nice|cool|good|go|stop|plus|\\+)[\\s\\p{Punct}]*$")
    private val ukLexemes = Regex("(?iu)(?<![\\p{L}])(що|щоб|щось|якщо|але|мене|тебе|мені|тобі|ти|говориш|любиш|хочеш|робиш|пишеш|кажеш|можеш|будеш|вже|ще|трохи|кава|кави|каву|його|привіт|зараз|можна|будь\\s+ласка|дуже|цього|чого|чому|також|завжди|ніколи|бо|чи|навіть|тут|тому|як|справи|дякую|найкраща|розкаж\\p{L}*|поясн\\p{L}*|допомож\\p{L}*|порад\\p{L}*)(?![\\p{L}])")
    private val ruLexemes = Regex("(?iu)(?<![\\p{L}])(что|чтобы|что-то|если|но|меня|тебя|мне|тебе|ты|говоришь|любишь|хочешь|делаешь|пишешь|можешь|будешь|его|привет|сейчас|можно|пожалуйста|очень|хорошо|ладно|теперь|конечно|всегда|никогда|даже|потому|как|дела|спасибо|расскаж\\p{L}*|объясн\\p{L}*|помог\\p{L}*|посовет\\p{L}*)(?![\\p{L}])")

    /** Normalizes UI language codes (`"uk"`, `"ru"`, `"en"`, ...) and native names to canonical English names. */
    fun normalizeLanguage(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return when (trimmed.lowercase()) {
            "uk", "ua", "ukrainian", "українська", "украинский" -> "Ukrainian"
            "ru", "russian", "русский", "російська" -> "Russian"
            "en", "english", "англійська", "английский" -> "English"
            "pl", "polish", "польська", "польский", "polski" -> "Polish"
            "de", "german", "німецька", "немецкий", "deutsch" -> "German"
            "fr", "french", "французька", "французский", "français", "francais" -> "French"
            "es", "spanish", "іспанська", "испанский", "español", "espanol" -> "Spanish"
            "it", "italian", "італійська", "итальянский", "italiano" -> "Italian"
            "pt", "portuguese", "португальська", "португальский", "português", "portugues" -> "Portuguese"
            else -> trimmed
        }
    }

    /** How many of the latest user turns [detect] reads. */
    const val TURNS_READ = 3

    private fun detectCyrillicTurn(text: String): String? {
        val ukCount = ukrainian.findAll(text).count()
        val ruCount = russian.findAll(text).count()
        if (ukCount > 0 && ruCount == 0) return "Ukrainian"
        if (ruCount > 0 && ukCount == 0) return "Russian"
        if (ukCount > 0 && ruCount > 0) {
            return if (ukCount >= ruCount) "Ukrainian" else "Russian"
        }
        val ukScore = ukLexemes.findAll(text).count()
        val ruScore = ruLexemes.findAll(text).count()
        return when {
            ukScore > ruScore && ukScore > 0 -> "Ukrainian"
            ruScore > ukScore && ruScore > 0 -> "Russian"
            else -> null
        }
    }

    /** "Ukrainian", "Russian" or null when the user's recent turns do not name one. Newest turn first. */
    fun detect(userTurnsNewestFirst: List<String>): String? {
        for (text in userTurnsNewestFirst.take(TURNS_READ)) {
            detectCyrillicTurn(text)?.let { return it }
            val cyrillicLetters = cyrillic.findAll(text).count()
            val latinLetters = latin.findAll(text).count()
            // Mostly Latin: end the search as non-Cyrillic, unless it is only a tiny chat ack ("ok", "lol") in an ongoing dialogue.
            if (latinLetters > cyrillicLetters && !shortLatinAck.matches(text)) return null
            // A Cyrillic turn without distinctive letters or lexemes, or no letters at all, looks one turn back.
        }
        return null
    }

    /** True when [text] is written predominantly in Latin letters (beyond short acks like "ok"). */
    fun isLatinTurn(text: String): Boolean {
        val c = cyrillic.findAll(text).count()
        val l = latin.findAll(text).count()
        return l > c && l >= 4 && !shortLatinAck.matches(text)
    }

    /** Detects a character's language from an explicit setting or full compiled persona texts. */
    fun characterLanguage(character: Character, profile: CharacterProfile, compiledSections: List<String> = emptyList()): String? {
        normalizeLanguage(profile.responseLanguage).takeIf { it.isNotBlank() }?.let { return it }
        val sources = (compiledSections + listOf(
            character.instructions,
            character.description,
            character.canon,
            profile.identity,
            profile.personality,
            profile.communicationStyle,
            profile.dialogueExamples,
            profile.values,
        )).filter { it.isNotBlank() }
        if (sources.isEmpty()) return null
        val joined = sources.joinToString("\n")
        detect(listOf(joined))?.let { return it }
        val ukScore = ukLexemes.findAll(joined).count()
        val ruScore = ruLexemes.findAll(joined).count()
        return when {
            ukScore > ruScore && ukScore > 0 -> "Ukrainian"
            ruScore > ukScore && ruScore > 0 -> "Russian"
            else -> null
        }
    }

    /**
     * The language section. When [pinnedLanguage] is explicitly configured on the character profile,
     * enforce it strictly regardless of the UI locale; otherwise preserve the tested dynamic rule
     * keeping the section compact (< 330 chars) with anti-calque & native speech naturalness.
     */
    fun instruction(detected: String?, configured: String, character: Boolean, pinnedLanguage: String? = null): String {
        val pinned = pinnedLanguage?.let(::normalizeLanguage)?.takeIf { it.isNotBlank() }
        if (pinned != null) {
            return buildString {
                append("Reply strictly in ").append(pinned).append(", regardless of the app interface language. ")
                append("Write natively like a living person in everyday talk: natural idioms, grammar, case/gender agreement, and accurate actor roles; ")
                append("no calques, surzhyk, translationese, or unprompted language switches.")
                if (character) append(" Keep the character's saved voice and style.")
            }
        }
        return buildString {
            append("Reply in the language of the user's latest message")
            if (detected != null) append(" (").append(detected).append(')')
            append("; if it shows none, keep the conversation's language, or else use ").append(configured).append(". ")
            append(if (character) "A language the character's saved instructions set, or one the user asks for, comes first. "
                else "A language the owner instructions set, or one the user asks for, comes first. ")
            append("Write it natively, not as a translation. No calques.")
            if (character) append(" Keep the character's saved voice and style.")
        }
    }
}
