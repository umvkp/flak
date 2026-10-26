package dev.flak.ai.domain.files

/** A standalone HTML page of [blocks]: escaped text, no script, links only to http(s)/mailto. */
object Html {
    fun write(title: String, blocks: List<Block>): ByteArray = buildString {
        append("<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>")
        append(esc(title)).append("</title><style>body{font-family:sans-serif;max-width:48em;margin:2em auto;padding:0 1em;line-height:1.5}")
        append("pre{background:#f3f3f3;padding:.8em;overflow-x:auto}code{font-family:monospace}table{border-collapse:collapse}td,th{border:1px solid #999;padding:.3em .6em}")
        append("blockquote{border-left:3px solid #999;margin-left:0;padding-left:1em;color:#444}</style></head><body>\n")
        // The lists open now, outermost first (depth, numbered), each with its last item still open: a nested list goes
        // inside that item, so the list around it goes on (FILE-07).
        val lists = ArrayDeque<Pair<Int, Boolean>>()
        fun closeList() { lists.removeLast().let { append(if (it.second) "</li>\n</ol>\n" else "</li>\n</ul>\n") } }
        fun closeLists() { while (lists.isNotEmpty()) closeList() }
        blocks.forEach { b ->
            if (b !is Block.Item) closeLists()
            when (b) {
                is Block.Heading -> append("<h${b.level}>").append(runs(b.text)).append("</h${b.level}>\n")
                is Block.Paragraph -> append("<p>").append(runs(b.text).replace("\n", "<br>")).append("</p>\n")
                is Block.Quote -> append("<blockquote>").append(runs(b.text).replace("\n", "<br>")).append("</blockquote>\n")
                is Block.Code -> append("<pre><code").append(if (b.language.isNotBlank()) " class=\"language-${esc(b.language)}\"" else "").append(">").append(esc(b.text)).append("</code></pre>\n")
                Block.Rule -> append("<hr>\n")
                is Block.Item -> {
                    while (lists.isNotEmpty() && lists.last().first > b.depth) closeList()
                    val top = lists.lastOrNull()
                    if (top != null && top.first == b.depth && top.second == b.ordered) append("</li>\n")
                    else {
                        if (top != null && top.first == b.depth) closeList() else if (top != null) append("\n")
                        append(if (!b.ordered) "<ul>\n" else if (b.number == 1) "<ol>\n" else "<ol start=\"${b.number}\">\n")
                        lists.addLast(b.depth to b.ordered)
                    }
                    val box = b.checked?.let { if (it) "☑ " else "☐ " }.orEmpty()
                    append("<li>").append(box).append(runs(b.text))
                }
                is Block.Table -> {
                    append("<table><thead><tr>")
                    b.header.forEach { append("<th>").append(runs(it)).append("</th>") }
                    append("</tr></thead><tbody>\n")
                    b.rows.forEach { r -> append("<tr>"); r.forEach { append("<td>").append(runs(it)).append("</td>") }; append("</tr>\n") }
                    append("</tbody></table>\n")
                }
            }
        }
        closeLists()
        append("</body></html>\n")
    }.toByteArray(Charsets.UTF_8)

    fun esc(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun runs(runs: List<Run>) = runs.joinToString("") { r ->
        var t = esc(r.text)
        if (r.code) t = "<code>$t</code>"
        if (r.bold) t = "<strong>$t</strong>"
        if (r.italic) t = "<em>$t</em>"
        if (r.strike) t = "<del>$t</del>"
        if (r.link.startsWith("https://") || r.link.startsWith("http://") || r.link.startsWith("mailto:")) t = "<a href=\"${esc(r.link)}\">$t</a>"
        t
    }
}

/**
 * Rich Text Format of [blocks]: every character outside ASCII as `\uN?` (a signed 16-bit number, so emoji go as their two
 * surrogates), `\`, `{`, `}` escaped; headings, bold, italic, strike, code, lists and tables as RTF's own marks.
 */
object Rtf {
    fun write(blocks: List<Block>): ByteArray = buildString {
        append("{\\rtf1\\ansi\\ansicpg1252\\deff0\\uc1{\\fonttbl{\\f0\\fswiss Arial;}{\\f1\\fmodern Courier New;}}\n")
        append("{\\colortbl;\\red5\\green99\\blue193;}\n")
        blocks.forEach { b ->
            when (b) {
                is Block.Heading -> append("\\pard\\sb240\\sa120\\b\\fs${listOf(36, 32, 28, 26, 24, 22)[b.level - 1]} ").append(runs(b.text)).append("\\b0\\fs22\\par\n")
                is Block.Paragraph -> append("\\pard\\sa120\\fs22 ").append(runs(b.text)).append("\\par\n")
                is Block.Quote -> append("\\pard\\li567\\sa120\\i\\fs22 ").append(runs(b.text)).append("\\i0\\par\n")
                is Block.Code -> b.text.split('\n').forEach { append("\\pard\\f1\\fs20 ").append(esc(it.replace("\t", "    "))).append("\\f0\\par\n") }
                Block.Rule -> append("\\pard\\brdrb\\brdrs\\brdrw10\\brsp20 \\par\n")
                is Block.Item -> {
                    val mark = b.checked?.let { if (it) "☑" else "☐" } ?: if (b.ordered) "${b.number}." else "•"
                    append("\\pard\\li${360 + 360 * b.depth}\\fi-360\\sa60\\fs22 ").append(esc(mark)).append("\\tab ").append(runs(b.text)).append("\\par\n")
                }
                is Block.Table -> {
                    val columns = maxOf(b.header.size, b.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
                    val width = 9000 / columns
                    fun row(cells: List<List<Run>>, header: Boolean) {
                        append("\\trowd\\trgaph108")
                        (1..columns).forEach { append("\\clbrdrt\\brdrs\\clbrdrl\\brdrs\\clbrdrb\\brdrs\\clbrdrr\\brdrs\\cellx${width * it}") }
                        append("\n")
                        (0 until columns).forEach { c -> append("\\pard\\intbl\\fs22 ").append(if (header) "\\b " else "").append(runs(cells.getOrNull(c).orEmpty())).append(if (header) "\\b0" else "").append("\\cell ") }
                        append("\\row\n")
                    }
                    row(b.header, true)
                    b.rows.forEach { row(it, false) }
                    append("\\pard\\par\n")
                }
            }
        }
        append("}")
    }.toByteArray(Charsets.US_ASCII)

    fun esc(v: String): String = buildString {
        v.forEach { c ->
            when {
                c == '\\' || c == '{' || c == '}' -> append('\\').append(c)
                c == '\n' -> append("\\line ")
                c == '\t' -> append("\\tab ")
                c.code in 0x20..0x7E -> append(c)
                c.code < 0x20 -> Unit
                else -> append("\\u").append(c.code.toShort().toInt()).append('?')
            }
        }
    }

    private fun runs(runs: List<Run>) = runs.joinToString("") { r ->
        var t = esc(r.text)
        if (r.code) t = "{\\f1 $t}"
        if (r.bold) t = "{\\b $t}"
        if (r.italic) t = "{\\i $t}"
        if (r.strike) t = "{\\strike $t}"
        if (r.link.startsWith("http")) t = "{\\field{\\*\\fldinst{HYPERLINK \"${esc(r.link).replace("\"", "")}\"}}{\\fldrslt{\\cf1\\ul $t}}}"
        t
    }
}
