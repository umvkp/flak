package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import org.json.JSONObject

/**
 * One character's video settings, stored as [Character.videoConfig]. The video model itself is
 * [Character.videoModel] (the same owner-level slot the model resolver already reads). Values that
 * depend on a model — length, resolution, aspect ratio — are only preferences: the request uses one
 * only when the selected model's own catalog entry lists it.
 *
 * Defaults keep existing characters working after migration: video stays available on request,
 * the character's references travel with it, and it never starts a video on its own.
 */
data class CharacterVideoSettings(
    val enabled: Boolean = true,
    /** Default length in seconds when the request names none; null = the model's shortest. */
    val defaultDuration: Int? = null,
    val resolution: String? = null,
    val aspectRatio: String? = null,
    /** Send the character's reference photos so the video keeps their identity. */
    val useReferences: Boolean = true,
    /** The character may start a video on its own during an ordinary conversation. */
    val autonomous: Boolean = false,
) {
    fun toJson(): String = JSONObject()
        .put("enabled", enabled)
        .put("useReferences", useReferences)
        .put("autonomous", autonomous)
        .apply {
            defaultDuration?.let { put("defaultDuration", it) }
            resolution?.let { put("resolution", it) }
            aspectRatio?.let { put("aspectRatio", it) }
        }.toString()

    companion object {
        fun parse(json: String): CharacterVideoSettings {
            val o = runCatching { JSONObject(json.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            return CharacterVideoSettings(
                enabled = o.optBoolean("enabled", true),
                defaultDuration = o.optInt("defaultDuration", 0).takeIf { it > 0 },
                resolution = o.optString("resolution").takeIf { it.isNotBlank() },
                aspectRatio = o.optString("aspectRatio").takeIf { it.isNotBlank() },
                useReferences = o.optBoolean("useReferences", true),
                autonomous = o.optBoolean("autonomous", false),
            )
        }

        fun of(character: Character) = parse(character.videoConfig)
    }
}

/** Motion-only prompt & framing helpers for animating a character or chat photo («Оживити»). */
object CharacterPhotoAnimator {
    fun buildMotionPrompt(
        character: Character?,
        scene: VisualScene? = null,
        motionHint: String = "",
    ): String = buildString {
        append("Animate this exact photograph into a smooth, lifelike short video clip. ")
        append("Preserve the exact person, facial identity, eyes, hair, body proportions, clothing, starting pose, lighting, camera framing, and setting from the initial frame. ")
        append("Add subtle, natural human movement: gentle breathing, realistic blinking and warm gaze, slight posture or weight shift, natural hair and fabric movement, with physically accurate hands, joints, and anatomy throughout. ")
        character?.name?.trim()?.takeIf { it.isNotBlank() }?.let {
            append("Subject: ").append(it).append(". ")
        }
        scene?.let { s ->
            val details = listOfNotNull(
                s.location.takeIf { it.isNotBlank() }?.let { "setting: $it" },
                s.clothing.takeIf { it.isNotBlank() }?.let { "clothing: $it" },
                s.emotional.takeIf { it.isNotBlank() }?.let { "mood: $it" },
            )
            if (details.isNotEmpty()) append(details.joinToString("; ")).append(". ")
        }
        if (motionHint.isNotBlank()) {
            append("Motion direction: ").append(motionHint.trim()).append(". ")
        }
        if (!AUDIO_HINT_RX.containsMatchIn(motionHint)) {
            append("Silent video: no spoken dialogue, no voice, no speech.")
        }
    }.trim()

    private val AUDIO_HINT_RX = Regex("(?iu)(?<![\\p{L}])(говори\\p{L}*|каж\\p{L}*|скаж\\p{L}*|голос\\p{L}*|звук\\p{L}*|озвуч\\p{L}*|шепоч\\p{L}*|стогн\\p{L}*|крич\\p{L}*|speak\\p{L}*|talk\\p{L}*|say\\p{L}*|voice\\p{L}*|sound\\p{L}*|audio\\p{L}*|dialog\\p{L}*|whisper\\p{L}*|moan\\p{L}*)(?![\\p{L}])")

    fun closestAspectRatio(width: Int, height: Int, supported: List<String>): String? {
        if (width <= 0 || height <= 0 || supported.isEmpty()) return null
        val target = width.toDouble() / height.toDouble()
        fun parseRatio(r: String): Double? {
            val parts = r.split(':').mapNotNull { it.trim().toDoubleOrNull() }
            return if (parts.size == 2 && parts[0] > 0 && parts[1] > 0) parts[0] / parts[1] else null
        }
        return supported.filter { parseRatio(it) != null }
            .minByOrNull { kotlin.math.abs(kotlin.math.ln(parseRatio(it)!! / target)) }
    }
}
