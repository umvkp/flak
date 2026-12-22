package dev.flak.ai.domain.visual

import org.json.JSONArray
import org.json.JSONObject

/**
 * How literally an image request is followed.
 * STRICT: explicit request and reference images are followed literally, nothing is invented.
 * BALANCED: explicit attributes are locked, unspecified details may be filled in.
 * CREATIVE: more freedom for unspecified details (explicit ones are still kept).
 */
enum class FidelityMode(val title: String, val hint: String) {
    STRICT("Точно", "Максимально буквально за запитом і референсом"),
    BALANCED("Збалансовано", "Головне зберігається, дрібниці можна доповнити"),
    CREATIVE("Творчо", "Більше вільної інтерпретації");

    /** Reference-based requests are never looser than Strict unless the user chose Creative. */
    fun forReferences(hasReferences: Boolean) = if (hasReferences && this == BALANCED) STRICT else this

    companion object {
        const val KEY = "imageFidelity"

        fun of(name: String?) = entries.find { it.name == name } ?: BALANCED
    }
}

/**
 * Prompt adaptation for image generation (chat messages are always sent verbatim).
 * OFF: wording kept as written (only technical formatting).
 * SAFE: ambiguous/colloquial style words are made precise; every explicit attribute is kept.
 * ENHANCED: preserve the request first; clarify only problematic wording before generating.
 * Never an automatic second request after a provider refusal (docs/CONTENT_POLICY.md); the user
 * may ask for an alternative wording on the refusal card and send it themselves.
 */
enum class AdaptationMode(val title: String, val hint: String) {
    INHERIT_GLOBAL("Глобально", "Динамічно використовувати глобальний режим"),
    OFF("Вимкнено", "Передавати запит майже без змін"),
    SAFE("Безпечно", "Уточнювати формулювання, не змінюючи задум"),
    ENHANCED("Посилено", "Зберігати задум і уточнювати лише проблемні частини до генерації");

    companion object {
        const val KEY = "promptAdaptation"

        fun of(name: String?) = if (name == "STRONG") ENHANCED else entries.find { it.name == name && it != INHERIT_GLOBAL } ?: SAFE

        fun effective(chat: String?, global: String?): AdaptationMode =
            of(if (chat.isNullOrBlank() || chat == INHERIT_GLOBAL.name) global else chat)
    }
}

/** What a reference image is used for. */
enum class ReferenceRole(val label: String) {
    IDENTITY("identity (face, hair, body)"),
    OUTFIT("outfit"),
    SCENE("setting"),
    LIGHTING("lighting and time of day"),
    FRAMING("framing"),
    POSE("pose"),
    PROPS("props"),
    STYLE("photo style");

    companion object {
        val FULL = listOf(IDENTITY, OUTFIT, SCENE, LIGHTING, FRAMING, POSE, PROPS)
    }
}

/**
 * Reference mode of the images the user attached, from the user's own words. By default an
 * attached photo in "show me your photo" / "зроби так" is identity + outfit + scene + framing
 * (+ lighting, pose, props). In a character chat that has its own reference photos, the face stays
 * the character's unless the user explicitly says the attached face is the one to use.
 */
object ReferenceModes {
    private const val F = "(?iu)"
    private val faceOnly = Regex("$F(лише|тільки|тiльки|only)\\s+(обличчя|лице|face)|face only")
    private val useFace = Regex("$F(обличчя|лице|face)\\s+(як|з|from|like)|це\\s+(я|ти|вона|він|її обличчя)|same face|this is (me|you|her|him)")
    private val outfit = Regex(
        "$F(одяг|вбрання|образ|аутфіт|outfit|clothes)\\s+(як|з|from|like)|такий\\s+(самий\\s+)?(одяг|образ)|same (outfit|clothes)|" +
            "(?<![\\p{L}])(?:вдягн\\p{L}*|одягн\\p{L}*|надінь\\p{L}*|примір\\p{L}*|наден\\p{L}*|пример\\p{L}*)\\s+(?:цю|це|оцю|оце|таку|таке|эту|это)|" +
            "(?:wear|put\\s+on|try\\s+on)\\s+(?:this|that|these)\\b|" +
            "(?<![\\p{L}])(?:оця|отака|ця|така)\\s+(?:маєч\\p{L}*|майк\\p{L}*|футболк\\p{L}*|сукн\\p{L}*|спідниц\\p{L}*|шорт\\p{L}*|куртк\\p{L}*|кофт\\p{L}*|блуз\\p{L}*|білизн\\p{L}*|купальн\\p{L}*|топ\\p{L}*|ліф\\p{L}*|трус\\p{L}*|піжам\\p{L}*|халат\\p{L}*|светр\\p{L}*|худі|джинс\\p{L}*|штани|брюк\\p{L}*)|" +
            "(?:^|[.!?]\\s+)(?:отака|оця)\\s+як\\s+на\\s+фото(?![\\p{L}])|" +
            "(?<![\\p{L}])оця(?![\\p{L}])[^\\n]{0,40}(?<![\\p{L}])цю\\s+хочу(?![\\p{L}])",
    )
    private val scene = Regex("$F(фон|місце|сцена|обстановка|інтер.?єр|background|setting|place)\\s+(як|з|from|like)|same (background|setting|place|room)")
    private val pose = Regex(
        "$F(поз\\p{L}*|pose)\\s+(?:(?:була|буде|была|будет)\\s+)?(?:(?:о?так[ау]|такая|такую)\\s+)?(як|з|from|like)|same pose|" +
            "(повтори|повторити|залиш|збережи|та\\s+сама|ту\\s+саму|така\\s+ж|таку\\s+ж|тільки|лише|only|keep|copy|repeat)\\s+(\\p{L}+\\s+)?(поз[\\p{L}]*|pose)",
    )
    private val poseLikeRef = Regex(
        "$F(?<![\\p{L}])(?:зроби\\s+(?:таке\\s+ж|таку\\s+ж|отаку|отаке)|(?:покажи\\s+)?(?:таке\\s+ж\\s+(?:фото|світлин\\p{L}*|знімок)|отак[уе]?\\s*\\)?$)|same\\s+shot|like\\s+this\\s+(?:photo|picture|pose))(?![\\p{L}])",
    )
    private val style = Regex("$F(стиль|style)\\s+(як|з|from|like)|в такому стилі|in this style|same style")
    private val notFace = Regex("$F(не|без)\\s+(це|її|його|цього)?\\s*(обличчя|лице)|not (her|his|this) face|ignore the face")

