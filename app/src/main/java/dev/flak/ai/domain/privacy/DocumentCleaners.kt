package dev.flak.ai.domain.privacy

import dev.flak.ai.domain.privacy.MetadataNotRemoved.Reason
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A tolerant pass over serialized XML: tags are found with their quoted attribute values (a `>` inside a value never ends a tag),
 * comments, CDATA and processing instructions are copied untouched, and only what a rule names changes. The document's text,
 * namespaces and order stay byte for byte, which a DOM round trip would not promise.
 */
internal class XmlRewrite(
    /** (element, attribute, value) → the new value, null to drop the attribute, or the same value to keep it. */
    val attribute: (String, String, String) -> String? = { _, _, v -> v },
    /** Elements removed with everything inside them. */
    val drop: Set<String> = emptySet(),
    /** Elements whose text is replaced. */
    val text: Map<String, String> = emptyMap(),
) {
    private val attr = Regex("([^\\s=/>]+)(\\s*=\\s*)(\"[^\"]*\"|'[^']*')")

    fun apply(xml: String): String {
        val out = StringBuilder(xml.length)
        var i = 0
        var dropDepth = 0
        var dropName = ""
        var textOf: String? = null
        while (i < xml.length) {
            val lt = xml.indexOf('<', i)
            if (lt < 0) { if (dropDepth == 0) out.append(textPart(xml.substring(i), textOf)); break }
            if (lt > i && dropDepth == 0) out.append(textPart(xml.substring(i, lt), textOf))
            val end = when {
                xml.startsWith("<!--", lt) -> xml.indexOf("-->", lt).let { if (it < 0) xml.length else it + 3 }
                xml.startsWith("<![CDATA[", lt) -> xml.indexOf("]]>", lt).let { if (it < 0) xml.length else it + 3 }
                xml.startsWith("<?", lt) -> xml.indexOf("?>", lt).let { if (it < 0) xml.length else it + 2 }
                xml.startsWith("<!", lt) -> xml.indexOf('>', lt).let { if (it < 0) xml.length else it + 1 }
                else -> tagEnd(xml, lt)
            }
            val raw = xml.substring(lt, end)
            i = end
            if (raw.startsWith("<!") || raw.startsWith("<?")) { if (dropDepth == 0) out.append(raw); continue }
            val closing = raw.startsWith("</")
            val selfClosing = raw.endsWith("/>")
            val name = raw.removePrefix("</").removePrefix("<").takeWhile { !it.isWhitespace() && it != '/' && it != '>' }
            if (dropDepth > 0) {
                if (name == dropName) { if (closing) dropDepth-- else if (!selfClosing) dropDepth++ }
                continue
            }
            if (!closing && name in drop) {
                if (!selfClosing) { dropDepth = 1; dropName = name }
                continue
            }
            if (closing) {
                if (name == textOf) textOf = null
                out.append(raw)
                continue
            }
            val changed = attr.replace(raw) { m ->
                val a = m.groupValues[1]
                val quoted = m.groupValues[3]
                val value = quoted.substring(1, quoted.length - 1)
                when (val next = attribute(name, a, value)) {
                    null -> ""
                    value -> m.value
                    else -> "$a${m.groupValues[2]}${quoted[0]}$next${quoted[0]}"
                }
            }
            // A dropped attribute leaves its space behind: only a changed tag is tidied, an untouched one stays byte for byte.
            out.append(if (changed == raw) raw else changed.replace(Regex("\\s+(?=/?>$)"), ""))
            if (!selfClosing && name in text) textOf = name
        }
        return out.toString()
    }

    private fun textPart(t: String, inside: String?): String = if (inside != null && t.isNotBlank()) text.getValue(inside) else t

    private fun tagEnd(xml: String, from: Int): Int {
        var q = 0.toChar()
        var j = from + 1
        while (j < xml.length) {
            val c = xml[j]
            if (q != 0.toChar()) { if (c == q) q = 0.toChar() }
            else if (c == '"' || c == '\'') q = c
            else if (c == '>') return j + 1
            j++
        }
        return xml.length
    }
}

