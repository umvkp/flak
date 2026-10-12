package dev.flak.ai.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * Service blocks some models (or a character's own instructions) put into the answer text —
 * `<internal_state>…</internal_state>`, `<thinking>…</thinking>`, runtime metadata — are not part of
 * the reply. They are split off before anything is shown or stored as message text. Blocks inside
 * code fences are content and stay.
 */
object HiddenBlocks {
    data class Block(val tag: String, val text: String)

    data class Split(val visible: String, val hidden: List<Block>)

    val TAGS =
        setOf(
            "internal_state", "internal", "hidden", "hidden_state", "character_state", "state_update",
            "thinking", "think", "reasoning", "scratchpad", "inner_monologue", "inner_thoughts",
            "runtime", "runtime_state", "runtime_metadata", "metadata", "memory_update", "system_state",
        )

    /**
     * FlaK's own runtime facts for the model (what a past turn actually delivered or failed to
     * deliver) travel in the `runtime` service channel, never as the character's speech. The model
     * reads them as metadata; anything it writes back in that channel is split off by [split]
     * before the reply is shown or stored, so a fact can never become a visible message.
     */
    fun runtime(note: String): String = "<runtime>$note</runtime>"

    /** Blocks that hold the model's reasoning; a reply of only these is reasoning-only output, not service text. */
    val REASONING_TAGS = setOf("thinking", "think", "reasoning", "scratchpad", "inner_monologue", "inner_thoughts")

    private val open = Regex("<\\s*([A-Za-z_][A-Za-z0-9_-]*)(\\s[^<>]*?)?\\s*(/?)>")
    private val strayClose = Regex("</\\s*([A-Za-z_][A-Za-z0-9_-]*)\\s*>")

    /**
     * @param complete false while streaming: an opened block hides everything after it until it is
     *   closed, and a half-written opening tag at the very end is held back (no flicker). When the
     *   answer is complete, an unclosed block ends at its first blank line.
     */
    fun split(text: String, complete: Boolean = true): Split {
        if (text.indexOf('<') < 0) return Split(text, emptyList())
        val visible = StringBuilder()
        val hidden = mutableListOf<Block>()
        var i = 0
        var fenced = false
        while (i < text.length) {
            // Code fences: everything inside is shown as written.
            if (text.startsWith("```", i) && (i == 0 || text[i - 1] == '\n')) {
                fenced = !fenced
                val end = text.indexOf('\n', i).let { if (it < 0) text.length else it + 1 }
                visible.append(text, i, end)
                i = end
                continue
            }
            if (!fenced && text[i] == '<') {
                val m = open.matchAt(text, i)
                val tag = m?.groupValues?.get(1)?.lowercase()
                if (m != null && tag in TAGS && m.groupValues[3] == "/") {
                    // <internal_state/>: an empty block.
                    i = m.range.last + 1
                    continue
                }
                if (m != null && tag in TAGS) {
                    val bodyStart = m.range.last + 1
                    val close = Regex("</\\s*${Regex.escape(m.groupValues[1])}\\s*>", RegexOption.IGNORE_CASE).find(text, bodyStart)
                    if (close != null) {
                        hidden += Block(tag!!, text.substring(bodyStart, close.range.first).trim())
                        i = close.range.last + 1
                        trimAfterBlock(visible)
                        continue
                    }
                    if (!complete) {
                        // Still being written: hide it for now.
                        hidden += Block(tag!!, text.substring(bodyStart).trim())
                        i = text.length
                        continue
                    }
                    val blank = text.indexOf("\n\n", bodyStart).let { if (it < 0) text.length else it }
                    hidden += Block(tag!!, text.substring(bodyStart, blank).trim())
                    i = blank
                    continue
                }
                // A closing tag without its opening one (malformed output) is dropped too.
                val stray = if (m == null) strayClose.matchAt(text, i) else null
                if (stray != null && stray.groupValues[1].lowercase() in TAGS) {
                    i = stray.range.last + 1
                    trimAfterBlock(visible)
                    continue
                }
                if (m == null && stray == null && !complete && isPartialOpening(text.substring(i))) break
            }
            // Plain text up to the next tag or fence is copied in one go (split runs on every streamed chunk).
            var next = i + 1
            while (next < text.length && text[next] != '<' && text[next] != '`') next++
            visible.append(text, i, next)
            i = next
        }
        return Split(visible.toString().trim('\n', ' ').replace(Regex("\\n{3,}"), "\n\n"), hidden)
    }

    fun visible(text: String) = split(text).visible

    private fun trimAfterBlock(visible: StringBuilder) {
        // A removed block leaves no stray blank lines where it was.
        while (visible.endsWith("\n\n\n")) visible.setLength(visible.length - 1)
    }

    /** "<inter" at the end of a streamed text could become "<internal_state>". */
    private fun isPartialOpening(rest: String): Boolean {
        if (rest.length > 40 || rest.contains('>') || rest.contains('\n')) return false
        val name = rest.removePrefix("<").removePrefix("/").trimStart().lowercase()
        return name.isEmpty() || TAGS.any { it.startsWith(name.substringBefore(' ')) }
    }

    fun toJson(blocks: List<Block>): JSONArray = JSONArray(blocks.map { JSONObject().put("tag", it.tag).put("text", it.text.take(8000)) })

    fun fromJson(a: JSONArray?): List<Block> = a?.let { (0 until it.length()).mapNotNull { i -> it.optJSONObject(i)?.let { o -> Block(o.optString("tag"), o.optString("text")) } } }.orEmpty()

}
