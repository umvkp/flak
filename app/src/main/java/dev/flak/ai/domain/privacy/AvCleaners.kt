package dev.flak.ai.domain.privacy

import dev.flak.ai.domain.privacy.MetadataNotRemoved.Reason
import java.io.ByteArrayOutputStream

/**
 * WebM/Matroska, in place on a copy: the segment's dates, muxing and writing apps, title, ids and file names, the Tags and the
 * Attachments (cover art, fonts) become Void elements of the same length, so the seek index and the cues keep pointing right.
 */
internal object EbmlCleaner {
    private const val EBML = 0x1A45DFA3L
    private const val SEGMENT = 0x18538067L
    private const val INFO = 0x1549A966L
    private const val TAGS = 0x1254C367L
    private const val ATTACHMENTS = 0x1941A469L
    private const val CLUSTER = 0x1F43B675L
    private val INFO_PRIVATE = mapOf(
        0x4461L to MetaCategory.DATES, 0x4D80L to MetaCategory.SOFTWARE, 0x5741L to MetaCategory.SOFTWARE,
        0x7BA9L to MetaCategory.DESCRIPTION, 0x73A4L to MetaCategory.IDS, 0x7384L to MetaCategory.PATHS,
        0x3CB923L to MetaCategory.IDS, 0x3C83ABL to MetaCategory.PATHS, 0x3EB923L to MetaCategory.IDS,
        0x3E83BBL to MetaCategory.PATHS, 0x4444L to MetaCategory.IDS,
    )

    private data class El(val id: Long, val start: Long, val data: Long, val size: Long?) {
        fun end(limit: Long) = size?.let { data + it } ?: limit
    }

    private fun vint(s: Store, at: Long, keepMarker: Boolean): Pair<Long, Int> {
        val first = s.u8(at)
        if (first == 0) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.EBML, "vint at $at")
        val len = Integer.numberOfLeadingZeros(first) - 23
        var v = if (keepMarker) first.toLong() else (first and (0xFF shr len)).toLong()
        for (k in 1 until len) v = (v shl 8) or s.u8(at + k).toLong()
        return v to len
    }

    private fun element(s: Store, at: Long): El {
        val (id, idLen) = vint(s, at, keepMarker = true)
        val (size, sizeLen) = vint(s, at + idLen, keepMarker = false)
        val unknown = size == (1L shl (7 * sizeLen)) - 1
        return El(id, at, at + idLen + sizeLen, if (unknown) null else size)
    }

    private fun children(s: Store, from: Long, to: Long): Sequence<El> = sequence {
        var p = from
        while (p < to) {
            val e = element(s, p)
            val end = e.end(to)
            if (end > to) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.EBML, "element past its parent")
            yield(e)
            if (e.size == null) break
            p = end
        }
    }

    /** The element at [start] up to [end] becomes one Void element (id 0xEC) of the same total length, its bytes zeroed. */
    private fun void(s: Store, start: Long, end: Long) {
        val total = end - start
        val len = if (total >= 9) 8 else (total - 1).toInt()
        val value = total - 1 - len
        val header = ByteArray(1 + len)
        header[0] = 0xEC.toByte()
        val coded = value or (1L shl (7 * len))
        for (k in 0 until len) header[1 + k] = (coded ushr (8 * (len - 1 - k))).toByte()
        s.zero(start, total)
        s.write(start, header)
    }

    fun clean(s: Store, name: String = ""): MetadataReport {
        val removed = mutableSetOf<MetaCategory>()
        var sawSegment = false
        for (top in children(s, 0, s.size)) {
            when (top.id) {
                EBML -> {}
                SEGMENT -> {
                    sawSegment = true
                    val end = top.end(s.size)
                    for (e in children(s, top.data, end)) {
                        val eEnd = e.end(end)
                        when (e.id) {
                            INFO -> for (c in children(s, e.data, eEnd)) INFO_PRIVATE[c.id]?.let { cat ->
                                removed += cat
                                void(s, c.start, c.end(eEnd))
                            }
                            TAGS -> { removed += TextMeta.categories(s.ascii(e.data, minOf(eEnd - e.data, 1L shl 20).toInt())); void(s, e.start, eEnd) }
                            ATTACHMENTS -> { removed += setOf(MetaCategory.THUMBNAIL, MetaCategory.CUSTOM); void(s, e.start, eEnd) }
                            CLUSTER -> if (e.size == null) throw MetadataNotRemoved(Reason.UNSUPPORTED, FileFormat.EBML, "cluster of unknown size")
                        }
                    }
                }
                else -> if (top.id != 0xECL) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.EBML, "top-level element")
            }
        }
        if (!sawSegment) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.EBML, "no segment")
        return MetadataReport(FileFormat.EBML, removed, kept = listOf("timing", "streams"), name = name)
    }
}