/**
 * DOCX, XLSX, PPTX and their macro and template variants; ODT, ODS, ODP and the rest of OpenDocument. The package is written
 * again entry by entry: the document properties are replaced by empty ones, authors of comments and revisions become «Author»,
 * revision ids, document variables, absolute paths and printer settings go, embedded pictures are cleaned, and every entry gets
 * the same neutral time. A signed package is never changed (its signature would break): see [MetadataSanitizer].
 */
internal object ZipDocCleaner {
    private const val MAX_ENTRIES = 5_000
    private const val MAX_ENTRY = 64L * 1024 * 1024
    private const val MAX_TOTAL = 256L * 1024 * 1024
    private const val AUTHOR = "Author"

    private val CORE = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:dcmitype="http://purl.org/dc/dcmitype/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"></cp:coreProperties>"""
    private val APP = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties" xmlns:vt="http://schemas.openxmlformats.org/officeDocument/2006/docPropsVTypes"></Properties>"""
    private val CUSTOM = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/custom-properties" xmlns:vt="http://schemas.openxmlformats.org/officeDocument/2006/docPropsVTypes"></Properties>"""

    private fun odfMeta(version: String) = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-meta xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:meta="urn:oasis:names:tc:opendocument:xmlns:meta:1.0" xmlns:dc="http://purl.org/dc/elements/1.1/" office:version="$version"><office:meta/></office:document-meta>"""
    private fun odfSettings(version: String) = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-settings xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:config="urn:oasis:names:tc:opendocument:xmlns:config:1.0" office:version="$version"/>"""

    private val coreCategories = mapOf(
        "dc:creator" to MetaCategory.PEOPLE, "cp:lastModifiedBy" to MetaCategory.PEOPLE, "dcterms:created" to MetaCategory.DATES,
        "dcterms:modified" to MetaCategory.DATES, "cp:lastPrinted" to MetaCategory.DATES, "dc:title" to MetaCategory.DESCRIPTION,
        "dc:subject" to MetaCategory.DESCRIPTION, "dc:description" to MetaCategory.DESCRIPTION, "cp:keywords" to MetaCategory.DESCRIPTION,
        "cp:category" to MetaCategory.DESCRIPTION, "cp:contentStatus" to MetaCategory.DESCRIPTION, "cp:revision" to MetaCategory.IDS,
        "dc:identifier" to MetaCategory.IDS, "dc:language" to MetaCategory.CUSTOM,
        "Application" to MetaCategory.SOFTWARE, "AppVersion" to MetaCategory.SOFTWARE, "Company" to MetaCategory.PEOPLE,
        "Manager" to MetaCategory.PEOPLE, "Template" to MetaCategory.PATHS, "TotalTime" to MetaCategory.DATES, "HyperlinkBase" to MetaCategory.PATHS,
        "meta:initial-creator" to MetaCategory.PEOPLE, "meta:creation-date" to MetaCategory.DATES, "dc:date" to MetaCategory.DATES,
        "meta:generator" to MetaCategory.SOFTWARE, "meta:editing-cycles" to MetaCategory.IDS, "meta:editing-duration" to MetaCategory.DATES,
        "meta:keyword" to MetaCategory.DESCRIPTION, "meta:user-defined" to MetaCategory.CUSTOM, "meta:template" to MetaCategory.PATHS,
        "meta:print-date" to MetaCategory.DATES, "meta:printed-by" to MetaCategory.PEOPLE, "property" to MetaCategory.CUSTOM,
    )

    /** Which categories a properties part names with a value. */
    private fun propertiesFound(xml: String): Set<MetaCategory> = coreCategories.filter { (el, _) ->
        val e = Regex.escape(el)
        Regex("<$e\\b[^>]*>\\s*[^<\\s][^<]*<").containsMatchIn(xml) || Regex("<$e\\b[^>]*\\b(name|xlink:href|meta:name)=").containsMatchIn(xml)
    }.values.toSet()

