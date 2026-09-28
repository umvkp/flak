package dev.flak.ai.domain.visual

import dev.flak.ai.domain.ModelInfo

/** Limits are model capabilities, measured on the exact prompt string sent in ImageRequest. */
internal object ImagePromptBudget {
    private val labels = Regex("(?i)(?=\\b(?:Subject|Appearance|Fixed visual traits|Requested for this photo|Scene continuity|Edit source assignments|Place|Action|Holding|Nearby|Posture|Pose|Expression|Gaze|Hair|Clothing|Accessories|Capture|Camera|Light|Time|Do not show|Latest user request):\\s)")
    private val required = Regex("(?i)^(?:Subject|Appearance|Fixed visual traits|Requested for this photo|Scene continuity|Edit source assignments|Place|Action|Holding|Nearby|Posture|Pose|Expression|Clothing|Capture|Do not show|Latest user request):")
    private val useful = Regex("(?i)^(?:Gaze|Hair|Accessories|Camera|Light|Time):")

    fun limit(info: ModelInfo): Int? {
        val raw = info.raw
        val declared = listOf(raw.optInt("max_prompt_length"), raw.optInt("prompt_max_length"),
            raw.optInt("max_prompt_chars"), raw.optJSONObject("limits")?.optInt("max_prompt_length") ?: 0)
            .firstOrNull { it > 0 }
        if (declared != null) return declared
        return if (info.id.contains("grok-imagine-image-2.0", true) || info.name.contains("Grok Imagine Image 2.0", true)) 8000 else null
    }

    fun sections(prompt: String): List<String> = labels.split(prompt).map(String::trim).filter(String::isNotBlank)
        .map { it.substringBefore(':').take(32) }.filter { it.matches(Regex("[A-Za-z ]+")) }

    fun reportedLimit(message: String): Int? = Regex("(?i)(?:maximum allowed length of|max(?:imum)? prompt (?:length|size)(?: is|:)?|limit(?: is| of|:))\\s*(\\d{3,6})")
        .find(message)?.groupValues?.get(1)?.toIntOrNull()

    fun prepare(prompt: String, info: ModelInfo, stronger: Boolean = false, ceilingOverride: Int? = null,
        identityReferenceAvailable: Boolean = false): String {
        val ceiling = ceilingOverride ?: limit(info) ?: return prompt
        val safe = (ceiling * if (stronger) 0.86 else 0.95).toInt()
        if (prompt.length <= safe && !stronger) return prompt
        // Character compiler labels the current identity, scene and user delta. Keep these verbatim.
        // Freeform prompts have no safe section boundaries: report mismatch instead of truncating intent.
        val currentMarker = "\nLatest user request:"
        val currentAt = prompt.lastIndexOf(currentMarker)
        val body = if (currentAt >= 0) prompt.substring(0, currentAt) else prompt
        val current = if (currentAt >= 0) prompt.substring(currentAt + 1).trim() else ""
        val chunks = labels.split(body).map(String::trim).filter(String::isNotBlank) + listOfNotNull(current.takeIf(String::isNotBlank))
        if (chunks.none { required.containsMatchIn(it) }) {
            if (prompt.length <= safe) return prompt
            throw PromptTooLong("Промпт ${prompt.length} символів перевищує ліміт моделі $ceiling; змініть генератор або скоротіть запит")
        }
        val identityText = Regex("(?i)^(?:Appearance|Fixed visual traits):")
        val must = chunks.filter { required.containsMatchIn(it) && !(identityReferenceAvailable && identityText.containsMatchIn(it)) } +
            if (identityReferenceAvailable) listOf("Appearance: preserve the exact canonical identity from the supplied face/body reference images.") else emptyList()
        val optional = chunks.filter { useful.containsMatchIn(it) }
        val extras = chunks.filterNot { it in must || it in optional || identityReferenceAvailable && identityText.containsMatchIn(it) }
        fun packet(parts: List<String>) = parts.joinToString("\n")
        var kept = must
        if (!stronger) {
            for (part in optional + extras) {
                if (packet(kept + part).length <= safe) kept = kept + part
            }
        }
        val result = packet(kept)
        if (result.length > safe) throw PromptTooLong("Обов'язковий контекст фото (${result.length} символів) перевищує ліміт моделі $ceiling; оберіть генератор з більшим лімітом")
        return result
    }

    fun isLengthRejection(message: String): Boolean = Regex("(?i)(prompt.{0,45}(length|characters|chars).{0,65}(exceeds|maximum|limit|too long)|max(?:imum)? prompt (?:length|size)|prompt too long)").containsMatchIn(message)
}

class PromptTooLong(message: String) : IllegalArgumentException(message)
