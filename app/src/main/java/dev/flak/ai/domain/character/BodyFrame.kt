package dev.flak.ai.domain.character

import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ReferenceTag

/**
 * PHO-10 (audit 9.5.0): «nude» as a word of undress, never the colour — «nude tights», «nude heels», «nude lipstick», «nude-coloured
 * dress» were rewritten «undressed tights», a frame read as undressed, and her dress in a cafe became outerwear. For regex alternations.
 */
internal const val NUDE_WORD = "nude(?![\\s-]+(?:colou?r\\w*|tone\\w*|shade\\w*|tights|stockings|pantyhose|nylons|heels|pumps|shoes|sandals|flats|" +
    "lipstick|lip\\w*|makeup|make-up|nail\\w*|polish|manicure|eyeshadow|palette|dress\\w*|top|slip|blouse|skirt|sweater|cardigan|trench|coat|knit|" +
    "silk|satin|beige|pink|blush|bodysuit|leotard|bra|panties|lingerie|underwear)(?![\\p{L}]))"

/**
 * IMG-147 (the user, 2026-11-15: «не прикріплюй зображувальні референси BODY та ANATOMY до звичайних одягнених і портретних кадрів»):
 * every enabled body reference went with every photo, a selfie in a t-shirt too. Seedream on OpenRouter checks the pictures it is
 * given: with an explicit anatomy reference beside her face a dressed selfie was refused in 3 s, 2 of 2, while the same prompt with
 * her face alone, or with a topless figure reference, was drawn (2026-11-15). In a dressed frame her figure is said in words
 * (Appearance `body:`, `features:`); a figure reference goes with a frame that shows her figure, an anatomy reference only with a
 * frame where she is undressed. What she wears is the scene's clothing, written by the brief from the conversation.
 */
object BodyFrame {
    private val HARMLESS_BARE = Regex("(?i)\\bbare[-\\s]+(?:shoulders?|shouldered|feet|foot|legs?|arms?|neck|ankles?|hands?|knees?|midriffs?|thighs?|collarbones?|clavicles?)\\b")
    private val GENITAL_AND_INTIMATE_EXPOSURE = Regex(
        "(?iu)(?<![\\p{L}])(" +
            "vulva|pussy|vagina|labia|clitoris|clit|pubic|crotch|groin|genitals?|anus|nipples?|areol(?:a|ae|as)|" +
            "пізд\\p{L}*|пизд\\p{L}*|піс(?:я|ю|і|ьк\\p{L}*|юн\\p{L}*)|піхв\\p{L}*|вагін\\p{L}*|вульв\\p{L}*|клітор\\p{L}*|лобок\\p{L}*|анус\\p{L}*" +
            ")(?![\\p{L}])"
    )
    private val LOWER_BODY_OR_INTIMATE_POSE = Regex(
        "(?iu)(?<![\\p{L}])(" +
            "(?:spread|parted|open)\\s+(?:legs|thighs)|between\\s+(?:her\\s+)?(?:legs|thighs)|" +
            "розсун\\p{L}*\\s+(?:ног\\p{L}*|ніж\\p{L}*)|позстав\\p{L}*\\s+(?:ног\\p{L}*|ніж\\p{L}*)|" +
            "розкри\\p{L}*\\s+(?:ног\\p{L}*|ніж\\p{L}*)|між\\s+(?:ніг|стег\\p{L}*)" +
            ")(?![\\p{L}])"
    )
    private val UNDRESSED = Regex(
        "(?iu)(?<![\\p{L}])(undress\\w*|naked|" + NUDE_WORD + "|nudity|topless|bottomless|nothing on|no top|no bottoms?|no bra|no panties|no underwear|no clothing|no clothes|" +
            "without\\s+clothes|гола|голу|голі|голою|голая|голую|оголен\\p{L}*|обнажен\\p{L}*|без\\s+одягу|без\\s+одежды|без\\s+білизни|без\\s+трус\\p{L}*|без\\s+ліф\\p{L}*|" +
            "цицьк\\p{L}*|сиськ\\p{L}*|груди\\s+(?:голі|видно|без)|голої\\s+поп\\p{L}*|голу\\s+поп\\p{L}*|всю\\s+попу|поп\\p{L}*\\s+без|" +
            "bare (?:bottom|butt|buttocks|breasts?|chest|body|hips)|" +
            "(?:breasts?|chest|bottom|butt|buttocks|hips)\\s+(?:is\\s+|are\\s+)?(?:bare|naked|nude|unclothed|undressed|exposed|uncovered))(?![\\p{L}])"
    )
    private val FIGURE = Regex(
        "(?i)\\b(lingerie|underwear|panties|bra|bralette|bikini|swimsuit|swimwear|thong|briefs|towel|bodysuit|corset|teddy|negligee|babydoll|chemise|" +
            "crop[- ]top|sports bra|short shorts|leggings|tight|form[- ]fitting|figure[- ]hugging|butt|buttocks|bottom|rear view|from behind)\\b"
    )
    private val FACE_CLOSE_UP = Regex(
        "(?i)\\b(close[- ]?up\\s+(?:of\\s+(?:her |his |the )?face|from\\s+(?:her |his |the )?shoulders\\s+up)|" +
            "from\\s+(?:her |his |the )?shoulders\\s+up,?\\s+(?:the\\s+)?camera\\s+close\\s+to\\s+(?:her |his |the )?face|" +
            "shoulders[- ]?up|head[- ]?and[- ]?shoulders)\\b"
    )

