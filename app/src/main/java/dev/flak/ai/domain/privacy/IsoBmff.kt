package dev.flak.ai.domain.privacy

import dev.flak.ai.domain.privacy.MetadataNotRemoved.Reason

/**
 * ISO base media files — MP4, MOV, M4A, 3GP and HEIF/AVIF — are cleaned in place on a copy: a box that only carries metadata becomes
 * a `free` box of the same size with its bytes zeroed, so every offset in the file (the sample tables point into `mdat`) stays
 * right and the video plays as before. Nothing is re-encoded and timing is untouched.
 */
internal object IsoBmff {
    data class Box(val type: String, val start: Long, val header: Int, val size: Long) {
        val data get() = start + header
        val end get() = start + size
    }

    private const val TABLE_LIMIT = 64L * 1024 * 1024
    private val TIMED_METADATA_HANDLERS = setOf("meta", "camm")
    private val TIMED_METADATA_ENTRIES = setOf("gpmd", "camm", "mebx", "rtmd", "mett", "metx", "urim")

    fun boxes(s: Store, from: Long, to: Long, format: FileFormat): List<Box> {
        val list = mutableListOf<Box>()
        var p = from
        while (p + 8 <= to) {
            var size = s.u32(p)
            val type = s.ascii(p + 4, 4)
            var header = 8
            when (size) {
                1L -> { size = s.u64(p + 8); header = 16 }
                0L -> size = to - p
            }
            if (size < header || p + size > to) throw MetadataNotRemoved(Reason.MALFORMED, format, "box $type at $p")
            list += Box(type, p, header, size)
            p += size
        }
        return list
    }

    /** The box becomes `free` of the same size and everything inside it is zeroed. */
    private fun free(s: Store, box: Box) {
        s.write(box.start + 4, "free".toByteArray(Charsets.ISO_8859_1))
        s.zero(box.data, box.end - box.data)
    }

    private fun peek(s: Store, box: Box, limit: Int = 1 shl 20): String =
        s.ascii(box.data, minOf(box.end - box.data, limit.toLong()).toInt())

    /** What a user-data or metadata box held, read before it is freed (QuickTime keys, iTunes atoms, XMP). */
    private fun categoriesOf(text: String): Set<MetaCategory> {
        val c = '©'
        return buildSet {
            if ("${c}xyz" in text || "ISO6709" in text || "location" in text.lowercase()) add(MetaCategory.LOCATION)
            if ("${c}mak" in text || "${c}mod" in text || ".make" in text || ".model" in text || "manu" in text || "modl" in text) add(MetaCategory.DEVICE)
            if ("${c}swr" in text || "${c}too" in text || ".software" in text) add(MetaCategory.SOFTWARE)
            if ("${c}ART" in text || "${c}aut" in text || ".author" in text || ".artist" in text || "${c}wrt" in text) add(MetaCategory.PEOPLE)
            if ("${c}day" in text || "creationdate" in text.lowercase()) add(MetaCategory.DATES)
            if ("${c}nam" in text || "${c}des" in text || "${c}cmt" in text || ".title" in text || ".description" in text) add(MetaCategory.DESCRIPTION)
            if ("covr" in text) add(MetaCategory.THUMBNAIL)
            if ("<x:xmpmeta" in text || "<rdf:" in text) addAll(TextMeta.categories(text))
        }.ifEmpty { setOf(MetaCategory.CUSTOM) }
    }

    private fun zeroTimes(s: Store, box: Box): Boolean {
        val version = s.u8(box.data)
        val (at, len) = if (version == 1) box.data + 4 to 16 else box.data + 4 to 8
        if (at + len > box.end) return false
        val had = s.bytes(at, len).any { it.toInt() != 0 }
        s.zero(at, len.toLong())
        return had
    }

    fun cleanVideo(s: Store, name: String = ""): MetadataReport {
        val f = FileFormat.MP4
        val removed = mutableSetOf<MetaCategory>()
        val notes = mutableListOf<String>()
        val top = boxes(s, 0, s.size, f)
        if (top.none { it.type == "moov" }) throw MetadataNotRemoved(Reason.MALFORMED, f, "no moov")
        val fragmented = top.any { it.type == "moof" }
        for (box in top) when (box.type) {
            "moov" -> movie(s, box, fragmented, removed, notes)
            "udta", "meta" -> { removed += categoriesOf(peek(s, box)); free(s, box) }
            "uuid" -> { removed += categoriesOf(peek(s, box)); free(s, box) }
            "free", "skip" -> s.zero(box.data, box.end - box.data)
        }
        val last = top.lastOrNull()?.end ?: 0L
        if (last < s.size) { s.zero(last, s.size - last); removed += MetaCategory.APPENDED }
        return MetadataReport(f, removed, kept = listOf("timing", "streams"), notes = notes, name = name)
    }

    private fun movie(s: Store, moov: Box, fragmented: Boolean, removed: MutableSet<MetaCategory>, notes: MutableList<String>) {
        for (box in boxes(s, moov.data, moov.end, FileFormat.MP4)) when (box.type) {
            "mvhd" -> if (zeroTimes(s, box)) removed += MetaCategory.DATES
            "trak" -> track(s, box, fragmented, removed, notes)
            "udta", "meta", "uuid" -> { removed += categoriesOf(peek(s, box)); free(s, box) }
        }
    }

