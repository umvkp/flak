package dev.flak.ai.domain.privacy

import java.io.ByteArrayInputStream
import java.util.zip.Inflater
import java.util.zip.ZipInputStream

/**
 * The second, independent look at a cleaned file: its own small readers, sharing no code with the cleaners, list anything that
 * still names a person, a place, a device or a time. A cleaned file with residue is never passed on (VERIFY_FAILED). It checks
 * what the cleaners claim to remove; content the user wrote (a document's text, a comment's text) is not metadata and not checked.
 */
internal object MetadataVerifier {
    fun residue(format: FileFormat, s: Store): List<String> = runCatching {
        when (format) {
            FileFormat.JPEG -> jpeg(s.bytes(0, s.size.toInt()))
            FileFormat.PNG -> png(s.bytes(0, s.size.toInt()))
            FileFormat.WEBP -> webp(s.bytes(0, s.size.toInt()))
            FileFormat.GIF -> gif(s.bytes(0, s.size.toInt()))
            FileFormat.HEIF -> generic(s, heif = true)
            FileFormat.MP4 -> mp4(s)
            FileFormat.EBML -> ebml(s)
            FileFormat.MP3 -> mp3(s.bytes(0, s.size.toInt()))
            FileFormat.WAV -> wav(s.bytes(0, s.size.toInt()))
            FileFormat.OOXML, FileFormat.ODF -> office(s.bytes(0, s.size.toInt()))
            FileFormat.PDF -> pdf(s.bytes(0, s.size.toInt()))
            FileFormat.RTF -> rtf(String(s.bytes(0, s.size.toInt()), Charsets.ISO_8859_1))
            FileFormat.SVG -> svg(String(s.bytes(0, s.size.toInt()), Charsets.UTF_8))
            else -> listOf("format not verifiable")
        }
    }.getOrElse { listOf("unreadable after cleaning: ${it.javaClass.simpleName}") }

