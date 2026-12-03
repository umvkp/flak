package dev.flak.ai.domain.character

/**
 * The user, 2026-12-03 (9.3.25 on the phone): «прибрати *ремарки* — тільки жива пряма мова в месенджері». A character's reply loses
 * its actions written in single asterisks («*штовхає*», «*відсуваюсь*»); bold («**так**») and the words around stay as they were.
 */
object StageDirections {
    private val ACTION = Regex("(?<!\\*)\\*(?!\\*)[^*\\n]{1,240}?(?<!\\*)\\*(?!\\*)")

    fun strip(text: String): String {
        if (!text.contains('*')) return text
        return text.replace(ACTION, "")
            .lines().joinToString("\n") { it.replace(Regex("[ \\t]{2,}"), " ").trim() }
            .replace(Regex("\\n{3,}"), "\n\n").trim()
    }
}
