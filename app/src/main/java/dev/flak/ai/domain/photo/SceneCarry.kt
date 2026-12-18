package dev.flak.ai.domain.photo

import dev.flak.ai.domain.visual.ShotRelation
import org.json.JSONArray

/**
 * When her previous photo goes to the generator beside her clean face references (the owner, 2026-12-18: «фото втратили якість,
 * особливо видно на шкірі … лице не те»).
 *
 * Each generated photo is a little smoother and a little further from her real face than its references. Sent as the reference of the
 * next one, then that one of the next, it made a copy of a copy: plastic skin and a face drifting away along a series. Her clean face
 * references always lead; the previous photo goes beside them only where its pixels are the point:
 * - the user picked that photo ([explicit]) or asked to change it ([ShotRelation.EDIT]);
 * - the same shot again or the same scene from another angle, and only when that photo was itself made from the clean references
 *   alone — never a chain.
 * Another frame of the scene, or a relation the brief left open, takes the scene from words, the face from the references.
 */
object SceneCarry {
    /** The reference id a photo's snapshot records for a previous photo sent with it (CharacterPhotos.resolvedReferenceIds). */
    const val PREVIOUS = "previous_shot"

    fun mayCarry(explicit: Boolean, continueScene: Boolean, relation: ShotRelation, referentReferences: String?): Boolean = when {
        explicit -> true
        !continueScene -> false
        relation == ShotRelation.EDIT -> true
        relation == ShotRelation.SAME_SHOT || relation == ShotRelation.ANOTHER_ANGLE -> !chained(referentReferences)
        else -> false
    }

    /** Whether a photo whose snapshot recorded [references] was made from an earlier photo of hers. */
    fun chained(references: String?): Boolean {
        val array = runCatching { JSONArray(references?.ifBlank { "[]" } ?: "[]") }.getOrNull() ?: return false
        return (0 until array.length()).any { array.optString(it) == PREVIOUS }
    }
}
