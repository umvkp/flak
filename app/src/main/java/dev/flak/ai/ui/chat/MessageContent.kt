package dev.flak.ai.ui.chat

/** Provider-neutral, stable block model for one assistant message. */
internal data class MessageContent(val blocks: List<MessageBlock>) {
    companion object {
        fun parse(markdown: String, streaming: Boolean = false): MessageContent {
            val rawBlocks = segments(markdown).flatMap { segment ->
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
