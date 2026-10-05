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