    /**
     * True only when the user's own words explicitly say the attached photo's face IS this
     * character's ("це ти" / "this is you" / "same face" / "це я"…) — never inferred from the
     * default [FULL] fallback used for framing a single photo. This is intentionally stricter than
     * [of]: it is the sole trigger for turning a chat attachment into a durable identity reference,
     * so an unrelated photo attached for some other reason (an outfit idea, "make one like this")
     * never silently becomes the character's face.
     */
    fun explicitIdentity(text: String): Boolean = (useFace.containsMatchIn(text) || yourPhoto.containsMatchIn(text)) && !notFace.containsMatchIn(text)

    /**
     * "оце твоє фото", "це твоє фото", "ось як ти виглядаєш", "запам'ятай свою зовнішність",
     * "this is your photo" — also with a one-letter slip in "твоє" (the real repro: "оце таоє фото").
     */
    private val yourPhoto =
        Regex(
            "$F((^|[^\\p{L}])(о?це|ось|вот|это)\\s+(т[\\p{L}]{1,2}[єе]|своє|свое)\\s+(фото|світлин|знімок|селфі)|ось\\s+як\\s+ти\\s+виглядаєш|так\\s+ти\\s+виглядаєш|запам.?ятай\\s+(свою|твою)\\s+зовнішн|this is (what )?(you|your (photo|face|picture))( look like)?|that'?s you)"
        )

    fun of(text: String, characterHasOwnReferences: Boolean): List<ReferenceRole> {
        val picked = linkedSetOf<ReferenceRole>()
        if (faceOnly.containsMatchIn(text)) return listOf(ReferenceRole.IDENTITY)
        if (outfit.containsMatchIn(text)) picked += ReferenceRole.OUTFIT
        if (scene.containsMatchIn(text)) picked += listOf(ReferenceRole.SCENE, ReferenceRole.LIGHTING)
        if (pose.containsMatchIn(text)) picked += listOf(ReferenceRole.POSE, ReferenceRole.FRAMING)
        if (style.containsMatchIn(text)) picked += ReferenceRole.STYLE
        if (useFace.containsMatchIn(text)) picked += ReferenceRole.IDENTITY
        if (picked.isEmpty() && characterHasOwnReferences && poseLikeRef.containsMatchIn(text)) picked += listOf(ReferenceRole.POSE, ReferenceRole.FRAMING, ReferenceRole.OUTFIT)
        if (picked.isEmpty()) picked += ReferenceRole.FULL
        // The character's own references anchor the face; an attached photo sets everything else.
        if (characterHasOwnReferences && !useFace.containsMatchIn(text)) picked -= ReferenceRole.IDENTITY
        if (notFace.containsMatchIn(text)) picked -= ReferenceRole.IDENTITY
        return picked.toList()
    }
}