/** MP3: ID3v2 at the start, APEv2, Lyrics3 and ID3v1 at the end are cut; the audio frames are copied whole. */
internal object Mp3Cleaner {
    private val frames = mapOf(
        "TPE1" to MetaCategory.PEOPLE, "TPE2" to MetaCategory.PEOPLE, "TCOM" to MetaCategory.PEOPLE, "TOPE" to MetaCategory.PEOPLE,
        "TDRC" to MetaCategory.DATES, "TYER" to MetaCategory.DATES, "TDAT" to MetaCategory.DATES, "TDEN" to MetaCategory.DATES,
        "TSSE" to MetaCategory.SOFTWARE, "TENC" to MetaCategory.SOFTWARE, "TIT2" to MetaCategory.DESCRIPTION, "TALB" to MetaCategory.DESCRIPTION,
        "COMM" to MetaCategory.DESCRIPTION, "APIC" to MetaCategory.THUMBNAIL, "PRIV" to MetaCategory.CUSTOM, "TXXX" to MetaCategory.CUSTOM,
        "GEOB" to MetaCategory.CUSTOM, "UFID" to MetaCategory.IDS,
    )

    fun clean(b: ByteArray, name: String = ""): Cleaned {
        val removed = mutableSetOf<MetaCategory>()
        var start = 0
        while (b.startsWithAt(start, "ID3") && start + 10 <= b.size) {
            val size = (0 until 4).fold(0) { v, k -> (v shl 7) or (b[start + 6 + k].toInt() and 0x7F) }
            val footer = if (b[start + 5].toInt() and 0x10 != 0) 10 else 0
            val end = start + 10 + size + footer
            if (end > b.size) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP3, "ID3v2 size")
            val text = latin1(b, start, end - start)
            frames.forEach { (id, cat) -> if (id in text) removed += cat }
            if (removed.isEmpty()) removed += MetaCategory.CUSTOM
            start = end
        }
        var end = b.size
        if (end - 128 >= start && b.startsWithAt(end - 128, "TAG")) {
            end -= 128
            removed += setOf(MetaCategory.PEOPLE, MetaCategory.DESCRIPTION)
            if (end - 227 >= start && b.startsWithAt(end - 227, "TAG+")) end -= 227
        }
        if (end - 15 >= start && b.startsWithAt(end - 9, "LYRICS200")) {
            val n = latin1(b, end - 15, 6).toIntOrNull() ?: throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP3, "Lyrics3")
            end -= 15 + n
            removed += MetaCategory.DESCRIPTION
        }
        if (end - 32 >= start && b.startsWithAt(end - 32, "APETAGEX")) {
            val r = Bytes(b, little = true)
            val size = r.u32(end - 32 + 12).toInt()
            val header = if (r.u32(end - 32 + 20) and 0x80000000L != 0L) 32 else 0
            end -= size + header
            removed += TextMeta.categories(latin1(b, maxOf(start, end), minOf(size + header, b.size - maxOf(start, end))))
        }
        if (end <= start) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP3, "no audio")
        val audio = b.copyOfRange(start, end)
        val sync = (0 until minOf(audio.size - 1, 4096)).any { (audio[it].toInt() and 0xFF) == 0xFF && (audio[it + 1].toInt() and 0xE0) == 0xE0 }
        if (!sync) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.MP3, "no frame sync")
        return Cleaned(audio, MetadataReport(FileFormat.MP3, removed, name = name))
    }
}

/** WAV: the format, the samples and the playback chunks (cue, smpl, inst, plst, fact) stay; INFO, bext, iXML, XMP and ID3 go. */
internal object WavCleaner {
    private val keep = setOf("fmt ", "data", "fact", "cue ", "smpl", "inst", "plst")

    fun clean(b: ByteArray, name: String = ""): Cleaned {
        if (b.startsWithAt(0, "RF64")) throw MetadataNotRemoved(Reason.UNSUPPORTED, FileFormat.WAV, "RF64")
        if (b.size < 12 || !b.startsWithAt(0, "RIFF") || !b.startsWithAt(8, "WAVE")) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.WAV, "header")
        val r = Bytes(b, little = true)
        val removed = mutableSetOf<MetaCategory>()
        val body = ByteArrayOutputStream(b.size)
        val riffEnd = minOf(b.size.toLong(), 8 + r.u32(4)).toInt()
        var i = 12
        var sawData = false
        while (i + 8 <= riffEnd) {
            val id = latin1(b, i, 4)
            val len = r.u32(i + 4)
            val end = minOf(b.size.toLong(), i + 8 + len + (len and 1)).toInt()
            if (i + 8 + len > b.size) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.WAV, "chunk $id")
            if (id in keep) {
                body.write(b, i, end - i)
                if ((end - i) % 2 == 1) body.write(0)
                if (id == "data") sawData = true
            } else removed += when (id) {
                "LIST" -> TextMeta.categories(latin1(b, i + 8, len.toInt()))
                "bext" -> setOf(MetaCategory.PEOPLE, MetaCategory.DATES, MetaCategory.DESCRIPTION, MetaCategory.IDS)
                "iXML", "_PMX", "axml" -> TextMeta.categories(latin1(b, i + 8, len.toInt()))
                "id3 ", "ID3 " -> setOf(MetaCategory.PEOPLE, MetaCategory.DESCRIPTION)
                "JUNK", "PAD ", "FLLR" -> emptySet()
                else -> setOf(MetaCategory.CUSTOM)
            }
            i = end
        }
        if (!sawData) throw MetadataNotRemoved(Reason.MALFORMED, FileFormat.WAV, "no data")
        if (riffEnd < b.size) removed += MetaCategory.APPENDED
        val bytes = body.toByteArray()
        return Cleaned("RIFF".toByteArray() + le32(4L + bytes.size) + "WAVE".toByteArray() + bytes, MetadataReport(FileFormat.WAV, removed, name = name))
    }
}
