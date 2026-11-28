package dev.flak.ai.domain.privacy

import dev.flak.ai.domain.privacy.MetadataNotRemoved.Reason
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one owner of «what does this file say about its author, and take it out» (the user, 2026-10-26). Everything happens on the
 * device, on a copy; the user's own file is never changed. A file is cleaned, then read again by [MetadataVerifier]; only a file
 * that passes both is handed on. When a step fails the answer is [MetadataNotRemoved], never the original in its place.
 */
object MetadataSanitizer {
    /** Formats cleaned in memory are read whole up to this size; MP4/MOV/HEIF and WebM are cleaned in place on a disk copy. */
    const val MEMORY_LIMIT = 64L * 1024 * 1024

    private val textExtensions = setOf("txt", "md", "markdown", "csv", "tsv", "json", "jsonl", "xml", "yaml", "yml", "html", "htm", "log",
        "kt", "java", "py", "js", "ts", "css", "sql", "ini", "toml", "srt", "vtt", "ics", "vcf")

    /** The format by the file's own bytes; the name only separates text formats and an Office package from a plain ZIP. */
    fun detect(head: ByteArray, name: String? = null): FileFormat {
        fun at(i: Int, vararg b: Int) = head.size >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val brand = if (head.size >= 12) String(head, 8, 4, Charsets.ISO_8859_1) else ""
        return when {
            at(0, 0xFF, 0xD8, 0xFF) -> FileFormat.JPEG
            at(0, 0x89, 0x50, 0x4E, 0x47) -> FileFormat.PNG
            head.startsWithAt(0, "RIFF") && head.startsWithAt(8, "WEBP") -> FileFormat.WEBP
            head.startsWithAt(0, "RIFF") && head.startsWithAt(8, "WAVE") || head.startsWithAt(0, "RF64") -> FileFormat.WAV
            head.startsWithAt(0, "RIFF") && head.startsWithAt(8, "AVI ") -> FileFormat.AVI
            head.startsWithAt(0, "GIF8") -> FileFormat.GIF
            head.startsWithAt(4, "ftyp") && brand in setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif", "avis", "mif2") ->
                if (brand == "msf1" || brand == "hevc" || brand == "avis") FileFormat.MP4 else FileFormat.HEIF
            head.startsWithAt(4, "ftyp") || head.startsWithAt(4, "moov") || head.startsWithAt(4, "mdat") || head.startsWithAt(4, "wide") || head.startsWithAt(4, "free") && ext in setOf("mov", "mp4", "m4a") -> FileFormat.MP4
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> FileFormat.EBML
            head.startsWithAt(0, "ID3") || ext == "mp3" && at(0, 0xFF) && head.size > 1 && (head[1].toInt() and 0xE0) == 0xE0 -> FileFormat.MP3
            String(head, 0, minOf(head.size, 1024), Charsets.ISO_8859_1).contains("%PDF-") -> FileFormat.PDF
            at(0, 0x50, 0x4B, 0x03, 0x04) -> when (ext) {
                "docx", "docm", "dotx", "dotm", "xlsx", "xlsm", "xltx", "xltm", "pptx", "pptm", "potx", "potm", "ppsx", "ppsm", "vsdx" -> FileFormat.OOXML
                "odt", "ods", "odp", "odg", "odf", "ott", "ots", "otp", "odm" -> FileFormat.ODF
                else -> if (String(head, Charsets.ISO_8859_1).contains("mimetypeapplication/vnd.oasis.opendocument")) FileFormat.ODF else FileFormat.ZIP
            }
            at(0, 0xD0, 0xCF, 0x11, 0xE0) -> FileFormat.LEGACY_OFFICE
            head.startsWithAt(0, "{\\rtf") -> FileFormat.RTF
            head.startsWithAt(0, "II*\u0000") || head.startsWithAt(0, "MM\u0000*") -> FileFormat.TIFF
            ext == "svg" || String(head, 0, minOf(head.size, 4096), Charsets.UTF_8).let { "<svg" in it && ("<?xml" in it || it.trimStart().startsWith("<svg")) } -> FileFormat.SVG
            else -> FileFormat.OTHER_MEDIA
        }
    }

