package dev.flak.ai.domain.character

import java.io.File
import java.security.MessageDigest

/**
 * Which of [known] a file is byte for byte: sizes first (a file of another size is another picture), then SHA-256, each file read
 * at most once. The one way FlaK tells a file is one it made: her delivered photos among attachments ([OwnPhotos]) and generated
 * images among a character's references ([GeneratedReferences]).
 *
 * A picture FlaK kept before it cleaned what it receives still has the provider's metadata, and its copy in the gallery now has none
 * (the user, 2026-11-11: «метадані мають чиститися і при отриманні і збереженні фото»): the same pixels then match by their bytes
 * without metadata, among known files no smaller than the file and at most [METADATA_SLACK] larger. Only a file that itself has no
 * metadata can be such a copy (a camera's photo has its EXIF and is never one), so only such a file is looked for that way; each
 * known file is cleaned once per process for its size and time ([CLEAN_DIGESTS]) — the independent verify of 8.5.3: cleaned again
 * on every turn, the known photos of a character were read and cleaned on the turn's path.
 */
class SameBytes<T>(known: List<T>, private val path: (T) -> String) {
    private val bySize = known.mapNotNull { k -> File(path(k)).takeIf { it.isFile }?.let { it.length() to k } }.groupBy({ it.first }, { it.second })
    private val digests = HashMap<String, String?>()

    /** The known item whose file has exactly the bytes of [file], or the same bytes without metadata ([cleanDigest]), or null. */
    fun of(file: String): T? {
        val f = File(file)
        if (!f.isFile) return null
        val same = bySize[f.length()].orEmpty()
        if (same.isNotEmpty()) digest(file)?.let { own -> same.firstOrNull { digest(path(it)) == own }?.let { return it } }
        if (bySize.keys.none { it in f.length()..f.length() + METADATA_SLACK }) return null
        val clean = cleanDigest(file) ?: return null
        // A file with metadata of its own is no cleaned copy of anything FlaK kept.
        if (clean != digest(file)) return null
        return bySize.filterKeys { it in f.length()..f.length() + METADATA_SLACK }.values.flatten().firstOrNull { cleanDigest(path(it)) == clean }
    }

    private fun digest(file: String) = digests.getOrPut(file) {
        runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            File(file).inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    /** The digest of [file]'s bytes without metadata; a file the sanitizer cannot read has none. */
    private fun cleanDigest(file: String): String? {
        val f = File(file)
        if (!f.isFile || f.length() > CLEAN_LIMIT) return null
        val key = "${f.absolutePath}|${f.length()}|${f.lastModified()}"
        synchronized(CLEAN_DIGESTS) { if (CLEAN_DIGESTS.containsKey(key)) return CLEAN_DIGESTS[key] }
        val digest = runCatching { sha256(dev.flak.ai.domain.privacy.MetadataSanitizer.cleanBytes(f.readBytes(), f.name, record = false).bytes) }.getOrNull()
        synchronized(CLEAN_DIGESTS) { CLEAN_DIGESTS[key] = digest }
        return digest
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal companion object {
        /** A provider's metadata (EXIF, XMP, a C2PA manifest) is at most this much of a picture. */
        const val METADATA_SLACK = 1L shl 20
        /** Pictures up to this size are cleaned to compare; a larger file is compared by its bytes only. */
        const val CLEAN_LIMIT = 40L shl 20
        /** Clean digests by path, size and time, kept for the process: the latest [CLEAN_CACHE] files. */
        const val CLEAN_CACHE = 1024
        val CLEAN_DIGESTS = object : LinkedHashMap<String, String?>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>) = size > CLEAN_CACHE
        }
    }
}
