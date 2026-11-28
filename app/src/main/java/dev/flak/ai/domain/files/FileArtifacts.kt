package dev.flak.ai.domain.files

import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.json.JSONObject

/**
 * FILE-01…03 (the user, 2026-10-26: «користувач просить створити TXT-файл усієї розмови, але модель відмовляє»; «у кожному
 * режимі користувач має вміти попросити створити файл, отримати реальне вкладення»): the one place FlaK makes a file — for
 * the `create_file` and `export_conversation` tools of every chat and for the chat menu's export. A file is generated,
 * checked as its format (strict JSON, well-formed XML, a complete OOXML package, a PDF with its trailer), written whole to
 * FlaK's media folder and only then returned; a reply's card is made from what this returns.
 *
 * DOC and XLS (the binary Word 97 and Excel 97 formats) are not written: FlaK has no generator of them, and a DOCX or HTML
 * renamed `.doc` is no DOC. Asked for one, the tool says so and offers DOCX/XLSX ([Unsupported]).
 */
enum class FileFormat(val extension: String, val mime: String, val kind: Kind) {
    TXT("txt", "text/plain", Kind.TEXT),
    MD("md", "text/markdown", Kind.TEXT),
    JSON("json", "application/json", Kind.TEXT),
    CSV("csv", "text/csv", Kind.TABLE),
    TSV("tsv", "text/tab-separated-values", Kind.TABLE),
    HTML("html", "text/html", Kind.DOCUMENT),
    XML("xml", "application/xml", Kind.TEXT),
    YAML("yaml", "application/yaml", Kind.TEXT),
    RTF("rtf", "application/rtf", Kind.DOCUMENT),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", Kind.DOCUMENT),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", Kind.TABLE),
    PDF("pdf", "application/pdf", Kind.DOCUMENT),
    ;

    enum class Kind { TEXT, DOCUMENT, TABLE }

    companion object {
        /** What a tool or a file name names: «docx», «.DOCX», «yml», «markdown», «text». */
        fun of(name: String): FileFormat? = when (val v = name.trim().trimStart('.').lowercase()) {
            "yml" -> YAML
            "markdown" -> MD
            "text", "plain" -> TXT
            "htm" -> HTML
            else -> entries.firstOrNull { it.extension == v }
        }

        /** Formats FlaK knows by name but cannot write, with what it offers instead. */
        val UNSUPPORTED = mapOf("doc" to DOCX, "xls" to XLSX, "ppt" to null, "pptx" to null, "odt" to DOCX, "ods" to XLSX, "odp" to null)
    }
}

class UnsupportedFormat(val requested: String, val instead: FileFormat?) :
    IllegalArgumentException("FlaK cannot write .$requested files" + (instead?.let { "; it can write .${it.extension} (${it.name}) instead" } ?: "") +
        ". Supported: " + FileFormat.entries.joinToString { it.extension })

/** A file FlaK made: what a message's `files` entry and its card hold. */
data class Artifact(val id: String, val name: String, val mime: String, val size: Long, val path: String, val created: Long) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("mime", mime).put("size", size)
        .put("path", path).put("originalPath", path).put("generated", true).put("created", created)
}

object FileArtifacts {
    /** A generated file's limit: what a phone writes and shares without trouble (a chat's whole archive stays far under it). */
    const val MAX_BYTES = 40L * 1024 * 1024

    /** FlaK's media folder: what a backup carries and a restore puts back (Backup.kt), a temporary chat's cleanup deletes. */
    fun dir(filesDir: File) = File(filesDir, "media")

    /**
     * The bytes of [format] for [title] from [content] (Markdown or the format's own text) or [sheets] (tables).
     * Throws [IllegalArgumentException] with what is wrong when the content is not valid for the format.
     */
    fun render(format: FileFormat, title: String, content: String, sheets: List<Sheet>? = null): ByteArray {
        val bytes = when (format) {
            FileFormat.TXT, FileFormat.MD, FileFormat.YAML -> normalizedText(content).toByteArray(Charsets.UTF_8)
            FileFormat.JSON -> {
                val text = unfenced(content)
                StrictJson.parse(text)
                (text.trimEnd() + "\n").toByteArray(Charsets.UTF_8)
            }
            FileFormat.XML -> unfenced(content).also(::checkXml).toByteArray(Charsets.UTF_8)
            FileFormat.CSV, FileFormat.TSV -> {
                val sheet = (sheets ?: tablesOf(content)).first()
                Sheets.delimited(sheet, if (format == FileFormat.CSV) ',' else '\t')
            }
            FileFormat.XLSX -> Xlsx.write(title, sheets ?: tablesOf(content))
            FileFormat.HTML -> Html.write(title, MarkdownDocument.parse(content))
            FileFormat.RTF -> Rtf.write(MarkdownDocument.parse(content))
            FileFormat.DOCX -> Docx.write(title, MarkdownDocument.parse(content))
            FileFormat.PDF -> Pdf.write(MarkdownDocument.parse(content))
        }
        require(bytes.size <= MAX_BYTES) { "The file would be ${bytes.size} bytes; the limit is $MAX_BYTES" }
        verify(format, bytes)
        return bytes
    }

