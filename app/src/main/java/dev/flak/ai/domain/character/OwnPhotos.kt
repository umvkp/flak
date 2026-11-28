package dev.flak.ai.domain.character

/**
 * Which images the user attaches are the character's own photos: byte for byte one FlaK made and delivered to the user as
 * her photo, in this chat or another of hers (CHR-11). Backup 28 (Pixel 10, 15.10 21:21): the user attached five of
 * Character 1's delivered photos with «А це хто»; the request carried the pictures alone, DeepSeek saw a body from behind with
 * no face and answered as her «Олег, це не я… не моє тіло, не моя кімната», and the extraction kept «чужі відверті фото»
 * as her focus. FlaK knows where those bytes came from and says so; what the user means by sending them stays the model's
 * to read.
 */
object OwnPhotos {
    /** A photo FlaK delivered as the character's: its file, the chat it went to and when. */
    data class Delivered(val path: String, val conversationId: String?, val created: Long)

    /** Attached image (0-based, in the message's order) → the delivered photo it is byte for byte. */
    fun match(attached: List<String>, delivered: List<Delivered>): Map<Int, Delivered> {
        if (attached.isEmpty() || delivered.isEmpty()) return emptyMap()
        val same = SameBytes(delivered) { it.path }
        return attached.mapIndexedNotNull { i, value -> same.of(value.substringAfter('|'))?.let { i to it } }.toMap()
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
}
