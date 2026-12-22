package dev.flak.ai.domain.character.state

/** Only visible cues leave the chat. Never include the incident or the user's words in an image request. */
internal object PhotoEmotion {
    fun describe(moment: EngineState?, energy: Double, irritation: Double, enthusiasm: Double): String = when {
        moment == null -> ""
        moment.recoveringUntil > moment.now -> "softening, slightly guarded expression"
        moment.hurt > 0 || moment.irritation > 0.5 || irritation > 0.5 -> "restrained expression, lips at rest"
        moment.activity == Activity.WAKING || moment.activity == Activity.FALLING_ASLEEP -> "sleepy eyes, relaxed features"
        moment.sleepPressure >= 0.75 || energy < 0.35 -> "slightly tired eyes, relaxed mouth"
        enthusiasm > 0.7 -> "animated eyes, spontaneous expression"
        else -> ""
    }
}
