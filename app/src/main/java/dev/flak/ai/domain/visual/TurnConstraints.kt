package dev.flak.ai.domain.visual

import dev.flak.ai.domain.character.VisualScene

/** Field-level facts from the current user turn. These supersede soft scene facts, never canon. */
data class TurnConstraints(private val explicit: ExplicitAttributes.Found) {
    val isEmpty: Boolean get() = explicit.isEmpty
    val hasSceneChange: Boolean get() = explicit.scene.isNotBlank()

    private fun rejected(value: String): Boolean = value.isNotBlank() && explicit.avoid.any { value.contains(it, ignoreCase = true) }

    fun visual(old: VisualContext): VisualContext {
        val placeChanged = explicit.scene.isNotBlank() && !old.environment.contains(explicit.scene, ignoreCase = true)
        return old.copy(
            environment = explicit.scene.ifBlank { old.environment.takeUnless(::rejected).orEmpty() },
            clothing = explicit.outfit.joinToString(", ").ifBlank { old.clothing.takeUnless(::rejected).orEmpty() },
            lighting = explicit.lighting.ifBlank { old.lighting.takeUnless(::rejected).orEmpty() },
            objects = explicit.props.joinToString(", ").ifBlank { old.objects.takeUnless(::rejected).orEmpty() },
            action = if (placeChanged) "" else old.action,
            avoid = (old.avoid.split(',').map { it.trim() } + explicit.avoid).filter { it.isNotBlank() }.distinct().joinToString(", "),
        )
    }

    fun scene(old: VisualScene): VisualScene {
        // PHO-01 (audit 9.5.0): «на кухні» and the brief's «her small kitchen in the evening» are one place (IMG-117): its look and her
        // action there stay; a bare «home kitchen» erased «stirring a pot of soup at the stove».
        val samePlace = explicit.scene.isNotBlank() && SameThing.covers(explicit.scene, old.location)
        val placeChanged = explicit.scene.isNotBlank() && !old.location.contains(explicit.scene, ignoreCase = true) && !samePlace
        return old.copy(
            location = if (samePlace) old.location else explicit.scene.ifBlank { old.location.takeUnless(::rejected).orEmpty() },
            clothing = explicit.outfit.joinToString(", ").ifBlank { old.clothing.takeUnless(::rejected).orEmpty() },
            lighting = explicit.lighting.ifBlank { old.lighting.takeUnless(::rejected).orEmpty() },
            heldObjects = explicit.props.joinToString(", ").ifBlank { old.heldObjects.takeUnless(::rejected).orEmpty() },
            action = if (placeChanged) "" else old.action,
        )
    }

    companion object {
        private val correction = Regex("(?iu)(?<![\\p{L}])(ні|насправді|замість|без|виправ|зміни|прибери|перероби|не\\s+так|не\\s+там|не\\s+туди|не\\s+те|не\\s+то|не\\s+з\\s+того\\s+боку|з\\s+іншої\\s+сторони|actually|instead|without|change|replace|remove|wrong|incorrect)(?![\\p{L}])|(?iu)(?<![ву]\\s)(?<![\\p{L}])(які|яка|який|какие|какая|какой)\\s+(?:ще\\s+)?(?:шорт|спідниц|майк|купальник|футболк|сукн|юбк|штан|джинс|куртк)")

        fun from(text: String): TurnConstraints = TurnConstraints(ExplicitAttributes.extract(text))

        /** The user's turn as it can describe the character's scene: never what the user says about themselves (Speakers). */
        fun aboutCharacter(userText: String): TurnConstraints = from(Speakers.aboutCharacter(userText, Speakers.Speaker.USER))

        /** An exchange, line by line, as it can describe the character's scene (Speakers). */
        fun aboutCharacter(lines: List<Pair<Speakers.Speaker, String>>): TurnConstraints =
            from(lines.joinToString(". ") { (speaker, text) -> Speakers.aboutCharacter(text, speaker) })

        /** Text-only corrections are retained in the conversation's visual runtime state. */
        fun isCorrection(text: String): Boolean = correction.containsMatchIn(text)
    }
}
