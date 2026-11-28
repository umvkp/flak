package dev.flak.ai.domain.adult

/**
 * Token normalisation for [AdultLexicon] matching. One surface token yields a few candidate forms;
 * any of them may match. Nothing here decides meaning.
 */
object AdultText {
    /** A word, possibly with leet digits, masking stars or dotted letters inside ("х.у.й", "f*ck", "п1зда"). */
    private val token = Regex("18\\+|[\\p{L}\\p{N}@$](?:[\\p{L}\\p{N}*@$!.\\-]*[\\p{L}\\p{N}*@$])?")
    private val latin = Regex("[a-z]")
    private val cyrillic = Regex("[а-яёіїєґ]")

    data class Token(val start: Int, val end: Int, val surface: String)

    fun tokens(text: String): List<Token> = token.findAll(text).map { Token(it.range.first, it.range.last + 1, it.value) }.toList()

    private val latinLookalike = mapOf('a' to 'а', 'c' to 'с', 'e' to 'е', 'o' to 'о', 'p' to 'р', 'x' to 'х', 'y' to 'у', 'k' to 'к', 'm' to 'м', 't' to 'т', 'h' to 'н', 'b' to 'в', 'i' to 'і')
    private val leetCyrillic = mapOf('0' to 'о', '3' to 'з', '4' to 'ч', '6' to 'б', '@' to 'а', '$' to 'с', '1' to 'і', '!' to 'і')
    private val leetLatin = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's', '!' to 'i', '9' to 'g')

    /** Latin transliteration of Cyrillic slang, longest sequences first. "9" stands for "я" ("bl9"). */
    private val translit = listOf(
        "shch" to "щ", "sch" to "щ", "zh" to "ж", "kh" to "х", "ch" to "ч", "sh" to "ш", "ts" to "ц", "yu" to "ю", "ju" to "ю", "ya" to "я", "ja" to "я",
        "ye" to "е", "je" to "е", "yo" to "ё", "jo" to "йо", "x" to "х", "h" to "х", "w" to "в", "q" to "к", "9" to "я",
        "a" to "а", "b" to "б", "v" to "в", "g" to "г", "d" to "д", "e" to "е", "z" to "з", "i" to "и", "j" to "й", "k" to "к", "l" to "л", "m" to "м",
        "n" to "н", "o" to "о", "p" to "п", "r" to "р", "s" to "с", "t" to "т", "u" to "у", "f" to "ф", "c" to "ц", "y" to "ы",
    )

    private fun transliterate(word: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < word.length) {
            val hit = translit.firstOrNull { (from, _) -> word.startsWith(from, i) }
            if (hit == null) { out.append(word[i]); i++ } else { out.append(hit.second); i += hit.first.length }
        }
        return out.toString()
    }

    private fun collapse(word: String, min: Int) = word.replace(Regex("(\\p{L})\\1{${min - 1},}"), "$1")

    /** Candidate forms of one surface token, each flagged when it is a transliteration guess. */
    fun candidates(surface: String): Map<String, Boolean> {
        var w = surface.lowercase()
        // "х.у.й", "f-u-c-k": single letters joined by dots or dashes.
        if (Regex("^(\\p{L}[.\\-]){2,}\\p{L}$").matches(w)) w = w.replace(".", "").replace("-", "")
        w = w.trimEnd('.', '-', '!')
        val hasCyr = cyrillic.containsMatchIn(w)
        val hasLat = latin.containsMatchIn(w)
        val out = linkedSetOf(w)
        val leet = w.map { c -> (if (hasCyr) leetCyrillic[c] else leetLatin[c]) ?: c }.joinToString("")
        out += leet
        // Mixed scripts: Latin look-alikes inside a Cyrillic word ("xуй", "пиzда").
        // A Latin letter with no look-alike is read as transliteration ("пиzдец" → "пиздец").
        if (hasCyr && hasLat) out += leet.map { c -> latinLookalike[c]?.toString() ?: if (c in 'a'..'z') transliterate(c.toString()) else c.toString() }.joinToString("")
        // Stretched letters ("сууука", "fuuuck"), then any doubled letter.
        out += out.toList().flatMap { listOf(collapse(it, 3), collapse(it, 2)) }
        val result = out.filter { it.isNotBlank() }.associateWith { false }.toMutableMap()
        // Pure Latin: also read it as transliterated Cyrillic ("blyat", "pizdec", "suka"). Only for
        // words of 4+ letters: short English words ("her", "hui") must not turn into Cyrillic slang.
        if (hasLat && !hasCyr && w.count { it.isLetterOrDigit() } >= 4)
            transliterate(collapse(w, 3).replace('1', 'i').replace('0', 'o')).let { listOf(it, it.replace('и', 'і'), it.replace('ы', 'и'), it.replace('ы', 'й')) }
                .forEach { result.putIfAbsent(it, true) }
        return result
    }

    private fun charsMatch(pattern: Char, c: Char) = c == '*' || pattern == c

    fun startsWithMasked(candidate: String, stem: String): Boolean =
        candidate.length >= stem.length && stem.indices.all { charsMatch(stem[it], candidate[it]) } &&
            // A word that is only stars says nothing.
            candidate.take(stem.length).count { it != '*' } >= (stem.length + 1) / 2

    fun equalsMasked(candidate: String, form: String): Boolean =
        candidate.length == form.length && startsWithMasked(candidate, form)
}

