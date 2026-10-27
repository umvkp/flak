package dev.flak.ai.domain.files

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** XML text and attribute escaping; characters XML 1.0 cannot hold (most C0 controls) are dropped. */
internal fun xml(value: String): String = buildString(value.length) {
    value.forEach { c ->
        when {
            c == '&' -> append("&amp;"); c == '<' -> append("&lt;"); c == '>' -> append("&gt;"); c == '"' -> append("&quot;")
            c < ' ' && c != '\t' && c != '\n' && c != '\r' -> Unit
            c == '￾' || c == '￿' -> Unit
            else -> append(c)
        }
    }
}

internal fun zip(entries: List<Pair<String, String>>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { z ->
        entries.forEach { (name, body) ->
            z.putNextEntry(ZipEntry(name))
            z.write(body.toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
    }
    return out.toByteArray()
}

private const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

private fun core(title: String): String {
    val now = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
    return XML_HEAD + "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" " +
        "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
        "<dc:title>${xml(title)}</dc:title><dc:creator>FlaK</dc:creator>" +
        "<dcterms:created xsi:type=\"dcterms:W3CDTF\">$now</dcterms:created><dcterms:modified xsi:type=\"dcterms:W3CDTF\">$now</dcterms:modified></cp:coreProperties>"
}

/** A Word document (OOXML, .docx) of [blocks]: real heading styles, numbered and bulleted lists, tables, links, code. */
object Docx {
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    fun write(title: String, blocks: List<Block>): ByteArray {
        val links = mutableListOf<String>()
        val body = StringBuilder()
        val numbering = mutableListOf<Pair<Int, Int>>() // each numbered list: its level and its first number
        // The list open at each depth (its numId): a nested list lives inside its item, so the list around it goes on
        // (FILE-07); any other block ends every list.
        val open = sortedMapOf<Int, Int>()
        blocks.forEach { b ->
            if (b !is Block.Item) open.clear()
            when (b) {
                is Block.Heading -> body.append(para(b.text, links, style = "Heading${b.level}"))
                is Block.Paragraph -> body.append(para(b.text, links))
                is Block.Quote -> body.append(para(b.text, links, style = "Quote"))
                is Block.Rule -> body.append("<w:p><w:pPr><w:pBdr><w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"1\" w:color=\"999999\"/></w:pBdr></w:pPr></w:p>")
                is Block.Code -> b.text.split('\n').forEach { line ->
                    body.append("<w:p><w:pPr><w:pStyle w:val=\"Code\"/></w:pPr><w:r><w:t xml:space=\"preserve\">${xml(line.replace("\t", "    "))}</w:t></w:r></w:p>")
                }
                is Block.Item -> {
                    // Each numbered list starts again from its own number (a list of its own).
                    val level = b.depth.coerceIn(0, 8)
                    open.keys.filter { it > level }.forEach { open.remove(it) }
                    val same = open[level]?.let { (it != 1) == b.ordered } == true
                    if (!same) open[level] = if (b.ordered) { numbering += level to b.number.coerceAtLeast(0); numbering.size + 1 } else 1
                    val prefix = if (b.checked != null) (if (b.checked) "☑ " else "☐ ") else ""
                    body.append(para(listOf(Run(prefix)) + b.text, links, numId = open.getValue(level), level = level))
                }
                is Block.Table -> body.append(table(b, links))
            }
        }
        val document = XML_HEAD + "<w:document xmlns:w=\"$W\" xmlns:r=\"$R\"><w:body>$body" +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>"
        val rels = XML_HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rIdStyles\" Type=\"$R/styles\" Target=\"styles.xml\"/>" +
            "<Relationship Id=\"rIdNumbering\" Type=\"$R/numbering\" Target=\"numbering.xml\"/>" +
            links.mapIndexed { i, url -> "<Relationship Id=\"rIdLink${i + 1}\" Type=\"$R/hyperlink\" Target=\"${xml(url)}\" TargetMode=\"External\"/>" }.joinToString("") +
            "</Relationships>"
        return zip(listOf(
            "[Content_Types].xml" to XML_HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
                "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
                "<Override PartName=\"/word/numbering.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml\"/>" +
                "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/></Types>",
            "_rels/.rels" to XML_HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rId1\" Type=\"$R/officeDocument\" Target=\"word/document.xml\"/>" +
                "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/></Relationships>",
            "docProps/core.xml" to core(title),
            "word/document.xml" to document,
            "word/_rels/document.xml.rels" to rels,
            "word/styles.xml" to styles(),
            "word/numbering.xml" to numbering(numbering),
        ))
    }

    private fun para(runs: List<Run>, links: MutableList<String>, style: String? = null, numId: Int? = null, level: Int = 0): String {
        val ppr = buildString {
            if (style != null || numId != null) {
                append("<w:pPr>")
                if (style != null) append("<w:pStyle w:val=\"$style\"/>")
                if (numId != null) append("<w:numPr><w:ilvl w:val=\"$level\"/><w:numId w:val=\"$numId\"/></w:numPr>")
                append("</w:pPr>")
            }
        }
        return "<w:p>$ppr${runs(runs, links)}</w:p>"
    }

    private fun runs(runs: List<Run>, links: MutableList<String>): String = buildString {
        runs.forEach { r ->
            val rpr = buildString {
                append("<w:rPr>")
                if (r.link.isNotBlank()) append("<w:rStyle w:val=\"Hyperlink\"/>")
                if (r.bold) append("<w:b/>")
                if (r.italic) append("<w:i/>")
                if (r.strike) append("<w:strike/>")
                if (r.code) append("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\" w:cs=\"Consolas\"/><w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"EEEEEE\"/>")
                append("</w:rPr>")
            }
            // A line break inside a paragraph stays a line break.
            val text = r.text.split('\n').joinToString("<w:br/>") { "<w:t xml:space=\"preserve\">${xml(it)}</w:t>" }
            val run = "<w:r>$rpr$text</w:r>"
            if (r.link.isNotBlank() && (r.link.startsWith("http://") || r.link.startsWith("https://") || r.link.startsWith("mailto:"))) {
                links += r.link
                append("<w:hyperlink r:id=\"rIdLink${links.size}\">$run</w:hyperlink>")
            } else append(run)
        }
    }

    private fun table(t: Block.Table, links: MutableList<String>): String = buildString {
        val columns = maxOf(t.header.size, t.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
        val width = 9638 / columns
        append("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>")
        listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach { append("<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>") }
        append("</w:tblBorders></w:tblPr><w:tblGrid>")
        repeat(columns) { append("<w:gridCol w:w=\"$width\"/>") }
        append("</w:tblGrid>")
        fun row(cells: List<List<Run>>, header: Boolean) {
            append("<w:tr>")
            if (header) append("<w:trPr><w:tblHeader/></w:trPr>")
            (0 until columns).forEach { c ->
                val runs = cells.getOrNull(c).orEmpty().let { if (header) it.map { r -> r.copy(bold = true) } else it }
                append("<w:tc><w:tcPr><w:tcW w:w=\"$width\" w:type=\"dxa\"/></w:tcPr><w:p>${runs(runs, links)}</w:p></w:tc>")
            }
            append("</w:tr>")
        }
        row(t.header, true)
        t.rows.forEach { row(it, false) }
        append("</w:tbl><w:p/>")
    }

    private fun styles(): String {
        val headings = (1..6).joinToString("") { level ->
            val size = listOf(40, 32, 28, 26, 24, 22)[level - 1]
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading$level\"><w:name w:val=\"heading $level\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
                "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"120\"/><w:outlineLvl w:val=\"${level - 1}\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"$size\"/></w:rPr></w:style>"
        }
        return XML_HEAD + "<w:styles xmlns:w=\"$W\">" +
            "<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Calibri\" w:eastAsia=\"Calibri\"/><w:sz w:val=\"22\"/><w:lang w:val=\"uk-UA\"/></w:rPr></w:rPrDefault>" +
            "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\" w:line=\"276\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
            headings +
            "<w:style w:type=\"paragraph\" w:styleId=\"Quote\"><w:name w:val=\"Quote\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:ind w:left=\"567\"/><w:pBdr><w:left w:val=\"single\" w:sz=\"12\" w:space=\"8\" w:color=\"999999\"/></w:pBdr></w:pPr><w:rPr><w:i/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Code\"><w:name w:val=\"Code\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/><w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F3F3F3\"/></w:pPr><w:rPr><w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\" w:cs=\"Consolas\"/><w:sz w:val=\"20\"/></w:rPr></w:style>" +
            "<w:style w:type=\"character\" w:styleId=\"Hyperlink\"><w:name w:val=\"Hyperlink\"/><w:rPr><w:color w:val=\"0563C1\"/><w:u w:val=\"single\"/></w:rPr></w:style>" +
            "<w:style w:type=\"table\" w:styleId=\"TableGrid\"><w:name w:val=\"Table Grid\"/><w:tblPr><w:tblCellMar><w:left w:w=\"108\" w:type=\"dxa\"/><w:right w:w=\"108\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr></w:style>" +
            "</w:styles>"
    }

    /** numId 1: bullets; numId 2…: one decimal list per numbered list, each starting at its own first number. */
    private fun numbering(orderedLists: List<Pair<Int, Int>>): String {
        fun levels(ordered: Boolean) = (0..8).joinToString("") { l ->
            val indent = 720 + 360 * l
            if (ordered) "<w:lvl w:ilvl=\"$l\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%${l + 1}.\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"$indent\" w:hanging=\"360\"/></w:pPr></w:lvl>"
            else "<w:lvl w:ilvl=\"$l\"><w:start w:val=\"1\"/><w:numFmt w:val=\"bullet\"/><w:lvlText w:val=\"${if (l % 2 == 0) "•" else "◦"}\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"$indent\" w:hanging=\"360\"/></w:pPr></w:lvl>"
        }
        return XML_HEAD + "<w:numbering xmlns:w=\"$W\">" +
            "<w:abstractNum w:abstractNumId=\"0\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${levels(false)}</w:abstractNum>" +
            "<w:abstractNum w:abstractNumId=\"1\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${levels(true)}</w:abstractNum>" +
            "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num>" +
            orderedLists.withIndex().joinToString("") { (n, list) ->
                "<w:num w:numId=\"${n + 2}\"><w:abstractNumId w:val=\"1\"/>" +
                    (0..8).joinToString("") { l -> "<w:lvlOverride w:ilvl=\"$l\"><w:startOverride w:val=\"${if (l == list.first) list.second else 1}\"/></w:lvlOverride>" } + "</w:num>"
            } +
            "</w:numbering>"
    }
}

/**
 * An Excel workbook (OOXML, .xlsx): one worksheet per [Sheet], text as inline strings, numbers with their digits, dates
 * with a date format, formulas as formulas. FlaK computes no formula: their values are empty and the workbook asks the
 * application to calculate on open (`fullCalcOnLoad`); a viewer that does not calculate shows them empty.
 */
object Xlsx {
    fun write(title: String, sheets: List<Sheet>): ByteArray {
        val entries = mutableListOf<Pair<String, String>>()
        entries += "[Content_Types].xml" to XML_HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
            "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" +
            sheets.indices.joinToString("") { "<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" } +
            "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/></Types>"
        entries += "_rels/.rels" to XML_HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
            "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/></Relationships>"
        entries += "docProps/core.xml" to core(title)
        entries += "xl/workbook.xml" to XML_HEAD + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>" +
            sheets.mapIndexed { i, s -> "<sheet name=\"${xml(s.name)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" }.joinToString("") + "</sheets>" +
            filterNames(sheets) + "<calcPr calcId=\"191029\" fullCalcOnLoad=\"1\"/></workbook>"
        entries += "xl/_rels/workbook.xml.rels" to XML_HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            sheets.indices.joinToString("") { "<Relationship Id=\"rId${it + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>" } +
            "<Relationship Id=\"rIdStyles\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>"
        // Style 0: general; 1: date (built-in format 14); 2: date and time (22); 3: the header row (bold on a light fill).
        // XLSX-01 (Kirk, 2026-10-26): every cell has a thin border and wraps at the top of its row, so a long text stays in its
        // column and a date never runs into the text beside it; style 0 is the default, so a cell without «s» has it too.
        val cell = "borderId=\"1\" xfId=\"0\" applyBorder=\"1\" applyAlignment=\"1\""
        entries += "xl/styles.xml" to XML_HEAD + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
            "<fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>" +
            "<fills count=\"3\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill>" +
            "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFE7ECF2\"/><bgColor indexed=\"64\"/></patternFill></fill></fills>" +
            "<borders count=\"2\"><border><left/><right/><top/><bottom/><diagonal/></border>" +
            "<border>" + listOf("left", "right", "top", "bottom").joinToString("") { "<$it style=\"thin\"><color rgb=\"FFBFC5CC\"/></$it>" } + "<diagonal/></border></borders>" +
            // LibreOffice draws a cell without «s» in the Normal style (cellStyleXfs), Excel in cellXfs 0: both say the same.
            "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" applyBorder=\"1\" applyAlignment=\"1\">$WRAP_TOP</xf></cellStyleXfs>" +
            "<cellXfs count=\"4\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" $cell>$WRAP_TOP</xf>" +
            "<xf numFmtId=\"14\" fontId=\"0\" fillId=\"0\" $cell applyNumberFormat=\"1\">$WRAP_TOP</xf>" +
            "<xf numFmtId=\"22\" fontId=\"0\" fillId=\"0\" $cell applyNumberFormat=\"1\">$WRAP_TOP</xf>" +
            "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" $cell applyFont=\"1\" applyFill=\"1\"><alignment wrapText=\"1\" vertical=\"center\"/></xf></cellXfs>" +
            "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"
        sheets.forEachIndexed { i, s -> entries += "xl/worksheets/sheet${i + 1}.xml" to sheet(s) }
        return zip(entries)
    }

    private const val WRAP_TOP = "<alignment wrapText=\"1\" vertical=\"top\"/>"
    /** A wider column only wastes the screen: a longer text wraps inside it. */
    private const val MAX_WIDTH = 50

    /** The first row names the columns when the sheet has rows under it and every cell of it is text. */
    private fun hasHeader(s: Sheet) = s.rows.size > 1 && s.rows[0].isNotEmpty() && s.rows[0].all { it is Cell.Text }

    private fun columns(s: Sheet) = s.rows.maxOfOrNull { it.size } ?: 0

    /** Excel names each sheet's filter range; without the name it may drop the filter when the workbook is saved again. */
    private fun filterNames(sheets: List<Sheet>): String {
        val names = sheets.mapIndexedNotNull { i, s ->
            if (!hasHeader(s)) null
            else "<definedName name=\"_xlnm._FilterDatabase\" localSheetId=\"$i\" hidden=\"1\">" +
                xml("'" + s.name.replace("'", "''") + "'!\$A\$1:\$" + column(columns(s) - 1) + "\$" + s.rows.size) + "</definedName>"
        }
        return if (names.isEmpty()) "" else "<definedNames>${names.joinToString("")}</definedNames>"
    }

    fun column(index: Int): String {
        var n = index + 1
        val out = StringBuilder()
        while (n > 0) { val r = (n - 1) % 26; out.insert(0, ('A' + r)); n = (n - 1) / 26 }
        return out.toString()
    }

    private fun sheet(s: Sheet): String = buildString {
        append(XML_HEAD).append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
        val columns = columns(s)
        val header = hasHeader(s)
        // The header stays in view while the rows scroll under it.
        if (header) append("<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>" +
            "<selection pane=\"bottomLeft\" activeCell=\"A2\" sqref=\"A2\"/></sheetView></sheetViews>")
        if (columns > 0) {
            append("<cols>")
            (0 until columns).forEach { c ->
                val longest = s.rows.maxOfOrNull { row -> Sheets.delimitedText(row.getOrNull(c) ?: Cell.Empty).length } ?: 0
                append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"${(longest + 2).coerceIn(8, MAX_WIDTH)}\" customWidth=\"1\"/>")
            }
            append("</cols>")
        }
        append("<sheetData>")
        s.rows.forEachIndexed { r, row ->
            append("<row r=\"${r + 1}\">")
            (0 until columns).forEach { c ->
                val ref = "${column(c)}${r + 1}"
                val cell = row.getOrNull(c) ?: Cell.Empty
                val bold = if (r == 0 && s.rows.size > 1 && cell is Cell.Text) " s=\"3\"" else ""
                when (cell) {
                    is Cell.Text -> append("<c r=\"$ref\" t=\"inlineStr\"$bold><is><t xml:space=\"preserve\">${xml(cell.value)}</t></is></c>")
                    is Cell.Number -> append("<c r=\"$ref\"><v>${cell.raw}</v></c>")
                    is Cell.Bool -> append("<c r=\"$ref\" t=\"b\"><v>${if (cell.value) 1 else 0}</v></c>")
                    is Cell.Date -> append("<c r=\"$ref\" s=\"${if (cell.iso.length > 10) 2 else 1}\"><v>${Sheets.serial(cell.iso)}</v></c>")
                    is Cell.Formula -> append("<c r=\"$ref\"><f>${xml(cell.expression)}</f></c>")
                    // An empty cell is written with its style, so the grid has no gaps.
                    Cell.Empty -> append("<c r=\"$ref\"${if (r == 0 && header) " s=\"3\"" else ""}/>")
                }
            }
            append("</row>")
        }
        append("</sheetData>")
        if (header) append("<autoFilter ref=\"A1:${column(columns - 1)}${s.rows.size}\"/>")
        append("</worksheet>")
    }
}