/** What a reference image shows, as described by a vision model (English values). */
data class ReferenceBrief(
    val subject: String = "",
    val outfit: String = "",
    val scene: String = "",
    val lighting: String = "",
    val time: String = "",
    val framing: String = "",
    val pose: String = "",
    val props: String = "",
    val mood: String = "",
    val style: String = "",
) {
    val isEmpty get() = listOf(outfit, scene, lighting, time, framing, pose, props).all { it.isBlank() }

    fun toJson(): JSONObject =
        JSONObject().put("subject", subject).put("outfit", outfit).put("scene", scene).put("lighting", lighting).put("time", time).put("framing", framing).put("pose", pose).put("props", props).put("mood", mood).put("style", style)

    companion object {
        fun from(o: JSONObject?): ReferenceBrief =
            if (o == null) ReferenceBrief()
            else
                ReferenceBrief(
                    o.optString("subject"),
                    o.optString("outfit"),
                    o.optString("scene").ifBlank { o.optString("setting") },
                    o.optString("lighting"),
                    o.optString("time"),
                    o.optString("framing"),
                    o.optString("pose"),
                    o.optString("props"),
                    o.optString("mood"),
                    o.optString("style"),
                )
    }
}

/** A class of clothing / setting / light / framing a word refers to, with its drift opposites. */
private data class Term(val pattern: Regex, val value: String, val group: String, val avoid: List<String> = emptyList())

/**
 * Visual attributes the user stated explicitly in the latest request (Ukrainian, English, Russian),
 * normalised to short English phrases. These win over everything else (reference, stored scene,
 * conversation flavour).
 */
object ExplicitAttributes {
    private const val F = "(?iu)"
    private val B = "(?:(?<=[\\p{L}\\p{N}_])(?![\\p{L}\\p{N}_])|(?<![\\p{L}\\p{N}_])(?=[\\p{L}\\p{N}_]))"
    /** A photo word, and a mirror the photo is taken in («в дзеркалі», «у дзеркало», «через дзеркало», "in the mirror"; not «не в …»). */
    private const val SHOT = "селфі|селфи|selfie|сфот\\p{L}*|фот\\p{L}*|знім\\p{L}*|світлин\\p{L}*|photo\\p{L}*|pic\\p{L}*|shot"
    private const val IN_MIRROR = "(?<![\\p{L}])(?<!не\\s)(в|у|через|in|into|through)\\s+(the\\s+)?(дзеркал|зеркал|mirror)"

    private val colors =
        listOf(
            "біл(?!я(?![\\p{L}])|яв)|white|бел" to "white",
            "чорн|black|черн" to "black",
            "червон|red|красн" to "red",
            "син|blue|голуб|блакитн" to "blue",
            "зелен|green" to "green",
            "сір|grey|gray|сер" to "grey",
            "рожев|pink|розов" to "pink",
            "жовт|yellow|желт" to "yellow",
            "бежев|beige" to "beige",
            "фіолет|purple" to "purple",
        )

    private val fabrics =
        listOf(
            "сіточк|сеточк|сітк|сетк|mesh|fishnet" to "mesh",
            "мережив|кружев|lace" to "lace",
            "шовк|шелк|атлас|silk|satin" to "silk",
        )

    private val negation = Regex("(?iu)(?<![\\p{L}])(?:замість|замест|вместо|без|не\\s+[ву]|instead\\s+of|without|not\\s+in|no|не|ні|нет|прибери|прибрати|убери|убрать|відміни|нащо|навіщо|зачем|(?<![ву]\\s)(?:які|яка|який|яке|какие|какая|какой|какое)|not|remove|drop|why)\\s+(?:\\p{L}+\\s+){0,2}$")
    private val undressNegation = Regex("(?iu)(?<![\\p{L}])(не|ні|нет|not|never)\\s+$")
    private val UNDRESSED_REQUEST = Regex(
        "(?iu)(?:без\\s+(?:усього\\s+|всякого\\s+|нічого\\s+|жадного\\s+)?(?:одягу|одежды|вещей|білизни|трус\\p{L}*|clothing|clothes)(?![\\p{L}])|" +
            "without\\s+(?:any\\s+)?(?:clothes|clothing)(?![\\p{L}])|" +
            "(?<![\\p{L}])(?:голою|гола|голу|голим|голая|голую|оголена|оголеною|оголен[аі]|обнажен\\p{L}*|" +
            "роздягнена|роздягнута|роздягнись|роздягтися|раздетая|раздета|раздеться|" +
            "undressed|unclothed|stark\\s+naked|completely\\s+bare|in\\s+the\\s+nude|naked|nude|" +
            "пізд\\p{L}*|пизд\\p{L}*|вагін\\p{L}*|піхв\\p{L}*|вульв\\p{L}*|клітор\\p{L}*|піс(?:я|ю|і|ьк\\p{L}*|юн\\p{L}*)|" +
            "pussy|vulva|vagina|labia|clit(?:oris)?|crotch|genitals?|pubic|anus)(?![\\p{L}]))"
    )