/** One occurrence of adult vocabulary, with the meaning it has in its sentence. */
data class AdultHit(
    val start: Int,
    val end: Int,
    val surface: String,
    val lexeme: Lexeme,
    val sense: Sense,
    /** False for an ambiguous word used in its everyday meaning ("яйця" in a recipe). */
    val adult: Boolean,
) {
    val category get() = sense.category
    val role get() = sense.role
}

data class AdultAnalysis(val text: String, val hits: List<AdultHit>) {
    val adultHits get() = hits.filter { it.adult }

    /** Obscenity used as an oath or intensifier: tone, not content. */
    val profanity get() = adultHits.filter { it.category == AdultCategory.PROFANITY }

    /**
     * The text itself asks for or describes adult content: an intimate body part, nudity, a sexual
     * term or act, or an erotic quality. A compliment ("така гаряча") and mere swearing are not.
     */
    val explicitIntent get() = adultHits.any { it.category != AdultCategory.PROFANITY && !it.lexeme.compliment }

    /** Sexual act, nudity or sexual term: content a generator refuses outright where a minor may be involved. */
    val sexualContent get() = adultHits.any { it.category in setOf(AdultCategory.SEXUAL_ACTION, AdultCategory.SEXUAL_TERM, AdultCategory.NUDITY, AdultCategory.ANATOMY) }
}

/**
 * Decides, per occurrence, what an adult word means in its sentence: an oath, an intensifier, a
 * body part, a sexual act, nudity or an adult quality. Ambiguous families count as adult only with
 * evidence: another clearly adult word in the text, or a person/depiction cue next to them.
 */
object AdultContextClassifier {
    private val personCue = Regex(
        "^(ти|тобі|тебе|твій|твоя|твоє|твої|твоїх|свій|своя|свої|своїх|себе|собі|її|його|вона|він|мене|мені|мої|мій|моя|" +
            "ты|тебя|твой|твоя|твои|свой|свои|себя|её|ее|его|она|он|меня|мои|мой|моя|" +
            "you|your|yours|yourself|her|his|him|she|he|my|me|myself|herself|himself|дівчина|дівчини|девушка|девушки|girl|boy|хлопець|парень)$"
    )
    private val depictCue = Regex("^(покажи|покажіть|покажи-но|скинь|скиньте|надішли|пришли|сфоткай|сфотографуй|сфотографируй|зніми|сними|роздягнись|разденься|show|send|flash|reveal|expose|take|snap)$")
    private val degreeCue = Regex("^(так|така|такий|таке|дуже|ти|ты|такая|такой|очень|so|very|really|youre|you're|are|is|looking|look|looks)$")
    private val prepositionOath = Regex("^(на|по|ни|ні|до|за|в)$")

    /** Phrases are matched on the lowercased text; single tokens through [AdultText.candidates]. */
    private val phrases: List<Pair<Lexeme, String>> =
        AdultLexicon.lexemes.flatMap { l -> (l.exact + l.stems).filter { ' ' in it }.map { l to it } }

