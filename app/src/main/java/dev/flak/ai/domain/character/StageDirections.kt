package dev.flak.ai.domain.character

/**
 * The user, 2026-12-03 (9.3.25 on the phone): «прибрати *ремарки* — тільки жива пряма мова в месенджері». A character's reply loses
 * its actions written in single asterisks («*штовхає*», «*відсуваюсь*»); bold («**так**») and the words around stay as they were.
 */
object StageDirections {
    private val ACTION = Regex("(?<![\\p{L}\\*])\\*(?!\\*)[^*\\n]{1,240}?(?<!\\*)\\*(?![\\p{L}\\*])")
    private val LEADING_PAREN = Regex("(?m)^[ \\t]*\\(([^()\\n]{3,120})\\)[ \\t]+(?=\\S)")
    private const val ADV = "(?:(?:тихо|ледь|повільно|обережно|ніжно|м['’]яко|легко|злегка|сором['’]язливо|грайливо|сонно|раптом|тихонько|осторожно|нежно|медленно|слегка|чуть|softly|quietly|gently|slowly|slightly|shyly|playfully)\\s+)"
    private val NON_STAGE_PARTICIPLE = Regex("(?iu)(?<![\\p{L}])(?:кажучи|говорячи|відповідаючи|думаючи|знаючи|розуміючи|бачачи|боячись|сподіваючись|чекаючи|сумуючи|говоря|отвечая|думая)(?![\\p{L}])")
    private val FIRST_PERSON_SUBJECT = Regex("(?iu)(?<![\\p{L}])(?:я|ми|мы|i)(?![\\p{L}])")
    private val STAGE_ACTION_START = Regex(
        "(?iu)^\\s*$ADV?(?:" +
            "(?:зітха|видиха|вдиха|посміха|усміха|притиска|притул|обійма|облизу|шепоч|смію|смієт|тремт|тремч|кива|відвод|закрива|прикрива|куса|прикушу|дивлю|дивит|потягу|зіва|хита|морга|підморгу|червоні|глад|торка|відсува|штовха|тулю|тулит|вздыха|выдыха|улыба|прижима|обнима|шепч|смею|смеёт|дрож|кива|куса|смотрю|потягива|красне|глад|прикаса|отодвига|толка)\\p{L}*|" +
            "\\p{L}+(?:ючи|учи|ачи|ячи|шись|чись|аюсь|яюсь|уюсь|юся|уся)(?![\\p{L}])|" +
            "(?:sigh|smil|whisper|laugh|exhal|inhal|blush|hugg|kiss|nodd|shiver|trembl|smirk|grin|wink|gasp|giggl|shrug|lean|stretch|yawn|glanc|bit|lick|breath|murmur|chuckl|snuggl|cuddl)(?:s|es|ed|ing)?(?![\\p{L}])|" +
            "(?:hug|nod|smile|exhale|inhale|tremble|giggle|glance|bite|breathe|chuckle|snuggle|cuddle)(?:s)?(?![\\p{L}])" +
            ")",
    )

    private fun isStageParen(inner: String): Boolean {
        val trimmed = inner.trim()
        if (trimmed.contains(',') && !STAGE_ACTION_START.containsMatchIn(trimmed)) return false
        if (FIRST_PERSON_SUBJECT.containsMatchIn(trimmed)) return false
        val match = STAGE_ACTION_START.find(trimmed) ?: return false
        return !NON_STAGE_PARTICIPLE.containsMatchIn(match.value)
    }

    fun strip(text: String): String {
        if (!text.contains('*') && !text.contains('(')) return text
        var out = if (text.contains('*')) text.replace(ACTION, "") else text
        if (out.contains('(')) {
            out = LEADING_PAREN.replace(out) { m -> if (isStageParen(m.groupValues[1])) "" else m.value }
        }
        if (out == text) return text
        return out
            .lines().joinToString("\n") { it.replace(Regex("[ \\t]{2,}"), " ").trim() }
            .replace(Regex("\\n{3,}"), "\n\n").trim()
    }
}
