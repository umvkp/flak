package dev.flak.ai.domain.character

/** Short-lived cues for the current exchange. Never store a judgement about the user. */
internal object ConversationRhythm {
    private val question = Regex("""[?？][!?.…)]*\s*$""")
    private val words = Regex("""[\p{L}\p{N}]+""")
    private val detailAsk = Regex("""(?iu)(?:розкаж|расскаж|поясн|объясн|детальн|подробн|історі|истори|чому|почему|як це|как это|explain|story|detail)""")
    private val sycophanticOpening = Regex("""(?iu)^[\s*_«"]*(?:о,\s*це\s+так\s+|як\s+чудово|як\s+класно,\s*що|я\s+так\s+рада,\s*що|чудова\s+ідея|це\s+дійсно\s+чудово|о,\s*это\s+так|как\s+здорово|отличная\s+идея|that's\s+so\s+|what\s+a\s+great|i'm\s+so\s+glad)""")

    fun cue(replies: List<String>, users: List<String>): String? {
        if (replies.size < 2 || users.isEmpty()) return null
        val last = users.last().trim()
        if (last.isEmpty()) return null
        val lastTwo = replies.takeLast(2).map(String::trim)
        if (lastTwo.any(String::isBlank)) return null
        if (replies.size >= 3 && replies.takeLast(3).count { sycophanticOpening.containsMatchIn(it.trim()) } >= 2) {
            return "React directly from your own side without opening with automatic praise or echoing their words."
        }
        if (replies.size >= 3 && users.size >= 3) {
            val recent = replies.takeLast(3).map(String::trim)
            if (recent.none(String::isBlank)) {
                val asking = recent.all { question.containsMatchIn(it) }
                val brief = users.takeLast(3).all { line ->
                    line.isNotBlank() && line.length <= 48 && words.findAll(line).take(5).count() <= 4 &&
                        '?' !in line && '？' !in line
                }
                when {
                    asking && brief -> return "Give them room. A small reaction or thought of your own can stand alone. Short answers do not imply anger."
                    asking -> return "Stay with what they just said. Respond in your own way without automatically handing back another question."
                    brief && recent.all { it.length >= 220 } ->
                        return "A brief reply can fit their pace unless they asked for detail. No need to explain the change in length."
                }
            }
        }
        val casualUser = last.length <= 120 && !detailAsk.containsMatchIn(last)
        if (casualUser && lastTwo.all { it.length >= 380 }) {
            return "Keep your next reply brief — one or two concise sentences like real messaging, without a long wall of text."
        }
        return null
    }
}
