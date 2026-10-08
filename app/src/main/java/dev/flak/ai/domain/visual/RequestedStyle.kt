package dev.flak.ai.domain.visual

/**
 * The visual style or medium the user named in this request, in the user's own words.
 *
 * The turn decision classifies only RAW_PHONE, CINEMATIC and EDITORIAL. Anything else the user
 * asked for — anime, a watercolour, a 3D render, black-and-white film, a studio photoshoot — was
 * left unclassified, so a character photo fell back to its RAW phone default, whose style line
 * forbids a CGI, studio or posed look: the provider received the request together with an
 * instruction against it. A named style now wins over the decision and over the default.
 *
 * [AS_REQUESTED] carries the matched words so a later "another angle" keeps the style.
 */
object RequestedStyle {
    const val AS_REQUESTED = "AS_REQUESTED:"
    private val classified = setOf("RAW_PHONE", "CINEMATIC", "EDITORIAL")

    private val cinematic = listOf("кінематограф", "кинематограф", "cinematic", "film still", "як у кіно", "как в кино")
    private val editorial = listOf("editorial", "журнальн", "magazine")
    private val named = listOf(
        "аніме", "аниме", "anime", "манга", "manga",
        "мультяш", "мультфільм", "мультфильм", "cartoon", "pixar", "дісне", "disney",
        "ілюстрац", "иллюстрац", "illustration", "намальован", "нарисован", "sketch", "скетч", "ескіз", "эскиз",
        "акварел", "watercolor", "watercolour", "олією", "маслом", "oil painting", "живопис",
        "3d", "3д", "рендер", "render", "cgi",
        "піксель", "пиксель", "pixel art", "8-bit", "8 біт", "8 бит",
        "чорно-біл", "черно-бел", "black and white", "black-and-white", "b&w", "монохром", "monochrome",
        "плівк", "пленк", "film photo", "analog", "аналогов", "35mm", "35 мм", "полароїд", "полароид", "polaroid",
        "вінтаж", "винтаж", "vintage", "ретро", "retro",
        "студійн", "студийн", "studio", "фотосесі", "фотосесси", "photoshoot", "глянц", "glamour", "гламур",
        "комікс", "комикс", "comic",
    )
    private val negation = Regex("(?iu)(?:^|[^\\p{L}])(не|без|no|not|without)\\s+(\\p{L}+\\s+)?$")

    /** "CINEMATIC", "EDITORIAL", "AS_REQUESTED:<the user's words>" or null when nothing is named. */
    fun of(userText: String): String? {
        val text = userText.lowercase()
        fun found(stems: List<String>) = stems.mapNotNull { stem ->
            var at = text.indexOf(stem)
            while (at >= 0 && negation.containsMatchIn(text.substring(maxOf(0, at - 24), at))) at = text.indexOf(stem, at + 1)
            at.takeIf { it >= 0 }
        }
        if (found(cinematic).isNotEmpty()) return "CINEMATIC"
        if (found(editorial).isNotEmpty()) return "EDITORIAL"
        val starts = found(named)
        if (starts.isEmpty()) return null
        // The whole words the user wrote, in their order: «студійну», «чорно-білому».
        val words = starts.sorted().map { start ->
            var from = start
            while (from > 0 && (userText[from - 1].isLetterOrDigit() || userText[from - 1] == '-')) from--
            var to = start
            while (to < userText.length && (userText[to].isLetterOrDigit() || userText[to] in "-&")) to++
            userText.substring(from, to)
        }.distinct()
        return AS_REQUESTED + words.joinToString(", ")
    }

    /** A style a continuation may carry on: a classified one or one the user named. */
    fun isKnown(style: String?) = style != null && (style in classified || style.startsWith(AS_REQUESTED))

    /** The user's own words for an [AS_REQUESTED] style; null for anything else. */
    fun words(style: String) = style.takeIf { it.startsWith(AS_REQUESTED) }?.removePrefix(AS_REQUESTED)
}
