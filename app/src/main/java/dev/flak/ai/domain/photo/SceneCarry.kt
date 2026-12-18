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
 * - the same shot again or the same scene from another angle: when the user's words ask for it, always; when only the brief reads it
 *   so, only a photo that was itself made from the clean references alone — never a chain nobody asked for.
 * Another frame of the scene, or a relation the brief left open, takes the scene from words, the face from the references.
 */
object SceneCarry {
    /** The reference id a photo's snapshot records for a previous photo sent with it (CharacterPhotos.resolvedReferenceIds). */
    const val PREVIOUS = "previous_shot"

    /**
     * [asked]: the user's own words ask for that shot again — «зроби так само», «повтори позу», «інший ракурс» (ShotCommands): the photo
     * goes then even when it was itself made from an earlier one; the chain is cut only where nobody asked for those pixels.
     */
    fun mayCarry(explicit: Boolean, continueScene: Boolean, relation: ShotRelation, referentReferences: String?, asked: Boolean = false): Boolean = when {
        explicit -> true
        !continueScene -> false
        relation == ShotRelation.EDIT -> true
        relation == ShotRelation.SAME_SHOT || relation == ShotRelation.ANOTHER_ANGLE -> asked || !chained(referentReferences)
        else -> false
    }

    /** Whether a photo whose snapshot recorded [references] was made from an earlier photo of hers. */
    fun chained(references: String?): Boolean {
        val array = runCatching { JSONArray(references?.ifBlank { "[]" } ?: "[]") }.getOrNull() ?: return false
        return (0 until array.length()).any { array.optString(it) == PREVIOUS }
    }
}
