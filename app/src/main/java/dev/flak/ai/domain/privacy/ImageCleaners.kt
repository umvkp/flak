package dev.flak.ai.domain.privacy

import dev.flak.ai.domain.privacy.MetadataNotRemoved.Reason
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater

/** One image format's cleaner: the bytes in, the cleaned bytes and what was taken out. The picture's own data is copied byte for byte. */
data class Cleaned(val bytes: ByteArray, val report: MetadataReport)

private fun malformed(format: FileFormat, detail: String): Nothing = throw MetadataNotRemoved(Reason.MALFORMED, format, detail)

/**
 * JPEG: every APPn and COM segment the picture does not need is left out; ICC (APP2) and Adobe's colour transform (APP14) stay; the
 * JFIF header stays without its thumbnail; what follows the end-of-image marker (a second picture, a gain map, a phone's trailer)
 * is cut. A rotated photo keeps an EXIF block with its orientation only.
 */
internal object JpegCleaner {
    private const val XMP = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val XMP_EXT = "http://ns.adobe.com/xmp/extension/\u0000"

    fun clean(b: ByteArray, name: String = ""): Cleaned {
        val f = FileFormat.JPEG
        if (b.size < 4 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) malformed(f, "no SOI")
        val removed = mutableSetOf<MetaCategory>()
        val kept = mutableListOf<String>()
        val notes = mutableListOf<String>()
        var orientation = 1
        // Segments to write, in order; a null payload means «copy b[from, to) as it is».
        val out = ByteArrayOutputStream(b.size)
        out.write(0xFF); out.write(0xD8)
        var insertExifAt = -1 // position in [out] where the orientation-only EXIF goes
        var i = 2
        var sawEoi = false
        var first = true
        while (i < b.size) {
            if ((b[i].toInt() and 0xFF) != 0xFF) malformed(f, "marker expected at $i")
            while (i < b.size && (b[i].toInt() and 0xFF) == 0xFF) i++
            if (i >= b.size) malformed(f, "truncated marker")
            val m = b[i].toInt() and 0xFF
            i++
            if (m == 0xD9) {
                out.write(0xFF); out.write(0xD9)
                sawEoi = true
                break
            }
            if (m in 0xD0..0xD7 || m == 0x01) {
                out.write(0xFF); out.write(m)
                continue
            }
            if (i + 2 > b.size) malformed(f, "truncated segment")
            val len = Bytes(b).u16(i)
            if (len < 2 || i + len > b.size) malformed(f, "segment length")
            val p = i + 2
            val pl = len - 2
            val end = i + len
            fun keep() { out.write(0xFF); out.write(m); out.write(b, i, len) }
            when (m) {
                0xE0 -> when {
                    b.startsWithAt(p, "JFIF\u0000") && pl >= 14 -> {
                        val thumbW = b[p + 12].toInt() and 0xFF
                        val thumbH = b[p + 13].toInt() and 0xFF
                        if (thumbW * thumbH > 0) removed += MetaCategory.THUMBNAIL
                        out.write(0xFF); out.write(0xE0); out.write(be16(16))
                        out.write(b, p, 12)
                        out.write(0); out.write(0)
                        if (first) insertExifAt = out.size()
                    }
                    b.startsWithAt(p, "JFXX\u0000") -> removed += MetaCategory.THUMBNAIL
                    else -> removed += MetaCategory.CUSTOM
                }
                0xE1 -> when {
                    p + 6 <= end && b.startsWithAt(p, "Exif\u0000\u0000") -> {
                        val r = Tiff.read(b.copyOfRange(p + 6, end))
                        removed += r.categories
                        if (r.categories.isEmpty()) removed += MetaCategory.CUSTOM
                        orientation = r.orientation
                    }
                    b.startsWithAt(p, XMP) || b.startsWithAt(p, XMP_EXT) -> removed += TextMeta.categories(latin1(b, p, pl))
                    else -> removed += MetaCategory.CUSTOM
                }
                0xE2 -> when {
                    b.startsWithAt(p, "ICC_PROFILE\u0000") -> { keep(); if ("ICC" !in kept) kept += "ICC" }
                    b.startsWithAt(p, "MPF\u0000") -> removed += MetaCategory.APPENDED
                    else -> removed += MetaCategory.CUSTOM
                }
                0xEB -> { removed += MetaCategory.PROVENANCE; if ("c2pa" !in notes) notes += "c2pa" }
                0xED -> removed += TextMeta.categories(latin1(b, p, pl)) + MetaCategory.DESCRIPTION
                0xEE -> if (b.startsWithAt(p, "Adobe")) { keep(); kept += "Adobe" } else removed += MetaCategory.CUSTOM
                in 0xE3..0xEF -> removed += MetaCategory.CUSTOM
                0xFE -> removed += MetaCategory.DESCRIPTION
                0xDA -> {
                    keep()
                    // Entropy-coded data runs to the next marker that is neither a stuffed 0xFF00 nor a restart.
                    var j = end
                    while (j < b.size - 1) {
                        if ((b[j].toInt() and 0xFF) == 0xFF) {
                            val nx = b[j + 1].toInt() and 0xFF
                            if (nx == 0x00 || nx in 0xD0..0xD7) { j += 2; continue }
                            if (nx == 0xFF) { j++; continue }
                            break
                        }
                        j++
                    }
                    out.write(b, end, j - end)
                    i = j
                    first = false
                    continue
                }
                else -> keep()
            }
            if (m != 0xE0) first = false
            i = end
        }
        if (!sawEoi) malformed(f, "no EOI")
        if (i < b.size) {
            removed += MetaCategory.APPENDED
            val tail = b.copyOfRange(i, b.size)
            if (tail.indexOf(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())) >= 0) notes += "second-image"
        }
        var bytes = out.toByteArray()
        if (orientation != 1) {
            val tiff = Tiff.orientationOnly(orientation)
            val seg = byteArrayOf(0xFF.toByte(), 0xE1.toByte()) + be16(2 + 6 + tiff.size) + "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
            val at = if (insertExifAt > 0) insertExifAt else 2
            bytes = bytes.copyOfRange(0, at) + seg + bytes.copyOfRange(at, bytes.size)
            kept += "orientation"
        }
        return Cleaned(bytes, MetadataReport(f, removed, kept, notes, name = name))
    }
}

