package dev.flak.ai.domain.visual

import dev.flak.ai.domain.character.PhotoCapture
import org.json.JSONArray
import org.json.JSONObject

/**
 * Structured framing/crop-bounds verdict for a generated character photo.
 *
 * `COMPLETE`: vision check verified that requested subject parts/elements fit in frame.
 * `CROPPED`: vision check detected requested body parts or elements cut off by frame edges.
 * `UNVERIFIED`: no vision check ran or the check returned no verdict.
 */
data class FramingAssessment(
    val framingStatus: String,
    val outOfFrame: List<String> = emptyList(),
    val shouldOfferWiderFraming: Boolean = framingStatus == AnatomyConsistency.FRAMING_CROPPED && outOfFrame.isNotEmpty(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("framingStatus", framingStatus)
        .put("outOfFrame", JSONArray(outOfFrame))
        .put("shouldOfferWiderFraming", shouldOfferWiderFraming)
}

/**
 * Pre-generation spatial & anatomical consistency normalizer and framing-retry helper.
 *
 * Enforces single-owner arm allocation across prompt sections (`Requested`, `Composition`,
 * `Scene continuity`) so the image generator does not receive 3-arm or contradictory pose claims:
 * - Mirror selfie (`mirror == true`): 1 arm holds the phone in the reflection -> 1 free arm max.
 * - Front-camera selfie (`SELFIE && !mirror`): phone out of frame -> 1 free arm max.
 * - Timer / external camera (`PHOTO_OF_CHARACTER`, `CHARACTER_HOLDING_PHONE`): up to 2 body arms,
 *   no duplicate same-side or cross-section arm conflicts.
 */
object AnatomyConsistency {
    const val FRAMING_COMPLETE = "COMPLETE"
    const val FRAMING_CROPPED = "CROPPED"
    const val FRAMING_UNVERIFIED = "UNVERIFIED"

    data class SceneAnatomyInput(
        val capture: PhotoCapture,
        val mirror: Boolean,
        val requested: String = "",
        val composition: String = "",
        val action: String = "",
        val posture: String = "",
        val heldObjects: String = "",
    )

    data class SceneAnatomyResult(
        val requested: String,
        val composition: String,
        val action: String,
        val posture: String,
        val heldObjects: String,
        val freeArmBudget: Int,
        val allocatedArms: Int,
        val adjustments: List<String> = emptyList(),
    )

    private val CLAUSE_SPLIT = Regex("[^,;]+[,;]?")
    private val ARM_OR_HAND = Regex("(?iu)\\b(hand|hands|palm|palms|arm|arms|forearm|forearms|elbow|elbows|wrist|wrists)\\b")
    private val PLURAL_ARM_NOUN = Regex("(?iu)\\b(hands|palms|arms|forearms|elbows|wrists)\\b")
    private val BOTH_ARMS = Regex("(?iu)\\b(both\\s+(?:her\\s+|his\\s+|their\\s+)?(?:hands|arms|forearms|elbows|wrists)|two\\s+(?:hands|arms)|hands\\s+(?:clasped|together|behind|resting|folded)|arms\\s+(?:crossed|folded|behind|raised|around))\\b")
    private val BOTH_HANDS_IN_PHRASE = Regex("(?iu)\\b(?:with|in)\\s+both\\s+hands\\b")
    private val CAMERA_PHONE_ARM = Regex("(?iu)\\b(phone|smartphone|cellphone|camera)\\b")
    private val LEFT_SIDE = Regex("(?iu)\\bleft\\s+(?:hand|palm|arm|forearm|elbow|wrist)\\b")
    private val RIGHT_SIDE = Regex("(?iu)\\bright\\s+(?:hand|palm|arm|forearm|elbow|wrist)\\b")
    private val OTHER_HAND_TAIL = Regex("(?iu)(?:[,;]|\\s+(?:and|while)(?:\\s+\\p{L}+){0,2})\\s*\\bthe\\s+other\\s+(?:(?:hand|arm|forearm|elbow|wrist)\\b|(?:on|at|in|by|near|against|behind|across|over|under|resting|holding|touching|raised|lifted|tucked|down|relaxed)\\b)[^,;.]*")
    private val NON_BODY_ARM_IDIOM = Regex("(?iu)\\barm'?s'?[- ]length\\b")
    private val SECOND_ARM_ALREADY = Regex("(?iu)\\b(?:other|second|another)\\b|\\bat\\s+(?:her|his|their)\\s+sides?\\b")
    private val STRETCHED_SELFIE_ARM = Regex("(?iu)\\b(?:outstretched|extended|reaching|straightened|long)\\s+(?:[\\p{L}]+\\s+){0,2}(?:arm|hand|wrist)\\b[^,;.]*\\b(?:camera|phone|smartphone|lens|viewer|foreground|selfie)\\b|\\b(?:wide[- ]angle|fisheye)\\b[^,;.]*")
    private val LYING_POSTURE = Regex("(?iu)\\b(lying|reclining|sprawled|on her back|on her stomach|on her belly|on her side|лежить|лежачи)\\b")
    private val SITTING_POSTURE = Regex("(?iu)\\b(sitting|seated|perched|crouching|kneeling|сидить|сидячи)\\b")
    private val LEADING_ARM_CLAUSE = Regex("(?iu)^\\s*(?:(?:her|his|their|one|the)\\s+)?(?:(?:left|right|other|free)\\s+)?(?:hand|hands|palm|palms|arm|arms|forearm|forearms|elbow|elbows|wrist|wrists)\\b")

    private val LOWER_BODY_CUTOFF = Regex("(?iu)\\b(legs?|knees?|thighs?|feet|foot|ankles?|calves|hips?|waist|bottom|butt|buttocks|lower\\s+body|full\\s+body|full\\s+length)\\b")
    private val TORSO_CUTOFF = Regex("(?iu)\\b(chest|breasts?|bust|torso|stomach|belly|navel|shoulders?|arms?|hands?|elbows?)\\b")
    private val TIGHT_CROP_LINE = Regex("(?im)^(?:Composition|Camera|Capture):.*$")
    private val TIGHT_CROP_PHRASE = Regex("(?i)\\b(chest-up portrait|shoulders-up|head and shoulders|close-up|tightly framed)\\b")
    private val EXISTING_FRAMING_ADJUSTMENT = Regex("(?im)\\n?Framing adjustment:[^\\n]*")

    fun assessFraming(verdict: PhotoVerdict?): FramingAssessment {
        if (verdict == null) return FramingAssessment(FRAMING_UNVERIFIED, emptyList(), false)
        val cleaned = verdict.outOfFrame.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return if (cleaned.isNotEmpty() || verdict.framingStatus == FRAMING_CROPPED) {
            FramingAssessment(FRAMING_CROPPED, cleaned, shouldOfferWiderFraming = cleaned.isNotEmpty())
        } else if (verdict.framingStatus != FRAMING_COMPLETE) {
            FramingAssessment(FRAMING_UNVERIFIED, emptyList(), false)
        } else {
            FramingAssessment(FRAMING_COMPLETE, emptyList(), false)
        }
    }

    fun freeArmBudget(capture: PhotoCapture, mirror: Boolean): Int = when {
        capture == PhotoCapture.ENVIRONMENT -> 2
        mirror || capture == PhotoCapture.SELFIE -> 1
        else -> 2
    }

    fun normalize(input: SceneAnatomyInput): SceneAnatomyResult {
        if (input.capture == PhotoCapture.ENVIRONMENT) {
            return SceneAnatomyResult(
                requested = input.requested,
                composition = input.composition,
                action = input.action,
                posture = input.posture,
                heldObjects = input.heldObjects,
                freeArmBudget = 2,
                allocatedArms = 0,
            )
        }
        val budget = freeArmBudget(input.capture, input.mirror)
        var allocated = 0
        var cameraArmClaimed = false
        var cameraSide: String? = null
        val usedSides = mutableSetOf<String>()
        val seenSignatures = mutableSetOf<String>()
        val adjustments = mutableListOf<String>()

        fun sideOf(clause: String): String? = when {
            LEFT_SIDE.containsMatchIn(clause) && !RIGHT_SIDE.containsMatchIn(clause) -> "LEFT"
            RIGHT_SIDE.containsMatchIn(clause) && !LEFT_SIDE.containsMatchIn(clause) -> "RIGHT"
            else -> null
        }

        fun signatureOf(clause: String): String = clause.lowercase()
            .replace(Regex("\\b(her|his|their|the|a|an|one|other|another|left|right|slightly|gently|lightly)\\b"), " ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

        fun isArmClause(clause: String): Boolean {
            val withoutIdiom = NON_BODY_ARM_IDIOM.replace(clause, "")
            return ARM_OR_HAND.containsMatchIn(withoutIdiom)
        }

        fun hasTwoArmClaim(clause: String): Boolean =
            BOTH_ARMS.containsMatchIn(clause) ||
                PLURAL_ARM_NOUN.containsMatchIn(clause) ||
                (LEFT_SIDE.containsMatchIn(clause) && RIGHT_SIDE.containsMatchIn(clause)) ||
                (isArmClause(clause) && OTHER_HAND_TAIL.containsMatchIn(clause))

        fun trimOtherHand(clause: String): String? {
            val match = OTHER_HAND_TAIL.find(clause) ?: return null
            val beforeOther = clause.substring(0, match.range.first)
            if (!isArmClause(beforeOther)) return null
            return OTHER_HAND_TAIL.replace(clause, "").trim().let {
                if (clause.trimEnd().endsWith(",") || clause.trimEnd().endsWith(";")) "$it${clause.trimEnd().last()}" else it
            }
        }

        fun filterField(fieldName: String, raw: String, allowDrop: Boolean): String {
            if (raw.isBlank()) return raw
            val clauses = CLAUSE_SPLIT.findAll(raw).map { it.value }.toList()
            if (clauses.isEmpty()) return raw
            val kept = mutableListOf<String>()
            var changed = false
            for (clause in clauses) {
                if (fieldName in setOf("Composition", "Action", "Posture") &&
                    !input.mirror && input.capture == PhotoCapture.SELFIE &&
                    STRETCHED_SELFIE_ARM.containsMatchIn(clause) && allowDrop
                ) {
                    changed = true
                    adjustments += "$fieldName: dropped stretched selfie-arm / wide-angle clause"
                    continue
                }
                val echoedFromAction = fieldName == "Held" && clause.trim(',', ';', ' ').isNotBlank() &&
                    input.action.contains(clause.trim(',', ';', ' '), ignoreCase = true)
                if (echoedFromAction) {
                    if (LEADING_ARM_CLAUSE.containsMatchIn(clause) && allowDrop) {
                        changed = true
                        adjustments += "Held: dropped duplicate arm clause already stated in Action"
                        continue
                    }
                    kept += clause
                    continue
                }
                if (!isArmClause(clause)) {
                    kept += clause
                    continue
                }
                if (input.mirror && CAMERA_PHONE_ARM.containsMatchIn(clause)) {
                    // One mirror camera arm holds the phone (not free-arm budget), unless this clause also claims a second hand.
                    if (cameraArmClaimed && allowDrop) {
                        changed = true
                        adjustments += "$fieldName: dropped duplicate mirror camera arm clause"
                        continue
                    }
                    cameraArmClaimed = true
                    if (cameraSide == null) cameraSide = sideOf(clause)
                    var mirrorClause = clause
                    if (OTHER_HAND_TAIL.containsMatchIn(mirrorClause)) {
                        if (allocated + 1 <= budget) {
                            allocated += 1
                        } else if (allowDrop) {
                            trimOtherHand(mirrorClause)?.let {
                                mirrorClause = it
                                changed = true
                                adjustments += "$fieldName: trimmed over-budget other-hand claim from mirror camera arm"
                            }
                        }
                    } else if (BOTH_HANDS_IN_PHRASE.containsMatchIn(mirrorClause)) {
                        mirrorClause = BOTH_HANDS_IN_PHRASE.replace(mirrorClause, "in one hand")
                        changed = true
                        adjustments += "$fieldName: normalized mirror phone grip to one hand"
                    } else if (BOTH_ARMS.containsMatchIn(mirrorClause) || PLURAL_ARM_NOUN.containsMatchIn(mirrorClause)) {
                        if (allocated < budget) allocated += 1
                    }
                    kept += mirrorClause
                    continue
                }

                // First trim an unsplit trailing "and the other hand..." when allowed and budget would be exceeded.
                var normalizedClause = clause
                if ((allowDrop || (fieldName == "Requested" && budget < 2)) && OTHER_HAND_TAIL.containsMatchIn(normalizedClause) && allocated + 2 > budget) {
                    trimOtherHand(normalizedClause)?.let { trimmed ->
                        normalizedClause = trimmed
                        changed = true
                        adjustments += "$fieldName: trimmed trailing second-hand claim"
                    }
                }

                val isTwoArm = hasTwoArmClaim(normalizedClause)
                val cost = if (isTwoArm) 2 else 1
                val side = sideOf(normalizedClause)
                val sig = signatureOf(normalizedClause)

                if (allowDrop) {
                    if (side != null && (side == cameraSide || side in usedSides)) {
                        changed = true
                        adjustments += "$fieldName: dropped conflicting $side arm clause"
                        continue
                    }
                    if (sig.isNotBlank() && sig in seenSignatures) {
                        changed = true
                        adjustments += "$fieldName: dropped duplicate arm clause"
                        continue
                    }
                    if (allocated + cost > budget) {
                        changed = true
                        adjustments += "$fieldName: dropped over-budget arm clause ($allocated+$cost>$budget)"
                        continue
                    }
                }

                allocated += cost
                if (side != null) usedSides += side
                if (isTwoArm && LEFT_SIDE.containsMatchIn(normalizedClause) && RIGHT_SIDE.containsMatchIn(normalizedClause)) {
                    usedSides += "LEFT"
                    usedSides += "RIGHT"
                }
                if (sig.isNotBlank()) seenSignatures += sig
                kept += normalizedClause
            }
            if (!changed) return raw
            return kept.joinToString("").trim().trimEnd(',', ';').trim()
        }

        // Priority: Requested & Composition declare intent first; Scene continuity yields on conflict.
        val reqOut = filterField("Requested", input.requested, allowDrop = false)
        val compOut = filterField("Composition", input.composition, allowDrop = true)
        var actOut = filterField("Action", input.action, allowDrop = true)
        var postOut = filterField("Posture", input.posture, allowDrop = true)
        val heldOut = filterField("Held", input.heldObjects, allowDrop = true)

        // In non-selfie full/portrait shots with body/look references, a lone active single-arm gesture
        // ("one arm lifted to her hair") with the second arm unstated often leaves both reference shoulders
        // hanging down while sprouting a detached third arm. Anchor her second arm explicitly.
        if (budget == 2 && !input.mirror && input.capture != PhotoCapture.SELFIE && allocated == 1) {
            val allFields = listOf(reqOut, compOut, actOut, postOut, heldOut).joinToString(" ")
            if (!SECOND_ARM_ALREADY.containsMatchIn(allFields)) {
                val restAnchor = when {
                    LYING_POSTURE.containsMatchIn(allFields) -> ", her other arm resting naturally on the surface beside her"
                    SITTING_POSTURE.containsMatchIn(allFields) -> ", her other arm resting naturally at her side or lap"
                    else -> ", her other arm resting naturally at her side"
                }
                val anchorClause = { s: String -> s.trim().trimEnd(',', ';') + restAnchor }
                if (postOut.isNotBlank() && isArmClause(postOut)) {
                    postOut = anchorClause(postOut)
                    adjustments += "Posture: anchored unspecified second arm to her side"
                } else if (actOut.isNotBlank() && isArmClause(actOut)) {
                    actOut = anchorClause(actOut)
                    adjustments += "Action: anchored unspecified second arm to her side"
                } else {
                    postOut = if (postOut.isNotBlank()) anchorClause(postOut) else restAnchor.removePrefix(", ")
                    adjustments += "Posture: anchored unspecified second arm from held/composition clause"
                }
            }
        }

        return SceneAnatomyResult(
            requested = reqOut,
            composition = compOut,
            action = actOut,
            posture = postOut,
            heldObjects = heldOut,
            freeArmBudget = budget,
            allocatedArms = allocated,
            adjustments = adjustments,
        )
    }

    /**
     * Widens framing ONLY as needed to fit body parts or elements that were cut off in the first
     * attempt, preserving face, identity, references, place, pose, outfit, and lighting intact.
     */
    fun widerFramingPromptAdjustment(prompt: String, outOfFrame: List<String>): String {
        val parts = outOfFrame.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (parts.isEmpty()) return prompt
        val joined = parts.joinToString(", ")
        val needsLower = LOWER_BODY_CUTOFF.containsMatchIn(joined)
        val needsTorso = TORSO_CUTOFF.containsMatchIn(joined)
        val framingHint = when {
            needsLower -> "step back slightly to a wider three-quarter or full-length frame"
            needsTorso -> "step back slightly to a medium or waist-up frame"
            else -> "pull back slightly for a slightly wider frame"
        }
        var updated = EXISTING_FRAMING_ADJUSTMENT.replace(prompt.trimEnd(), "")
        if (needsLower || needsTorso) {
            updated = TIGHT_CROP_LINE.replace(updated) { match ->
                val line = match.value
                if (!TIGHT_CROP_PHRASE.containsMatchIn(line)) line
                else line.replace(Regex("(?i)\\bchest-up portrait\\b"), if (needsLower) "three-quarter portrait" else "waist-up portrait")
                    .replace(Regex("(?i)\\b(?:shoulders-up|head and shoulders|close-up)\\b"), if (needsLower) "wider three-quarter view" else "medium waist-up view")
                    .replace(Regex("(?i)\\btightly framed\\b"), "comfortably framed")
            }
        }
        val instruction = "Framing adjustment: $framingHint so $joined ${if (parts.size == 1) "fits" else "fit"} completely inside the frame without cropping; keep the same face, identity, references, place, pose, outfit, and lighting."
        val styleIndex = updated.indexOf("\nStyle:")
        return if (styleIndex >= 0) {
            updated.substring(0, styleIndex) + "\n" + instruction + updated.substring(styleIndex)
        } else {
            "$updated\n$instruction"
        }
    }
}