    /**
     * A garment she does something to — takes off, lifts, pulls down, unbuttons — is what she wears, never the outfit asked for and
     * never «not this» (IMG-117). Folder 1's own prompt of 15.10 19:20 «…зніми светр ще і зроби фото» said «outfit: sweater»;
     * 12.11 «Підніми майку і зроби фото в повний зріст» put «sleeveless tank top, bare arms» in place of the brief's «a white camisole
     * lifted above her belly, grey shorts pulled low on her hips» and the shorts into «Do not show». What the frame shows of it is the
     * brief's: it reads the words. Up to three words between («зніми ще й светр», «зніми нарешті цей светр», «підніми свою білу майку»,
     * «зніми з себе светр»), none a photo word («зніми фото в сукні» is a dress) and none a preposition: «скинь у купальнику», «зніми в
     * сукні» send or take a photo of her in it. Said of her too: «фото, де ти знімаєш светр».
     */
    private val actedOn = Regex("(?iu)(?<![\\p{L}])(зніми|знімай|зняти|знімаєш|знімає|скинь|скидай|скинути|підніми|піднімай|підійми|піднімаєш|піднімає|" +
        "задери|задирай|задираєш|спусти|опусти|стягни|стягуй|стягуєш|розстебни|розстібай|розстібаєш|сними|снимай|снимаешь|снимает|подними|" +
        "поднимаешь|задери|спусти|расстегни|take off|taking off|takes off|lift|lifting|lifts|pull (?:up|down|off)|pulls (?:up|down|off)|unbutton)" +
        "\\s+(?!(?:$SHOT)(?![\\p{L}]))(?:(?:з|із|зі|с|со)\\s+(?:себе|себя)\\s+|(?:with|from)\\s+herself\\s+)?" +
        "(?:(?!(?:$PREPOSITION)\\s)(?!(?:$SHOT)(?![\\p{L}]))\\p{L}+\\s+){0,3}$")
    private const val PREPOSITION = "в|у|на|з|із|зі|с|со|до|під|над|для|о|об|по|при|за|перед|in|on|at|for|with|into|from|to"

    private val sleeveless = listOf("sweater", "hoodie", "cardigan", "jacket", "long sleeves")

    private val terms =
        listOf(
            Term(Regex("$F${B}(майк|майці|майку|топ без рукав|без рукав|tank ?top|camisole|sleeveless|майка)"), "sleeveless tank top, bare arms", "top", sleeveless),
            Term(Regex("$F${B}(футбол[кц]|t[- ‐‑]?shirt|tee$B)"), "t-shirt", "top", listOf("sweater", "hoodie")),
            Term(Regex("$F${B}(светр|свитер|sweater|jumper)"), "sweater", "top"),
            Term(Regex("$F${B}(худі|худи|hoodie)"), "hoodie", "top"),
            Term(Regex("$F${B}(сорочк|сорочц|рубашк|(?<!\\b[tT][- ‐‑])(?<![tT])shirt|blouse|блуз)"), "shirt", "top"),
            Term(Regex("$F${B}(сукн|сукен|платт|плать|dress(es)?$B)"), "dress", "outfit"),
            Term(Regex("$F${B}(шорт|shorts)"), "shorts", "bottom", listOf("trousers", "long pants")),
            Term(Regex("$F${B}(джинс|jeans)"), "jeans", "bottom"),
            Term(Regex("$F${B}(спідниц|юбк|skirt)"), "skirt", "bottom"),
            Term(Regex("$F${B}(піжам|пижам|pajama|pyjama)"), "pajamas", "outfit"),
            Term(Regex("$F${B}(білизн|бель[её]|lingerie|underwear)"), "lingerie", "outfit"),
            Term(Regex("$F${B}(трусик|трус[иіа]|стрінг|стринг|panties|thong|briefs)"), "panties", "bottom"),
            Term(Regex("$F${B}(ліфчик|лифчик|бюстгальт|бралет|bralette)"), "bra", "top"),
            Term(Regex("$F${B}(купальник|купальниц|бікіні|бикини|swimsuit|bikini)"), "swimwear", "outfit"),
            Term(Regex("$F${B}(халат|bathrobe|robe)"), "bathrobe", "outfit"),
            Term(Regex("$F${B}(куртк|jacket)"), "jacket", "layer"),
            Term(Regex("$F${B}(пальт|coat)"), "coat", "layer"),
        )

    private val scenes =
        listOf(
            Term(Regex("$F${B}(кухн|kitchen)"), "home kitchen", "scene", listOf("living room", "couch", "bedroom")),
            Term(Regex("$F${B}(спальн|bedroom)"), "bedroom", "scene"),
            Term(Regex("$F${B}(вітальн|гостин|living room)"), "living room", "scene"),
            Term(Regex("$F${B}(диван|couch|sofa)"), "on the couch", "scene"),
            Term(Regex("$F${B}(ванн[аі]й?|bathroom)"), "bathroom", "scene"),
            Term(Regex("$F${B}(балкон|balcony)"), "balcony", "scene"),
            Term(Regex("$F${B}(вулиц|улиц|street)"), "street", "scene"),
            Term(Regex("$F${B}(парк(у|ом|і|а)?$B|parks?$B)"), "park", "scene"),
            Term(Regex("$F${B}(кафе|кав.?ярн|cafe|coffee shop)"), "cafe", "scene"),
            Term(Regex("$F${B}(офіс|офис|office)"), "office", "scene"),
            Term(Regex("$F${B}(пляж|beach)"), "beach", "scene"),
        )