/**
 * PNG: the picture's chunks and its colour chunks stay; text, time, EXIF, C2PA and any unknown ancillary chunk go; an unknown
 * critical chunk is a picture FlaK does not understand (fail-closed). A rotated PNG keeps an eXIf with the orientation only.
 */
internal object PngCleaner {
    private val SIG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
    private val keep = setOf("IHDR", "PLTE", "IDAT", "IEND", "tRNS", "cHRM", "gAMA", "iCCP", "sRGB", "sBIT", "bKGD", "pHYs", "hIST",
        "cICP", "mDCV", "cLLI", "acTL", "fcTL", "fdAT", "sPLT")
    private val textKeys = mapOf(
        "author" to MetaCategory.PEOPLE, "copyright" to MetaCategory.PEOPLE, "creation time" to MetaCategory.DATES,
        "software" to MetaCategory.SOFTWARE, "source" to MetaCategory.DEVICE, "title" to MetaCategory.DESCRIPTION,
        "description" to MetaCategory.DESCRIPTION, "comment" to MetaCategory.DESCRIPTION, "disclaimer" to MetaCategory.DESCRIPTION,
        "warning" to MetaCategory.DESCRIPTION,
    )

    fun clean(b: ByteArray, name: String = ""): Cleaned {
        val f = FileFormat.PNG
        if (b.size < 8 || !b.copyOfRange(0, 8).contentEquals(SIG)) malformed(f, "signature")
        val r = Bytes(b)
        val removed = mutableSetOf<MetaCategory>()
        val kept = mutableListOf<String>()
        val out = ByteArrayOutputStream(b.size)
        out.write(SIG)
        var orientation = 1
        var exifInserted = false
        var i = 8
        var ended = false
        while (i + 12 <= b.size) {
            val len = r.u32(i)
            if (len > Int.MAX_VALUE || i + 12 + len > b.size) malformed(f, "chunk length")
            val type = latin1(b, i + 4, 4)
            val data = i + 8
            val end = (i + 12 + len).toInt()
            if ((type == "IDAT" || type == "IEND") && orientation != 1 && !exifInserted) {
                out.write(chunk("eXIf", Tiff.orientationOnly(orientation)))
                exifInserted = true
                kept += "orientation"
            }
            when {
                type in keep -> { out.write(b, i, end - i); if (type == "iCCP" && "ICC" !in kept) kept += "ICC" }
                type == "eXIf" -> {
                    val t = Tiff.read(b.copyOfRange(data, data + len.toInt()))
                    removed += t.categories.ifEmpty { setOf(MetaCategory.CUSTOM) }
                    orientation = t.orientation
                }
                type == "tEXt" || type == "zTXt" || type == "iTXt" -> {
                    val keyEnd = (data until data + len.toInt()).firstOrNull { b[it].toInt() == 0 } ?: (data + len.toInt())
                    val key = latin1(b, data, keyEnd - data).lowercase()
                    removed += when {
                        key == "xml:com.adobe.xmp" -> textOf(type, b, keyEnd + 1, data + len.toInt())?.let(TextMeta::categories) ?: setOf(MetaCategory.CUSTOM)
                        key.startsWith("raw profile type exif") || key.startsWith("raw profile type app1") -> setOf(MetaCategory.CUSTOM, MetaCategory.DEVICE)
                        else -> setOf(textKeys[key] ?: MetaCategory.CUSTOM)
                    }
                }
                type == "tIME" -> removed += MetaCategory.DATES
                type == "caBX" || type == "dSIG" -> removed += MetaCategory.PROVENANCE
                type[0].isUpperCase() -> throw MetadataNotRemoved(Reason.UNSUPPORTED, f, "critical chunk $type")
                else -> removed += MetaCategory.CUSTOM
            }
            i = end
            if (type == "IEND") { ended = true; break }
        }
        if (!ended) malformed(f, "no IEND")
        if (i < b.size) removed += MetaCategory.APPENDED
        return Cleaned(out.toByteArray(), MetadataReport(f, removed, kept, name = name))
    }