    /** Office packages are recognised by their content too: a DOCX saved under another name is still a DOCX. */
    private fun refineZip(bytes: ByteArray, format: FileFormat): FileFormat =
        if (format != FileFormat.ZIP) format
        else if (String(bytes, 0, minOf(bytes.size, 1 shl 16), Charsets.ISO_8859_1).contains("[Content_Types].xml")) FileFormat.OOXML else format

    fun kind(file: File, name: String? = file.name): MediaKind {
        val head = file.inputStream().use { input -> ByteArray(4096).let { b -> val n = input.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } }
        val f = detect(head, name)
        return if (f == FileFormat.OTHER_MEDIA && name?.substringAfterLast('.', "")?.lowercase() in textExtensions) MediaKind.NONE else f.kind
    }

    /** A picture inside a document: cleaned and verified like any other, reported as part of its document. */
    internal fun cleanImageBytes(b: ByteArray, name: String): Cleaned = cleanBytes(b, name, record = false)

    /**
     * Cleans and verifies [bytes] (a copy: the caller's array is not changed). Throws [MetadataNotRemoved] for a format FlaK does
     * not clean, a damaged file, a signed or encrypted document, or residue the verifier still finds.
     */
    fun cleanBytes(bytes: ByteArray, name: String = "", record: Boolean = true): Cleaned {
        if (bytes.size > MEMORY_LIMIT) throw MetadataNotRemoved(Reason.TOO_LARGE, null)
        val format = refineZip(bytes, detect(bytes.copyOfRange(0, minOf(bytes.size, 4096)), name))
        val cleaned = when (format) {
            FileFormat.JPEG -> JpegCleaner.clean(bytes, name)
            FileFormat.PNG -> PngCleaner.clean(bytes, name)
            FileFormat.WEBP -> WebpCleaner.clean(bytes, name)
            FileFormat.GIF -> GifCleaner.clean(bytes, name)
            FileFormat.SVG -> SvgCleaner.clean(bytes, name)
            FileFormat.HEIF -> bytes.copyOf().let { c -> Cleaned(c, IsoBmff.cleanHeif(ArrayStore(c), name)) }
            FileFormat.MP4 -> bytes.copyOf().let { c -> Cleaned(c, IsoBmff.cleanVideo(ArrayStore(c), name)) }
            FileFormat.EBML -> bytes.copyOf().let { c -> Cleaned(c, EbmlCleaner.clean(ArrayStore(c), name)) }
            FileFormat.MP3 -> Mp3Cleaner.clean(bytes, name)
            FileFormat.WAV -> WavCleaner.clean(bytes, name)
            FileFormat.OOXML, FileFormat.ODF -> ZipDocCleaner.clean(bytes, name)
            FileFormat.PDF -> PdfCleaner.clean(bytes, name)
            FileFormat.RTF -> RtfCleaner.clean(bytes, name)
            FileFormat.LEGACY_OFFICE -> throw MetadataNotRemoved(
                if (String(bytes, Charsets.UTF_16LE).contains("EncryptionInfo")) Reason.ENCRYPTED else Reason.UNSUPPORTED, format)
            else -> throw MetadataNotRemoved(Reason.UNSUPPORTED, format)
        }
        verify(cleaned.report.format, ArrayStore(cleaned.bytes))
        if (record) record(cleaned.report)
        return cleaned
    }

