package dev.flak.ai.domain.photo

import kotlin.random.Random

/**
 * Refactor stage 3.2, Pose Engine (RFC 5.3.3, RR-05): her poses repeated because variety was only a line asking the scene brief to
 * vary, and no pose was ever recorded. Here the pose of a new photo is read into a [Family]; when the brief gives one of the last
 * three photos' families, code picks another that fits the place and the camera. The user's own pose words, the same shot, an edit
 * and an action that fixes the body (cooking, walking, sleeping) are never overridden.
 */
object PoseEngine {
    enum class Family(
        /** The pose as the scene's posture, without a pronoun (a character may be a man). */
        val words: String,
        /** Where it can happen; null = anywhere. */
        val needs: Regex? = null,
    ) {
        LYING_FRONT("lying on the stomach, propped up on both forearms, feet raised behind", BED),
        LYING("lying comfortably on one side on the pillows, head resting on one hand, body relaxed", SOFT),
        CURLED_UP("sitting relaxed with one leg loosely bent to the side, leaning back comfortably", SOFT),
        KNEELING("kneeling on the bed, sitting back on the heels", BED),
        SITTING_FLOOR("sitting on the floor with the knees drawn up, back against the furniture", HOME),
        PERCHED("sitting casually on the edge of the counter or windowsill, body relaxed", PERCH),
        SITTING("sitting back comfortably on the seat, legs relaxed", SEAT),
        WALKING("caught mid-step, the body turned slightly toward the camera", WALK),
        LEANING("leaning one shoulder against the wall beside, body relaxed", null),
        TURNED("half-turned away from the camera, looking back over the shoulder", null),
        STANDING("standing relaxed with the weight on one leg", null),
    }

    enum class PoseMood { ANY, CASUAL, WARM, COZY, OUTDOOR }

    data class PoseOption(
        val text: String,
        val placeNeeds: Regex? = null,
        val selfieSafe: Boolean = true,
        val tightCropSafe: Boolean = false,
        val mood: PoseMood = PoseMood.ANY,
    )

    private const val P = "(?iu)"
    private val BED = Regex("$P\\bbed(room)?\\b")
    private val SOFT = Regex("$P\\b(bed(room)?|sofa|couch|armchair|living room)\\b")
    private val HOME = Regex("$P\\b(bed(room)?|living room|sofa|couch|apartment|flat|home|room)\\b")
    private val PERCH = Regex("$P\\b(kitchen|counter|windowsill|window sill|balcony)\\b")
    private val SEAT = Regex("$P\\b(bed(room)?|sofa|couch|armchair|chair|stool|bench|cafe|café|restaurant|bar|table|desk|kitchen|living room|office|car|balcony|park)\\b")
    private val WALK = Regex("$P\\b(street|park|road|sidewalk|pavement|square|beach|hallway|corridor|outside|outdoors|city|town|alley|promenade|embankment)\\b")
    private val MOOD_WARM = Regex("$P\\b(warm\\w*|playful\\w*|flirt\\w*|teas\\w*|affection\\w*|intimat\\w*|smiling\\s+warmly|tender\\w*|cheeky|soft\\s+laugh|grin\\w*|kiss\\w*|усм[іи]х|грайлив|флірт|ніжн|тепл|цілу)\\b")
    private val MOOD_COZY = Regex("$P\\b(tired|sleepy|evening|night|cozy|cosy|loung\\w*|lazy|morning|rest\\w*|unhurried|sofa|couch|bed|blanket|втом\\w*|сонн\\w*|веч[іе]р|ніч|ліжк|диван|затиш)\\b")
    private val MOOD_OUTDOOR = Regex("$P\\b(street|park|road|sidewalk|pavement|square|beach|cafe|café|balcony|outside|outdoors|city|town|alley|promenade|embankment|вулиц|парк|кав.?ярн|балкон)\\b")

