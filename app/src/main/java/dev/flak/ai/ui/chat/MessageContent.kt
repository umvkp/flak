package dev.flak.ai.ui.chat

/** Provider-neutral, stable block model for one assistant message. */
internal data class MessageContent(val blocks: List<MessageBlock>) {
    companion object {
        fun parse(markdown: String, streaming: Boolean = false): MessageContent {
            val source = if (streaming) withoutPendingStructure(markdown) else markdown
            val rawBlocks = segments(source).flatMap { segment ->
                if (segment is Segment.Prose) proseAndTables(segment.text).flatMap { part ->
                    if (part is Segment.Prose) proseBlocks(part.text).map { Segment.Prose(it) }
                    else listOf(part)
                } else listOf(segment)
            }
            val occurrences = mutableMapOf<String, Int>()
            return MessageContent(rawBlocks.mapIndexed { index, segment ->
                val kind = when (segment) {
                    is Segment.Code -> "code"
                    is Segment.Table -> "table"
                    is Segment.Prose -> proseKind(segment.text).name.lowercase()
                }
                val raw = when (segment) {
                    is Segment.Code -> "${segment.language}\n${segment.code}"
                    is Segment.Table -> (segment.headers + segment.rows.flatten()).joinToString("\u001f")
                    is Segment.Prose -> segment.text
                }
                val signature = "$kind:${raw.hashCode().toUInt().toString(16)}"
                val occurrence = (occurrences[signature] ?: 0) + 1
                occurrences[signature] = occurrence
                // The growing tail keeps its Compose/AndroidView identity between tokens. Once a
                // new block starts, the old tail receives its content ID exactly once.
                val id = if (streaming && index == rawBlocks.lastIndex) "tail:$index:$kind" else "$signature:$occurrence"
                when (segment) {
                    is Segment.Code -> MessageBlock.Code(id, segment.language, segment.code, segment.closed)
                    is Segment.Table -> MessageBlock.Table(id, segment.headers, segment.rows)
                    is Segment.Prose -> MessageBlock.Prose(id, proseKind(segment.text), segment.text)
                }
            })
        }
    }
}

private val TABLE_SEPARATOR = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")

/**
 * While a reply streams, an unfinished line that only becomes clear once it ends is held back: a closing fence being
 * typed («`», «``») was a line of the code, and a table row with fewer cells than the header («| Kotlin | с») a paragraph
 * after the table, and the next moment neither was. The main chat keys blocks by place, so the reply lost the height of that line and
 * of what followed and grew it back, again and again (Pixel 10, 4.2.0-rc.25, 120 Hz recording: about a screen every
 * ~0.4 s). The newest block may still change its kind (it is the tail).
 */
internal fun withoutPendingStructure(markdown: String): String {
    val unfinished = markdown.substringAfterLast('\n')
    if (unfinished.isEmpty() || unfinished.length == markdown.length) return markdown
    val before = markdown.dropLast(unfinished.length)
    val line = unfinished.trim()
    val inFence = (segments(before).lastOrNull() as? Segment.Code)?.closed == false
    if (inFence) return if (line.isNotEmpty() && line.all { it == '`' || it == '~' }) before else markdown
    val table = before.removeSuffix("\n").split('\n').takeLastWhile { it.trimStart().startsWith("|") }
    if (!line.startsWith("|") || table.none { TABLE_SEPARATOR.matches(it) }) return markdown
    // A row joins the table once it has the header's cells («| Alpha | 1»); «| Kotlin |» of a five-column table is not yet.
    fun cells(row: String) = row.trim().removePrefix("|").removeSuffix("|").split('|').size
    return if (cells(line) >= cells(table.first())) markdown else before
}

internal enum class ProseKind { PARAGRAPH, HEADING, ORDERED_LIST, UNORDERED_LIST, CHECKLIST, BLOCK_QUOTE, HORIZONTAL_RULE }

internal sealed interface MessageBlock {
    val id: String

    data class Prose(override val id: String, val kind: ProseKind, val markdown: String) : MessageBlock
    data class Code(override val id: String, val language: String, val rawCode: String, val closed: Boolean) : MessageBlock
    data class Table(override val id: String, val headers: List<String>, val rows: List<List<String>>) : MessageBlock
}

private fun proseKind(markdown: String): ProseKind {
    val first = markdown.lineSequence().firstOrNull()?.trimStart().orEmpty()
    return when {
        first.matches(HEADING_LINE) -> ProseKind.HEADING
        first.matches(HORIZONTAL_RULE_LINE) -> ProseKind.HORIZONTAL_RULE
        first.startsWith('>') -> ProseKind.BLOCK_QUOTE
        first.matches(CHECKLIST_LINE) -> ProseKind.CHECKLIST
        first.matches(ORDERED_LINE) -> ProseKind.ORDERED_LIST
        first.matches(UNORDERED_LINE) -> ProseKind.UNORDERED_LIST
        else -> ProseKind.PARAGRAPH
    }
}

private val HEADING_LINE = Regex("#{1,6}\\s+.*")
private val HORIZONTAL_RULE_LINE = Regex("(?:\\*{3,}|-{3,}|_{3,})\\s*")
private val CHECKLIST_LINE = Regex("[-*+]\\s+\\[[ xX]]\\s+.*")
private val ORDERED_LINE = Regex("\\d{1,9}[.)]\\s+.*")
private val UNORDERED_LINE = Regex("[-*+]\\s+.*")