    /**
     * Writes [bytes] for the file the user knows as [name]: whole and synced to a part file, then renamed into place, so no
     * half-written file is ever listed. On the device it is `media/artifact-<id>.<ext>` (a backup keeps FlaK's media by
     * their own names); opening, saving and sharing give it [name].
     */
    fun store(filesDir: File, name: String, mime: String, bytes: ByteArray, now: Long = System.currentTimeMillis()): Artifact {
        val id = dev.flak.ai.data.uid()
        val folder = dir(filesDir).apply { mkdirs() }
        val ext = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(10)
        val target = File(folder, "artifact-$id" + if (ext.isBlank()) "" else ".$ext")
        val partial = File(folder, ".artifact-$id.part")
        java.io.FileOutputStream(partial).use { out -> out.write(bytes); out.fd.sync() }
        if (!partial.renameTo(target)) { partial.delete(); throw java.io.IOException("Could not write $name") }
        return Artifact(id, name, mime, target.length(), target.absolutePath, now)
    }

    /** LF line ends, no BOM: the text a user typed or a model wrote, every character of it. */
    fun normalizedText(content: String): String = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

    /** A model often wraps a JSON or XML file in a Markdown fence; the fence is no part of the file. */
    fun unfenced(content: String): String {
        val t = normalizedText(content).trim()
        val m = Regex("^```[\\w+-]*\\n([\\s\\S]*?)\\n```$").matchEntire(t)
        return m?.groupValues?.get(1) ?: t
    }

    /** The Markdown tables of [content] as sheets: a cell that is a plain number becomes a number, «00123» stays text. */
    fun tablesOf(content: String): List<Sheet> {
        val tables = MarkdownDocument.parse(content).filterIsInstance<Block.Table>()
        require(tables.isNotEmpty()) { "No table: give sheets (rows of cells) or a Markdown table" }
        val taken = mutableSetOf<String>()
        return tables.mapIndexed { i, t ->
            Sheet(Sheets.sheetName("", i, taken), (listOf(t.header) + t.rows).map { row -> row.map { Sheets.cell(typed(it.plain().trim())) } })
        }
    }

    private val NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?")
    private fun typed(v: String): Any = if (NUMBER.matches(v)) StrictJson.Num(v) else v

    private val DOCTYPE = Regex("<!(DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)

    private fun checkXml(text: String) {
        // No DTD or entity declaration at all: a file a model wrote must not reach the device's files or the network, here
        // or in the app that opens it. Read from the text, so it holds whatever parser the platform has: Android's ignores
        // the Apache feature below, and «<!DOCTYPE x [<!ENTITY e SYSTEM "file:///…">]>» passed on the device (FILE-06).
        require(!DOCTYPE.containsMatchIn(text)) { "XML with a DOCTYPE or ENTITY declaration is not written" }
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        factory.isExpandEntityReferences = false
        try {
            factory.newDocumentBuilder().apply { setErrorHandler(null) }.parse(org.xml.sax.InputSource(java.io.StringReader(text)))
        } catch (e: Exception) {
            throw IllegalArgumentException("Not well-formed XML: ${e.message}")
        }
    }

    /** The made file is its format: a broken one is never stored or offered. */
    fun verify(format: FileFormat, bytes: ByteArray) {
        when (format) {
            FileFormat.DOCX, FileFormat.XLSX -> {
                val names = mutableSetOf<String>()
                ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        names += e.name
                        if (e.name.endsWith(".xml") || e.name.endsWith(".rels")) checkXml(z.readBytes().toString(Charsets.UTF_8))
                    }
                }
                val main = if (format == FileFormat.DOCX) "word/document.xml" else "xl/workbook.xml"
                check("[Content_Types].xml" in names && "_rels/.rels" in names && main in names) { "Incomplete ${format.name} package" }
            }
            FileFormat.PDF -> {
                val head = String(bytes, 0, minOf(8, bytes.size), Charsets.ISO_8859_1)
                val tail = String(bytes, maxOf(0, bytes.size - 1024), minOf(1024, bytes.size), Charsets.ISO_8859_1)
                check(head.startsWith("%PDF-") && tail.contains("%%EOF")) { "The PDF was not written whole" }
            }
            FileFormat.RTF -> {
                val text = bytes.toString(Charsets.US_ASCII)
                var depth = 0
                var i = 0
                while (i < text.length) {
                    when (text[i]) { '\\' -> i++; '{' -> depth++; '}' -> depth-- }
                    check(depth >= 0) { "Unbalanced RTF" }
                    i++
                }
                check(text.startsWith("{\\rtf1") && depth == 0) { "Unbalanced RTF" }
            }
            else -> Unit
        }
    }
}
