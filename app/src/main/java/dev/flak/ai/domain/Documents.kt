package dev.flak.ai.domain

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Xml
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import org.xmlpull.v1.XmlPullParser

/**
 * Canonical cap for ONE attached/imported file anywhere FlaK reads a user-picked file off local
 * storage: chat attachments, Character/Agent reference files, project (Deep Research) file
 * ingestion, instruction-file import, and the file-picker device action. Provider-specific payload
 * limits (e.g. [dev.flak.ai.network.ImageInput.MAX_BYTES], which decides re-encoding, not whether a
 * file can be picked at all) are separate and unaffected by this constant.
 */
const val MAX_ATTACHMENT_FILE_BYTES = 100 * 1024 * 1024

/**
 * Streams into [target] without holding the file in memory; over [limit] bytes the partial copy is
 * removed and an [IllegalArgumentException] is thrown, as [readBounded] does.
 */
fun InputStream.copyBounded(target: java.io.File, limit: Long) {
    var total = 0L
    try {
        target.outputStream().use { out ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                total += count
                require(total <= limit) { "File exceeds $limit bytes" }
                out.write(buffer, 0, count)
            }
        }
    } catch (e: Throwable) {
        target.delete()
        throw e
    }
}

fun InputStream.readBounded(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(out.size() + count <= limit) { "File exceeds $limit bytes" }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

class OfficeDocumentParser(private val context: Context) : DocumentParser {
    override fun parse(name: String, bytes: ByteArray): String =
        when (kindOf(name, bytes)) {
            "pdf" -> {
                if (Build.VERSION.SDK_INT < 35)
                    throw DocumentUnreadable(DocumentUnreadable.Kind.PDF_NEEDS_ANDROID_15, "PDF text extraction requires Android 15 or newer")
                val file = File.createTempFile("document-", ".pdf", context.cacheDir)
                try {
                    file.writeBytes(bytes)
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { pdf ->
                            buildString {
                                for (i in 0 until pdf.pageCount) pdf.openPage(i).use { page ->
                                    page.textContents.forEach { appendLine(it.text) }
                                }
                            }
                        }
                    }
                        .also {
                            if (it.isBlank()) throw DocumentUnreadable(DocumentUnreadable.Kind.PDF_NO_TEXT_LAYER, "PDF has no text layer; OCR is required")
                        }
                } finally {
                    file.delete()
                }
            }
            "docx", "xlsx", "pptx" -> officeText(kindOf(name, bytes), bytes)
            else -> TextDocumentParser().parse(name, bytes)
        }
}

/**
 * The document's kind: its extension, or — for a name without one (shared from another app, a
 * download without it) — its content: «%PDF», or an Office ZIP by the part it holds.
 */
internal fun kindOf(name: String, bytes: ByteArray): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext.isNotBlank() && ext.length <= 5 && ext != name.lowercase()) return ext
    if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "%PDF") return "pdf"
    if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
        runCatching {
            ZipInputStream(bytes.inputStream()).use { zip ->
                var scanned = 0
                while (scanned++ < 200) {
                    val entry = zip.nextEntry ?: break
                    when {
                        entry.name.startsWith("word/") -> return "docx"
                        entry.name.startsWith("xl/") -> return "xlsx"
                        entry.name.startsWith("ppt/") -> return "pptx"
                    }
                }
            }
        }
    return ext
}

/** Parts of one Office file that are read: at most 10 MB each, 20 MB together. */
private const val OFFICE_PART_BYTES = 10 * 1024 * 1024
private const val OFFICE_TOTAL_BYTES = 20 * 1024 * 1024

/**
 * The text of a DOCX, XLSX or PPTX file. A spreadsheet is read sheet by sheet, one row per line with its cells
 * separated by tabs: numbers, inline strings, formula results and booleans included (only the shared strings
 * were read before, so a table of figures reached the model as its labels without one value). Slides come in
 * their number order (the ZIP order put «slide10» before «slide2»).
 */
