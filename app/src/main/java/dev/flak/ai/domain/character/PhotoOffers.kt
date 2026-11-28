package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import dev.flak.ai.data.CharacterState

/**
 * When she may offer a photo of herself on her own (IMG-54; the user, 2026-10-20: «"Хочеш, покажу, як я лежу? 😏" подібне
 * потрібно зробити коли певний рівень довіри виростає — це додає природності та живості»).
 *
 * The relationship the conversation built decides, never a word count or a timer: closeness and trust grown past a new
 * relationship's (0.2 and 0.4), and no quarrel going on. Then the request tells her, as a fact about the chat, that she may
 * offer; the photo is made only on the user's yes to it (IMG-10, IMG-53), whatever the photo setting says about photos of
 * her own accord. No example of an offer is given: a model copies an example word for word.
 */
object PhotoOffers {
    const val CLOSENESS = 0.5
    const val TRUST = 0.45
    const val TENSION = 0.3

    const val LINE = "You and the user are close enough that occasionally, only when the conversation's topic and mood naturally call for a photo, " +
        "you may offer in your own words to send them one (keep everyday talk focused on the topic rather than pitching photos unprompted); it is made only once they agree."

    fun closeEnough(character: Character, state: CharacterState?, now: Long = System.currentTimeMillis()): Boolean {
        if (!character.relationshipEnabled) return false
        val label = CharacterProfile.parse(character.profile).effective().relationshipLabel
        // Where the relationship stands (Relationship.standing): a couple the user named is close by its label.
        val r = Relationship.parse(state?.relationship ?: "{}", label).decay(now - (state?.lastInteractionAt ?: now)).standing()
        return r.closeness >= CLOSENESS && r.trust >= TRUST && r.tension <= TENSION
    }

    fun closeEnough(character: Character, projectedRelationship: Relationship): Boolean {
        if (!character.relationshipEnabled) return false
        val label = CharacterProfile.parse(character.profile).effective().relationshipLabel
        val r = (if (projectedRelationship.label.isBlank() && label.isNotBlank()) projectedRelationship.copy(label = label) else projectedRelationship).standing()
        return r.closeness >= CLOSENESS && r.trust >= TRUST && r.tension <= TENSION
    }
}
