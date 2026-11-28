package dev.flak.ai.domain.privacy

import java.io.File
import java.io.RandomAccessFile

/**
 * What a file says about the person behind it besides its content (the user, 2026-10-26: one central sanitizer, local, fail-closed,
 * on copies). Each cleaner names what it took away by these categories, so the user sees «location, device, people…» and not a
 * list of tag numbers.
 */
enum class MetaCategory {
    /** GPS coordinates, ISO 6709 positions, place names written by the camera. */
    LOCATION,
    /** Camera or phone make, model, serial numbers, lens, printer. */
    DEVICE,
    /** Authors, last editors, owners, comment and revision authors, initials, account ids. */
    PEOPLE,
    /** Capture, creation, modification and print times. */
    DATES,
    /** The app or library that wrote the file. */
    SOFTWARE,
    /** Titles, subjects, keywords, descriptions, comments embedded as metadata. */
    DESCRIPTION,
    /** Unique ids: image and document ids, revision session ids, file ids. */
    IDS,
    /** Maker notes, custom properties, vendor boxes, private application data. */
    CUSTOM,
    /** Embedded thumbnails and previews that may show an older version. */
    THUMBNAIL,
    /** Local file paths and template locations. */
    PATHS,
    /** Content credentials (C2PA) that would no longer verify once the file changes. */
    PROVENANCE,
    /** Bytes after the end of the image or document: trailers, hidden second images. */
    APPENDED,
    /** Timed metadata tracks of a video (GPS, motion, camera data per frame). */
    TRACKS,
}

/** The kind of file as the settings name it: each has its own switch. */
enum class MediaKind { PHOTO, VIDEO, DOCUMENT, NONE }

enum class FileFormat(val label: String, val kind: MediaKind) {
    JPEG("JPEG", MediaKind.PHOTO),
    PNG("PNG", MediaKind.PHOTO),
    WEBP("WebP", MediaKind.PHOTO),
    GIF("GIF", MediaKind.PHOTO),
    HEIF("HEIF", MediaKind.PHOTO),
    SVG("SVG", MediaKind.PHOTO),
    TIFF("TIFF", MediaKind.PHOTO),
    MP4("MP4/MOV", MediaKind.VIDEO),
    EBML("WebM/MKV", MediaKind.VIDEO),
    MP3("MP3", MediaKind.VIDEO),
    WAV("WAV", MediaKind.VIDEO),
    OOXML("Office Open XML", MediaKind.DOCUMENT),
    ODF("OpenDocument", MediaKind.DOCUMENT),
    PDF("PDF", MediaKind.DOCUMENT),
    RTF("RTF", MediaKind.DOCUMENT),
    LEGACY_OFFICE("DOC/XLS/PPT", MediaKind.DOCUMENT),
    ZIP("ZIP", MediaKind.DOCUMENT),
    AVI("AVI", MediaKind.VIDEO),
    OTHER_MEDIA("", MediaKind.NONE),
}

/** What one cleaning did: the categories taken away, what was deliberately kept, and anything the user should know. */
data class MetadataReport(
    val format: FileFormat,
    val removed: Set<MetaCategory>,
    val kept: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    /** Something that may carry metadata was left (an embedded OLE object, comments text): the user decides. */
    val partial: Boolean = false,
    val at: Long = System.currentTimeMillis(),
    val name: String = "",
)

/**
 * The file could not be cleaned and is not passed on as if it were (fail-closed). [reason] is what the user is told; the
 * original is never sent unless the user chooses it.
 */
class MetadataNotRemoved(val reason: Reason, val format: FileFormat?, detail: String = "") :
    Exception("Metadata not removed (${reason.name.lowercase()}${format?.let { ", ${it.label}" } ?: ""})${if (detail.isNotBlank()) ": $detail" else ""}") {
    enum class Reason { UNSUPPORTED, MALFORMED, SIGNED, ENCRYPTED, TOO_LARGE, VERIFY_FAILED }
}

/** Random access to the bytes being cleaned: an array in memory, or a temporary copy on disk for large video. */
interface Store {
    val size: Long
    fun read(at: Long, into: ByteArray, off: Int = 0, len: Int = into.size - off)
    fun write(at: Long, from: ByteArray, off: Int = 0, len: Int = from.size - off)