    private fun u16(b: ByteArray, i: Int, le: Boolean = false) =
        if (le) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, i: Int, le: Boolean = false): Long =
        if (le) (0..3).fold(0L) { v, k -> v or ((b[i + k].toLong() and 0xFF) shl (8 * k)) } else (0..3).fold(0L) { v, k -> (v shl 8) or (b[i + k].toLong() and 0xFF) }
    private fun has(b: ByteArray, at: Int, s: String) = at + s.length <= b.size && s.indices.all { b[at + it] == s[it].code.toByte() }

    /** An EXIF block is allowed only as orientation alone: one tag in the first IFD, no second IFD. */
    private fun exifOnlyOrientation(tiff: ByteArray): Boolean {
        if (tiff.size < 8) return false
        val le = tiff[0] == 'I'.code.toByte()
        val ifd = u32(tiff, 4, le).toInt()
        if (ifd + 2 > tiff.size) return false
        val count = u16(tiff, ifd, le)
        if (count != 1 || ifd + 2 + 12 + 4 > tiff.size) return false
        return u16(tiff, ifd + 2, le) == 0x0112 && u32(tiff, ifd + 14, le) == 0L
    }

    private fun jpeg(b: ByteArray): List<String> {
        val r = mutableListOf<String>()
        var i = 2
        while (i + 4 <= b.size) {
            if ((b[i].toInt() and 0xFF) != 0xFF) return r + "broken segment chain"
            val m = b[i + 1].toInt() and 0xFF
            if (m == 0xDA) break
            if (m in 0xD0..0xD7 || m == 0x01 || m == 0xFF) { i += if (m == 0xFF) 1 else 2; continue }
            val len = u16(b, i + 2)
            val p = i + 4
            when {
                m == 0xE0 && has(b, p, "JFIF") && (b[p + 12].toInt() != 0 || b[p + 13].toInt() != 0) -> r += "JFIF thumbnail"
                m == 0xE0 && !has(b, p, "JFIF") -> r += "APP0"
                m == 0xE1 && has(b, p, "Exif") -> if (!exifOnlyOrientation(b.copyOfRange(p + 6, i + 2 + len))) r += "EXIF"
                m == 0xE1 -> r += "APP1"
                m == 0xE2 && !has(b, p, "ICC_PROFILE") -> r += "APP2"
                m in 0xE3..0xED || m == 0xEF -> r += "APP${m - 0xE0}"
                m == 0xEE && !has(b, p, "Adobe") -> r += "APP14"
                m == 0xFE -> r += "comment"
            }
            i += 2 + len
        }
        val eoi = (b.size - 2 downTo 0).firstOrNull { (b[it].toInt() and 0xFF) == 0xFF && (b[it + 1].toInt() and 0xFF) == 0xD9 }
        if (eoi == null || eoi + 2 != b.size) r += "bytes after the image"
        return r
    }

    private fun png(b: ByteArray): List<String> {
        val r = mutableListOf<String>()
        var i = 8
        while (i + 12 <= b.size) {
            val len = u32(b, i).toInt()
            val type = String(b, i + 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "tEXt", "zTXt", "iTXt", "tIME", "caBX", "dSIG" -> r += type
                "eXIf" -> if (!exifOnlyOrientation(b.copyOfRange(i + 8, i + 8 + len))) r += "eXIf"
            }
            i += 12 + len
            if (type == "IEND") break
        }
        if (i != b.size) r += "bytes after IEND"
        return r
    }

    private fun webp(b: ByteArray): List<String> {
        val r = mutableListOf<String>()
        var i = 12
        while (i + 8 <= b.size) {
            val type = String(b, i, 4, Charsets.ISO_8859_1)
            val len = u32(b, i + 4, le = true).toInt()
            when (type) {
                "XMP " -> r += "XMP"
                "EXIF" -> if (!exifOnlyOrientation(b.copyOfRange(i + 8, i + 8 + len))) r += "EXIF"
                "VP8 ", "VP8L", "VP8X", "ALPH", "ANIM", "ANMF", "ICCP" -> {}
                else -> r += type
            }
            i += 8 + len + (len and 1)
        }
        if (u32(b, 4, le = true) + 8 != b.size.toLong()) r += "RIFF size"
        return r
    }

    private fun gif(b: ByteArray): List<String> {
        val r = mutableListOf<String>()
        for (i in 0 until b.size - 13) {
            if ((b[i].toInt() and 0xFF) == 0x21 && (b[i + 1].toInt() and 0xFF) == 0xFF && b[i + 2].toInt() == 11) {
                val id = String(b, i + 3, 11, Charsets.ISO_8859_1)
                if (id == "XMP DataXMP") r += "XMP"
            }
        }
        if (String(b, Charsets.ISO_8859_1).contains("<x:xmpmeta")) r += "XMP"
        return r.distinct()
    }

    /** Markers any image or video format writes for EXIF and XMP; none may be left. */
    private fun generic(s: Store, heif: Boolean): List<String> {
        val r = mutableListOf<String>()
        val chunk = 1 shl 20
        var at = 0L
        while (at < s.size) {
            val n = minOf(chunk.toLong() + 64, s.size - at).toInt()
            val t = String(s.bytes(at, n), Charsets.ISO_8859_1)
            if ("<x:xmpmeta" in t || "http://ns.adobe.com/xap/1.0/" in t) r += "XMP"
            if (heif && Regex("Exif\u0000\u0000(MM\u0000\\*|II\\*\u0000)").containsMatchIn(t)) r += "EXIF"
            at += chunk
        }
        return r.distinct()
    }

    private fun mp4(s: Store): List<String> {
        val r = mutableListOf<String>()
        fun walk(from: Long, to: Long, path: String) {
            var p = from
            while (p + 8 <= to) {
                var size = s.u32(p)
                val type = s.ascii(p + 4, 4)
                var header = 8
                if (size == 1L) { size = s.u64(p + 8); header = 16 }
                if (size == 0L) size = to - p
                if (size < header) { r += "box size"; return }
                val data = p + header
                when {
                    type == "udta" || type == "meta" || type == "uuid" -> r += "$path/$type"
                    type == "mvhd" || type == "tkhd" || type == "mdhd" -> {
                        val len = if (s.u8(data) == 1) 16 else 8
                        if (s.bytes(data + 4, len).any { it.toInt() != 0 }) r += "$path/$type time"
                    }
                    type == "hdlr" && path.endsWith("mdia") -> if (s.ascii(data + 8, 4) in setOf("meta", "camm")) r += "metadata track"
                    type in setOf("moov", "trak", "mdia") -> walk(data, p + size, "$path/$type")
                }
                p += size
            }
        }
        walk(0, s.size, "")
        return r + generic(s, heif = false)
    }

    private fun ebml(s: Store): List<String> {
        val r = mutableListOf<String>()
        fun vint(at: Long, marker: Boolean): Pair<Long, Int> {
            val f = s.u8(at)
            var len = 1
            while (len <= 8 && f and (0x80 shr (len - 1)) == 0) len++
            var v = if (marker) f.toLong() else (f and (0xFF shr len)).toLong()
            for (k in 1 until len) v = (v shl 8) or s.u8(at + k).toLong()
            return v to len
        }
        val bad = setOf(0x4461L, 0x4D80L, 0x5741L, 0x7BA9L, 0x73A4L, 0x7384L, 0x1254C367L, 0x1941A469L)
        fun walk(from: Long, to: Long, depth: Int) {
            var p = from
            while (p < to) {
                val (id, il) = vint(p, true)
                val (size, sl) = vint(p + il, false)
                val unknown = size == (1L shl (7 * sl)) - 1
                val data = p + il + sl
                if (id in bad) r += "element %x".format(id)
                if (id == 0x18538067L || id == 0x1549A966L) walk(data, if (unknown) to else data + size, depth + 1)
                if (unknown) return
                p = data + size
            }
        }
        walk(0, s.size, 0)
        return r
    }

    private fun mp3(b: ByteArray): List<String> = buildList {
        if (has(b, 0, "ID3")) add("ID3v2")
        if (b.size >= 128 && has(b, b.size - 128, "TAG")) add("ID3v1")
        if (String(b, maxOf(0, b.size - 4096), minOf(4096, b.size), Charsets.ISO_8859_1).contains("APETAGEX")) add("APEv2")
    }

    private fun wav(b: ByteArray): List<String> {
        val r = mutableListOf<String>()
        var i = 12
        while (i + 8 <= b.size) {
            val id = String(b, i, 4, Charsets.ISO_8859_1)
            val len = u32(b, i + 4, le = true)
            if (id !in setOf("fmt ", "data", "fact", "cue ", "smpl", "inst", "plst")) r += id
            i += (8 + len + (len and 1)).toInt()
        }
        return r
    }

    private fun office(b: ByteArray): List<String> {
        val r = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(b)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.lowercase()
                if (!(name.endsWith(".xml") || name.endsWith(".rels"))) continue
                val t = zip.readBytes().toString(Charsets.UTF_8)
                when {
                    name == "docprops/core.xml" -> if (Regex("<(dc:creator|cp:lastModifiedBy|dcterms:created|dcterms:modified|dc:title|cp:keywords|cp:revision)\\b").containsMatchIn(t)) r += "core properties"
                    name == "docprops/app.xml" -> if (Regex("<(Application|Company|Manager|Template)\\b").containsMatchIn(t)) r += "app properties"
                    name == "docprops/custom.xml" -> if ("<property" in t) r += "custom properties"
                    name.endsWith("meta.xml") -> if (Regex("<(meta:initial-creator|dc:creator|meta:creation-date|dc:date|meta:generator|meta:user-defined|dc:title)\\b").containsMatchIn(t)) r += "meta.xml"
                    else -> {
                        Regex("\\s(?:[\\w]+:)?author=\"([^\"]*)\"").findAll(t).forEach { if (it.groupValues[1] !in setOf("", "Author")) r += "author in $name" }
                        if (Regex("\\sw:rsid\\w*=").containsMatchIn(t)) r += "rsid in $name"
                        if (Regex("<w:(rsids|docVars)\\b|<x15ac:absPath\\b|<w15:presenceInfo\\b").containsMatchIn(t)) r += "private element in $name"
                        Regex("<dc:creator>([^<]*)</dc:creator>").findAll(t).forEach { if (it.groupValues[1] != "Author") r += "creator in $name" }
                        Regex("<author>([^<]*)</author>").findAll(t).forEach { if (it.groupValues[1] != "Author") r += "author in $name" }
                        if (Regex("Target=\"(file:/|[A-Za-z]:\\\\)").containsMatchIn(t)) r += "local path in $name"
                    }
                }
            }
        }
        return r.distinct()
    }

    private fun pdf(b: ByteArray): List<String> {
        val t = String(b, Charsets.ISO_8859_1)
        val r = mutableListOf<String>()
        val texts = mutableListOf(t)
        // Object streams and metadata streams are read again, inflated by this reader alone.
        Regex("stream\\r?\\n").findAll(t).forEach { m ->
            val dictStart = t.lastIndexOf("<<", m.range.first)
            if (dictStart < 0) return@forEach
            val dict = t.substring(dictStart, m.range.first)
            if (!Regex("/Type\\s*/(ObjStm|Metadata)").containsMatchIn(dict)) return@forEach
            val len = Regex("/Length\\s+(\\d+)(?!\\s+\\d+\\s+R)").find(dict)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            val data = b.copyOfRange(m.range.last + 1, minOf(b.size, m.range.last + 1 + len))
            texts += if ("/FlateDecode" in dict) {
                val inf = Inflater()
                try {
                    inf.setInput(data)
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(65536)
                    while (!inf.finished()) {
                        val n = inf.inflate(buf)
                        if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_PDF_STREAM) throw MetadataNotRemoved(MetadataNotRemoved.Reason.TOO_LARGE, FileFormat.PDF, "stream")
                    }
                    String(out.toByteArray(), Charsets.ISO_8859_1)
                } catch (_: java.util.zip.DataFormatException) {
                    ""
                } finally {
                    inf.end()
                }
            } else String(data, Charsets.ISO_8859_1)
        }
        val info = Regex("/Info\\s+(\\d+)\\s+(\\d+)\\s+R").findAll(t).map { it.groupValues[1] }.toSet()
        for (text in texts) {
            if (Regex("<(dc:creator|xmp:CreateDate|xmp:ModifyDate|pdf:Producer|xmp:CreatorTool|dc:title|pdf:Keywords)\\b").containsMatchIn(text)) r += "XMP"
            for (n in info) Regex("(?<![0-9])$n\\s+\\d+\\s+obj\\s*<<(.*?)>>", RegexOption.DOT_MATCHES_ALL).find(text)?.let { if (it.groupValues[1].isNotBlank()) r += "Info" }
            Regex("/ID\\s*\\[\\s*<([0-9A-Fa-f]*)>").findAll(text).forEach { if (it.groupValues[1].any { c -> c != '0' }) r += "ID" }
        }
        return r.distinct()
    }

    private fun rtf(t: String): List<String> = buildList {
        if ("{\\info" in t) add("info")
        if ("\\*\\generator" in t) add("generator")
        if (Regex("\\\\revdttm").containsMatchIn(t)) add("revision time")
    }

    private fun svg(t: String): List<String> = buildList {
        if (Regex("(?i)<metadata\\b").containsMatchIn(t)) add("metadata")
        if ("<!--" in t) add("comment")
    }

    private const val MAX_PDF_STREAM = 64 * 1024 * 1024
}