    private val light =
        listOf(
            Term(Regex("$F${B}(вранці|зранку|ранок|ранков|утром|morning)"), "soft morning daylight", "light", listOf("evening lamp light", "night", "dark interior")),
            Term(Regex("$F${B}(вдень|денне світло|денного світла|днём|daylight|daytime)"), "natural daylight", "light", listOf("evening lamp light", "night", "dark interior")),
            Term(Regex("$F${B}(ввечері|вечір|вечірн|вечером|evening)"), "warm evening light", "light"),
            Term(Regex("$F${B}(вночі|нічн|ночью|at night|night)"), "night", "light"),
            Term(Regex("$F${B}(захід сонця|закат|sunset)"), "sunset light", "light"),
        )

    private val framing =
        listOf(
            // IMG-60: «селфі в дзеркалі» is a mirror shot; as «selfie» it set her front camera over the brief's mirror. Only a mirror
            // the photo is taken in: «розбила дзеркало», «біля дзеркала», «не в дзеркалі» are no mirror shot (the user: «не сприймало
            // будь-яку згадку дзеркала як команду створити дзеркальне фото»).
            Term(Regex("$F((дзеркальн|зеркальн)\\p{L}*\\s+(селфі|селфи|фот|знімок|світлин)|mirror\\s+(selfie|shot|pic|photo)" +
                "|($SHOT)[^.!?\\n]{0,20}?$IN_MIRROR|$IN_MIRROR\\p{L}*[^.!?\\n]{0,12}?($SHOT))"), "mirror selfie", "framing"),
            Term(Regex("$F${B}(селфі|селфи|selfie)"), "selfie", "framing"),
            Term(Regex("$F(на (весь|повний) зріст|у повний зріст|в повний зріст|в полный рост|full.?body)"), "full body shot", "framing", listOf("tight close-up portrait")),
            Term(Regex("$F(по пояс|до пояса|waist.?up|medium shot)"), "medium shot, waist-up", "framing", listOf("tight close-up portrait")),
            Term(Regex("$F(крупним планом|крупный план|close.?up)"), "close-up portrait", "framing"),
        )

    private val props =
        listOf(
            Term(Regex("$F${B}(чашк|кружк|горнят|mugs?$B|cups?$B)"), "a mug in hands", "props"),
            Term(Regex("$F${B}(книг|books?$B)"), "a book", "props"),
            Term(Regex("$F${B}(келих|бокал|wine glass)"), "a wine glass", "props"),
            Term(Regex("$F${B}(телефон|смартфон|phone|smartphone)"), "phone", "props"),
        )

    data class Found(val outfit: List<String>, val scene: String, val lighting: String, val framing: String, val props: List<String>, val avoid: List<String>) {
        val isEmpty get() = outfit.isEmpty() && scene.isBlank() && lighting.isBlank() && framing.isBlank() && props.isEmpty() && avoid.isEmpty()
    }

    /**
     * Every garment [named] by the user is one [fresh], the brief's clothing for this frame, names by these same garment words and with
     * the colour the user said (IMG-117): «купальник» and the brief's «a black bikini», «майка» and «a white ribbed cotton camisole».
     * «купальник» and the brief's «a light summer dress», «червона сукня» and «a blue silk dress» are other garments: the user's stand.
     */
    fun sameGarments(named: List<String>, fresh: String): Boolean {
        if (named.isEmpty() || fresh.isBlank()) return false
        val said = extract(fresh).outfit.map { it.lowercase() }
        val words = Regex("\\p{L}+").findAll(fresh.lowercase()).map { it.value }.toSet()
        return named.map { it.lowercase() }.all { n ->
            said.any { f ->
                n == f || f.endsWith(" $n") ||
                    (n.endsWith(" $f") && n.removeSuffix(" $f").split(' ').all { w -> w in words }) ||
                    SameThing.saidBy(n, f)
            }
        }
    }

    private val CLAUSE_BREAK_RX = Regex("[,;]|\\s+(?:і|й|та|або|а|и|or|and)\\s+", RegexOption.IGNORE_CASE)

