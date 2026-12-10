package dev.flak.ai.domain.privacy

import dev.flak.ai.domain.privacy.MetadataNotRemoved.Reason
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * PDF, changed in place without moving a byte: the cross-reference table keeps pointing at every object, so the document opens
 * as before. The Info dictionary's entries become spaces, the file ids zeros, every XMP packet a minimal empty one, markup
 * annotations lose their author and times, JPEG pictures their EXIF, and private application data goes. Object streams are
 * inflated, cleaned and written again within their old length. An encrypted or signed PDF is never changed.
 */
internal object PdfCleaner {
    const val LIMIT = 48L * 1024 * 1024
    private const val MINIMAL_XMP = "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?><x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
        "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"/></x:xmpmeta><?xpacket end=\"w\"?>"
    private val MARKUP = setOf("/Text", "/FreeText", "/Line", "/Square", "/Circle", "/Polygon", "/PolyLine", "/Highlight", "/Underline",
        "/Squiggly", "/StrikeOut", "/Stamp", "/Caret", "/Ink", "/Popup", "/FileAttachment", "/Sound", "/Redact")
    private val INFO_KEYS = mapOf(
        "Author" to MetaCategory.PEOPLE, "Creator" to MetaCategory.SOFTWARE, "Producer" to MetaCategory.SOFTWARE,
        "CreationDate" to MetaCategory.DATES, "ModDate" to MetaCategory.DATES, "Title" to MetaCategory.DESCRIPTION,
        "Subject" to MetaCategory.DESCRIPTION, "Keywords" to MetaCategory.DESCRIPTION, "Trapped" to MetaCategory.CUSTOM,
    )

    private class Entry(val key: String, val keyAt: Int, val valueAt: Int, val end: Int)

    /** PDF tokens over a Latin-1 view of the bytes (one char per byte, so an index is a byte offset). */
    private class Lexer(val t: CharSequence) {
        fun ws(from: Int): Int {
            var i = from
            while (i < t.length) {
                val c = t[i]
                if (c == '%') { while (i < t.length && t[i] != '\n' && t[i] != '\r') i++; continue }
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\u000C' || c == '\u0000') i++ else break
            }
            return i
        }

        private fun delimiter(c: Char) = c in "()<>[]{}/%" || c.isWhitespace() || c == '\u0000'

