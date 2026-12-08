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
    private val RUNTIME_LEAK_PREFIXES = listOf(
        "[No photo was sent with this reply.]",
        "[No photo was actually sent in this turn",
        "[FlaK delivered a successful photo in this turn.",
    )
    private val leakedRuntimeNote = Regex(
        "\\[(?:No photo was sent with this reply\\.|No photo was actually sent in this turn(?::[^\\n\\]]{0,300})?\\.|FlaK delivered a successful photo in this turn\\.[^\\n\\]]{0,800})\\]"
    )

    /**
     * @param complete false while streaming: an opened block hides everything after it until it is
     *   closed, and a half-written opening tag at the very end is held back (no flicker). When the
     *   answer is complete, an unclosed block ends at its first blank line.
     */
    fun split(text: String, complete: Boolean = true): Split {
        // MD-15: a reply never opens with blank lines or an indent on either path. The fast path returned the text as it came, so
        // DeepSeek V3.1's replies that open with six spaces or «\n\n» (2026-11-20 20:09–20:11, CoreWeave) were stored and drawn
        // indented — four spaces open a code block in Markdown — while a reply with a «[» anywhere in it went the long way and was
        // trimmed. Its end stays as it came: prose before a tool call keeps the space the next part joins on (StreamingStateTest).
        if (text.indexOf('<') < 0 && text.indexOf('[') < 0) return Split(text.trimStart('\n', '\r', ' ', '\t'), emptyList())
        val visible = StringBuilder()
        val hidden = mutableListOf<Block>()
        var i = 0
        var fenced = false
        var inlineTicks = 0
        var heldTail = false
        var strippedTail = false
        while (i < text.length) {
            // Code fences: everything inside is shown as written.
            if (inlineTicks == 0 && text.startsWith("```", i) && (i == 0 || text[i - 1] == '\n')) {
                fenced = !fenced
                val end = text.indexOf('\n', i).let { if (it < 0) text.length else it + 1 }
                visible.append(text, i, end)
                strippedTail = false
                i = end
                continue
            }
            if (!fenced && text[i] == '`') {
                var run = 0
                while (i + run < text.length && text[i + run] == '`') run++
                inlineTicks = when {
                    // Inline code ends within its paragraph; a lone backtick («п`ять») opens nothing (NET-08).
                    inlineTicks == 0 -> if (closesInParagraph(text, i + run, run, complete)) run else 0
                    run == inlineTicks -> 0
                    else -> inlineTicks
                }
                visible.append(text, i, i + run)
                strippedTail = false
                i += run
                continue
            }
            if (!fenced && inlineTicks == 0 && text[i] == '<') {
                val m = open.matchAt(text, i)
                val tag = m?.groupValues?.get(1)?.lowercase()
                if (m != null && tag in TAGS && m.groupValues[3] == "/") {
                    // <internal_state/>: an empty block.
                    strippedTail = true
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
                        strippedTail = true
                        continue
                    }
                    if (!complete) {
                        // Still being written: hide it for now.
                        hidden += Block(tag!!, text.substring(bodyStart).trim())
                        heldTail = true
                        i = text.length
                        continue
                    }
                    val blank = text.indexOf("\n\n", bodyStart).let { if (it < 0) text.length else it }
                    hidden += Block(tag!!, text.substring(bodyStart, blank).trim())
                    strippedTail = true
                    i = blank
                    continue
                }
                // A closing tag without its opening one (malformed output) is dropped too.
                val stray = if (m == null) strayClose.matchAt(text, i) else null
                if (stray != null && stray.groupValues[1].lowercase() in TAGS) {
                    // A chat template that opens <think> itself leaves only the closing tag in the reply: all before it was the
                    // reasoning (NET-02). With nothing after the tag, what was written is the reply.
                    val reasoning = stray.groupValues[1].lowercase()
                    if (reasoning in REASONING_TAGS && visible.isNotBlank() && text.substring(stray.range.last + 1).isNotBlank()) {
                        hidden += Block(reasoning, visible.toString().trim())
                        visible.clear()
                    }
                    i = stray.range.last + 1
                    trimAfterBlock(visible)
                    strippedTail = true
                    continue
                }
                if (m == null && stray == null && !complete && isPartialOpening(text.substring(i))) {
                    heldTail = true
                    break
                }
            }
            if (!fenced && inlineTicks == 0 && text[i] == '[') {
                val leaked = leakedRuntimeNote.matchAt(text, i)
                if (leaked != null) {
                    hidden += Block("runtime", leaked.value)
                    i = leaked.range.last + 1
                    trimAfterBlock(visible)
                    if (i < text.length && text[i] == ' ' && (visible.isEmpty() || visible.last() == ' ' || visible.last() == '\n')) i++
                    strippedTail = true
                    continue
                }
                if (!complete && isPartialRuntimeLeak(text.substring(i))) {
                    heldTail = true
                    break
                }
            }
            // Plain text up to the next tag or fence is copied in one go (split runs on every streamed chunk).
            var next = i + 1
            while (next < text.length && text[next] != '<' && text[next] != '[' && text[next] != '`') next++
            visible.append(text, i, next)
            strippedTail = false
            i = next
        }
        return Split(tidy(visible.toString(), complete || heldTail || strippedTail), hidden)
    }

    private val BLANK_RUN = Regex("\\n{3,}")

    /** A reply's visible ends: no blank lines or spaces before its first word (or after its last when complete), at most one blank line in a row. */
    private fun tidy(text: String, complete: Boolean = true): String {
        val trimmed = if (complete) text.trim('\n', '\r', ' ', '\t') else text.trimStart('\n', '\r', ' ', '\t')
        return if (trimmed.contains("\n\n\n")) BLANK_RUN.replace(trimmed, "\n\n") else trimmed
    }

    fun visible(text: String) = split(text).visible

    /** Whether a run of [ticks] backticks closes before the paragraph of [from] ends, or still may while the text is being written. */
    private fun closesInParagraph(text: String, from: Int, ticks: Int, complete: Boolean): Boolean {
        val end = text.indexOf("\n\n", from).let { if (it < 0) text.length else it }
        var i = from
        while (i < end) {
            if (text[i] != '`') { i++; continue }
            var run = 0
            while (i + run < end && text[i + run] == '`') run++
            if (run == ticks) return true
            i += run
        }
        return !complete && end == text.length
    }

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

    private fun isPartialRuntimeLeak(rest: String): Boolean {
        if (rest.length > 360 || rest.contains(']') || rest.contains('\n')) return false
        return RUNTIME_LEAK_PREFIXES.any { prefix ->
            if (rest.length <= prefix.length) prefix.startsWith(rest) else rest.startsWith(prefix)
        }
    }

    fun toJson(blocks: List<Block>): JSONArray = JSONArray(blocks.map { JSONObject().put("tag", it.tag).put("text", it.text.take(8000)) })

    fun fromJson(a: JSONArray?): List<Block> = a?.let { (0 until it.length()).mapNotNull { i -> it.optJSONObject(i)?.let { o -> Block(o.optString("tag"), o.optString("text")) } } }.orEmpty()

}
