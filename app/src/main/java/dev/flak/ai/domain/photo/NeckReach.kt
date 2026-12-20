package dev.flak.ai.domain.photo

import dev.flak.ai.domain.character.seenFromBehind

/**
 * A head turns only as far as a real neck lets it (8c5f2520 asked the brief for it in words; the brief still broke it).
 *
 * The owner, 2026-12-17 («повернулася але бік спав вниз або бедро занадто стиснуте і виходить неприродньо»): «lying face-down in the
 * shallow water with her chest low, hips lifted», framed «from low at the foot of the tub … her face turned back over her shoulder»
 * with «eyes peeking back at the lens». Lying on the front, a camera behind her feet cannot see her eyes; the generator twisted her
 * side and pressed her hip to draw both. Here, in code, a face-down pose seen from behind loses the look back, and her face rests
 * turned to the side instead — what the body can do.
 */
internal object NeckReach {
    private const val P = "(?iu)"

    /** Lying on the front, on all fours or with the chest down: the head cannot turn back to a camera behind her. */
    private val FACE_DOWN = Regex(
        "$P\\b(face[- ]?down|prone|(lying|lies|lay|stretched|sprawled)\\s+(out\\s+)?on\\s+(her|his|their|the)\\s+(stomach|belly|front)|" +
            "on\\s+all\\s+fours|on\\s+(her|his|their)\\s+hands\\s+and\\s+knees|bent\\s+over|bending\\s+over|arched\\s+back|" +
            "chest\\s+(low|down|pressed|lowered)|" +
            "(head|face|cheek)\\s+(down\\s+)?(on|against|into)\\s+the\\s+(pillow|mattress|bed|sheets?|floor))\\b",
    )

    /** A look back over the shoulder to the camera. */
    private val LOOK_BACK = Regex(
        "$P\\b(over\\s+(her|his|their|the|one)\\s+shoulders?|(looking|looks|look|glanc\\w*|peek\\w*|peering|turn\\w*)\\s+back|" +
            "back\\s+(at|toward|towards)\\s+the\\s+(lens|camera|viewer)|face\\s+turned\\s+(back|toward|towards)\\s+the\\s+(lens|camera))",
    )

    private const val FACE_RESTING = "her face resting sideways on her folded arms"
    private const val EXPRESSION_RESTING = "a relaxed, contented look in profile, eyes half-closed"

    /** Whether [composition] or [posture] put her face down with the camera behind her. */
    fun faceDownFromBehind(composition: String, posture: String, change: String = ""): Boolean =
        (FACE_DOWN.containsMatchIn(posture) || FACE_DOWN.containsMatchIn(composition) || FACE_DOWN.containsMatchIn(change)) &&
            seenFromBehind(composition, posture, change)

    /** [text] without the clauses that turn her face back; [replacement] stands where one was cut, once. */
    fun withoutLookBack(text: String, replacement: String): String {
        if (!LOOK_BACK.containsMatchIn(text)) return text
        val clauses = text.split(Regex("\\s*[,;]\\s*")).filter { it.isNotBlank() }
        val kept = clauses.filterNot { LOOK_BACK.containsMatchIn(it) }
        return (kept + replacement).joinToString(", ").trim()
    }

    /** The spec whose face-down pose seen from behind keeps her head within a real neck's reach; any other spec as it is. */
    fun apply(spec: PhotoShotSpec): PhotoShotSpec {
        val cast = spec.cast
        val composition = cast?.composition.orEmpty()
        if (!faceDownFromBehind(composition, spec.scene.posture, spec.change)) return spec
        val touched = LOOK_BACK.containsMatchIn(composition) || LOOK_BACK.containsMatchIn(spec.scene.posture) || LOOK_BACK.containsMatchIn(spec.expression)
        if (!touched) return spec
        val postureHasIt = LOOK_BACK.containsMatchIn(spec.scene.posture)
        return spec.copy(
            cast = cast?.copy(composition = if (LOOK_BACK.containsMatchIn(composition)) withoutLookBack(composition, if (postureHasIt) "her face to one side" else FACE_RESTING) else composition),
            scene = if (postureHasIt) spec.scene.copy(posture = withoutLookBack(spec.scene.posture, FACE_RESTING)) else spec.scene,
            expression = if (LOOK_BACK.containsMatchIn(spec.expression)) {
                spec.expression.split(Regex("\\s*[,;]\\s*")).filterNot { LOOK_BACK.containsMatchIn(it) || LENS.containsMatchIn(it) }
                    .joinToString(", ").ifBlank { EXPRESSION_RESTING }
            } else spec.expression,
        )
    }

    /** An expression clause about her eyes on the lens: a face turned to the side does not look into it. */
    private val LENS = Regex("$P\\b(lens|camera|viewer)\\b")
}
