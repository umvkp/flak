package dev.flak.ai.domain.character

/**
 * How much of a character's streamed reply may be shown while it is still being written (LAT-01).
 *
 * A character's prose used to wait for the whole step (TextTurn.provisionalProse), so the user saw «Пише…» until the last
 * word: the Character 1 chat of 2026-10-20 03:24 had its first word at 5.7 s and showed the reply at 13.3 s. The wait guarded two
 * things, and only these: a tool-planning line written before a tool call («[The user asks for another photo. Let me call the
 * image tool.]»), and a claim of a photo the runtime truth check may still cut. In the backups' 868 character replies a tool
 * call followed the prose 5 times and the check cut nothing outside those five.
 *
 * So the reply shows whole sentences and lines as they arrive, up to the first one either of those could be: a sentence the
 * truth check could cut (a completed media action in the first person, [dev.flak.ai.domain.visual.RuntimeClaimGuard.mayClaim]),
 * a bracketed or tagged line, or one that talks about tools. From that sentence on, the rest waits for the step's end as before.
 */
object ProseReveal {
    /** A sentence ends at a line break, or at . ! ? … followed by a space (an emoji or a quote may stand between). */
    private val end = Regex("\\n|(?<=[.!?…])[\"»”)\\]]?\\s+")
    private val planning = Regex("(?iu)(?<![\\p{L}])(tool|tools|function|функці[юяї]|інструмент\\p{L}*|инструмент\\p{L}*|generate_\\p{L}*|runtime|flak|the user|let me|I will call|I'll call)(?![\\p{L}])")

    /**
     * The end (exclusive) of the part of [text] that may be shown, at least [from]: whole sentences after [from], stopping
     * before the first one that may still be cut or is not the character's words. [text] is one step's prose so far.
     */
    fun safeEnd(text: CharSequence, from: Int): Int {
        var shown = from
        var cursor = from
        for (m in end.findAll(text, from)) {
            val sentence = text.subSequence(cursor, m.range.last + 1).toString()
            if (!safe(sentence)) return shown
            shown = m.range.last + 1
            cursor = shown
        }
        return shown
    }

    /** A sentence the user may see before the step ends: nothing the truth check could cut, nothing that is not her words. */
    fun safe(sentence: String): Boolean {
        val s = sentence.trim()
        if (s.isEmpty()) return true
        if (s.startsWith("[") || s.contains('<')) return false
        if (planning.containsMatchIn(s)) return false
        return !dev.flak.ai.domain.visual.RuntimeClaimGuard.mayClaim(s)
    }
}