    fun bytes(at: Long, len: Int): ByteArray = ByteArray(len).also { read(at, it) }
    fun u8(at: Long): Int = bytes(at, 1)[0].toInt() and 0xFF
    fun u16(at: Long): Int = bytes(at, 2).let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }
    fun u32(at: Long): Long = bytes(at, 4).let { b -> (0 until 4).fold(0L) { v, i -> (v shl 8) or (b[i].toLong() and 0xFF) } }
    fun u64(at: Long): Long = bytes(at, 8).let { b -> (0 until 8).fold(0L) { v, i -> (v shl 8) or (b[i].toLong() and 0xFF) } }
    fun ascii(at: Long, len: Int): String = String(bytes(at, len), Charsets.ISO_8859_1)

    /** Overwrites [len] bytes with zeros, in chunks: a gigabyte of track data never sits in memory. */
    fun zero(at: Long, len: Long) {
        val chunk = ByteArray(minOf(len, 64L * 1024).toInt().coerceAtLeast(1))
        var done = 0L
        while (done < len) {
            val n = minOf(chunk.size.toLong(), len - done).toInt()
            write(at + done, chunk, 0, n)
            done += n
        }
    }
}

class ArrayStore(val array: ByteArray) : Store {
    override val size: Long get() = array.size.toLong()
    override fun read(at: Long, into: ByteArray, off: Int, len: Int) {
        if (at < 0 || at + len > array.size) throw MetadataNotRemoved(MetadataNotRemoved.Reason.MALFORMED, null, "read past the end")
        System.arraycopy(array, at.toInt(), into, off, len)
    }
    override fun write(at: Long, from: ByteArray, off: Int, len: Int) = System.arraycopy(from, off, array, at.toInt(), len)
}

class FileStore(private val file: RandomAccessFile) : Store {
    override val size: Long get() = file.length()
    override fun read(at: Long, into: ByteArray, off: Int, len: Int) {
        if (at < 0 || at + len > size) throw MetadataNotRemoved(MetadataNotRemoved.Reason.MALFORMED, null, "read past the end")
        file.seek(at)
        file.readFully(into, off, len)
    }
    override fun write(at: Long, from: ByteArray, off: Int, len: Int) {
        file.seek(at)
        file.write(from, off, len)
    }
}

/** Big-endian and little-endian integers out of a byte array, bounds-checked (a malformed file fails, never crashes). */
internal class Bytes(val b: ByteArray, private val little: Boolean = false) {
    fun u8(i: Int): Int = at(i, 1).let { b[i].toInt() and 0xFF }
    fun u16(i: Int): Int {
        at(i, 2)
        val x = b[i].toInt() and 0xFF
        val y = b[i + 1].toInt() and 0xFF
        return if (little) x or (y shl 8) else (x shl 8) or y
    }
    fun u32(i: Int): Long {
        at(i, 4)
        var v = 0L
        for (k in 0 until 4) {
            val byte = b[if (little) i + 3 - k else i + k].toLong() and 0xFF
            v = (v shl 8) or byte
        }
        return v
    }
    private fun at(i: Int, n: Int) {
        if (i < 0 || i + n > b.size) throw MetadataNotRemoved(MetadataNotRemoved.Reason.MALFORMED, null, "truncated")
    }
}

internal fun be16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
internal fun be32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
internal fun le32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
internal fun ByteArray.startsWithAt(at: Int, prefix: String): Boolean =
    at >= 0 && at + prefix.length <= size && prefix.indices.all { this[at + it] == prefix[it].code.toByte() }
internal fun ByteArray.indexOf(needle: ByteArray, from: Int = 0): Int {
    outer@ for (i in from..size - needle.size) {
        for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
        return i
    }
    return -1
}
internal fun latin1(b: ByteArray, off: Int = 0, len: Int = b.size - off) = String(b, off, len, Charsets.ISO_8859_1)

/**
 * EXIF/TIFF: which kinds of personal data a block holds, and the orientation to keep. Read by every image cleaner (JPEG, PNG eXIf,
 * WebP EXIF, HEIF Exif item) so «what EXIF tells» has one owner.
 */
internal object Tiff {
    data class Reading(val categories: Set<MetaCategory>, val orientation: Int)

    private val device = setOf(0x010F, 0x0110, 0xA431, 0xA433, 0xA434, 0xA435, 0xC614)
    private val people = setOf(0x013B, 0x8298, 0xA430)
    private val dates = setOf(0x0132, 0x9003, 0x9004, 0x9010, 0x9011, 0x9012, 0x9290, 0x9291, 0x9292)
    private val software = setOf(0x0131, 0x000B)
    private val description = setOf(0x010E, 0x9286, 0x9C9B, 0x9C9C, 0x9C9D, 0x9C9E, 0x9C9F)
    private val ids = setOf(0xA420)
    private val custom = setOf(0x927C, 0xC4A5, 0x8773)

