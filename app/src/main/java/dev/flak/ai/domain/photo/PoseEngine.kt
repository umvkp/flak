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

    private const val P = "(?iu)"
    private val BED = Regex("$P\\bbed(room)?\\b")
    private val SOFT = Regex("$P\\b(bed(room)?|sofa|couch|armchair|living room)\\b")
    private val HOME = Regex("$P\\b(bed(room)?|living room|sofa|couch|apartment|flat|home|room)\\b")
    private val PERCH = Regex("$P\\b(kitchen|counter|windowsill|window sill|balcony)\\b")
    private val SEAT = Regex("$P\\b(bed(room)?|sofa|couch|armchair|chair|stool|bench|cafe|café|restaurant|bar|table|desk|kitchen|living room|office|car|balcony|park)\\b")
    private val WALK = Regex("$P\\b(street|park|road|sidewalk|pavement|square|beach|hallway|corridor|outside|outdoors|city|town|alley|promenade|embankment)\\b")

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
}