    /** iTXt text when it is not compressed; zTXt and compressed iTXt are inflated within a bound. */
    private fun textOf(type: String, b: ByteArray, from: Int, to: Int): String? = runCatching {
        when (type) {
            "iTXt" -> {
                val compressed = b[from].toInt() != 0
                var p = from + 2
                repeat(2) { while (p < to && b[p].toInt() != 0) p++; p++ }
                if (compressed) inflate(b.copyOfRange(p, to)) else String(b, p, to - p, Charsets.UTF_8)
            }
            "zTXt" -> inflate(b.copyOfRange(from + 1, to))
            else -> latin1(b, from, to - from)
        }
    }.getOrNull()

    private fun inflate(data: ByteArray): String {
        val inf = Inflater()
        return try {
            inf.setInput(data)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished() && out.size() < 1_000_000) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        } finally {
            inf.end()
        }
    }

    fun chunk(type: String, data: ByteArray): ByteArray {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        val crc = CRC32().apply { update(t); update(data) }.value
        return be32(data.size.toLong()) + t + data + be32(crc)
    }
}

/**
 * WebP: the picture's chunks (VP8, VP8L, ALPH, ANIM, ANMF) and its ICC profile stay; EXIF, XMP and unknown chunks go; the VP8X flags
 * and the RIFF size are written again. A rotated WebP keeps an EXIF chunk with the orientation only.
 */
internal object WebpCleaner {
    private val keep = setOf("VP8 ", "VP8L", "VP8X", "ALPH", "ANIM", "ANMF", "ICCP")

    fun clean(b: ByteArray, name: String = ""): Cleaned {
        val f = FileFormat.WEBP
        if (b.size < 20 || !b.startsWithAt(0, "RIFF") || !b.startsWithAt(8, "WEBP")) malformed(f, "header")
        val r = Bytes(b, little = true)
        val riffEnd = minOf(b.size.toLong(), 8 + r.u32(4)).toInt()
        val removed = mutableSetOf<MetaCategory>()
        val kept = mutableListOf<String>()
        val chunks = ByteArrayOutputStream(b.size)
        var orientation = 1
        var vp8xAt = -1
        var i = 12
        while (i + 8 <= riffEnd) {
            val type = latin1(b, i, 4)
            val len = r.u32(i + 4)
            val padded = len + (len and 1)
            if (i + 8 + len > b.size) malformed(f, "chunk length")
            val end = minOf(b.size.toLong(), i + 8 + padded).toInt()
            when (type) {
                in keep -> {
                    if (type == "VP8X") vp8xAt = chunks.size()
                    if (type == "ICCP") kept += "ICC"
                    chunks.write(b, i, end - i)
                    if (end - i < 8 + padded) chunks.write(0)
                }
                "EXIF" -> {
                    val data = b.copyOfRange(i + 8, (i + 8 + len).toInt())
                    val tiff = if (data.startsWithAt(0, "Exif\u0000\u0000")) data.copyOfRange(6, data.size) else data
                    val t = Tiff.read(tiff)
                    removed += t.categories.ifEmpty { setOf(MetaCategory.CUSTOM) }
                    orientation = t.orientation
                }
                "XMP " -> removed += TextMeta.categories(latin1(b, i + 8, len.toInt()))
                else -> removed += MetaCategory.CUSTOM
            }
            i = end
        }
        if (riffEnd < b.size) removed += MetaCategory.APPENDED
        var body = chunks.toByteArray()
        if (vp8xAt >= 0) {
            var flags = body[vp8xAt + 8].toInt() and 0xFF
            flags = flags and 0x04.inv() and 0x08.inv()
            if (orientation != 1) {
                flags = flags or 0x08
                val tiff = Tiff.orientationOnly(orientation)
                body = body + "EXIF".toByteArray() + le32(tiff.size.toLong()) + tiff + (if (tiff.size % 2 == 1) byteArrayOf(0) else byteArrayOf())
                kept += "orientation"
            }
            body[vp8xAt + 8] = flags.toByte()
        }
        val out = "RIFF".toByteArray() + le32(4L + body.size) + "WEBP".toByteArray() + body
        return Cleaned(out, MetadataReport(f, removed, kept, name = name))
    }
}

