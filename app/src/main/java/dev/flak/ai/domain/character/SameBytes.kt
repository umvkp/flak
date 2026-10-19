package dev.flak.ai.domain.character

import java.io.File
import java.security.MessageDigest

/**
 * Which of [known] a file is byte for byte: sizes first (a file of another size is another picture), then SHA-256, each file read
 * at most once. The one way FlaK tells a file is one it made: her delivered photos among attachments ([OwnPhotos]) and generated
 * images among a character's references ([GeneratedReferences]).
 */
class SameBytes<T>(known: List<T>, private val path: (T) -> String) {
    private val bySize = known.mapNotNull { k -> File(path(k)).takeIf { it.isFile }?.let { it.length() to k } }.groupBy({ it.first }, { it.second })
    private val digests = HashMap<String, String?>()

    /** The known item whose file has exactly the bytes of [file], or null. */
    fun of(file: String): T? {
        val f = File(file)
        val same = if (f.isFile) bySize[f.length()].orEmpty() else emptyList()
        if (same.isEmpty()) return null
        val own = digest(file) ?: return null
        return same.firstOrNull { digest(path(it)) == own }
    }

    private fun digest(file: String) = digests.getOrPut(file) { runCatching { sha256(File(file)) }.getOrNull() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