    /** [tiff] starts at the byte-order mark («II» or «MM»). */
    fun read(tiff: ByteArray): Reading {
        if (tiff.size < 8) return Reading(emptySet(), 1)
        val little = when {
            tiff[0] == 'I'.code.toByte() && tiff[1] == 'I'.code.toByte() -> true
            tiff[0] == 'M'.code.toByte() && tiff[1] == 'M'.code.toByte() -> false
            else -> return Reading(setOf(MetaCategory.CUSTOM), 1)
        }
        val r = Bytes(tiff, little)
        val found = mutableSetOf<MetaCategory>()
        var orientation = 1
        val seen = mutableSetOf<Long>()
        fun ifd(offset: Long, depth: Int, sub: Boolean): Long {
            if (depth > 4 || offset <= 0 || offset >= tiff.size || !seen.add(offset)) return 0
            val o = offset.toInt()
            val count = runCatching { r.u16(o) }.getOrElse { return 0 }
            if (count > 1000) return 0
            for (k in 0 until count) {
                val e = o + 2 + k * 12
                if (e + 12 > tiff.size) break
                val tag = r.u16(e)
                when {
                    tag == 0x0112 && !sub -> orientation = r.u16(e + 8).coerceIn(1, 8)
                    tag == 0x8825 -> found += MetaCategory.LOCATION
                    tag == 0x8769 || tag == 0xA005 -> ifd(r.u32(e + 8), depth + 1, true)
                    tag in device -> found += MetaCategory.DEVICE
                    tag in people -> found += MetaCategory.PEOPLE
                    tag in dates -> found += MetaCategory.DATES
                    tag in software -> found += MetaCategory.SOFTWARE
                    tag in description -> found += MetaCategory.DESCRIPTION
                    tag in ids -> found += MetaCategory.IDS
                    tag in custom -> found += MetaCategory.CUSTOM
                }
            }
            val next = o + 2 + count * 12
            return if (next + 4 <= tiff.size) r.u32(next) else 0
        }
        val first = r.u32(4)
        val ifd1 = ifd(first, 0, false)
        if (ifd1 > 0) found += MetaCategory.THUMBNAIL
        return Reading(found, orientation)
    }

    /** A TIFF block with only the orientation tag (no dates, no device), as the cleaned file's EXIF. */
    fun orientationOnly(orientation: Int): ByteArray =
        "MM".toByteArray() + be16(42) + be32(8) + be16(1) + be16(0x0112) + be16(3) + be32(1) + be16(orientation) + be16(0) + be32(0)
}

/** XMP packets and similar text: which kinds of personal data they name. Read only to tell the user; the packet is removed whole. */
internal object TextMeta {
    fun categories(text: String): Set<MetaCategory> {
        val t = text.lowercase()
        return buildSet {
            if (Regex("gps|latitude|longitude|iso6709|location|city|country").containsMatchIn(t)) add(MetaCategory.LOCATION)
            if (Regex("creator|author|artist|owner|by-line|rights|credit|lastmodifiedby|person").containsMatchIn(t)) add(MetaCategory.PEOPLE)
            if (Regex("\\b(make|model)\\b|serialnumber|lens|tiff:make|exif:").containsMatchIn(t)) add(MetaCategory.DEVICE)
            if (Regex("date|time|created|modified").containsMatchIn(t)) add(MetaCategory.DATES)
            if (Regex("creatortool|software|producer|generator|application").containsMatchIn(t)) add(MetaCategory.SOFTWARE)
            if (Regex("title|description|subject|keywords|caption|comment").containsMatchIn(t)) add(MetaCategory.DESCRIPTION)
            if (Regex("documentid|instanceid|uuid|uniqueid").containsMatchIn(t)) add(MetaCategory.IDS)
            if (Regex("history|derivedfrom|ingredient").containsMatchIn(t)) add(MetaCategory.CUSTOM)
        }.ifEmpty { setOf(MetaCategory.CUSTOM) }
    }
}

/**
 * Temporary copies are overwritten with zeros before they are deleted. On flash storage the controller may keep the old blocks;
 * this removes the copy from the file system and from any later read by FlaK, which is what an app can promise.
 */
fun wipeFile(file: File) = file.wipe()

internal fun File.wipe() {
    if (!isFile) return
    runCatching {
        RandomAccessFile(this, "rw").use { f ->
            val zero = ByteArray(64 * 1024)
            var left = f.length()
            f.seek(0)
            while (left > 0) {
                val n = minOf(left, zero.size.toLong()).toInt()
                f.write(zero, 0, n)
                left -= n
            }
            f.fd.sync()
        }
    }
    delete()
}