/** GIF: comments and application blocks other than looping (NETSCAPE2.0, ANIMEXTS1.0) and ICC go; frames are copied whole. */
internal object GifCleaner {
    fun clean(b: ByteArray, name: String = ""): Cleaned {
        val f = FileFormat.GIF
        if (b.size < 13 || !b.startsWithAt(0, "GIF8")) malformed(f, "header")
        val removed = mutableSetOf<MetaCategory>()
        val kept = mutableListOf<String>()
        val out = ByteArrayOutputStream(b.size)
        val packed = b[10].toInt() and 0xFF
        var i = 13 + if (packed and 0x80 != 0) 3 * (1 shl ((packed and 7) + 1)) else 0
        if (i > b.size) malformed(f, "colour table")
        out.write(b, 0, i)
        fun subBlocks(from: Int): Int {
            var p = from
            while (true) {
                if (p >= b.size) malformed(f, "sub-blocks")
                val n = b[p].toInt() and 0xFF
                p += 1 + n
                if (n == 0) return p
            }
        }
        var trailer = false
        while (i < b.size) {
            when (b[i].toInt() and 0xFF) {
                0x21 -> {
                    if (i + 2 > b.size) malformed(f, "extension")
                    val label = b[i + 1].toInt() and 0xFF
                    val end = subBlocks(i + 2)
                    when (label) {
                        0xFE -> removed += MetaCategory.DESCRIPTION
                        0xFF -> {
                            val id = if (i + 14 <= b.size) latin1(b, i + 3, 11) else ""
                            when {
                                id == "NETSCAPE2.0" || id == "ANIMEXTS1.0" -> out.write(b, i, end - i)
                                id == "ICCRGBG1012" -> { out.write(b, i, end - i); kept += "ICC" }
                                id == "XMP DataXMP" -> removed += TextMeta.categories(latin1(b, i + 14, end - i - 14))
                                else -> removed += MetaCategory.CUSTOM
                            }
                        }
                        else -> out.write(b, i, end - i)
                    }
                    i = end
                }
                0x2C -> {
                    if (i + 10 > b.size) malformed(f, "image descriptor")
                    val p = b[i + 9].toInt() and 0xFF
                    var j = i + 10 + if (p and 0x80 != 0) 3 * (1 shl ((p and 7) + 1)) else 0
                    j += 1 // LZW minimum code size
                    val end = subBlocks(j)
                    out.write(b, i, end - i)
                    i = end
                }
                0x3B -> { out.write(0x3B); i++; trailer = true; break }
                else -> malformed(f, "block at $i")
            }
        }
        if (!trailer) malformed(f, "no trailer")
        if (i < b.size) removed += MetaCategory.APPENDED
        return Cleaned(out.toByteArray(), MetadataReport(f, removed, kept, name = name))
    }
}

/** SVG: metadata elements, comments, editor paths and editor attributes go; the drawing stays as written. */
internal object SvgCleaner {
    fun clean(b: ByteArray, name: String = ""): Cleaned {
        var t = String(b, Charsets.UTF_8)
        val removed = mutableSetOf<MetaCategory>()
        fun cut(regex: Regex, cat: Set<MetaCategory>) {
            if (regex.containsMatchIn(t)) { removed += cat; t = regex.replace(t, "") }
        }
        Regex("(?is)<metadata\\b.*?</metadata\\s*>").findAll(t).forEach { removed += TextMeta.categories(it.value) }
        cut(Regex("(?is)<metadata\\b.*?</metadata\\s*>|<metadata\\b[^>]*/>"), emptySet())
        cut(Regex("(?s)<!--.*?-->"), setOf(MetaCategory.SOFTWARE, MetaCategory.DESCRIPTION))
        cut(Regex("(?is)<sodipodi:namedview\\b.*?(/>|</sodipodi:namedview\\s*>)"), setOf(MetaCategory.CUSTOM))
        cut(Regex("\\s(sodipodi:docname|inkscape:export-filename|inkscape:export-xdpi|inkscape:export-ydpi|inkscape:version|sodipodi:absref)=(\"[^\"]*\"|'[^']*')"),
            setOf(MetaCategory.PATHS, MetaCategory.SOFTWARE))
        return Cleaned(t.toByteArray(Charsets.UTF_8), MetadataReport(FileFormat.SVG, removed, name = name))
    }
}