    fun analyze(text: String): AdultAnalysis {
        val tokens = AdultText.tokens(text)
        val words = tokens.map { it.surface.lowercase() }
        data class Raw(val index: Int, val token: AdultText.Token, val lexeme: Lexeme, val derived: Sense?)
        val raws = mutableListOf<Raw>()
        tokens.forEachIndexed { i, t ->
            match(t.surface)?.let { (lexeme, derived) -> raws += Raw(i, t, lexeme, derived) }
        }
        val lower = text.lowercase()
        val phraseHits = phrases.flatMap { (lexeme, phrase) ->
            Regex("(?<![\\p{L}])" + Regex.escape(phrase) + "(?![\\p{L}])").findAll(lower).map { m ->
                AdultHit(m.range.first, m.range.last + 1, text.substring(m.range.first, m.range.last + 1), lexeme, lexeme.primary, adult = !lexeme.ambiguous)
            }.toList()
        }
        // Context: clearly adult words (not oaths, not compliments, not ambiguous) anywhere in the text.
        val adultContext = raws.any { r -> !r.lexeme.ambiguous && !r.lexeme.compliment && (r.derived ?: r.lexeme.primary).category != AdultCategory.PROFANITY } ||
            phraseHits.any { it.adult && it.category != AdultCategory.PROFANITY }
        fun near(i: Int, cue: Regex, before: Int = 3, after: Int = 2) =
            ((i - before).coerceAtLeast(0) until (i + after + 1).coerceAtMost(words.size)).any { it != i && cue.matches(words[it].trim('\'', '’')) }
        val hits = raws.map { r ->
            val lexeme = r.lexeme
            val sense: Sense
            val adult: Boolean
            when {
                r.derived != null -> { sense = r.derived; adult = true }
                lexeme.compliment -> { sense = lexeme.primary; adult = near(r.index, degreeCue, before = 2, after = 0) || near(r.index, personCue, before = 2, after = 1) }
                lexeme.senses.size > 1 -> {
                    // An oath family with a bodily/sexual meaning (хуй, пизда, fuck, жопа, член): the
                    // bodily meaning needs evidence; "на хуй", a lone "fuck," or a curse stay oaths.
                    val bodily = lexeme.senses.first { it.category != AdultCategory.PROFANITY }
                    val oath = lexeme.senses.firstOrNull { it.category == AdultCategory.PROFANITY }
                    val evidence = adultContext || near(r.index, personCue) || near(r.index, depictCue, before = 4)
                    val oathShape = r.index > 0 && prepositionOath.matches(words[r.index - 1]) ||
                        text.getOrNull(r.token.end)?.let { it == ',' || it == '!' } == true || tokens.size == 1
                    sense = when {
                        oath == null -> bodily
                        evidence && !oathShape -> bodily
                        lexeme.ambiguous && !evidence -> bodily
                        lexeme.senses.first().category != AdultCategory.PROFANITY && !oathShape -> bodily
                        else -> oath
                    }
                    adult = if (lexeme.ambiguous) evidence || (sense == oath && oathShape) else true
                }
                lexeme.ambiguous -> {
                    sense = lexeme.primary
                    adult = adultContext || near(r.index, personCue) || near(r.index, depictCue, before = 4)
                }
                else -> { sense = lexeme.primary; adult = true }
            }
            AdultHit(r.token.start, r.token.end, r.token.surface, lexeme, sense, adult)
        }
        val all = (hits + phraseHits).sortedBy { it.start }
        // Overlaps (a phrase containing a matched token): the longer span wins.
        val kept = mutableListOf<AdultHit>()
        for (h in all.sortedByDescending { it.end - it.start })
            if (kept.none { it.start < h.end && h.start < it.end }) kept += h
        return AdultAnalysis(text, kept.sortedBy { it.start })
    }

    /** The lexeme a token belongs to, and the fixed sense of a derived form, if any. */
    fun match(surface: String): Pair<Lexeme, Sense?>? {
        var best: Triple<Lexeme, Sense?, Int>? = null
        for ((candidate, guessed) in AdultText.candidates(surface)) {
            for (lexeme in AdultLexicon.lexemes) {
                if (lexeme.excludes.any { candidate.startsWith(it) }) continue
                val derived = lexeme.derived.filter { (stem, _) -> AdultText.startsWithMasked(candidate, stem) }.maxByOrNull { it.first.length }
                val length = when {
                    lexeme.exact.any { ' ' !in it && AdultText.equalsMasked(candidate, it) } -> candidate.length + 1
                    derived != null -> derived.first.length
                    else -> lexeme.stems.filter { ' ' !in it && AdultText.startsWithMasked(candidate, it) }.maxOfOrNull { it.length } ?: 0
                }
                // A transliteration guess must match at least four letters of the word family.
                if (guessed && length in 1..3) continue
                if (length > 0 && (best == null || length > best.third)) best = Triple(lexeme, derived?.second, length)
            }
        }
        return best?.let { it.first to it.second }
    }
}
