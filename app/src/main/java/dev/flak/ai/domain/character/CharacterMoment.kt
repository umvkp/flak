package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import dev.flak.ai.data.CharacterState
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.Message
import dev.flak.ai.domain.character.state.EngineState
import dev.flak.ai.domain.character.state.PhotoEmotion
import dev.flak.ai.domain.character.state.StateTurn

/** Read-only view of this chat at one point in time. Never write this projection back as a new interaction. */
internal data class CharacterMoment(
    val feelings: StateSnapshot,
    val relationship: Relationship,
    val body: EngineState?,
) {
    fun expression(): String {
        // The scene brief and the final request must agree, including during a reconciliation.
        if (body != null && body.recoveringUntil > body.now)
            return PhotoEmotion.describe(body, feelings.energy, feelings.irritation, feelings.enthusiasm)
        if (CharacterPsychology.isInConflict(feelings, relationship)) return "restrained expression, lips at rest"
        if (feelings.willingness in CharacterPsychology.BRAKE_WILLINGNESS) return ""
        return PhotoEmotion.describe(body, feelings.energy, feelings.irritation, feelings.enthusiasm)
    }

    /** Photo direction is visual only. Closeness and friendly requests do not prescribe a pose or attraction. */
    fun photoDirection(): String {
        val cue = expression()
        if (cue.isNotBlank()) return "When visible and unspecified, the expression can be: $cue."
        if (feelings.willingness in CharacterPsychology.BRAKE_WILLINGNESS) return ""
        if (feelings.mood.lowercase() in setOf("warm", "happy", "playful", "flirty", "affectionate", "teasing"))
            return "Genuine warmth and relaxed openness toward the camera if it fits the moment, natural lively eyes and subtle engagement rather than a blank stare."
        return ""
    }

    companion object {
        fun project(character: Character, profile: CharacterProfile, chat: Conversation, row: CharacterState?,
                    clearedAt: Long, now: Long, body: EngineState?): CharacterMoment {
            val (snap, rel) = CharacterPsychology.projectForConversation(row, profile, character.relationshipEnabled,
                chat.id, clearedAt, chat.incognito, now)
            val room = chat.kind == ConversationType.ROOM
            return CharacterMoment(if (room) CharacterPsychology.isolateForRoom(snap, profile.baselineEnergy) else snap,
                rel, if (room) null else body)
        }

        /** Caller supplies only history since the most recent reset in this conversation. */
        fun passiveBody(history: List<Message>, now: Long, profile: CharacterProfile): EngineState? {
            val previous = history.takeLast(8).asReversed().firstNotNullOfOrNull {
                if (it.role == "assistant") StateTurn.recorded(it.meta) else null
            }
            return StateTurn.project(previous, now, profile.workSchedule)
        }
    }
}