    /**
     * Anatomically grounded pose variants per family (32+ natural human options).
     * Every variant specifies realistic weight distribution, shoulder asymmetry, and connected arm/hand placement:
     * non-selfie full/medium options place both arms naturally; `selfieSafe` options leave at most one free hand.
     */
    val variants: Map<Family, List<PoseOption>> by lazy {
        mapOf(
            Family.LYING_FRONT to listOf(
                PoseOption("lying on the stomach on the bed, weight propped up on both forearms, shoulders uneven, lower legs bent upward loosely behind", BED, selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("lying on the stomach across the pillows, propped on both forearms with fingers resting lightly on the sheet, ankles crossed softly behind", BED, selfieSafe = false, tightCropSafe = false, mood = PoseMood.WARM),
                PoseOption("lying on the stomach diagonally on the mattress, one forearm supporting the chin and the other arm bent flat beside the chest", BED, selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
            ),
            Family.LYING to listOf(
                PoseOption("lying on one side on the pillows, head resting on one hand, upper shoulder dropping forward slightly while the other arm rests on the sheet", SOFT, selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("lying on one side with knees loosely bent, top arm resting gently along the waist and lower arm tucked beneath the pillow", SOFT, selfieSafe = false, tightCropSafe = false, mood = PoseMood.WARM),
                PoseOption("lying back comfortably into the pillows, shoulders asymmetric and one arm bent loosely near the collarbone while the other rests along the hip", SOFT, selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("lying comfortably on one side, head slightly tilted into the pillow, free hand resting lightly near the collarbone", SOFT, selfieSafe = true, tightCropSafe = true, mood = PoseMood.WARM),
            ),
            Family.CURLED_UP to listOf(
                PoseOption("sitting with one leg loosely bent to the side on the cushion, torso leaning gently into the backrest, one hand resting on the knee and the other on the seat", SOFT, selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("sitting curled slightly into the corner of the sofa, weight settled on one hip, one forearm resting on the thigh and the other hand tucked near the cushion edge", SOFT, selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("sitting with one leg loosely bent to the side, shoulders dipped unevenly, one hand resting lightly on the thigh", SOFT, selfieSafe = true, tightCropSafe = false, mood = PoseMood.WARM),
            ),
            Family.KNEELING to listOf(
                PoseOption("kneeling on the bed, weight settled back on the heels, spine tall and slightly asymmetric, hands resting lightly on the thighs", BED, selfieSafe = false, tightCropSafe = false, mood = PoseMood.WARM),
                PoseOption("kneeling upright on the mattress, one hip shifted gently aside, fingers resting naturally on the knees and shoulders relaxed unevenly", BED, selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("kneeling on the bed with hips resting near the heels, one hand placed down on the duvet for balance and the other resting along the thigh", BED, selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
            ),
            Family.SITTING_FLOOR to listOf(
                PoseOption("sitting on the floor with knees drawn up comfortably, back leaning against the bed frame, one arm resting across the shins and the other palm flat on the rug", HOME, selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("sitting on the floor against the sofa base, one knee up and the other leg extended casually, one hand resting on the knee and the other beside the hip", HOME, selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
                PoseOption("sitting on the floor beside the wall, shoulders slightly uneven, one arm bent across the raised knee and the other arm resting loosely along the floor", HOME, selfieSafe = false, tightCropSafe = false, mood = PoseMood.WARM),
            ),
            Family.PERCHED to listOf(
                PoseOption("perched casually on the edge of the kitchen counter, one palm braced down beside the hip and the other hand resting lightly on the thigh, shoulders slightly uneven", Regex("$P\\b(kitchen|counter)\\b"), selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
                PoseOption("sitting casually on the edge of the windowsill, weight leaning slightly forward, one hand resting on the frame and the other resting along the knee", Regex("$P\\b(windowsill|window sill|balcony)\\b"), selfieSafe = false, tightCropSafe = false, mood = PoseMood.COZY),
                PoseOption("sitting casually on the edge of the windowsill, one shoulder angled gently toward the light, free hand resting on the sill beside the hip", Regex("$P\\b(windowsill|window sill|balcony)\\b"), selfieSafe = true, tightCropSafe = false, mood = PoseMood.WARM),
                PoseOption("sitting casually on the edge of the counter, heels resting lightly off the floor, one hand braced beside the thigh and the other hanging naturally at the side", Regex("$P\\b(kitchen|counter)\\b"), selfieSafe = false, tightCropSafe = false, mood = PoseMood.WARM),
            ),
            Family.SITTING to listOf(
                PoseOption("sitting back into the seat with a slight natural slouch, weight shifted to one hip, one hand resting loosely on the lap and the other resting along the edge of the seat", SEAT, selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
                PoseOption("sitting forward slightly at the table, one elbow resting lightly on the surface and the other arm draped casually beside the torso", SEAT, selfieSafe = false, tightCropSafe = true, mood = PoseMood.WARM),
                PoseOption("sitting with one shoulder gently dipped toward the frame, free hand lightly tucked near the jawline or collarbone", SEAT, selfieSafe = true, tightCropSafe = true, mood = PoseMood.WARM),
                PoseOption("sitting upright yet unhurried, weight settled evenly into the chair, free hand resting naturally against the shoulder strap or sleeve", SEAT, selfieSafe = true, tightCropSafe = true, mood = PoseMood.CASUAL),
            ),
            Family.WALKING to listOf(
                PoseOption("caught mid-step along the pavement, weight rolling onto the front foot, one hand tucking stray hair behind the ear and the other hand lightly holding a bag strap or pocket edge", WALK, selfieSafe = false, tightCropSafe = false, mood = PoseMood.OUTDOOR),
                PoseOption("walking at an unhurried pace with natural shoulder motion, one hand resting loosely in a jacket pocket and the other hand swinging naturally beside the thigh", WALK, selfieSafe = false, tightCropSafe = false, mood = PoseMood.WARM),
                PoseOption("walking casually mid-step, shoulders subtly asymmetric, free hand brushing a stray lock near the temple", WALK, selfieSafe = true, tightCropSafe = true, mood = PoseMood.OUTDOOR),
            ),
            Family.LEANING to listOf(
                PoseOption("leaning one shoulder into the doorway or wall with weight settled onto the closer hip, one palm braced lightly against the wall and the other thumb hooked in a pocket", null, selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
                PoseOption("leaning gently against the doorway or window frame, head slightly tilted, free hand resting near the collarbone or sleeve edge", null, selfieSafe = true, tightCropSafe = true, mood = PoseMood.WARM),
                PoseOption("leaning forward slightly with one forearm resting on the nearby counter or table, shoulders uneven and the other hand loosely holding a sleeve edge", null, selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
                PoseOption("leaning one shoulder gently against the wall, weight relaxed into the hip, free hand resting lightly along the waist", null, selfieSafe = true, tightCropSafe = false, mood = PoseMood.COZY),
            ),
            Family.STANDING to listOf(
                PoseOption("standing with weight shifted onto the back leg and front knee slightly soft, one thumb hooked loosely in a pocket while the other hand adjusts a sleeve cuff", null, selfieSafe = false, tightCropSafe = false, mood = PoseMood.CASUAL),
                PoseOption("standing with subtle natural slouch and weight on one hip, one hand tucking a loose hair strand behind the ear and the other hand resting lightly at the waistband", null, selfieSafe = false, tightCropSafe = false, mood = PoseMood.WARM),
                PoseOption("standing with shoulders slightly uneven and head tilted gently, free hand tucking a stray strand of hair near the ear", null, selfieSafe = true, tightCropSafe = true, mood = PoseMood.WARM),
                PoseOption("standing upright yet unhurried, weight shifted to one side, free hand resting softly near the neckline", null, selfieSafe = true, tightCropSafe = true, mood = PoseMood.CASUAL),
            ),
        )
    }

    fun inferMood(hint: String, place: String): PoseMood = when {
        MOOD_WARM.containsMatchIn(hint) -> PoseMood.WARM
        MOOD_COZY.containsMatchIn(hint) || MOOD_COZY.containsMatchIn(place) -> PoseMood.COZY
        MOOD_OUTDOOR.containsMatchIn(place) -> PoseMood.OUTDOOR
        else -> PoseMood.CASUAL
    }

    /** The families, the most specific first: «lying on the stomach» is not plain lying, «sitting on the floor» not plain sitting. */
    // Lazy: [Family]'s own constructor reads this object, so an eager list could be built while Family is still being made (null entries).
    private val READ by lazy { listOf(
        Family.LYING_FRONT to Regex("$P\\b(lying|lies|lay)\\s+(face\\s*down|on\\s+(her|his|the|their)\\s+(stomach|belly|front))"),
        Family.CURLED_UP to Regex("$P\\b(curled|curls|tucked\\s+under|legs\\s+tucked|loosely\\s+bent\\s+to\\s+the\\s+side)"),
        Family.LYING to Regex("$P\\b(lying|lies|lay|reclin\\w*|sprawl\\w*)\\b"),
        Family.KNEELING to Regex("$P\\bkneel\\w*"),
        Family.SITTING_FLOOR to Regex("$P\\b(sitting|sits|seated)\\s+on\\s+the\\s+floor"),
        Family.PERCHED to Regex("$P\\b(perched|perching|sitting\\s+(?:casually\\s+)?on\\s+the\\s+(edge\\s+of\\s+the\\s+)?(counter|windowsill|window\\s+sill))"),
        Family.SITTING to Regex("$P\\b(sitting|sits|seated|sat|squat\\w*|crouch\\w*)\\b"),
        Family.WALKING to Regex("$P\\b(walking|walks|mid-step|mid\\s+step|strolling|striding)\\b"),
        Family.LEANING to Regex("$P\\blean\\w*"),
        Family.TURNED to Regex("$P\\b(over\\s+(her|his|the|their)\\s+shoulder|half-turned|turned\\s+away)"),
        Family.STANDING to Regex("$P\\b(standing|stands|stand)\\b"),
    ) }

    /**
     * A posture that carries the shot itself — the phone or mirror of a selfie, her back to the camera for a view from behind: changing
     * the body would change what was asked (MediaRecoveryTest IMG-57, SceneRestoreTest «from behind»).
     */
    private val CARRIES_THE_SHOT = Regex("$P\\b(phone|mirror|reflection|selfie|self-timer|timer|tripod|back\\s+to|from\\s+behind|facing\\s+away|(her|his|their)\\s+back)\\b")

    /** An action that sets the body itself: the pose follows it, and code does not move her away from what she is doing. */
    private val BODY_SET_BY_ACTION = Regex("$P\\b(cook\\w*|slic\\w*|chopp?\\w*|stirr?\\w*|bak\\w*|washing|iron\\w*|vacuum\\w*|walk\\w*|running|jogg?\\w*|danc\\w*|" +
        "sleep\\w*|asleep|nap\\w*|showering|bathing|in\\s+the\\s+(bath|shower)|swimm?\\w*|driv\\w*|cycl\\w*|exercis\\w*|stretch\\w*|yoga|working\\s+out|" +
        "putting\\s+on|getting\\s+dressed|undress\\w*|applying|mascara|makeup|brushing|" +
        "pour\\w*|sipp?\\w*|drink\\w*|eat\\w*|read(?:ing|s)?|text(?:ing|s)?|typ(?:ing|es|ed)|scroll\\w*|writ(?:ing|es|ten)?|look\\w*\\s+out|hold\\w*|petting|hugging|tying|braid\\w*|fixing|" +
        "working\\s+on|at\\s+the\\s+laptop|at\\s+her\\s+desk|on\\s+the\\s+phone|taking\\s+a\\s+selfie)\\b")

    /** The user named her pose (any language the app speaks); those words decide it. */
    private val ASKED = Regex("$P(\\b(pose|posing|posture|standing|sitting|lying|kneeling|leaning|on\\s+all\\s+fours|bend\\w*\\s+over)\\b|" +
        "\\b(back|behind|rear|butt|bum|ass)\\b|(?<!\\p{L})(ззаду|зі\\s+спини|спин[аиуоіею]|сідниц|поп[аиуоік]|задок|" +
        "поз[аиуоіею](?!\\p{L})|стоя|стоячи|сто[їя]ш|сид[иія]ш?(?!\\p{L})|сидячи|сидя|лежа(?!\\p{L})|лежачи|лежиш|лёжа|ляж|ляг|сядь|встань|стань|на\\s+колін|навколішки|рачк|нахил))")

    /**
     * Read, never given: «half-turned away, looking back over the shoulder» twists her torso against a camera the brief put in front
     * of her (the owner, 2026-12-17: «повернулася але бік спав вниз»); a look back stays the brief's, under its rules of the neck.
     */
    // A function, not a set: [Family]'s constructor reads this object, so a set of families built here could hold nulls.
    private fun neverGiven(f: Family) = f == Family.TURNED

    /** A front-camera selfie has one free hand: a pose propped on both forearms would need a third (the 2026-10-19 «3 руки» rule). */
    private fun needsBothArms(f: Family) = f == Family.LYING_FRONT

    /** Tight upper-body framing cannot fit full-body floor, kneeling, prone or walking poses without distorting anatomy. */
    private val TIGHT_CROP = Regex("$P\\b(close[- ]?up|head[- ]?and[- ]?shoulders|chest[- ]?up|shoulders[- ]?up|waist[- ]?up|medium\\s+(?:shot|portrait|frame)|portrait\\s+of\\s+(her|his)\\s+face)\\b")
    private fun needsWideFrame(f: Family) =
        f == Family.SITTING_FLOOR || f == Family.KNEELING || f == Family.LYING_FRONT || f == Family.WALKING

    fun asksPose(userText: String): Boolean = ASKED.containsMatchIn(userText)

    fun familyOf(posture: String): Family? = READ.firstOrNull { it.second.containsMatchIn(posture) }?.first

    /** The families of the latest [limit] photos (newest first) whose posture could be read. */
    fun recent(postures: List<String>, limit: Int = 3): List<Family> = postures.take(limit).mapNotNull(::familyOf)

    /**
     * The posture this photo gets: the brief's own, unless its family repeats [recent]; then another family that fits [place], at
     * random. A mirror selfie keeps its pose (phone and reflection). Null when the brief's posture stays.
     */
    /**
     * [selfie]: a front-camera selfie never gets a pose turned away from its own camera — «half-turned away … over the shoulder»
     * read as a view from behind and turned the selfie into someone else's photo of her (VisualEngineTest, CI 50024132271).
     */
    /** Physical contact cues (seat, knees, settled weight) that lock the body so a pose override never contradicts them. */
    private val PHYSICAL_SEAT_OR_CONTACT = Regex("$P\\b(on\\s+the\\s+(?:chair|sofa|couch|bed|stool|bench|floor|counter|rug|mattress)|knees?\\s+(?:bent|crossed|drawn|tucked)|weight\\s+settled\\s+on)\\b")

    fun vary(posture: String, action: String, place: String, mirror: Boolean, recent: List<Family>, random: Random = Random.Default, selfie: Boolean = false,
             composition: String = "", physical: String = ""): Family? {
        val now = familyOf(posture) ?: return null
        // An action that names a pose itself («lying close to Oleh») sets the body as cooking does.
        // The brief's camera is fixed with its pose: a view from behind, a mirror or her phone in the composition keeps the pose too
        // (the owner, 2026-12-17: a pose swapped under the brief's camera came twisted — «бік спав вниз, бедро занадто стиснуте»).
        if (mirror || now !in recent || BODY_SET_BY_ACTION.containsMatchIn(action) || familyOf(action) != null ||
            familyOf(composition) != null || familyOf(physical) != null ||
            BODY_SET_BY_ACTION.containsMatchIn(physical) || PHYSICAL_SEAT_OR_CONTACT.containsMatchIn(physical) ||
            CARRIES_THE_SHOT.containsMatchIn(posture) || CARRIES_THE_SHOT.containsMatchIn(composition) ||
            dev.flak.ai.domain.character.seenFromBehind(composition)) return null
        val tightCrop = TIGHT_CROP.containsMatchIn(composition)
        val fits = Family.entries.filter { f ->
            f !in recent && f != now && (f.needs == null || f.needs.containsMatchIn(place)) && !neverGiven(f) &&
                !(selfie && needsBothArms(f)) && !(tightCrop && needsWideFrame(f))
        }
        return fits.randomOrNull(random)
    }

    /**
     * Picks a non-repeating [Family] and a context-matched, anatomically grounded pose wording for the current
     * place, camera framing (`selfie`, `composition`), mood hint and recent posture phrases.
     */
    fun varyPhrase(
        posture: String,
        action: String,
        place: String,
        mirror: Boolean,
        recent: List<Family>,
        random: Random = Random.Default,
        selfie: Boolean = false,
        composition: String = "",
        physical: String = "",
        moodHint: String = "",
        recentPostures: List<String> = emptyList(),
    ): Pair<Family, String>? {
        val family = vary(posture, action, place, mirror, recent, random, selfie, composition, physical) ?: return null
        val tightCrop = TIGHT_CROP.containsMatchIn(composition)
        val pool = variants[family].orEmpty().filter { opt ->
            (opt.placeNeeds == null || opt.placeNeeds.containsMatchIn(place)) &&
                (!selfie || opt.selfieSafe) &&
                (!tightCrop || opt.tightCropSafe)
        }
        if (pool.isEmpty()) return family to family.words
        val recentSet = recentPostures.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        val fresh = pool.filterNot { it.text.trim().lowercase() in recentSet }.ifEmpty { pool }
        val mood = inferMood(moodHint, place)
        val moodMatched = fresh.filter { it.mood == mood }.ifEmpty { fresh.filter { it.mood == PoseMood.ANY } }.ifEmpty { fresh }
        return family to (moodMatched.randomOrNull(random)?.text ?: family.words)
    }
}