    private val PATH_TARGET = Regex("""Target="((?:file:/|[A-Za-z]:\\|\\\\)[^"]*)"""")

    fun clean(b: ByteArray, name: String = "", depth: Int = 0): Cleaned {
        val entries = read(b)
        val names = entries.map { it.first.name }
        val odf = names.firstOrNull() == "mimetype" && String(entries.first().second, Charsets.ISO_8859_1).startsWith("application/vnd.oasis.opendocument")
        val ooxml = "[Content_Types].xml" in names
        val format = when { odf -> FileFormat.ODF; ooxml -> FileFormat.OOXML; else -> throw MetadataNotRemoved(Reason.UNSUPPORTED, FileFormat.ZIP, "not an office package") }
        if (names.any { it.startsWith("_xmlsignatures/") || it == "META-INF/documentsignatures.xml" || it == "META-INF/macrosignatures.xml" })
            throw MetadataNotRemoved(Reason.SIGNED, format)
        if (odf && entries.firstOrNull { it.first.name == "META-INF/manifest.xml" }?.second?.let { String(it, Charsets.UTF_8) }?.contains("encryption-data") == true)
            throw MetadataNotRemoved(Reason.ENCRYPTED, format)
        val removed = mutableSetOf<MetaCategory>()
        val notes = mutableListOf<String>()
        var partial = false
        val version = if (odf) entries.firstOrNull { it.first.name == "content.xml" }?.second?.let { Regex("office:version=\"([^\"]+)\"").find(String(it, Charsets.UTF_8))?.groupValues?.get(1) } ?: "1.3" else ""
        val out = ByteArrayOutputStream(b.size)
        ZipOutputStream(out).use { zip ->
            zip.setComment(null)
            for ((entry, data) in entries) {
                val path = entry.name
                val lower = path.lowercase()
                val base = lower.substringAfterLast('/')
                val cleaned: ByteArray = when {
                    entry.isDirectory -> data
                    ooxml && lower == "docprops/core.xml" -> { removed += propertiesFound(text(data)); CORE.toByteArray() }
                    ooxml && lower == "docprops/app.xml" -> { removed += propertiesFound(text(data)); APP.toByteArray() }
                    ooxml && lower == "docprops/custom.xml" -> { if ("<property" in text(data)) removed += MetaCategory.CUSTOM; CUSTOM.toByteArray() }
                    odf && base == "meta.xml" -> { removed += propertiesFound(text(data)); odfMeta(version).toByteArray() }
                    odf && lower == "settings.xml" -> {
                        if (Regex("Printer(Name|Setup)\"[^>]*>[^<]+<").containsMatchIn(text(data))) removed += MetaCategory.DEVICE
                        odfSettings(version).toByteArray()
                    }
                    lower.endsWith(".rels") -> rels(text(data), removed).toByteArray()
                    lower.endsWith(".xml") || lower.endsWith(".vml") -> xml(path, text(data), odf, removed, notes).toByteArray()
                    base.matches(Regex(".*\\.(jpe?g|png|gif|webp|svg)")) -> runCatching { MetadataSanitizer.cleanImageBytes(data, base) }.fold(
                        { it.report.removed.forEach { c -> removed += c }; it.bytes },
                        { partial = true; if ("embedded-image" !in notes) notes += "embedded-image"; data },
                    )
                    base.matches(Regex(".*\\.(docx|docm|xlsx|xlsm|pptx|pptm|odt|ods|odp|odg)")) && depth < 2 -> runCatching { clean(data, base, depth + 1) }.fold(
                        { it.report.removed.forEach { c -> removed += c }; it.bytes },
                        { partial = true; if ("embedded-document" !in notes) notes += "embedded-document"; data },
                    )
                    base.endsWith(".bin") && "embeddings" in lower || base.matches(Regex(".*\\.(tiff?|ole|xls|doc|ppt)")) -> {
                        partial = true
                        if ("embedded-object" !in notes) notes += "embedded-object"
                        data
                    }
                    else -> data
                }
                val e = ZipEntry(path)
                e.time = DOS_EPOCH
                if (entry.method == ZipEntry.STORED) {
                    e.method = ZipEntry.STORED
                    e.size = cleaned.size.toLong()
                    e.compressedSize = cleaned.size.toLong()
                    e.crc = CRC32().apply { update(cleaned) }.value
                }
                zip.putNextEntry(e)
                zip.write(cleaned)
                zip.closeEntry()
            }
        }
        removed += MetaCategory.DATES // every entry's time in the package
        if (names.any { it.contains("comments", ignoreCase = true) || it.contains("threadedComments") }) notes += "comments-text"
        return Cleaned(out.toByteArray(), MetadataReport(format, removed, notes = notes.distinct(), partial = partial, name = name))
    }

    private fun text(b: ByteArray) = String(b, Charsets.UTF_8)

    private fun read(b: ByteArray): List<Pair<ZipEntry, ByteArray>> {
        val list = mutableListOf<Pair<ZipEntry, ByteArray>>()
        var total = 0L
        runCatching {
            ZipInputStream(ByteArrayInputStream(b)).use { zip ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (list.size >= MAX_ENTRIES) throw MetadataNotRemoved(Reason.TOO_LARGE, FileFormat.ZIP, "entries")
                    if (e.name.contains("..") || e.name.startsWith("/")) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.ZIP, "entry path")
                    val data = ByteArrayOutputStream()
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        data.write(buf, 0, n)
                        total += n
                        if (data.size() > MAX_ENTRY || total > MAX_TOTAL) throw MetadataNotRemoved(Reason.TOO_LARGE, FileFormat.ZIP, "uncompressed size")
                    }
                    list += e to data.toByteArray()
                }
            }
        }.onFailure { if (it is MetadataNotRemoved) throw it else throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.ZIP, it.javaClass.simpleName) }
        if (list.isEmpty()) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.ZIP, "empty")
        return list
    }

    /** A relationship to a local file (a template, a linked file) keeps only the file's name, never the folder it was in. */
    private fun rels(xml: String, removed: MutableSet<MetaCategory>): String = PATH_TARGET.replace(xml) { m ->
        removed += MetaCategory.PATHS
        "Target=\"${m.groupValues[1].substringAfterLast('/').substringAfterLast('\\')}\""
    }

    private fun xml(path: String, xml: String, odf: Boolean, removed: MutableSet<MetaCategory>, notes: MutableList<String>): String {
        val lower = path.lowercase()
        val identityPart = "persons/" in lower || "commentauthors" in lower || lower.endsWith("authors.xml") || "people.xml" in lower
        val rewrite = XmlRewrite(
            attribute = { el, a, v ->
                val local = a.substringAfter(':')
                val prefix = a.substringBefore(':', "")
                when {
                    v.isEmpty() -> v
                    local == "author" || local == "userName" -> { removed += MetaCategory.PEOPLE; AUTHOR }
                    local == "initials" -> { removed += MetaCategory.PEOPLE; "A" }
                    local == "userId" || local == "providerId" -> { removed += MetaCategory.PEOPLE; "" }
                    identityPart && (local == "name" || local == "displayName") -> { removed += MetaCategory.PEOPLE; AUTHOR }
                    prefix == "w" && local == "date" || local == "dateUtc" -> { removed += MetaCategory.DATES; null }
                    (local == "dt" || local == "created") && ("comment" in lower) -> { removed += MetaCategory.DATES; "1980-01-01T00:00:00Z" }
                    prefix == "w" && local.startsWith("rsid") -> { removed += MetaCategory.IDS; null }
                    a == "officeooo:rsid" || a == "officeooo:paragraph-rsid" -> { removed += MetaCategory.IDS; null }
                    a == "xlink:href" && odf && (v.startsWith("file:") || Regex("^/[A-Za-z]:|^[A-Za-z]:").containsMatchIn(v)) -> {
                        removed += MetaCategory.PATHS; v.substringAfterLast('/').substringAfterLast('\\')
                    }
                    else -> v
                }
            },
            drop = setOf("w:rsids", "w:docVars", "w15:docId", "w14:docId", "w15:presenceInfo", "x15ac:absPath", "w:attachedTemplate"),
            text = if (odf) mapOf("dc:creator" to AUTHOR, "dc:date" to "1980-01-01T00:00:00", "meta:creator-initials" to "A", "loext:sender-initials" to "A")
            else mapOf("author" to AUTHOR),
        )
        val result = rewrite.apply(xml)
        if (result != xml) {
            if (Regex("<(w:rsids|w15:docId|w14:docId)\\b").containsMatchIn(xml)) removed += MetaCategory.IDS
            if ("<w:docVars" in xml) removed += MetaCategory.CUSTOM
            if ("<x15ac:absPath" in xml || "<w:attachedTemplate" in xml) removed += MetaCategory.PATHS
            if ("<w15:presenceInfo" in xml) removed += MetaCategory.PEOPLE
            if (odf && ("<dc:creator" in xml || "<dc:date" in xml)) removed += setOf(MetaCategory.PEOPLE, MetaCategory.DATES)
        }
        if (!odf && Regex("<author>\\s*[^<\\s]").containsMatchIn(xml)) removed += MetaCategory.PEOPLE
        if (Regex("<(w:ins|w:del|text:changed-region|office:annotation|w:comment)\\b").containsMatchIn(xml)) notes += "revisions-text"
        return result
    }
}

