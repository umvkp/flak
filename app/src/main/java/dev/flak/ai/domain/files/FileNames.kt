package dev.flak.ai.domain.files

import java.text.Normalizer

/**
 * FILE-02: the name a file FlaK makes is given to the user under — an exported chat is named by its title, never by a
 * generated id (the user, 2026-10-26: «випадковий рядок замість назви розмови»: `shareText` fell back to `uid().md`).
 *
 * The name keeps the title's words, Ukrainian and emoji included (NFC), and is safe on every store a user saves to:
 * no path parts (`/`, `\`, `..`), no control or invisible direction characters, none of `<>:"|?*` (FAT/NTFS/SAF
 * providers refuse them; they become `_`), no trailing dots or spaces, no Windows device names, at most
 * [MAX_NAME_BYTES] bytes of UTF-8 with the extension, cut between whole characters (never inside a surrogate pair or a
 * combining sequence). The extension is added once.
 */
object FileNames {
    /** Bytes of UTF-8 a whole name (with its extension) may take: 255 is the limit of ext4, FAT and most providers. */
    const val MAX_NAME_BYTES = 200

    private val FORBIDDEN = Regex("[<>:\"/\\\\|?*]")
    // C0/C1 controls, bidi overrides and isolates, zero-width marks and the BOM: invisible, or able to make a name read otherwise.
    private val INVISIBLE = Regex("[\\p{Cc}\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]")
    private val RESERVED = Regex("(?i)^(con|prn|aux|nul|com[0-9]|lpt[0-9])$")

    /**
     * A safe file name for [title] with [extension] (without the dot), or [fallback] when nothing of the title is left.
     * «План подорожі.md» with extension `md` stays «План подорожі.md».
     */
    fun of(title: String, extension: String, fallback: String): String {
        val ext = extension.trim().trimStart('.').lowercase().filter { it.isLetterOrDigit() }.take(10)
        val suffix = if (ext.isBlank()) "" else ".$ext"
        val base = clean(title).let { if (ext.isNotBlank() && it.endsWith(suffix, ignoreCase = true)) it.dropLast(suffix.length).trimEnd(' ', '.') else it }
            .ifBlank { clean(fallback) }.ifBlank { "FlaK" }
        val guarded = if (RESERVED.matches(base)) "${base}_" else base
        return cut(guarded, MAX_NAME_BYTES - suffix.toByteArray().size) + suffix
    }

    /** The name's words with nothing a file system or a path could misread. */
    fun clean(value: String): String {
        val nfc = Normalizer.normalize(value, Normalizer.Form.NFC)
        return nfc.replace(INVISIBLE, " ")
            .replace(FORBIDDEN, "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            // «..» alone or as a part is a path step; a leading dot hides the file.
            .replace(Regex("\\.{2,}"), ".")
            .trim(' ', '.', '_')
    }

    /** [value] cut to [maxBytes] of UTF-8 at the end of a whole user-perceived character. */
    fun cut(value: String, maxBytes: Int): String {
        if (value.toByteArray().size <= maxBytes) return value
        val breaks = java.text.BreakIterator.getCharacterInstance()
        breaks.setText(value)
        var end = 0
        var next = breaks.next()
        while (next != java.text.BreakIterator.DONE && value.substring(0, next).toByteArray().size <= maxBytes) {
            end = next
            next = breaks.next()
        }
        return value.substring(0, end).trimEnd(' ', '.', '_')
    }

    /** «Назва (2).md» for the second file of one name in [taken] (case-insensitive), the name itself when it is free. */
    fun unique(name: String, taken: Set<String>): String {
        val lower = taken.map { it.lowercase() }.toSet()
        if (name.lowercase() !in lower) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 2
        while ("$stem ($n)$ext".lowercase() in lower) n++
        return "$stem ($n)$ext"
    }
}