        /** The end of the value that starts at [from] (after whitespace). */
        fun value(from: Int, depth: Int = 0): Int {
            if (depth > 64) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "nesting")
            val i = ws(from)
            if (i >= t.length) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "value past the end")
            return when (t[i]) {
                '(' -> string(i)
                '<' -> if (i + 1 < t.length && t[i + 1] == '<') dict(i, depth).second else t.indexOf('>', i).let { if (it < 0) bad() else it + 1 }
                '[' -> {
                    var j = i + 1
                    while (true) {
                        j = ws(j)
                        if (j >= t.length) bad()
                        if (t[j] == ']') return j + 1
                        j = value(j, depth + 1)
                    }
                    @Suppress("UNREACHABLE_CODE") j
                }
                '/' -> { var j = i + 1; while (j < t.length && !delimiter(t[j])) j++; j }
                else -> {
                    var j = i
                    while (j < t.length && !delimiter(t[j])) j++
                    if (j == i) bad()
                    // «12 0 R» is one value.
                    val a = ws(j)
                    var k = a
                    while (k < t.length && t[k].isDigit()) k++
                    if (k > a && t.substring(i, j).all(Char::isDigit)) {
                        val r = ws(k)
                        if (r < t.length && t[r] == 'R' && (r + 1 >= t.length || delimiter(t[r + 1]))) return r + 1
                    }
                    j
                }
            }
        }

        fun string(from: Int): Int {
            var depth = 0
            var i = from
            while (i < t.length) {
                when (t[i]) {
                    '\\' -> i++
                    '(' -> depth++
                    ')' -> { depth--; if (depth == 0) return i + 1 }
                }
                i++
            }
            bad()
        }

        /** Entries of the dictionary at [from] («<<») and the index after its «>>». */
        fun dict(from: Int, depth: Int = 0): Pair<List<Entry>, Int> {
            val entries = mutableListOf<Entry>()
            var i = from + 2
            while (true) {
                i = ws(i)
                if (i + 1 >= t.length) bad()
                if (t[i] == '>' && t[i + 1] == '>') return entries to i + 2
                if (t[i] != '/') bad()
                var k = i + 1
                while (k < t.length && !delimiter(t[k])) k++
                val key = t.substring(i + 1, k)
                val v = ws(k)
                val end = value(v, depth + 1)
                entries += Entry(key, i, v, end)
                i = end
            }
        }

        fun bad(): Nothing = throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "syntax")
    }

    private class Doc(val src: ByteArray) {
        val out = src.copyOf()
        val t = String(src, Charsets.ISO_8859_1)
        val lex = Lexer(t)
        val removed = mutableSetOf<MetaCategory>()
        val notes = mutableListOf<String>()
        var partial = false
        val objects: Map<Long, List<Int>> = Regex("(?<![0-9])(\\d+)\\s+(\\d+)\\s+obj\\b").findAll(t)
            .groupBy({ it.groupValues[1].toLong() }, { it.range.last + 1 })

        fun fill(from: Int, to: Int, c: Char) { for (k in from until to) out[k] = c.code.toByte() }
        fun put(at: Int, bytes: ByteArray) = System.arraycopy(bytes, 0, out, at, bytes.size)
        fun text(e: Entry) = t.substring(e.valueAt, e.end).trim()
    }

    fun clean(b: ByteArray, name: String = ""): Cleaned {
        val f = FileFormat.PDF
        if (b.size > LIMIT) throw MetadataNotRemoved(Reason.TOO_LARGE, f)
        val d = Doc(b)
        if (!d.t.substring(0, minOf(1024, d.t.length)).contains("%PDF-")) throw MetadataNotRemoved(Reason.MALFORMED, f, "header")
        if (Regex("/Encrypt\\s*(\\d+\\s+\\d+\\s+R|<<)").containsMatchIn(d.t)) throw MetadataNotRemoved(Reason.ENCRYPTED, f)
        if (Regex("/ByteRange\\s*\\[").containsMatchIn(d.t) || Regex("/Type\\s*/DocTimeStamp").containsMatchIn(d.t)) throw MetadataNotRemoved(Reason.SIGNED, f)
        val infoRefs = Regex("/Info\\s+(\\d+)\\s+\\d+\\s+R").findAll(d.t).map { it.groupValues[1].toLong() }.toSet()

        // The trailer's own /Info << … >> and /ID [ … ].
        Regex("/Info\\s*<<").findAll(d.t).forEach { m -> blankInfo(d, d.lex.dict(m.range.last - 1).first) }
        Regex("/ID\\s*\\[").findAll(d.t).forEach { m -> zeroIds(d, m.range.last) }

        for ((num, starts) in d.objects) for (start in starts) {
            val at = d.lex.ws(start)
            if (!d.t.startsWith("<<", at)) {
                // A bare string object an Info entry points at.
                if (at < d.t.length && (d.t[at] == '(' || d.t[at] == '<') && referencedByInfo(d, num)) blankString(d, at, d.lex.value(at))
                continue
            }
            val (entries, dictEnd) = runCatching { d.lex.dict(at) }.getOrNull() ?: continue
            val keys = entries.associateBy { it.key }
            if (num in infoRefs) blankInfo(d, entries)
            object_(d, entries)
            val type = keys["Type"]?.let(d::text)
            val subtype = keys["Subtype"]?.let(d::text)
            val stream = streamAfter(d, dictEnd)
            when {
                stream == null -> {}
                type == "/Metadata" -> replaceXmp(d, keys, stream)
                type == "/ObjStm" -> objectStream(d, keys, stream, infoRefs)
                subtype == "/Image" && keys["Filter"]?.let(d::text)?.removeSurrounding("[", "]")?.trim() == "/DCTDecode" -> jpegSegments(d, stream)
                type == "/EmbeddedFile" -> { d.partial = true; if ("embedded-file" !in d.notes) d.notes += "embedded-file" }
            }
        }
        return Cleaned(d.out, MetadataReport(f, d.removed, notes = d.notes, partial = d.partial, name = name))
    }

    private fun referencedByInfo(d: Doc, num: Long): Boolean =
        Regex("/Info\\s+(\\d+)\\s+\\d+\\s+R").findAll(d.t).any { info ->
            val n = info.groupValues[1].toLong()
            d.objects[n].orEmpty().any { s ->
                val at = d.lex.ws(s)
                d.t.startsWith("<<", at) && runCatching { d.lex.dict(at).first }.getOrDefault(emptyList()).any { e -> Regex("^$num\\s+\\d+\\s+R$").matches(d.text(e)) }
            }
        }

    /** The Info dictionary keeps its brackets; every entry in it becomes spaces. */
    private fun blankInfo(d: Doc, entries: List<Entry>) {
        for (e in entries) {
            if (d.text(e).isNotBlank() && d.text(e) != "()") d.removed += INFO_KEYS[e.key] ?: MetaCategory.CUSTOM
            d.fill(e.keyAt, e.end, ' ')
        }
    }

    private fun blankString(d: Doc, from: Int, to: Int) {
        if (to - from > 2) d.fill(from + 1, to - 1, ' ')
    }

    private fun zeroIds(d: Doc, arrayAt: Int) {
        val end = runCatching { d.lex.value(arrayAt) }.getOrNull() ?: return
        var i = arrayAt + 1
        while (true) {
            i = d.lex.ws(i)
            if (i >= end - 1) break
            val e = d.lex.value(i)
            if (d.t[i] == '<' || d.t[i] == '(') {
                for (k in i + 1 until e - 1) if (d.t[k].isLetterOrDigit() || d.t[i] == '(') d.out[k] = '0'.code.toByte()
                d.removed += MetaCategory.IDS
            }
            i = e
        }
    }

    /** Every dictionary: markup annotations lose their author and times, private application data goes. */
    private fun object_(d: Doc, entries: List<Entry>, buffer: ByteArray = d.out, text: CharSequence = d.t) {
        val keys = entries.associateBy { it.key }
        val type = keys["Type"]?.let { text.substring(it.valueAt, it.end).trim() }
        val subtype = keys["Subtype"]?.let { text.substring(it.valueAt, it.end).trim() }
        // DAT-12 (audit 9.5.0): only markup carries an author in /T; a form field's (/Widget) /T is its name, and blanking it merged fields.
        if (subtype in MARKUP || (type == "/Annot" && subtype == null)) {
            for (k in listOf("T", "M", "CreationDate")) keys[k]?.let { e ->
                val v = text.substring(e.valueAt, e.end).trim()
                if (v.length > 2 && (v[0] == '(' || v[0] == '<')) {
                    for (i in e.valueAt + 1 until e.end - 1) buffer[i] = ' '.code.toByte()
                    d.removed += if (k == "T") MetaCategory.PEOPLE else MetaCategory.DATES
                }
            }
            if ("Contents" in keys && "comments-text" !in d.notes) d.notes += "comments-text"
        }
        keys["PieceInfo"]?.let { e -> for (i in e.keyAt until e.end) buffer[i] = ' '.code.toByte(); d.removed += MetaCategory.CUSTOM }
    }

    private class Stream(val lengthEntry: Entry?, val data: Int, val length: Int)

    private fun streamAfter(d: Doc, dictEnd: Int): Stream? {
        val i = d.lex.ws(dictEnd)
        if (!d.t.startsWith("stream", i)) return null
        var data = i + 6
        if (d.t.startsWith("\r\n", data)) data += 2 else if (data < d.t.length && (d.t[data] == '\n' || d.t[data] == '\r')) data++
        // The dictionary before «stream» is re-read for its /Length (direct or an object).
        return Stream(null, data, -1)
    }

    private fun length(d: Doc, keys: Map<String, Entry>, s: Stream): Pair<Int, () -> Pair<Int, Int>> {
        val e = keys["Length"] ?: throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "stream without length")
        val v = d.text(e)
        Regex("^(\\d+)\\s+\\d+\\s+R$").find(v)?.let { ref ->
            val at = d.objects[ref.groupValues[1].toLong()]?.lastOrNull() ?: throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "length object")
            val from = d.lex.ws(at)
            var to = from
            while (to < d.t.length && d.t[to].isDigit()) to++
            return d.t.substring(from, to).toInt() to { from to to }
        }
        val from = d.lex.ws(e.valueAt)
        return v.toInt() to { from to e.end }
    }

    /** A stream that got shorter: its /Length is written in the old number's place, the freed bytes become line ends. */
    private fun rewriteStream(d: Doc, keys: Map<String, Entry>, s: Stream, oldLength: Int, data: ByteArray) {
        if (data.size > oldLength) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "cleaned stream does not fit")
        val (from, to) = length(d, keys, s).second()
        val number = data.size.toString()
        if (number.length > to - from) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "length field")
        d.put(from, number.padEnd(to - from, ' ').toByteArray(Charsets.ISO_8859_1))
        d.put(s.data, data)
        d.fill(s.data + data.size, s.data + oldLength, '\n')
    }

    private fun filter(d: Doc, keys: Map<String, Entry>): String? {
        if (keys["DecodeParms"] != null) return "parms"
        return keys["Filter"]?.let { d.text(it).removeSurrounding("[", "]").trim() }
    }

    private fun replaceXmp(d: Doc, keys: Map<String, Entry>, s: Stream) {
        val (len, _) = length(d, keys, s)
        if (s.data + len > d.src.size) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "metadata stream")
        val raw = d.src.copyOfRange(s.data, s.data + len)
        when (filter(d, keys)) {
            null -> {
                d.removed += TextMeta.categories(String(raw, Charsets.UTF_8))
                val packet = MINIMAL_XMP.toByteArray(Charsets.UTF_8)
                if (packet.size <= len) { d.put(s.data, packet); d.fill(s.data + packet.size, s.data + len, ' ') } else d.fill(s.data, s.data + len, ' ')
            }
            "/FlateDecode" -> {
                d.removed += TextMeta.categories(String(inflate(raw), Charsets.UTF_8))
                rewriteStream(d, keys, s, len, deflate(MINIMAL_XMP.toByteArray(Charsets.UTF_8)))
            }
            else -> throw MetadataNotRemoved(Reason.UNSUPPORTED, FileFormat.PDF, "metadata filter")
        }
    }

    private fun objectStream(d: Doc, keys: Map<String, Entry>, s: Stream, infoRefs: Set<Long>) {
        if (filter(d, keys) != "/FlateDecode") throw MetadataNotRemoved(Reason.UNSUPPORTED, FileFormat.PDF, "object stream filter")
        val (len, _) = length(d, keys, s)
        if (len < 0 || s.data + len > d.src.size) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "object stream")
        val plain = inflate(d.src.copyOfRange(s.data, s.data + len))
        val text = String(plain, Charsets.ISO_8859_1)
        val first = keys["First"]?.let { d.text(it).toIntOrNull() }?.takeIf { it in 0..text.length }
            ?: throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "object stream")
        val n = keys["N"]?.let { d.text(it).toIntOrNull() }?.coerceAtLeast(0) ?: 0
        val numbers = Regex("\\d+").findAll(text.substring(0, first)).mapNotNull { it.value.toLongOrNull() }.toList()
        val lex = Lexer(text)
        val buffer = plain.copyOf()
        for (k in 0 until minOf(n, numbers.size / 2)) {
            val num = numbers[2 * k]
            val offset = first + numbers[2 * k + 1]
            if (offset !in 0L until text.length.toLong()) continue
            val at = lex.ws(offset.toInt())
            if (at !in 0 until text.length || !text.startsWith("<<", at)) continue
            val entries = runCatching { lex.dict(at).first }.getOrNull() ?: continue
            if (num in infoRefs) for (e in entries) {
                if (e.end <= text.length && e.end <= buffer.size) {
                    if (text.substring(e.valueAt, e.end).trim().let { it.isNotBlank() && it != "()" }) d.removed += INFO_KEYS[e.key] ?: MetaCategory.CUSTOM
                    for (i in e.keyAt until e.end) buffer[i] = ' '.code.toByte()
                }
            }
            object_(d, entries, buffer, text)
        }
        if (!plain.contentEquals(buffer)) rewriteStream(d, keys, s, len, deflate(buffer))
    }

    /** EXIF, XMP, IPTC and comments inside a JPEG picture keep their segment and length; their bytes become zeros. */
    private fun jpegSegments(d: Doc, s: Stream) {
        var i = s.data
        val end = d.src.size
        if (i + 2 > end || (d.src[i].toInt() and 0xFF) != 0xFF || (d.src[i + 1].toInt() and 0xFF) != 0xD8) return
        i += 2
        while (i + 4 <= end) {
            if ((d.src[i].toInt() and 0xFF) != 0xFF) return
            val m = d.src[i + 1].toInt() and 0xFF
            if (m == 0xDA || m == 0xD9) return
            val len = ((d.src[i + 2].toInt() and 0xFF) shl 8) or (d.src[i + 3].toInt() and 0xFF)
            if (len < 2 || i + 2 + len > end) return
            if (m == 0xE1 || m == 0xED || m == 0xEC || m == 0xEB || m == 0xFE) {
                val p = i + 4
                d.removed += if (m == 0xE1 && p + 6 <= i + 2 + len && d.src.startsWithAt(p, "Exif\u0000\u0000"))
                    Tiff.read(d.src.copyOfRange(p + 6, i + 2 + len)).categories.ifEmpty { setOf(MetaCategory.CUSTOM) }
                else setOf(MetaCategory.CUSTOM)
                d.fill(p, i + 2 + len, '\u0000')
            }
            i += 2 + len
        }
    }

    private fun inflate(data: ByteArray): ByteArray {
        val inf = Inflater()
        inf.setInput(data)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        try {
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > LIMIT) throw MetadataNotRemoved(Reason.TOO_LARGE, FileFormat.PDF, "stream")
            }
        } catch (e: java.util.zip.DataFormatException) {
            throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.PDF, "stream data")
        } finally {
            inf.end()
        }
        return out.toByteArray()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val def = Deflater(Deflater.BEST_COMPRESSION)
        return try {
            def.setInput(data)
            def.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (!def.finished()) out.write(buf, 0, def.deflate(buf))
            out.toByteArray()
        } finally {
            def.end()
        }
    }
}
