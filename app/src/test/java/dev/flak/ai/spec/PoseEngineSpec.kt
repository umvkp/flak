package dev.flak.ai.spec

import java.util.Random

/**
 * Refactor Stage 2 (RFC_REFACTOR_2026-12-11 § 5.3 point 3, PC-08): the executable specification of the Pose Engine. Today «vary the
 * pose» is a request in the scene brief's text, nothing remembers the poses, and the photos repeat. The target: code picks the pose
 * from a catalogue, never one of this chat's last three, and only one the place and the shot allow (a selfie at arm's length shows
 * her down to the waist at most). The brief only puts the chosen pose into words. [ReferencePoseEngine] is the reference the
 * invariants in PoseEngineInvariantsTest are checked against; Stage 3 step 3 points [PoseEngines.current] at the production engine.
 */
enum class Stance { STANDING, SITTING, LYING, LEANING, WALKING, KNEELING }
enum class Hands { RELAXED, HOLDING_PHONE, IN_HAIR, ON_HIP, HOLDING_CUP, CROSSED, TOUCHING_FACE }
enum class Head { STRAIGHT, TILTED, TURNED_AWAY, LOOKING_DOWN, OVER_SHOULDER }
enum class Angle { EYE_LEVEL, SLIGHTLY_ABOVE, SLIGHTLY_BELOW, SIDE }
enum class Framing { CLOSE_UP, CHEST_UP, WAIST_UP, THREE_QUARTER, FULL_BODY }
enum class Shot { SELFIE_ARM, MIRROR_SELFIE, TAKEN_BY_SOMEONE, TIMER }
enum class Place { BED, SOFA, KITCHEN, BATHROOM, STREET, CAFE, HALLWAY, BALCONY, FLOOR }

data class Pose(val stance: Stance, val hands: Hands, val head: Head, val angle: Angle, val framing: Framing)

data class PoseContext(val place: Place, val shot: Shot)

interface PoseEngine {
    fun allowed(pose: Pose, context: PoseContext): Boolean
    /** The next pose for this chat: never one of [recent] (newest last). */
    fun pick(context: PoseContext, recent: List<Pose>, random: Random): Pose
}

object PoseEngines {
    /** Stage 3 step 3 replaces this with the production engine. */
    fun current(): PoseEngine = ReferencePoseEngine()
}

class ReferencePoseEngine : PoseEngine {
    private val catalogue: List<Pose> = Stance.entries.flatMap { s -> Hands.entries.flatMap { h -> Head.entries.flatMap { hd -> Angle.entries.flatMap { a -> Framing.entries.map { f -> Pose(s, h, hd, a, f) } } } } }

    override fun allowed(pose: Pose, context: PoseContext): Boolean {
        val (place, shot) = context
        val stanceFits = when (pose.stance) {
            Stance.LYING -> place in setOf(Place.BED, Place.SOFA, Place.FLOOR)
            Stance.SITTING -> place != Place.STREET && place != Place.HALLWAY
            Stance.WALKING -> place in setOf(Place.STREET, Place.HALLWAY, Place.BALCONY)
            Stance.KNEELING -> place in setOf(Place.BED, Place.SOFA, Place.FLOOR, Place.BALCONY)
            Stance.STANDING, Stance.LEANING -> place != Place.BED
        }
        val shotFits = when (shot) {
            // An arm's length shows her to the waist at most, the phone is in her hand, the camera is never below her.
            Shot.SELFIE_ARM -> pose.framing in setOf(Framing.CLOSE_UP, Framing.CHEST_UP, Framing.WAIST_UP) &&
                pose.hands == Hands.HOLDING_PHONE && pose.angle != Angle.SLIGHTLY_BELOW && pose.head != Head.TURNED_AWAY && pose.head != Head.OVER_SHOULDER
            Shot.MIRROR_SELFIE -> pose.hands == Hands.HOLDING_PHONE && pose.angle == Angle.EYE_LEVEL && pose.framing != Framing.CLOSE_UP && pose.stance != Stance.LYING
            Shot.TAKEN_BY_SOMEONE, Shot.TIMER -> pose.hands != Hands.HOLDING_PHONE || pose.framing != Framing.CLOSE_UP
        }
        return stanceFits && shotFits
    }

    /** Two poses read as the same photo when the body, the hands and the framing are the same. */
    private fun same(a: Pose, b: Pose) = a.stance == b.stance && a.hands == b.hands && a.framing == b.framing

    override fun pick(context: PoseContext, recent: List<Pose>, random: Random): Pose {
        val last = recent.takeLast(3)
        val fits = catalogue.filter { allowed(it, context) }
        val fresh = fits.filter { p -> last.none { same(it, p) } }
        val pool = fresh.ifEmpty { fits }
        // A new stance is preferred over a new hand when the place allows it.
        val newStance = pool.filter { p -> last.none { it.stance == p.stance } }
        val from = if (newStance.isNotEmpty() && random.nextInt(3) > 0) newStance else pool
        return from[random.nextInt(from.size)]
    }
}
