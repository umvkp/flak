package dev.flak.ai.domain.visual

/**
 * IMG-105 (the user, 2026-11-10: «промти в генератор мають іти тільки англійською»): every line an image generator receives is English.
 * One owner of that for her photo: her name goes in Latin letters, the user's words go as the brief's faithful English rendering of
 * them ([PhotoCast.requestEnglish]) or, with no brief, one call that only translates them ([of]). Backup 2026-11-10 17:00–17:37: every
 * prompt said «Subject: Персонаж 4», «1: Персонаж 4's face», «Only Персонаж 4 is in the photo».
 *
 * A translation is no rewording: every word about the photo, nothing softened, added or left out (docs/CONTENT_POLICY.md).
 */
object GeneratorEnglish {
    private val known = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun cyrillic(text: String): Boolean = text.any { java.lang.Character.UnicodeScript.of(it.code) == java.lang.Character.UnicodeScript.CYRILLIC }

    /** Ukrainian and Russian letters in Latin, by the Ukrainian national table (2010), Russian letters by their sound. */
    private val TABLE = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "h", 'ґ' to "g", 'д' to "d", 'е' to "e", 'є' to "ie", 'ж' to "zh", 'з' to "z",
        'и' to "y", 'і' to "i", 'ї' to "i", 'й' to "i", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
        'ь' to "", 'ю' to "iu", 'я' to "ia", '\'' to "", '’' to "", 'ʼ' to "",
        'ё' to "io", 'ы' to "y", 'э' to "e", 'ъ' to "",
    )
    /** At a word's start these letters read as in the national table: Yevhen, Yaroslav, Yizhak, Yosyp. */
    private val INITIAL = mapOf('є' to "ye", 'ю' to "yu", 'я' to "ya", 'ї' to "yi", 'й' to "y", 'ё' to "yo")

    fun latin(text: String): String {
        if (!cyrillic(text)) return text
        val out = StringBuilder()
        text.forEachIndexed { i, ch ->
            val lower = ch.lowercaseChar()
            val atStart = i == 0 || !text[i - 1].isLetter()
            val mapped = (if (atStart) INITIAL[lower] else null) ?: TABLE[lower]
            if (mapped == null) out.append(ch)
            else if (ch.isUpperCase() && mapped.isNotEmpty()) out.append(mapped.replaceFirstChar { it.uppercaseChar() }) else out.append(mapped)
        }
        return out.toString()
    }

    /**
     * Her name, and the forms the brief writes of it («Мирослава's», «Мирославу»), in Latin letters wherever a generator prompt has them.
     * The whole name first, then each word of a two-word name on its own; a form is the word's stem with a case ending of up to four
     * letters, the stem's last consonant free to change («Ольга» — «Ользі», the verify of 8.4.9).
     */
    fun names(prompt: String, name: String): String {
        val trimmed = name.trim()
        if (!cyrillic(trimmed)) return prompt
        var out = Regex("(?<![\\p{L}])" + Regex.escape(trimmed) + "(?![\\p{L}])").replace(prompt) { latin(trimmed) }
        trimmed.split(Regex("\\s+")).filter { cyrillic(it) && it.length >= 3 }.sortedByDescending { it.length }.forEach { word ->
            val stem = if (word.length > 3 && word.last().lowercaseChar() in "аяоеийіуюь") word.dropLast(1) else word
            val root = if (stem.length >= 4) stem.dropLast(1) else stem
            val form = Regex("(?<![\\p{L}])" + Regex.escape(root) + "\\p{IsCyrillic}{0,${4 + stem.length - root.length}}(?![\\p{L}])")
            out = form.replace(out) { latin(word) }
        }
        return out
    }

    fun prompt(words: String): String =
        "CHARACTER_REQUEST_IN_ENGLISH\nTranslate this message to an image generator into English: every word about the photo as the user wrote it — " +
            "what is shown, how much of her, the view, the place, the light — nothing softened, added or left out, no explanation. Answer with the English text only.\n\n$words"

    /** The English of the user's words for the generator: as written when they are English, else the translation (kept for the process). */
    suspend fun of(words: String, translate: suspend () -> String?): String? {
        val trimmed = words.trim()
        if (trimmed.isBlank() || !cyrillic(trimmed)) return trimmed
        known[trimmed]?.let { return it }
        // A translator that declines («I'm sorry, I can't help with that») gave no English of the words: never the request (the verify of
        // 8.4.9's first build), never kept.
        val english = translate()?.trim()?.trim('"', '«', '»')?.takeIf { it.isNotBlank() && !cyrillic(it) && !dev.flak.ai.domain.HelperRefusal.matches(it) } ?: return null
        known[trimmed] = english.take(600)
        return english.take(600)
    }

    internal fun forget() = known.clear()
}
