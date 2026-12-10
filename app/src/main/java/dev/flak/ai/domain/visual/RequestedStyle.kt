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

    /**
     * RTE-10 (audit 9.5.0): [stem] at [at] names the style — it starts a word, and the words that only begin like one are not it:
     * «біля мангалу» is no manga, «в живописному місці» no painting, «хліб з маслом» no oil painting, «журнальний столик» no magazine
     * shoot. Each switched her natural phone look off and could carry over to the next frame.
     */
    private fun named(text: String, stem: String, at: Int): Boolean {
        if (at > 0 && text[at - 1].isLetterOrDigit()) return false
        val rest = text.substring(at + stem.length)
        val before = text.substring(maxOf(0, at - 6), at)
        return when (stem) {
            "манга" -> !rest.startsWith("л")
            "живопис" -> !rest.startsWith("н")
            "маслом" -> !Regex("(?iu)(?:^|[^\\p{L}])(?:з|із|зі|с|со)\\s+$").containsMatchIn(before)
            "журнальн" -> !Regex("(?iu)^\\p{L}*\\s+(?:столик|стіл|стол)").containsMatchIn(rest)
            else -> true
        }
    }

    /** "CINEMATIC", "EDITORIAL", "AS_REQUESTED:<the user's words>" or null when nothing is named. */
    fun of(userText: String): String? {
        val text = userText.lowercase()
        fun found(stems: List<String>) = stems.mapNotNull { stem ->
            var at = text.indexOf(stem)
            while (at >= 0 && (negation.containsMatchIn(text.substring(maxOf(0, at - 24), at)) || !named(text, stem, at))) at = text.indexOf(stem, at + 1)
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

    /** A style a next frame carries on as asked for: one only words name ([of]); RAW_PHONE is also every photo's default. */
    fun carries(style: String?) = style != null && style != "RAW_PHONE" && isKnown(style)

    /** IMG-105: each Cyrillic style stem's English name, for a generator that gets English only. */
    private val ENGLISH = listOf(
        "аніме" to "anime", "аниме" to "anime", "манга" to "manga", "мультяш" to "cartoon", "мультфільм" to "cartoon", "мультфильм" to "cartoon",
        "дісне" to "Disney", "ілюстрац" to "illustration", "иллюстрац" to "illustration", "намальован" to "hand-drawn", "нарисован" to "hand-drawn",
        "скетч" to "sketch", "ескіз" to "sketch", "эскиз" to "sketch", "акварел" to "watercolour", "олією" to "oil painting", "маслом" to "oil painting",
        "живопис" to "painting", "3д" to "3D", "рендер" to "3D render", "піксель" to "pixel art", "пиксель" to "pixel art", "8 біт" to "8-bit",
        "8 бит" to "8-bit", "чорно-біл" to "black-and-white", "черно-бел" to "black-and-white", "монохром" to "monochrome", "плівк" to "film photo",
        "пленк" to "film photo", "аналогов" to "analog", "35 мм" to "35mm", "полароїд" to "Polaroid", "полароид" to "Polaroid", "вінтаж" to "vintage",
        "винтаж" to "vintage", "ретро" to "retro", "студійн" to "studio", "студийн" to "studio", "фотосесі" to "photoshoot", "фотосесси" to "photoshoot",
        "глянц" to "glossy", "гламур" to "glamour", "комікс" to "comic", "комикс" to "comic",
    )

    /** The English of an [AS_REQUESTED] style's words: a Latin word as written, a Cyrillic one by its stem's English name, else left out. */
    fun englishWords(style: String): String? = words(style)?.split(", ")?.mapNotNull { word ->
        if (!GeneratorEnglish.cyrillic(word)) word
        else word.lowercase().let { lower -> ENGLISH.firstOrNull { (stem, _) -> lower.contains(stem) }?.second }
    }?.distinct()?.joinToString(", ")?.takeIf { it.isNotBlank() }

    /** The user's own words for an [AS_REQUESTED] style; null for anything else. */
    fun words(style: String) = style.takeIf { it.startsWith(AS_REQUESTED) }?.removePrefix(AS_REQUESTED)
}