    fun extract(text: String): Found {
        val outfit = mutableListOf<String>()
        val avoid = linkedSetOf<String>()
        for (t in terms) {
            val m = t.pattern.find(text) ?: continue
            // Colour right before ("біла майка", "white tank top") OR right after ("майці білій", "шортики короткі рожеві").
            val rawBefore = text.substring(0, m.range.first).takeLast(32).lowercase()
            val before = rawBefore.substringAfterLast(',').substringAfterLast(';').let { seg ->
                val conj = Regex("(?iu)\\s+(?:і|й|та|або|а|и|or|and)\\s+").findAll(seg).lastOrNull()
                if (conj != null) seg.substring(conj.range.last + 1) else seg
            }
            // "замість светра" / "без куртки" / "які шорти" / "instead of a sweater": the garment is NOT wanted.
            if (negation.containsMatchIn(rawBefore)) {
                avoid += t.value
                continue
            }
            if (actedOn.containsMatchIn(text.substring(0, m.range.first).takeLast(48).lowercase())) continue
            val afterRaw = text.substring(m.range.last + 1).replaceFirst(Regex("^\\p{L}*"), "")
            val afterLocal = afterRaw.split(CLAUSE_BREAK_RX, limit = 2).first().take(36).lowercase()
            val colorBefore = colors.firstOrNull { (stem, _) ->
                Regex("(?iu)(?<![\\p{L}])($stem)\\p{L}*\\s+(?:[\\p{L}-]+\\s+){0,2}$").containsMatchIn(before)
            }?.second
            val colorAfter = if (colorBefore == null) colors.firstOrNull { (stem, _) ->
                Regex("(?iu)^\\s*(?:(?:коротк\\p{L}*|довг\\p{L}*|обтяг\\p{L}*|cropped|short|long|oversized|fitted|тій|ту|цю)\\s+){0,1}($stem)\\p{L}*(?![\\p{L}])").containsMatchIn(afterLocal)
            }?.second else null
            val color = colorBefore ?: colorAfter
            val fabric = fabrics.firstOrNull { (stem, _) ->
                Regex("(?iu)(?<![\\p{L}])($stem)\\p{L}*(?![\\p{L}])").containsMatchIn("$before $afterLocal")
            }?.second
            outfit += listOfNotNull(color, fabric, t.value).joinToString(" ")
            avoid += t.avoid
        }
        // "фото голою без одягу": explicit undress supersedes stored garments unless negated ("не гола").
        if (outfit.isEmpty()) {
            val uMatch = UNDRESSED_REQUEST.find(text)
            if (uMatch != null && !undressNegation.containsMatchIn(text.substring(0, uMatch.range.first).takeLast(12).lowercase())) {
                outfit += "undressed"
            }
        }
        fun first(list: List<Term>): Term? = list.firstOrNull { it.pattern.containsMatchIn(text) }
        // RTE-09 (audit 9.5.0): «Скинь фото, тільки не на кухні», «не вночі» — a place or a light the user says no to is avoided, never
        // the frame's place or light; it was set as the place and replaced the one the brief had chosen.
        fun unnegated(list: List<Term>): Term? {
            for (t in list) {
                val m = t.pattern.find(text) ?: continue
                if (negation.containsMatchIn(text.substring(0, m.range.first).takeLast(28))) avoid += t.value else return t
            }
            return null
        }
        val s = unnegated(scenes)?.also { avoid += it.avoid }
        val l = unnegated(light)?.also { avoid += it.avoid }
        val f = first(framing)?.also { avoid += it.avoid }
        val p = props.mapNotNull { term ->
            val match = term.pattern.find(text) ?: return@mapNotNull null
            if (negation.containsMatchIn(text.substring(0, match.range.first).takeLast(28))) {
                avoid += term.value
                null
            } else term.value
        }
        // Never "avoid" something the user asked for.
        val wanted = (outfit + listOfNotNull(s?.value, l?.value, f?.value) + p).joinToString(" ").lowercase()
        return Found(outfit, s?.value.orEmpty(), l?.value.orEmpty(), f?.value.orEmpty(), p, avoid.filterNot { a -> wanted.contains(a.substringBefore(' ')) })
    }

    /** Drift opposites for an attribute value described in words (e.g. a reference "sleeveless top"). */
    fun avoidFor(value: String): List<String> {
        if (value.isBlank()) return emptyList()
        return (terms + scenes + light + framing).filter { it.pattern.containsMatchIn(value) }.flatMap { it.avoid }.filterNot { value.lowercase().contains(it.substringBefore(' ')) }
    }
}

/** Whether two short visual phrases name the same thing (a shared content word; grey = gray). */
internal object SameThing {
    // Words that describe any scene and say nothing about which one.
    private val generic = setOf("light", "lighting", "soft", "warm", "natural", "home", "photo", "shot", "with", "from", "toward",
        "towards", "camera", "hands", "hand", "turned", "photographed", "side", "the", "and", "into", "onto", "dark", "bright", "long", "short")

    /**
     * Words that name one garment (IMG-93, restored by IMG-117). 09.11 12:34 «Скинь фото в білизні перед дзеркалом»: the request's
     * «lingerie» and the brief's «a matching bra and panties set …» shared no word, so the brief's own lingerie for this photo went to
     * «Do not show» beside «outfit: lingerie»; Seedream refused it.
     */
    private val UNDERWEAR = setOf("lingerie", "underwear", "bra", "bras", "panties", "knickers", "briefs", "thong", "bralette")

    private fun word(w: String) = if (w in UNDERWEAR) "underwear" else w.replace("gray", "grey").removeSuffix("es").removeSuffix("s")