internal fun officeText(kind: String, bytes: ByteArray): String {
    val wanted: (String) -> Boolean = when (kind) {
        "docx" -> { name -> name == "word/document.xml" }
        "xlsx" -> { name -> name == "xl/sharedStrings.xml" || name == "xl/workbook.xml" || name == "xl/_rels/workbook.xml.rels" || name.matches(SHEET_PART) }
        else -> { name -> name.matches(SLIDE_PART) }
    }
    val parts = linkedMapOf<String, ByteArray>()
    ZipInputStream(bytes.inputStream()).use { zip ->
        var total = 0
        while (true) {
            val entry = zip.nextEntry ?: break
            if (wanted(entry.name)) {
                val data = zip.readBounded(OFFICE_PART_BYTES)
                total += data.size
                require(total <= OFFICE_TOTAL_BYTES) { "Document exceeds $OFFICE_TOTAL_BYTES bytes of text parts" }
                parts[entry.name] = data
            }
            zip.closeEntry()
        }
    }
    val text = when (kind) {
        "docx" -> parts["word/document.xml"]?.let(::wordText).orEmpty()
        "xlsx" -> spreadsheet(parts)
        else -> parts.keys.sortedBy { SLIDE_PART.matchEntire(it)!!.groupValues[1].toLongOrNull() ?: Long.MAX_VALUE }
            .joinToString("\n") { paragraphs(parts.getValue(it), setOf("p")).trim() }
    }
    return text.also { if (it.isBlank()) throw DocumentUnreadable(DocumentUnreadable.Kind.NO_TEXT, "Document contains no supported text") }
}

private val SHEET_PART = Regex("xl/worksheets/sheet([0-9]+)\\.xml")
private val SLIDE_PART = Regex("ppt/slides/slide([0-9]+)\\.xml")

private fun pull(data: ByteArray): XmlPullParser = Xml.newPullParser().apply { setInput(data.inputStream(), "UTF-8") }

/**
 * A Word document's text: a paragraph per line, a table row per line with its cells separated by tabs (each cell's
 * paragraphs joined by a space). Before, every cell became a line of its own and a table lost its rows.
 */
private fun wordText(data: ByteArray): String = buildString {
    val parser = pull(data)
    var cells = 0
    var cellStarted = false
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> when (parser.name) {
                "tc" -> { cells++; if (cellStarted) append('\t'); cellStarted = true }
                "tr" -> cellStarted = false
            }
            XmlPullParser.TEXT -> append(parser.text)
            XmlPullParser.END_TAG -> when (parser.name) {
                "p" -> if (cells > 0) append(' ') else appendLine()
                "tc" -> { cells--; while (endsWith(' ')) setLength(length - 1) }
                "tr" -> appendLine()
                "t" -> Unit
            }
        }
        event = parser.next()
    }
}

/** Text events, a line break after each element named in [breaks]. */
private fun paragraphs(data: ByteArray, breaks: Set<String>): String = buildString {
    val parser = pull(data)
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        if (event == XmlPullParser.TEXT) append(parser.text).append(' ')
        if (event == XmlPullParser.END_TAG && parser.name in breaks) appendLine()
        event = parser.next()
    }
}

