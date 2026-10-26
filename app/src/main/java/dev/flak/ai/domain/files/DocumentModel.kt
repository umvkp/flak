package dev.flak.ai.domain.files

/**
 * A document FlaK writes as a file (DOCX, RTF, PDF, HTML), read from the Markdown a model or an export gives: headings,
 * paragraphs, lists, quotes, code, tables, rules. One reading of the text for every format, so a DOCX and a PDF of one
 * answer say the same. This is no renderer of the chat (that is Markwon, `ui/chat/Markdown.kt`): it keeps every
 * character of the text and only decides which block it belongs to.
 */
sealed interface Block {
    data class Heading(val level: Int, val text: List<Run>) : Block
    data class Paragraph(val text: List<Run>) : Block
    data class Item(val ordered: Boolean, val number: Int, val depth: Int, val text: List<Run>, val checked: Boolean? = null) : Block
    data class Quote(val text: List<Run>) : Block
    data class Code(val language: String, val text: String) : Block
    data class Table(val header: List<List<Run>>, val rows: List<List<List<Run>>>) : Block
    data object Rule : Block
}

/** A piece of text with its inline marks. */
data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val strike: Boolean = false, val link: String = "")

fun List<Run>.plain(): String = joinToString("") { it.text }

object MarkdownDocument {
    private val heading = Regex("^(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val fence = Regex("^\\s{0,3}(`{3,}|~{3,})\\s*([^`\\s]*).*$")
    private val bullet = Regex("^(\\s*)([-*+])\\s+(\\[( |x|X)]\\s+)?(.*)$")
    private val ordered = Regex("^(\\s*)(\\d{1,9})[.)]\\s+(.*)$")
    private val rule = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")
    private val tableDivider = Regex("^\\s*\\|?\\s*:?-{1,}:?\\s*(\\|\\s*:?-{1,}:?\\s*)*\\|?\\s*$")

    fun parse(markdown: String): List<Block> {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<Block>()
        val paragraph = mutableListOf<String>()
        fun flush() {
            if (paragraph.isNotEmpty()) out += Block.Paragraph(inline(paragraph.joinToString("\n")))
            paragraph.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val open = fence.matchEntire(line)
            if (open != null) {
                flush()
                val marker = open.groupValues[1]
                val body = mutableListOf<String>()
                i++
                // An unclosed fence keeps the rest of the text as code: nothing is lost.
                while (i < lines.size && !lines[i].trimStart().startsWith(marker)) body += lines[i++]
                out += Block.Code(open.groupValues[2], body.joinToString("\n"))
                i++
                continue
            }
            if (line.isBlank()) { flush(); i++; continue }
            val h = heading.matchEntire(line)
            if (h != null) { flush(); out += Block.Heading(h.groupValues[1].length, inline(h.groupValues[2])); i++; continue }
            if (rule.matches(line)) { flush(); out += Block.Rule; i++; continue }
            if (line.contains('|') && i + 1 < lines.size && tableDivider.matches(lines[i + 1])) {
                flush()
                val header = cells(line)
                val rows = mutableListOf<List<List<Run>>>()
                i += 2
                while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) rows += cells(lines[i++]).let { r ->
                    // Every row has the header's cells: a short row gets empty ones, a long one keeps its own.
                    if (r.size < header.size) r + List(header.size - r.size) { emptyList() } else r
                }
                out += Block.Table(header, rows)
                continue
            }
            if (line.trimStart().startsWith(">")) {
                flush()
                val quote = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) quote += lines[i++].trimStart().removePrefix(">").removePrefix(" ")
                out += Block.Quote(inline(quote.joinToString("\n")))
                continue
            }
            val b = bullet.matchEntire(line)
            if (b != null) {
                flush()
                val checked = b.groups[4]?.value?.equals("x", true)
                out += Block.Item(false, 0, depth(b.groupValues[1]), inline(b.groupValues[5]), checked)
                i++
                continue
            }
            val o = ordered.matchEntire(line)
            if (o != null) {
                flush()
                out += Block.Item(true, o.groupValues[2].toIntOrNull() ?: 1, depth(o.groupValues[1]), inline(o.groupValues[3]))
                i++
                continue
            }
            paragraph += line
            i++
        }
        flush()
        return out
    }

    private fun depth(indent: String) = indent.replace("\t", "    ").length / 2

    private fun cells(line: String): List<List<Run>> {
        var body = line.trim()
        if (body.startsWith("|")) body = body.drop(1)
        if (body.endsWith("|") && !body.endsWith("\\|")) body = body.dropLast(1)
        val parts = mutableListOf<String>()
        val cell = StringBuilder()
        var k = 0
        while (k < body.length) {
            val c = body[k]
            if (c == '\\' && k + 1 < body.length && body[k + 1] == '|') { cell.append('|'); k += 2; continue }
            if (c == '|') { parts += cell.toString(); cell.clear() } else cell.append(c)
            k++
        }
        parts += cell.toString()
        return parts.map { inline(it.trim()) }
    }

    /** Inline marks: `code`, **bold**, *italic* or _italic_, ~~strike~~, [text](url) and backslash escapes. */
    fun inline(text: String): List<Run> {
        val out = mutableListOf<Run>()
        val buf = StringBuilder()
        var bold = false
        var italic = false
        var strike = false
        fun emit() { if (buf.isNotEmpty()) { out += Run(buf.toString(), bold, italic, false, strike); buf.clear() } }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < text.length && text[i + 1] in "\\`*_{}[]()#+-.!|~>" -> { buf.append(text[i + 1]); i += 2 }
                c == '`' -> {
                    val ticks = text.drop(i).takeWhile { it == '`' }.length
                    val close = text.indexOf("`".repeat(ticks), i + ticks)
                    if (close < 0) { buf.append(text, i, i + ticks); i += ticks }
                    else { emit(); out += Run(text.substring(i + ticks, close).let { if (it.startsWith(" ") && it.endsWith(" ") && it.isNotBlank()) it.substring(1, it.length - 1) else it }, bold, italic, true, strike); i = close + ticks }
                }
                text.startsWith("**", i) || text.startsWith("__", i) -> {
                    val mark = text.substring(i, i + 2)
                    if (bold || text.indexOf(mark, i + 2) > 0) { emit(); bold = !bold } else buf.append(mark)
                    i += 2
                }
                text.startsWith("~~", i) -> {
                    if (strike || text.indexOf("~~", i + 2) > 0) { emit(); strike = !strike } else buf.append("~~")
                    i += 2
                }
                (c == '*' || c == '_') && (italic || (text.indexOf(c, i + 1) > i + 1 && (i + 1 < text.length && !text[i + 1].isWhitespace())) ) &&
                    // a «_» inside a word (snake_case) is a letter of it
                    !(c == '_' && i > 0 && text[i - 1].isLetterOrDigit() && i + 1 < text.length && text[i + 1].isLetterOrDigit()) -> { emit(); italic = !italic; i++ }
                c == '[' -> {
                    val close = text.indexOf("](", i)
                    val end = if (close > 0) text.indexOf(')', close + 2) else -1
                    if (close > 0 && end > 0 && !text.substring(i + 1, close).contains('\n')) {
                        emit()
                        inline(text.substring(i + 1, close)).forEach { out += it.copy(bold = it.bold || bold, italic = it.italic || italic, link = text.substring(close + 2, end).trim().substringBefore(' ')) }
                        i = end + 1
                    } else { buf.append(c); i++ }
                }
                else -> { buf.append(c); i++ }
            }
        }
        emit()
        return out
    }
}