    private fun words(s: String) = Regex("\\p{L}+").findAll(s.lowercase()).map { word(it.value) }
        .filter { it.length >= 4 && it !in generic }.toSet()

    fun overlaps(a: String, b: String): Boolean = (words(a) intersect words(b)).isNotEmpty()

    private val DROP_TANK_BOILERPLATE = setOf("bare", "arm")

    private fun allWords(s: String, dropTankBoilerplate: Boolean = false) = Regex("\\p{L}+").findAll(s.lowercase()).map { word(it.value) }
        .filter { it.length >= 3 && it !in generic && (!dropTankBoilerplate || it !in DROP_TANK_BOILERPLATE) }.toSet()

    /**
     * [specific] says all that [general] says, and more (IMG-96, restored by IMG-117): «dress» is said by «a knee-length grey slip
     * dress», «red dress» is not said by «a blue dress». Every word of three letters or more counts here: a colour is what tells two
     * dresses apart.
     */
    /** [general] says nothing [specific] does not (IMG-121): «a simple top and everyday trousers» is said by «… worn the way they sit on her». */
    fun saidBy(general: String, specific: String): Boolean {
        val g = allWords(general)
        if (g.isNotEmpty() && allWords(specific).containsAll(g)) return true
        val gCore = allWords(general, dropTankBoilerplate = true)
        return gCore.isNotEmpty() && allWords(specific).containsAll(gCore)
    }

    fun covers(general: String, specific: String): Boolean {
        val g = allWords(general)
        val spec = allWords(specific)
        if (g.isNotEmpty() && specific.length > general.length && spec.containsAll(g)) return true
        val gCore = allWords(general, dropTankBoilerplate = true)
        return gCore.isNotEmpty() && specific.length > general.length && spec.containsAll(gCore)
    }
}

/**
 * Visual attributes locked for one image, each with where it came from:
 * USER (latest request) > REFERENCE (attached image) > STORED (scene continuity) / CONVERSATION.
 * Conversation flavour ("я втомлена, загорнута в домашнє") may only colour the expression.
 */