    /**
     * Writes a cleaned copy of [source] to [target]. Video and HEIF are copied to [target] and cleaned there in place, so a long
     * video never sits in memory; everything else is read whole within [MEMORY_LIMIT]. On any failure [target] is wiped.
     */
    fun cleanFile(source: File, target: File, name: String = source.name): MetadataReport {
        require(source.isFile) { "missing file" }
        val head = source.inputStream().use { input -> ByteArray(4096).let { b -> val n = input.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } }
        val format = detect(head, name)
        try {
            target.parentFile?.mkdirs()
            if (format == FileFormat.MP4 || format == FileFormat.EBML || format == FileFormat.HEIF) {
                source.copyTo(target, overwrite = true)
                val report = RandomAccessFile(target, "rw").use { raf ->
                    val store = FileStore(raf)
                    val r = when (format) {
                        FileFormat.MP4 -> IsoBmff.cleanVideo(store, name)
                        FileFormat.EBML -> EbmlCleaner.clean(store, name)
                        else -> IsoBmff.cleanHeif(store, name)
                    }
                    verify(format, store)
                    r
                }
                return report.also(::record)
            }
            if (source.length() > MEMORY_LIMIT) throw MetadataNotRemoved(Reason.TOO_LARGE, format)
            val cleaned = cleanBytes(source.readBytes(), name)
            target.writeBytes(cleaned.bytes)
            return cleaned.report
        } catch (e: Throwable) {
            target.wipe()
            throw when (e) {
                is MetadataNotRemoved -> e
                is OutOfMemoryError -> MetadataNotRemoved(Reason.TOO_LARGE, format)
                else -> MetadataNotRemoved(Reason.MALFORMED, format, e.javaClass.simpleName)
            }
        }
    }

    private fun verify(format: FileFormat, store: Store) {
        val left = MetadataVerifier.residue(format, store)
        if (left.isNotEmpty()) throw MetadataNotRemoved(Reason.VERIFY_FAILED, format, left.joinToString())
    }

    private val _reports = MutableStateFlow<List<MetadataReport>>(emptyList())

    /** The latest cleanings of this process (no file names are kept beyond it), newest first, for Settings. */
    val reports: StateFlow<List<MetadataReport>> = _reports.asStateFlow()

    private fun record(report: MetadataReport) {
        _reports.value = (listOf(report) + _reports.value).take(20)
    }
}

/** The user's switches (Settings → Конфіденційність → Метадані файлів). Read on every use: a change applies at once. */
object MetadataPolicy {
    const val AUTO = "metaAuto"
    const val PHOTOS = "metaPhotos"
    const val VIDEOS = "metaVideos"
    const val DOCUMENTS = "metaDocuments"
    const val EXPORTED = "metaExported"
    const val SHOW_RESULT = "metaShowResult"

    @Volatile var auto = true
    @Volatile var photos = true
    @Volatile var videos = true
    @Volatile var documents = true
    @Volatile var exported = true
    @Volatile var showResult = false

    fun apply(values: Map<String, String>) {
        auto = values[AUTO] != "false"
        photos = values[PHOTOS] != "false"
        videos = values[VIDEOS] != "false"
        documents = values[DOCUMENTS] != "false"
        exported = values[EXPORTED] != "false"
        showResult = values[SHOW_RESULT] == "true"
    }

    private fun of(kind: MediaKind) = when (kind) {
        MediaKind.PHOTO -> photos
        MediaKind.VIDEO -> videos
        MediaKind.DOCUMENT -> documents
        MediaKind.NONE -> false
    }

    /** Before a file goes to a model. */
    fun forModel(kind: MediaKind) = auto && of(kind)

    /** Before a file leaves FlaK (share, save as, the gallery). */
    fun forExport(kind: MediaKind) = auto && exported && of(kind)

    /**
     * A picture a generator sends back, before FlaK keeps it (the user, 2026-11-11: «метадані мають чиститися і при отриманні і
     * збереженні фото»): its pixels as sent, its metadata (the provider's EXIF, XMP, C2PA) not kept.
     */
    fun forReceived(kind: MediaKind) = auto && of(kind)
}
