package dev.flak.ai.domain.context

/**
 * What the user wrote about themselves in Settings → «Про мене» (the user, 2026-10-30: «я в агентах та основному чаті закидав
 * інформацію про вразливості то вони плювалися … хоча я говорив що мені необхідно це бо я девопс»). Told nothing about who
 * they are, a model read a web shell or an exploit from a stranger. Sent as written to the main, project and agent chats,
 * never to a character or a room. FlaK adds nothing of its own to it.
 */
object AboutUser {
    const val KEY = "aboutUser"
    /** The longest text kept: about a page, so it never crowds out the conversation. */
    const val MAX_CHARS = 4_000

    fun of(settings: Map<String, String>): String? = settings[KEY]?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_CHARS)
}
