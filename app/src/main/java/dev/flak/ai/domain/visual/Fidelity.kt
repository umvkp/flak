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
    private val outfit = Regex("$F(одяг|вбрання|образ|аутфіт|outfit|clothes)\\s+(як|з|from|like)|такий\\s+(самий\\s+)?(одяг|образ)|same (outfit|clothes)")
    private val scene = Regex("$F(фон|місце|сцена|обстановка|інтер.?єр|background|setting|place)\\s+(як|з|from|like)|same (background|setting|place|room)")
    private val pose = Regex("$F(поза|позу|pose)\\s+(як|з|from|like)|same pose|(повтори|повторити|залиш|збережи|та\\s+сама|ту\\s+саму|така\\s+ж|таку\\s+ж|тільки|лише|only|keep|copy|repeat)\\s+(\\p{L}+\\s+)?(поз[\\p{L}]*|pose)")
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
            "біл|white|бел" to "white",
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

    private val negation = Regex("(?iu)(?<![\\p{L}])(замість|замест|вместо|без|не в|не у|instead of|without|not in|no)\\s+(\\p{L}+\\s+)?$")

    private val sleeveless = listOf("sweater", "hoodie", "cardigan", "jacket", "long sleeves")

    private val terms =
        listOf(
            Term(Regex("$F${B}(майк|майці|майку|топ без рукав|без рукав|tank ?top|camisole|sleeveless|майка)"), "sleeveless tank top, bare arms", "top", sleeveless),
            Term(Regex("$F${B}(футболк|t-?shirt|tee$B)"), "t-shirt", "top", listOf("sweater", "hoodie")),
            Term(Regex("$F${B}(светр|свитер|sweater|jumper)"), "sweater", "top"),
            Term(Regex("$F${B}(худі|худи|hoodie)"), "hoodie", "top"),
            Term(Regex("$F${B}(сорочк|сорочц|рубашк|(?<![tT]-)(?<![tT])shirt|blouse|блуз)"), "shirt", "top"),
            Term(Regex("$F${B}(сукн|сукен|платт|плать|dress(es)?$B)"), "dress", "outfit"),
            Term(Regex("$F${B}(шорт|shorts)"), "shorts", "bottom", listOf("trousers", "long pants")),
            Term(Regex("$F${B}(джинс|jeans)"), "jeans", "bottom"),
            Term(Regex("$F${B}(спідниц|юбк|skirt)"), "skirt", "bottom"),
            Term(Regex("$F${B}(піжам|пижам|pajama|pyjama)"), "pajamas", "outfit"),
            Term(Regex("$F${B}(білизн|бель[её]|lingerie|underwear)"), "lingerie", "outfit"),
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

    fun extract(text: String): Found {
        val outfit = mutableListOf<String>()
        val avoid = linkedSetOf<String>()
        for (t in terms) {
            val m = t.pattern.find(text) ?: continue
            // Colour right before the garment word ("біла майка", "в білій майці", "white tank top").
            val before = text.substring(0, m.range.first).takeLast(18).lowercase()
            // "замість светра" / "без куртки" / "instead of a sweater": the garment is NOT wanted.
            if (negation.containsMatchIn(before)) {
                avoid += t.value
                continue
            }
            val color = colors.firstOrNull { (stem, _) -> Regex("(?iu)(?<![\\p{L}])($stem)\\p{L}*\\s*$").containsMatchIn(before) }?.second
            outfit += listOfNotNull(color, t.value).joinToString(" ")
            avoid += t.avoid
        }
        fun first(list: List<Term>): Term? = list.firstOrNull { it.pattern.containsMatchIn(text) }
        val s = first(scenes)?.also { avoid += it.avoid }
        val l = first(light)?.also { avoid += it.avoid }
        val f = first(framing)?.also { avoid += it.avoid }
        val p = props.mapNotNull { term ->
            val match = term.pattern.find(text) ?: return@mapNotNull null
            if (negation.containsMatchIn(text.substring(0, match.range.first).takeLast(18))) {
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

    private fun words(s: String) = Regex("\\p{L}+").findAll(s.lowercase()).map { it.value.replace("gray", "grey").removeSuffix("es").removeSuffix("s") }
        .filter { it.length >= 4 && it !in generic }.toSet()

    fun overlaps(a: String, b: String): Boolean = (words(a) intersect words(b)).isNotEmpty()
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
            val outfit = pick("outfit", explicit.outfit.joinToString(", "), r?.outfit?.takeIf { has(ReferenceRole.OUTFIT) }, stored.clothing)
            val scene = pick("scene", explicit.scene, r?.scene?.takeIf { has(ReferenceRole.SCENE) }, stored.location)
            val lighting = pick("lighting", explicit.lighting, listOf(r?.lighting, r?.time).filterNot { it.isNullOrBlank() }.joinToString(", ").takeIf { has(ReferenceRole.LIGHTING) }, listOf(stored.lighting, stored.time).filter { it.isNotBlank() }.joinToString(", "))
            val framing = pick("framing", explicit.framing, r?.framing?.takeIf { has(ReferenceRole.FRAMING) }, "")
            val pose = pick("pose", "", r?.pose?.takeIf { has(ReferenceRole.POSE) }, stored.posture)
            val props = pick("props", explicit.props.joinToString(", "), r?.props?.takeIf { has(ReferenceRole.PROPS) }, stored.heldObjects)
            val avoid = linkedSetOf<String>()
            avoid += explicit.avoid
            // Old scene details replaced by the request or the reference are named as "not this".
            fun replaced(name: String, now: String, old: String) {
                if (old.isNotBlank() && now.isNotBlank() && src[name] != "stored" && !now.lowercase().contains(old.lowercase()) && !old.lowercase().contains(now.lowercase())) avoid += old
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
