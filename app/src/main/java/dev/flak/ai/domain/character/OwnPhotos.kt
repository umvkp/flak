package dev.flak.ai.domain.character

import java.io.File
import java.security.MessageDigest

/**
 * Which images the user attaches are the character's own photos: byte for byte one FlaK made and delivered to the user as
 * her photo, in this chat or another of hers (CHR-11). Backup 28 (Pixel 10, 15.10 21:21): the user attached five of
 * Ksyusha's delivered photos with «А це хто»; the request carried the pictures alone, DeepSeek saw a body from behind with
 * no face and answered as her «Макс, це не я… не моє тіло, не моя кімната», and the extraction kept «чужі відверті фото»
 * as her focus. FlaK knows where those bytes came from and says so; what the user means by sending them stays the model's
 * to read.
 */
object OwnPhotos {
    /** A photo FlaK delivered as the character's: its file, the chat it went to and when. */
    data class Delivered(val path: String, val conversationId: String?, val created: Long)

    /** Attached image (0-based, in the message's order) → the delivered photo it is byte for byte. */
    fun match(attached: List<String>, delivered: List<Delivered>): Map<Int, Delivered> {
        if (attached.isEmpty() || delivered.isEmpty()) return emptyMap()
        // Sizes first: a file of another size is another picture, and most attachments are never read twice.
        val bySize = delivered.mapNotNull { d -> File(d.path).takeIf { it.isFile }?.let { it.length() to d } }.groupBy({ it.first }, { it.second })
        val digests = HashMap<String, String?>()
        fun digest(path: String) = digests.getOrPut(path) { runCatching { sha256(File(path)) }.getOrNull() }
        return attached.mapIndexedNotNull { i, value ->
            val path = value.substringAfter('|')
            val file = File(path)
            val same = if (file.isFile) bySize[file.length()].orEmpty() else emptyList()
            if (same.isEmpty()) return@mapIndexedNotNull null
            val own = digest(path) ?: return@mapIndexedNotNull null
            same.firstOrNull { digest(it.path) == own }?.let { i to it }
        }.toMap()
    }

    /** FlaK's fact for the turn that carries the images: which of them are her photos, and where and when she sent each. */
    fun note(name: String, matched: Map<Int, Delivered>, conversationId: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? {
        if (matched.isEmpty()) return null
        val at = java.time.format.DateTimeFormatter.ofPattern("d MMMM 'at' HH:mm", java.util.Locale.ENGLISH)
        val each = matched.toSortedMap().entries.joinToString("; ") { (i, d) ->
            "image ${i + 1}: sent on " + java.time.Instant.ofEpochMilli(d.created).atZone(zone).format(at) +
                if (d.conversationId == conversationId) " in this chat" else " in another chat with the user"
        }
        return "[The images attached to the user's next message include photos of $name that FlaK made and delivered to the user as " +
            "$name's own photos ($each). They are $name's photos; FlaK does not know what the user means by sending them.]"
    }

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
