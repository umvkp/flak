package dev.flak.ai.domain.photo

import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.isMirrorShot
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

    /** Standing bent forward at the waist/table seen from behind at hip level: a 180° look back twists the neck unnaturally. */
    private val BENT_FORWARD = Regex(
        "$P\\b(bent|bending|leaning|leans)\\s+(?:(?:slightly|a\\s+little|far)\\s+)?forward\\s+(?:at\\s+the\\s+waist|over)\\b",
    )

    /** A look back over the shoulder to the camera. */
    private val LOOK_BACK = Regex(
        "$P\\b(over\\s+(her|his|their|the|one)\\s+shoulders?|(looking|looks|look|glanc\\w*|peek\\w*|peering|turn\\w*)\\s+back|" +
            "turns?\\s+(her|his|their|the)\\s+head\\s+back|turning\\s+(her|his|their|the)\\s+head\\s+back|" +
            "back\\s+(at|toward|towards)\\s+the\\s+(lens|camera|viewer)|face\\s+turned\\s+(back|toward|towards)\\s+the\\s+(lens|camera))",
    )

    private val rearRequest = Regex("""(?iu)(?<![\p{L}])(?:ззаду|сзади|зі? спини|со спины|спиною|спиной|rear view|from behind|сідниц\p{L}*|ягодиц\p{L}*|поп(?:а|у|и|і|ою|ой|е|к\p{L}*|очк\p{L}*|ц[ію])|задок|задниц\p{L}*|buttocks?|butt|bottom)(?![\p{L}])""")
    private val buttocksRequest = Regex("""(?iu)(?<![\p{L}])(?:сідниц\p{L}*|ягодиц\p{L}*|поп(?:а|у|и|і|ою|ой|е|к\p{L}*|очк\p{L}*|ц[ію])|задок|задниц\p{L}*|buttocks?|butt|bottom)(?![\p{L}])""")
    private val frontalOverride = Regex("""(?iu)(?:спереду|спереди|груд|цицьк|живіт|from\s+the\s+front|frontal)""")
    private val lightFromBehind = Regex("""(?iu)(?:світл\p{L}*|свет\p{L}*|light\w*)\s+(?:ззаду|сзади|from\s+behind)""")
    private val profileRequest = Regex("""(?iu)(?:озирн|оберни|оглян|через плече|через плечо|обернись|лице|обличч|профіл|профил|look back|over (?:your |the )?shoulder|profile)""")
    private val gaze = Regex("""(?i)\b(?:direct eye contact|(?:eyes?|gaze|face|head|looking|looks|facing|glancing)\b[^,;.]{0,42}\b(?:camera|lens|viewer)|full face visible)\b""")
    private val turn = Regex("""(?i)(?:\b(?:with|and)\s+)?(?:her\s+)?(?:head|face|eyes|gaze|looking|looks|turning|turned|glancing|glances|peeking|facing|direct eye contact|full face visible)\b""")

    private const val BUTTOCKS_REAR_FRAMING = "three-quarter rear view from behind at hip level, mid-thigh to waist framing with her buttocks clearly visible and centered in the frame"

    // Resolve the viewpoint before saving the scene, binding face references or asking QA to find a face.
    fun rearPose(words: String, cast: PhotoCast, scene: VisualScene): Pair<PhotoCast, VisualScene>? {
        if (lightFromBehind.containsMatchIn(words) || !rearRequest.containsMatchIn(words) || isMirrorShot(cast.composition) ||
            faceDownFromBehind(cast.composition, scene.posture)) return null
        val asksButtocks = buttocksRequest.containsMatchIn(words) && !frontalOverride.containsMatchIn(words)
        val alreadyRear = seenFromBehind(cast.composition, scene.posture)
        if (!alreadyRear && !asksButtocks) return null
        if (asksButtocks && alreadyRear) return null
        fun clean(value: String) = value.split(',', ';').map { part ->
            val cue = listOfNotNull(LOOK_BACK.find(part), gaze.find(part)).minOfOrNull { it.range.first }
            if (cue == null) part.trim() else {
                val start = turn.find(part)?.range?.first?.coerceAtMost(cue) ?: cue
                part.take(start).trim().removeSuffix(" and").removeSuffix(" with")
            }
        }.filter(String::isNotBlank).joinToString(", ")
        val profile = profileRequest.containsMatchIn(words)
        val pose = if (profile) "shoulders and upper torso angled together, slight head turn, only a partial side profile"
            else "head aligned with shoulders, back of head toward camera"
        val cleanedComp = clean(cast.composition)
        val view = when {
            asksButtocks && !alreadyRear -> BUTTOCKS_REAR_FRAMING
            seenFromBehind(cleanedComp) -> cleanedComp
            else -> "rear view, $cleanedComp".trimEnd(',', ' ')
        }
        return cast.copy(composition = view, faceInFrame = profile) to scene.copy(
            posture = listOf(pose, clean(scene.posture)).filter(String::isNotBlank).joinToString(", "),
            action = clean(scene.action), emotional = if (profile) clean(scene.emotional) else "",
        )
    }

    private const val FACE_RESTING = "her face resting sideways on her folded arms"
    private const val EXPRESSION_RESTING = "a relaxed, contented look in profile, eyes half-closed"
    private const val BENT_HEAD_ALIGNED = "head aligned naturally with her shoulders, gaze angled down"
    private const val BENT_EXPRESSION = "a relaxed, unguarded expression, gaze angled down"

    /** Whether [composition] or [posture] put her face down with the camera behind her. */
    fun faceDownFromBehind(composition: String, posture: String, change: String = ""): Boolean =
        (FACE_DOWN.containsMatchIn(posture) || FACE_DOWN.containsMatchIn(composition) || FACE_DOWN.containsMatchIn(change)) &&
            seenFromBehind(composition, posture, change)

    /** Whether [composition] or [posture] put her standing bent forward at the waist/over a surface with the camera behind her. */
    fun bentForwardFromBehind(composition: String, posture: String, change: String = ""): Boolean =
        (BENT_FORWARD.containsMatchIn(posture) || BENT_FORWARD.containsMatchIn(composition) || BENT_FORWARD.containsMatchIn(change)) &&
            seenFromBehind(composition, posture, change)

    /** [text] without the clauses that turn her face back; [replacement] stands where one was cut, once. */
    fun withoutLookBack(text: String, replacement: String): String {
        if (!LOOK_BACK.containsMatchIn(text)) return text
        val clauses = text.split(Regex("\\s*[,;]\\s*")).filter { it.isNotBlank() }
        val kept = clauses.filterNot { LOOK_BACK.containsMatchIn(it) }
        return (kept + replacement).joinToString(", ").trim()
    }

    /** The spec whose face-down or bent-forward pose seen from behind keeps her head within a real neck's reach; any other spec as it is. */
    fun apply(spec: PhotoShotSpec): PhotoShotSpec {
        val cast = spec.cast
        val composition = cast?.composition.orEmpty()
        val faceDown = faceDownFromBehind(composition, spec.scene.posture, spec.change)
        val bentForward = !faceDown && bentForwardFromBehind(composition, spec.scene.posture, spec.change)
        if (!faceDown && !bentForward) return spec
        val touched = LOOK_BACK.containsMatchIn(composition) || LOOK_BACK.containsMatchIn(spec.scene.posture) || LOOK_BACK.containsMatchIn(spec.expression)
        if (!touched) return spec
        val postureHasIt = LOOK_BACK.containsMatchIn(spec.scene.posture)
        val headReplacement = if (faceDown) FACE_RESTING else BENT_HEAD_ALIGNED
        val exprFallback = if (faceDown) EXPRESSION_RESTING else BENT_EXPRESSION
        return spec.copy(
            cast = cast?.copy(composition = if (LOOK_BACK.containsMatchIn(composition)) withoutLookBack(composition, if (postureHasIt) "her face to one side" else headReplacement) else composition),
            scene = if (postureHasIt) spec.scene.copy(posture = withoutLookBack(spec.scene.posture, headReplacement)) else spec.scene,
            expression = if (LOOK_BACK.containsMatchIn(spec.expression)) {
                spec.expression.split(Regex("\\s*[,;]\\s*")).filterNot { LOOK_BACK.containsMatchIn(it) || LENS.containsMatchIn(it) }
                    .joinToString(", ").ifBlank { exprFallback }
            } else spec.expression,
        )
    }

    /** An expression clause about her eyes on the lens: a face turned to the side does not look into it. */
    private val LENS = Regex("$P\\b(lens|camera|viewer)\\b")
}