private fun spreadsheet(parts: Map<String, ByteArray>): String {
    // Shared strings: the text of each <si>, its phonetic runs (<rPh>) left out.
    val shared = mutableListOf<String>()
    parts["xl/sharedStrings.xml"]?.let { data ->
        val parser = pull(data)
        val current = StringBuilder()
        var phonetic = 0
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> if (parser.name == "rPh") phonetic++
                XmlPullParser.TEXT -> if (phonetic == 0) current.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "rPh" -> phonetic--
                    "si" -> { shared += current.toString(); current.setLength(0) }
                }
            }
            event = parser.next()
        }
    }
    // Sheets in the workbook's order with their names; without a workbook, by their number.
    val targets = mutableMapOf<String, String>()
    parts["xl/_rels/workbook.xml.rels"]?.let { data ->
        val parser = pull(data)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                val id = parser.getAttributeValue(null, "Id")
                val target = parser.getAttributeValue(null, "Target")
                if (id != null && target != null) targets[id] = "xl/" + target.removePrefix("/xl/").removePrefix("/")
            }
            event = parser.next()
        }
    }
    val sheets = mutableListOf<Pair<String, String>>()
    parts["xl/workbook.xml"]?.let { data ->
        val parser = pull(data)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                val id = (0 until parser.attributeCount).firstOrNull { parser.getAttributeName(it) == "id" }?.let { parser.getAttributeValue(it) }
                val path = id?.let { targets[it] }
                if (path != null && path in parts) sheets += parser.getAttributeValue(null, "name").orEmpty() to path
            }
            event = parser.next()
        }
    }
    val listed = sheets.map { it.second }.toSet()
    parts.keys.filter { it.matches(SHEET_PART) && it !in listed }
        .sortedBy { SHEET_PART.matchEntire(it)!!.groupValues[1].toLongOrNull() ?: Long.MAX_VALUE }
        .forEach { sheets += "" to it }
    return sheets.joinToString("\n\n") { (name, path) ->
        val rows = sheetRows(parts.getValue(path), shared).trimEnd()
        (if (name.isNotBlank()) "## $name\n" else "") + rows
    }.trim()
}

private const val MAX_SHEET_COLS = 512
private const val MAX_SHEET_CHARS = 2_000_000

/** One line per row, cells by their column (A, B, … AA) separated by tabs; empty trailing cells dropped. */
private fun sheetRows(data: ByteArray, shared: List<String>): String = buildString {
    val parser = pull(data)
    var row = sortedMapOf<Int, String>()
    var column = -1
    var type = ""
    var value = StringBuilder()
    var inline = StringBuilder()
    var inValue = false
    var inInline = 0
    var nextColumn = 0
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT && length < MAX_SHEET_CHARS) {
        when (event) {
            XmlPullParser.START_TAG -> when (parser.name) {
                "row" -> { row = sortedMapOf(); nextColumn = 0 }
                "c" -> {
                    val rAttr = parser.getAttributeValue(null, "r")
                    column = if (rAttr.isNullOrBlank()) nextColumn else columnOf(rAttr) ?: -1
                    type = parser.getAttributeValue(null, "t").orEmpty()
                    value = StringBuilder(); inline = StringBuilder()
                }
                "v" -> inValue = true
                "is" -> inInline++
            }
            XmlPullParser.TEXT -> if (inValue) value.append(parser.text) else if (inInline > 0) inline.append(parser.text)
            XmlPullParser.END_TAG -> when (parser.name) {
                "v" -> inValue = false
                "is" -> inInline--
                "c" -> {
                    val raw = value.toString()
                    val cell = when (type) {
                        "s" -> raw.trim().toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                        "inlineStr" -> inline.toString()
                        "b" -> if (raw.trim() == "1") "TRUE" else if (raw.isBlank()) "" else "FALSE"
                        else -> raw
                    }.replace('\t', ' ').replace('\n', ' ').trim()
                    if (cell.isNotEmpty() && column in 0 until 16_384) row[column] = cell
                    if (column >= 0) nextColumn = column + 1
                }
                "row" -> if (row.isNotEmpty()) {
                    val last = row.lastKey()
                    if (last < MAX_SHEET_COLS) {
                        appendLine((0..last).joinToString("\t") { row[it].orEmpty() })
                    } else {
                        val dense = (0 until MAX_SHEET_COLS).filter { it <= last }.joinToString("\t") { row[it].orEmpty() }
                        val tail = row.tailMap(MAX_SHEET_COLS).values.joinToString("\t")
                        appendLine(if (tail.isEmpty()) dense else "$dense\t$tail")
                    }
                }
            }
        }
        event = parser.next()
    }
}

/** «B7» → 1, «AA3» → 26; null for an invalid or out-of-range column reference. */
private fun columnOf(reference: String): Int? {
    var n = 0
    var letters = 0
    for (ch in reference) {
        if (ch !in 'A'..'Z') break
        n = n * 26 + (ch - 'A' + 1)
        letters++
        if (letters > 3 || n > 16_384) return null
    }
    return if (letters == 0) null else n - 1
}