    private fun child(s: Store, parent: Box, vararg path: String): Box? {
        var cur = parent
        for (type in path) cur = boxes(s, cur.data, cur.end, FileFormat.MP4).firstOrNull { it.type == type } ?: return null
        return cur
    }

    private fun track(s: Store, trak: Box, fragmented: Boolean, removed: MutableSet<MetaCategory>, notes: MutableList<String>) {
        val hdlr = child(s, trak, "mdia", "hdlr")
        val handler = hdlr?.let { s.ascii(it.data + 8, 4) }.orEmpty()
        val stbl = child(s, trak, "mdia", "minf", "stbl")
        val entry = stbl?.let { child(s, it, "stsd") }?.let { stsd -> if (stsd.data + 16 <= stsd.end) s.ascii(stsd.data + 12, 4) else null }.orEmpty()
        if (handler in TIMED_METADATA_HANDLERS || entry in TIMED_METADATA_ENTRIES) {
            if (fragmented) throw MetadataNotRemoved(Reason.UNSUPPORTED, FileFormat.MP4, "timed metadata in a fragmented file")
            if (stbl == null) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP4, "metadata track without sample table")
            zeroSamples(s, stbl)
            free(s, trak)
            removed += MetaCategory.TRACKS
            if (entry == "camm" || entry == "gpmd" || handler == "camm") removed += MetaCategory.LOCATION
            return
        }
        if (handler == "vide") stbl?.let { child(s, it, "stsd") }?.let { if (blankEncoder(s, it)) removed += MetaCategory.SOFTWARE }
        for (box in boxes(s, trak.data, trak.end, FileFormat.MP4)) when (box.type) {
            "tkhd" -> if (zeroTimes(s, box)) removed += MetaCategory.DATES
            "udta", "meta", "uuid" -> { removed += categoriesOf(peek(s, box)); free(s, box) }
            "mdia" -> child(s, box, "mdhd")?.let { if (zeroTimes(s, it)) removed += MetaCategory.DATES }
        }
    }

    /**
     * A visual sample entry names the writer twice: the vendor (QuickTime's «appl», «FFMP») and the 32-byte compressor name
     * («Lavc… libx264», a phone's encoder). Both are labels no decoder reads; the codec's own configuration boxes stay.
     */
    private fun blankEncoder(s: Store, stsd: Box): Boolean {
        var had = false
        for (entry in boxes(s, stsd.data + 8, stsd.end, FileFormat.MP4)) {
            if (entry.data + 74 > entry.end) continue
            val vendor = entry.data + 12
            val compressor = entry.data + 42
            if (s.bytes(vendor, 4).any { it.toInt() != 0 } || s.bytes(compressor, 32).any { it.toInt() != 0 }) had = true
            s.zero(vendor, 4)
            s.zero(compressor, 32)
        }
        return had
    }

    private fun table(s: Store, box: Box): Bytes {
        val len = box.end - box.data
        if (len > TABLE_LIMIT) throw MetadataNotRemoved(Reason.TOO_LARGE, FileFormat.MP4, "sample table")
        return Bytes(s.bytes(box.data, len.toInt()))
    }

    /** Every sample of a metadata track is zeroed where it lies in `mdat`, from its sample table. */
    private fun zeroSamples(s: Store, stbl: Box) {
        val kids = boxes(s, stbl.data, stbl.end, FileFormat.MP4).associateBy { it.type }
        val stsz = kids["stsz"]?.let { table(s, it) }
        val stz2 = kids["stz2"]?.let { table(s, it) }
        val stsc = kids["stsc"]?.let { table(s, it) } ?: throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP4, "no stsc")
        val co64 = kids["co64"] != null
        val stco = (kids["stco"] ?: kids["co64"])?.let { table(s, it) } ?: throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP4, "no stco")
        val sizes: (Int) -> Long = when {
            stsz != null -> {
                val fixed = stsz.u32(4)
                if (fixed != 0L) { _ -> fixed } else { i -> stsz.u32(12 + i * 4) }
            }
            stz2 != null -> {
                val field = stz2.u8(7)
                when (field) {
                    16 -> { i -> stz2.u16(12 + i * 2).toLong() }
                    8 -> { i -> stz2.u8(12 + i).toLong() }
                    else -> { i -> ((stz2.u8(12 + i / 2) shr (if (i % 2 == 0) 4 else 0)) and 0xF).toLong() }
                }
            }
            else -> throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP4, "no stsz")
        }
        val sampleCount = (stsz?.u32(8) ?: stz2!!.u32(8)).toInt()
        val chunks = stco.u32(4).toInt()
        val runs = stsc.u32(4).toInt()
        var sample = 0
        var run = 0
        for (c in 1..chunks) {
            while (run + 1 < runs && stsc.u32(8 + (run + 1) * 12) <= c) run++
            val perChunk = stsc.u32(8 + run * 12 + 4).toInt()
            val offset = if (co64) (stco.u32(8 + (c - 1) * 8) shl 32) or stco.u32(12 + (c - 1) * 8) else stco.u32(8 + (c - 1) * 4)
            var length = 0L
            repeat(perChunk) { if (sample < sampleCount) { length += sizes(sample); sample++ } }
            if (offset < 0 || offset + length > s.size) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP4, "sample outside the file")
            s.zero(offset, length)
        }
    }

    /**
     * HEIF/AVIF: the Exif and XMP items are zeroed where `iloc` puts them; the picture items, their properties and the rotation
     * (`irot`, `imir`) stay. A construction FlaK cannot follow is fail-closed.
     */
    fun cleanHeif(s: Store, name: String = ""): MetadataReport {
        val f = FileFormat.HEIF
        val removed = mutableSetOf<MetaCategory>()
        val top = boxes(s, 0, s.size, f)
        val meta = top.firstOrNull { it.type == "meta" } ?: throw MetadataNotRemoved(Reason.MALFORMED, f, "no meta")
        val inner = boxes(s, meta.data + 4, meta.end, f).associateBy { it.type }
        val targets = mutableMapOf<Long, String>() // item id → "exif" | "xmp"
        inner["iinf"]?.let { iinf ->
            val v = s.u8(iinf.data)
            val first = iinf.data + 4 + if (v == 0) 2 else 4
            for (infe in boxes(s, first, iinf.end, f).filter { it.type == "infe" }) {
                val iv = s.u8(infe.data)
                if (iv < 2) continue
                val idLen = if (iv == 2) 2 else 4
                val id = if (idLen == 2) s.u16(infe.data + 4).toLong() else s.u32(infe.data + 4)
                val typeAt = infe.data + 4 + idLen + 2
                val type = s.ascii(typeAt, 4)
                when (type) {
                    "Exif" -> targets[id] = "exif"
                    "mime" -> {
                        val rest = s.ascii(typeAt + 4, (infe.end - typeAt - 4).toInt())
                        val contentType = rest.substringAfter('\u0000', "").substringBefore('\u0000')
                        if ("rdf+xml" in contentType || "xmp" in contentType.lowercase()) targets[id] = "xmp"
                    }
                }
            }
        }
        val idat = inner["idat"]
        val iloc = inner["iloc"]
        if (targets.isNotEmpty()) {
            if (iloc == null) throw MetadataNotRemoved(Reason.MALFORMED, f, "no iloc")
            val l = Bytes(s.bytes(iloc.data, (iloc.end - iloc.data).toInt()))
            val v = l.u8(0)
            if (v > 2) throw MetadataNotRemoved(Reason.UNSUPPORTED, f, "iloc v$v")
            val offsetSize = l.u8(4) shr 4
            val lengthSize = l.u8(4) and 0xF
            val baseSize = l.u8(5) shr 4
            val indexSize = if (v >= 1) l.u8(5) and 0xF else 0
            var p = 6
            fun n(size: Int): Long = when (size) {
                0 -> 0
                4 -> l.u32(p).also { p += 4 }
                8 -> ((l.u32(p) shl 32) or l.u32(p + 4)).also { p += 8 }
                else -> throw MetadataNotRemoved(Reason.UNSUPPORTED, f, "iloc field size $size")
            }
            val count = if (v < 2) l.u16(p).toLong().also { p += 2 } else l.u32(p).also { p += 4 }
            for (k in 0 until count) {
                val id = if (v < 2) l.u16(p).toLong().also { p += 2 } else l.u32(p).also { p += 4 }
                val method = if (v >= 1) (l.u16(p) and 0xF).also { p += 2 } else 0
                p += 2 // data_reference_index
                val base = n(baseSize)
                val extents = l.u16(p); p += 2
                val kind = targets[id]
                repeat(extents) {
                    if (indexSize > 0) n(indexSize)
                    val offset = n(offsetSize)
                    val length = n(lengthSize)
                    if (kind != null) {
                        val at = when (method) {
                            0 -> base + offset
                            1 -> (idat ?: throw MetadataNotRemoved(Reason.MALFORMED, f, "no idat")).data + base + offset
                            else -> throw MetadataNotRemoved(Reason.UNSUPPORTED, f, "construction method $method")
                        }
                        val len = if (length == 0L) s.size - at else length
                        if (at < 0 || at + len > s.size) throw MetadataNotRemoved(Reason.MALFORMED, f, "item outside the file")
                        val payload = s.bytes(at, minOf(len, 1L shl 20).toInt())
                        removed += if (kind == "exif") {
                            val tiffAt = if (payload.size >= 4) 4 + Bytes(payload).u32(0).toInt() else 0
                            Tiff.read(payload.copyOfRange(minOf(tiffAt, payload.size), payload.size)).categories.ifEmpty { setOf(MetaCategory.CUSTOM) }
                        } else TextMeta.categories(latin1(payload))
                        s.zero(at, len)
                    }
                }
            }
        }
        for (box in top) if (box.type == "uuid" || box.type == "udta") { removed += categoriesOf(peek(s, box)); free(s, box) }
        return MetadataReport(f, removed, kept = listOf("orientation", "ICC"), name = name)
    }
}
