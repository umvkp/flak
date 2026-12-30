package dev.flak.ai.domain.character

/**
 * The user, 2026-12-03 (9.3.25 on the phone): «прибрати *ремарки* — тільки жива пряма мова в месенджері». A character's reply loses
 * its actions written in single asterisks («*штовхає*», «*відсуваюсь*»); bold («**так**») and the words around stay as they were.
 */
object StageDirections {
    private val ACTION = Regex("(?<![\\p{L}\\*])\\*(?!\\*)[^*\\n]{1,240}?(?<!\\*)\\*(?![\\p{L}\\*])")
    private val STANDALONE_PAREN = Regex("(?m)^[ \\t]*\\(([^()\\n]{3,320})\\)[ \\t]*$")
    private val LEADING_PAREN = Regex("(?m)^[ \\t]*\\(([^()\\n]{3,120})\\)[ \\t]+(?=\\S)")
    private val LEADING_DIALOGUE_DASH = Regex("(?m)^[ \\t]*[—–][ \\t]+(?=\\S)")
    private const val ADV = "(?:(?:тихо|ледь|повільно|обережно|ніжно|м['’]яко|легко|злегка|сором['’]язливо|грайливо|сонно|раптом|тихонько|осторожно|нежно|медленно|слегка|чуть|спершу|спочатку|потім|далі|просто|мовчки|тихесенько|мимоволі|враз|згори|ближче|сначала|потом|молча|невольно|softly|quietly|gently|slowly|slightly|shyly|playfully)\\s+)"
    private val NON_STAGE_PARTICIPLE = Regex("(?iu)(?<![\\p{L}])(?:кажучи|говорячи|відповідаючи|думаючи|знаючи|розуміючи|бачачи|боячись|сподіваючись|чекаючи|сумуючи|хвилююс[ья]|погоджуюс[ья]|сподіваюс[ья]|сумую|радію|боюс[ья]|вибачаюс[ья]|сумніваюс[ья]|говоря|отвечая|думая|волнуюсь|соглашаюсь|надеюсь|скучаю|радуюсь|боюсь|извиняюсь)(?![\\p{L}])")
    private val FIRST_PERSON_START = Regex("(?iu)^\\s*(?:я|ми|мы|i)(?![\\p{L}])")
    private val STAGE_ACTION_START = Regex(
        "(?iu)^\\s*(?:$ADV){0,2}(?:" +
            "(?:зітха|видиха|вдиха|посміха|усміха|притиска|притул|обійма|облизу|шепоч|смію|смієт|тремт|тремч|кива|відвод|закрива|прикрива|куса|прикушу|дивлю|дивит|потягу|зіва|хита|морга|підморгу|червоні|глад|торка|відсува|штовха|тулю|тулит|" +
            "підходж|підходи|кладу|кладе|сіда|встаю|встає|ляга|нахиля|відрива|відверта|поверта|підніма|підійма|беру|бере|веду|веде|цілу|диха|фирка|віддих|присіда|спира|простяга|відпуска|прибира|забира|схиля|опуска|підвод|" +
            "вздыха|выдыха|улыба|прижима|обнима|шепч|смею|смеёт|дрож|кива|куса|смотрю|потягива|красне|глад|прикаса|отодвига|толка|" +
            "подхож|сажусь|ложусь|наклоня|отрыва|поворачива|поднима|целу|дыш|фырка|отдыша)\\p{L}*|" +
            "\\p{L}+(?:ючи|учи|ачи|ячи|шись|чись|аюсь|яюсь|уюсь|юся|уся)(?![\\p{L}])|" +
            "(?:sigh|smil|whisper|laugh|exhal|inhal|blush|hugg|kiss|nodd|shiver|trembl|smirk|grin|wink|gasp|giggl|shrug|lean|stretch|yawn|glanc|bit|lick|breath|murmur|chuckl|snuggl|cuddl|approach|bend|step|walk|sit|stand|lie|lay|place|put|pull|push|reach|turn|look|watch|touch|hold|grab|drop|lift|tilt|press|rest|pant|snort)(?:s|es|ed|ing)?(?![\\p{L}])|" +
            "(?:hug|nod|smile|exhale|inhale|tremble|giggle|glance|bite|breathe|chuckle|snuggle|cuddle)(?:s)?(?![\\p{L}])" +
            ")",
    )