/** RTF: the {\info} group, the generator, revision authors and times, rsids and user properties go; the text stays. */
internal object RtfCleaner {
    fun clean(b: ByteArray, name: String = ""): Cleaned {
        var t = String(b, Charsets.ISO_8859_1)
        if (!t.startsWith("{\\rtf")) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.RTF, "header")
        val removed = mutableSetOf<MetaCategory>()
        fun group(start: Int): Int {
            var depth = 0
            var i = start
            while (i < t.length) {
                when (t[i]) {
                    '\\' -> i++
                    '{' -> depth++
                    '}' -> { depth--; if (depth == 0) return i + 1 }
                }
                i++
            }
            throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.RTF, "unbalanced group")
        }
        fun cut(open: Regex, cats: Set<MetaCategory>, replacement: String = "") {
            while (true) {
                val m = open.find(t) ?: return
                val end = group(m.range.first)
                val inner = t.substring(m.range.first, end)
                removed += cats.ifEmpty { TextMeta.categories(inner) }
                t = t.substring(0, m.range.first) + replacement + t.substring(end)
                if (replacement.isNotEmpty() && t.indexOf(replacement) == m.range.first && open.find(t)?.range?.first == m.range.first) return
            }
        }
        cut(Regex("\\{\\\\info\\b"), setOf(MetaCategory.PEOPLE, MetaCategory.DATES, MetaCategory.DESCRIPTION))
        cut(Regex("\\{\\\\\\*\\\\generator\\b"), setOf(MetaCategory.SOFTWARE))
        cut(Regex("\\{\\\\\\*\\\\rsidtbl\\b"), setOf(MetaCategory.IDS))
        cut(Regex("\\{\\\\\\*\\\\userprops\\b"), setOf(MetaCategory.CUSTOM))
        cut(Regex("\\{\\\\\\*\\\\revtbl\\b"), setOf(MetaCategory.PEOPLE), "{\\*\\revtbl {Unknown;}}")
        val dates = Regex("\\\\revdttm(del)?-?\\d+ ?")
        if (dates.containsMatchIn(t)) { removed += MetaCategory.DATES; t = dates.replace(t, "") }
        val rsids = Regex("\\\\(insrsid|charrsid|sectrsid|pararsid|delrsid|tblrsid|styrsid|rsid|rsidroot)\\d+ ?")
        if (rsids.containsMatchIn(t)) { removed += MetaCategory.IDS; t = rsids.replace(t, "") }
        return Cleaned(t.toByteArray(Charsets.ISO_8859_1), MetadataReport(FileFormat.RTF, removed, name = name))
    }
}

/** 1980-01-01 00:00 local time, the earliest time a ZIP entry can hold: no entry tells when the file was made or cleaned. */
private val DOS_EPOCH: Long = java.util.GregorianCalendar(1980, 0, 1).timeInMillis
