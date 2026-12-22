package dev.flak.ai.domain.visual

internal object EverydayPhoto {
    private val tee = Regex("""(?i)(?<![\p{L}])(?:t[- ‐‑]?shirt|tee|футбол[кц]\p{L}*)(?![\p{L}])""")
    private val layered = Regex("""(?i)(?:two |double |layered |дві |две |поверх |over another )""")

    fun duplicateShirt(requested: List<String>, candidate: String): Boolean =
        requested.count { tee.containsMatchIn(it) } == 1 && tee.findAll(candidate).take(2).count() == 2

    fun singleShirt(text: String): Boolean =
        tee.findAll(text).count() == 1 && !layered.containsMatchIn(text)

    private val home = Regex("""(?i)(?<![\p{L}])(?:кухн|диван|ліжк|ліжц|кроват|вікн|окн|дзеркал|зеркал|тушш|kitchen|sofa|couch|bed\b|mirror|window)""")
    fun domestic(text: String) = home.containsMatchIn(text)
}