    private fun isStageParen(inner: String): Boolean {
        val trimmed = inner.trim()
        if (trimmed.contains(',') && !STAGE_ACTION_START.containsMatchIn(trimmed)) return false
        if (FIRST_PERSON_START.containsMatchIn(trimmed)) return false
        val match = STAGE_ACTION_START.find(trimmed) ?: return false
        return !NON_STAGE_PARTICIPLE.containsMatchIn(match.value)
    }

    /**
     * PSY-01 (audit 9.5.0): single asterisks are also Markdown's italics — a stress or a title. «Я *не* прийду» became «Я прийду»,
     * «дивилась *Один вдома* і ржала» lost the film. An action goes: one that starts with an action word, or that stands as a
     * sentence of its own («*підходить ближче*» at a line's start or after a sentence, followed by the end or a new sentence).
     * Anything else keeps its words and loses only the asterisks.
     */
    private fun isStageStar(text: String, m: MatchResult): Boolean {
        val inner = m.value.removePrefix("*").removeSuffix("*").trim()
        if (STAGE_ACTION_START.containsMatchIn(inner) && !FIRST_PERSON_START.containsMatchIn(inner.substringBefore(' '))) return true
        val before = text.substring(0, m.range.first).trimEnd(' ', '\t')
        val after = text.substring(m.range.last + 1).trimStart(' ', '\t')
        val startsSentence = before.isEmpty() || before.last() in ".!?…\n)"
        val endsSentence = after.isEmpty() || after.first() == '\n' || after.first() in ".!?…" && (after.length == 1 || after[1].isWhitespace()) ||
            after.first().isUpperCase()
        return startsSentence && endsSentence && inner.split(Regex("\\s+")).size >= 2
    }

    private val ACTIONS_IN_STYLE = Regex("(?iu)(?<![\\p{L}])(?:ремарк\\p{L}*|дії\\s+в\\s+зірочках|опис\\p{L}*\\s+ді\\p{L}*|оповід\\p{L}*|від\\s+третьої\\s+особи|ремарк|действи\\p{L}*\\s+в\\s+звёздочках|описани\\p{L}*\\s+действ\\p{L}*|roleplay\\s+actions|actions\\s+in\\s+asterisks|narrat\\p{L}*|third[\\s-]person|describ\\p{L}*\\s+actions|\\*[^*]{2,40}\\*)")

    /** PSY-11: the character's saved style or instructions ask for actions or narration: then they stay in the reply. */
    fun styleWritesActions(c: dev.flak.ai.data.Character): Boolean {
        val profile = CharacterProfile.parse(c.profile)
        // «без ремарок», «не пиши дії в зірочках», "no narration" ask the opposite.
        val negated = Regex("(?iu)(?<![\\p{L}])(?:без|не|ні|ніяких|жодних|никаких|no|not|never|without|don.t)(?![\\p{L}])")
        return listOf(profile.communicationStyle, c.instructions).any { text ->
            ACTIONS_IN_STYLE.findAll(text).any { m -> !negated.containsMatchIn(text.substring(maxOf(0, m.range.first - 30), m.range.first)) }
        }
    }

    fun strip(text: String): String {
        if (!text.contains('*') && !text.contains('(')) return text
        var out = if (text.contains('*')) ACTION.replace(text) { m -> if (isStageStar(text, m)) "" else m.value.removePrefix("*").removeSuffix("*") } else text
        var removedStandaloneParen = false
        if (out.contains('(')) {
            out = STANDALONE_PAREN.replace(out) { m ->
                if (isStageParen(m.groupValues[1])) {
                    removedStandaloneParen = true
                    ""
                } else m.value
            }
            out = LEADING_PAREN.replace(out) { m -> if (isStageParen(m.groupValues[1])) "" else m.value }
        }
        if (out == text) return text
        val collapsed = out
            .lines().joinToString("\n") { it.replace(Regex("[ \\t]{2,}"), " ").trim() }
            .replace(Regex("\\n{3,}"), "\n\n").trim()
        val cleaned = if (removedStandaloneParen && collapsed.isNotBlank()) {
            LEADING_DIALOGUE_DASH.replace(collapsed, "").trim()
        } else collapsed
        return cleaned
    }
}
