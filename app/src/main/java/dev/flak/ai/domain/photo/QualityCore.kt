package dev.flak.ai.domain.photo

/**
 * RFC 5.3.1, the Quality Core: the approved skin and camera text of each generator, sent word for word. The owner chose it in the
 * blind A/B of 2026-12-12 (RR-01); a length budget may shorten the scene, never this.
 *
 * Before 9.6.0 a prompt over a model's declared limit went through IMG-133's shortening: its compact replacements rewrote the skin
 * line into fewer words, and Seedream's one-paragraph caption, which has no section label, could be dropped whole as an «extra».
 * Now [protect] lifts the core out before any shortening and [restore] puts it back unchanged (at the end when its place was cut).
 */
object QualityCore {
    /** Every approved core text; the longer first, so a core inside another is never matched alone. */
    val TEXTS: List<String> = listOf(
        PhotoPromptAssembler.SEEDREAM_SKIN,
        PhotoPromptAssembler.SEEDREAM_SKIN_FRECKLED,
        PhotoPromptAssembler.ORIGINAL_SKIN,
        PhotoPromptAssembler.ORIGINAL_SKIN_FRECKLED,
        PhotoPromptAssembler.SEEDREAM_CAMERA,
        PhotoPromptAssembler.FACE_CAMERA,
        PhotoPromptAssembler.ORIGINAL_CAMERA,
        PhotoPromptAssembler.CORE_SKIN,
        PhotoPromptAssembler.CORE_SKIN_FRECKLED,
    ).sortedByDescending { it.length }
    // The labelled layout's skin line (PhotoRealismProfile.NATURAL_SKIN) is not here: for an editor of 1 500 characters it is said in its
    // approved short form («authentic unretouched skin for her age with real fine pores», IMG-133) — whole, it made the photo refused.

    private fun token(i: Int) = "QUALITYCORE$i"

    /** [prompt] with each core text it holds standing as a short token; the second value: the cores, by token index. */
    fun protect(prompt: String): Pair<String, List<String>> {
        var text = prompt
        val found = mutableListOf<String>()
        TEXTS.forEach { core ->
            if (text.contains(core)) {
                text = text.replace(core, token(found.size))
                found += core
            }
        }
        return text to found
    }

    /** How many characters the cores add back over their tokens. */
    fun reserve(cores: List<String>): Int = cores.withIndex().sumOf { (i, c) -> c.length - token(i).length + 2 }

    /** [shortened] with its tokens turned back into [cores]; a core whose token was cut is said at the end, as it was approved. */
    fun restore(shortened: String, cores: List<String>): String {
        var text = shortened
        val lost = mutableListOf<String>()
        cores.forEachIndexed { i, core -> if (text.contains(token(i))) text = text.replace(token(i), core) else lost += core }
        if (lost.isEmpty()) return text
        return text.trimEnd() + "\n" + lost.joinToString(", ") + "."
    }

    /** Whether every core of [original] reaches [sent] word for word. */
    fun kept(original: String, sent: String): Boolean = protect(original).second.all { sent.contains(it) }
}