data class AttributeLock(
    val outfit: String = "",
    val scene: String = "",
    val lighting: String = "",
    val framing: String = "",
    val pose: String = "",
    val props: String = "",
    val expression: String = "",
    val avoid: List<String> = emptyList(),
    val sources: Map<String, String> = emptyMap(),
    val referenceRoles: List<ReferenceRole> = emptyList(),
) {
    val isEmpty get() = listOf(outfit, scene, lighting, framing, pose, props).all { it.isBlank() } && avoid.isEmpty()

    fun toJson(): JSONObject =
        JSONObject()
            .put("outfit", outfit)
            .put("scene", scene)
            .put("lighting", lighting)
            .put("framing", framing)
            .put("pose", pose)
            .put("props", props)
            .put("expression", expression)
            .put("avoid", JSONArray(avoid))
            .put("sources", JSONObject(sources))
            .put("referenceMode", JSONArray(referenceRoles.map { it.name }))

    /** Compact list for the "Preserve:" part of a structured prompt. */
    fun preserveList(): List<String> = listOf(outfit, scene, lighting, framing, props).filter { it.isNotBlank() }

    companion object {
        /**
         * @param explicit attributes from the latest user request
         * @param reference description of the attached reference (only the roles in [roles] are used)
         * @param stored the scene this chat had so far (continuity), lowest priority
         * @param strict add drift opposites of the locked values (sweater for a tank top, …)
         */
        /** [text] says [item] as a whole word or phrase. */
        private fun names(text: String, item: String) = text.isNotBlank() &&
            Regex("(?iu)(?<![\\p{L}\\p{N}])" + Regex.escape(item) + "(?![\\p{L}\\p{N}])").containsMatchIn(text)

        fun build(
            explicit: ExplicitAttributes.Found,
            reference: ReferenceBrief?,
            roles: List<ReferenceRole>,
            stored: StoredScene,
            mood: String,
            strict: Boolean,
            /** The prompt the lock is added to: what it asks to show is never also «not this» (IMG-77). */
            shown: String = "",
            /**
             * What the scene brief wrote she wears in THIS frame, having read the user's words (empty when it wrote nothing new). When
             * it names the garment the user names by FlaK's own garment words ([ExplicitAttributes.sameGarments]), it is that garment's
             * description (IMG-96) and never «not this» (IMG-93): «в купальнику» locked «swimwear» and sent the brief's «a black bikini»
             * to «Do not show». Another garment never replaces the user's: a summer dress for «купальник» stays «not this».
             */
            fresh: String = "",
        ): AttributeLock {
            val src = linkedMapOf<String, String>()
            fun pick(name: String, user: String, ref: String?, old: String): String =
                when {
                    user.isNotBlank() -> user.also { src[name] = "user" }
                    !ref.isNullOrBlank() -> ref.also { src[name] = "reference" }
                    old.isNotBlank() -> old.also { src[name] = "stored" }
                    else -> ""
                }
            val r = reference
            fun has(role: ReferenceRole) = r != null && role in roles
            fun cleanRefField(s: String?): String? = s?.trim()?.takeUnless {
                it.isBlank() || it.equals("none", true) || it.equals("n/a", true) || it.equals("not applicable", true) || it.equals("no props", true)
            }
            // IMG-96 (09.11 17:13–17:23, 8.4.5; restored by IMG-117): the user's «в цьому платті» locked «dress», and the bare word
            // replaced the brief's dress in this photo and every later one («outfit: dress»): the generator drew a grey, pink, navy, cream
            // and lilac dress in turn. The garment the user names, said by this photo's scene with its look, is that garment with its look.
            val named = explicit.outfit.joinToString(", ")
            val asked = when {
                named == "undressed" && fresh.isNotBlank() && isUnclothedDescription(fresh) &&
                    !fresh.trim().equals("nothing on", ignoreCase = true) && !fresh.trim().equals("none", ignoreCase = true) -> fresh
                named.isNotBlank() && (SameThing.covers(named, stored.clothing) ||
                    fresh.equals(stored.clothing.trim(), ignoreCase = true) && ExplicitAttributes.sameGarments(explicit.outfit, fresh)) -> stored.clothing
                else -> named
            }
            val outfit = pick("outfit", asked, r?.outfit?.takeIf { has(ReferenceRole.OUTFIT) }, stored.clothing)
            // IMG-117: the place the user names, said by this photo's scene with its look, is that place with its look, as a garment is
            // (IMG-96): «у ванній» locked «bathroom» over the brief's «bathroom after a shower», «на кухні» «home kitchen» over «her small
            // kitchen in the morning».
            val place = if (explicit.scene.isNotBlank() && SameThing.covers(explicit.scene, stored.location)) stored.location else explicit.scene
            val scene = pick("scene", place, r?.scene?.takeIf { has(ReferenceRole.SCENE) }, stored.location)
            val lighting = pick("lighting", explicit.lighting, listOf(cleanRefField(r?.lighting), cleanRefField(r?.time)).filterNotNull().joinToString(", ").takeIf { has(ReferenceRole.LIGHTING) }, listOf(stored.lighting, stored.time).filter { it.isNotBlank() }.joinToString(", "))
            val framing = pick("framing", explicit.framing, cleanRefField(r?.framing)?.takeIf { has(ReferenceRole.FRAMING) }, "")
            val pose = pick("pose", "", cleanRefField(r?.pose)?.takeIf { has(ReferenceRole.POSE) }, stored.posture)
            val props = pick("props", explicit.props.joinToString(", "), cleanRefField(r?.props)?.takeIf { has(ReferenceRole.PROPS) }, stored.heldObjects)
            val avoid = linkedSetOf<String>()
            avoid += explicit.avoid
            // Old scene details replaced by the request or the reference are named as "not this".
            fun replaced(name: String, now: String, old: String) {
                // IMG-93 (restored by IMG-117): the same garment in other words is not replaced, and none of its clauses is «not this».
                if (old.isNotBlank() && now.isNotBlank() && src[name] != "stored" && !now.lowercase().contains(old.lowercase()) && !old.lowercase().contains(now.lowercase()) &&
                    !(name == "outfit" && (SameThing.overlaps(old, now) || (isUnclothedDescription(old) && isUnclothedDescription(now))))) avoid += old
            }
            replaced("outfit", outfit, stored.clothing)
            replaced("scene", scene, stored.location)
            replaced("lighting", lighting, listOf(stored.lighting, stored.time).filter { it.isNotBlank() }.joinToString(", "))
            if (strict) listOf(outfit, scene, lighting, framing).forEach { avoid += ExplicitAttributes.avoidFor(it) }
            val all = listOf(outfit, scene, lighting, framing, props).joinToString(" ").lowercase()
            val kept = listOf(outfit, scene, lighting, framing, pose, props)
            return AttributeLock(
                outfit, scene, lighting, framing, pose, props,
                expression = mood,
                // One item per entry, and never one that names what this photo shows. Pixel 10,
                // 2026-10-10: the request's sweater, jeans, kitchen and windowsill came back as «Do
                // not show: gray oversized sweater, blue jeans, kitchen, sitting on the windowsill»
                // — the stored scene said the same in other words, so the whole-string check above
                // read it as replaced, and the generator got «show X» and «do not show X» at once.
                avoid = avoid.flatMap { it.split(',') }.map { it.trim() }
                    .filter { a -> a.isNotBlank() && !all.contains(a.lowercase()) && kept.none { v -> SameThing.overlaps(a, v) } && !names(shown, a) }
                    .distinct().take(12),
                sources = src,
                referenceRoles = if (reference != null) roles else emptyList(),
            )
        }
    }
}

/** The stored scene fields the lock needs (kept independent of the character package). */
data class StoredScene(val clothing: String = "", val location: String = "", val lighting: String = "", val time: String = "", val posture: String = "", val heldObjects: String = "")