    private val BARE_OR_NONE_CLOTHING = Regex("(?iu)\\b(?:bare|nothing|none)\\b|\\bno\\s+longer\\s+worn\\b")

    /** Whether [composition] explicitly describes a head/shoulders/face close-up without lower body. */
    fun isFaceCloseUp(composition: String): Boolean =
        composition.isNotBlank() && FACE_CLOSE_UP.containsMatchIn(composition)

    fun undressed(vararg texts: String): Boolean = texts.any {
        if (it.isBlank()) return@any false
        val cleaned = HARMLESS_BARE.replace(it, "")
        UNDRESSED.containsMatchIn(cleaned) || GENITAL_AND_INTIMATE_EXPOSURE.containsMatchIn(cleaned)
    }

    /**
     * Whether any text asks for explicit intimate anatomy, genital exposure, or spread/parted lower-body poses.
     * Excludes non-intimate dressed phrases like "bare shoulders" or "bare back" in evening wear.
     */
    fun isExplicitIntimateRequest(vararg texts: String): Boolean = texts.any {
        if (it.isBlank()) return@any false
        val cleaned = HARMLESS_BARE.replace(it, "")
        undressed(cleaned) || LOWER_BODY_OR_INTIMATE_POSE.containsMatchIn(cleaned)
    }

    /** Whether a scene's [clothing] string describes undress/bare torso/breasts rather than dressed bare limbs/shoulders/feet. */
    fun isUnclothedClothing(clothing: String): Boolean {
        if (clothing.isBlank()) return false
        val cleaned = HARMLESS_BARE.replace(clothing, "")
        return UNDRESSED.containsMatchIn(cleaned) || GENITAL_AND_INTIMATE_EXPOSURE.containsMatchIn(cleaned) || BARE_OR_NONE_CLOTHING.containsMatchIn(cleaned)
    }

    /** Whether any text explicitly asks for lingerie, swimwear, a towel, or form-fitting attire. */
    fun wantsFigure(vararg texts: String): Boolean = texts.any { FIGURE.containsMatchIn(it) }

    /** A figure or anatomy reference, whether FlaK counts it among her identity references or sends it as an extra look. */
    fun isBody(reference: CharacterReference): Boolean = reference.tagList.any { it == ReferenceTag.BODY || it == ReferenceTag.ANATOMY }

    /**
     * Whether [reference] goes with a frame whose clothing/scene is [clothing] and [context]:
     * - never on an explicit face-only close-up unless undress is in the frame;
     * - anatomy when she is undressed;
     * - her figure when she is undressed or in underwear, swimwear, a towel or form-fitting clothes.
     */
    fun wants(reference: CharacterReference, clothing: String, vararg context: String, composition: String = ""): Boolean {
        val all = arrayOf(clothing, *context, composition)
        val bare = undressed(*all)
        if (!bare && composition.isNotBlank() && FACE_CLOSE_UP.containsMatchIn(composition)) return false
        return if (ReferenceTag.ANATOMY in reference.tagList) bare
        else bare || all.any { FIGURE.containsMatchIn(it) }
    }
}
