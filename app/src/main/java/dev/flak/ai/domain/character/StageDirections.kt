package dev.flak.ai.domain.character

/**
 * The user, 2026-12-03 (9.3.25 on the phone): «прибрати *ремарки* — тільки жива пряма мова в месенджері». A character's reply loses
 * its actions written in single asterisks («*штовхає*», «*відсуваюсь*»); bold («**так**») and the words around stay as they were.
 */
object StageDirections {
    private val ACTION = Regex("(?<![\\p{L}\\*])\\*(?!\\*)[^*\\n]{1,240}?(?<!\\*)\\*(?![\\p{L}\\*])")
    private val LEADING_PAREN = Regex("(?m)^[ \\t]*\\(([^()\\n]{3,120})\\)[ \\t]+(?=\\S)")
    private val STAGE_ACTION_HINT = Regex("(?iu)(?:(?<![\\p{L}])\\p{L}+(?:ючи|учи|ачи|ячи|шись|чись|аюсь|яюсь|уюсь|юся|уся|ing)(?![\\p{L}])|(?<![\\p{L}])(?:зітха|видиха|посміха|усміха|притиска|притул|обійма|облизу|шепоч|смію|тремч|кива|відвод|закрива|куса|дивлю|вздыха|выдыха|улыба|прижима|обнима|шепч|смею|дрож|sigh|smile|whisper|laugh|exhal|blush|hug|kiss|nod|shiver)\\p{L}*)")

    fun strip(text: String): String {
        if (!text.contains('*') && !text.contains('(')) return text
        var out = if (text.contains('*')) text.replace(ACTION, "") else text
        if (out.contains('(')) {
            out = LEADING_PAREN.replace(out) { m -> if (STAGE_ACTION_HINT.containsMatchIn(m.groupValues[1])) "" else m.value }
        }
        return out
            .lines().joinToString("\n") { it.replace(Regex("[ \\t]{2,}"), " ").trim() }
            .replace(Regex("\\n{3,}"), "\n\n").trim()
    }
}
