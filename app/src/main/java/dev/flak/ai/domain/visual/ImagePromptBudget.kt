package dev.flak.ai.domain.visual

import dev.flak.ai.domain.ModelInfo

/** Limits are model capabilities, measured on the exact prompt string sent in ImageRequest. */
internal object ImagePromptBudget {
    // Every section label the photo packets write (characterPhotoInput, the generic compiler).
    // Case-sensitive: the lower-case «place: … ; pose: …» inside a scene summary is not a section.
    // «Current request» and the reference legend were missing, so on a trim the user's own words
    // were glued to the Appearance chunk and dropped with it whenever a face reference existed.
    private const val NAMES = "Subject|Appearance|Fixed visual traits|Current request|Current visual request|Reference images, in order|References|" +
        "Requested for this photo|Current scene|Scene continuity|Edit source assignments|Place|Action|Holding|Nearby|Posture|Pose|Expression|Gaze|Hair|" +
        "Clothing|Accessories|Capture|Camera height|Camera|Light|Time|Style|Do not show|Latest user request"
    private val labels = Regex("(?=\\b(?:$NAMES):\\s)")
    private val required = Regex("^(?:Subject|Appearance|Fixed visual traits|Current request|Current visual request|Reference images, in order|References|Requested for this photo|" +
        "Current scene|Scene continuity|Edit source assignments|Place|Action|Holding|Nearby|Posture|Pose|Expression|Clothing|Capture|Camera height|Style|Do not show|Latest user request):")
    private val useful = Regex("^(?:Gaze|Hair|Accessories|Camera|Light|Time):")

    /**
     * IMG-69 (the user, 2026-10-24: «промпт під особливості генератора»): a generator that reads no negation — FLUX, a diffusion
     * model with a text encoder — draws what a «Do not show: hoodie, night» line names and reads «never above her» as «above her».
     * For it the prompt says what is there: the «Do not show» line and the negative tails of a line are left out; the rest stays.
     */
    fun forGenerator(prompt: String, info: ModelInfo): String {
        if (!readsNoNegation(info)) return prompt
        return prompt.lines().filterNot { it.startsWith("Do not show:") }.joinToString("\n") { line ->
            line.replace(Regex("[,;]\\s*(never|no|not|nobody|without)\\b[^,;.]*"), "").replace(Regex("\\s+\\."), ".")
        }.trim()
    }

    /** FLUX (Black Forest Labs) takes the prompt as a description, not as instructions: negations are drawn. */
    fun readsNoNegation(info: ModelInfo): Boolean = info.id.startsWith("black-forest-labs/", ignoreCase = true)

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

    fun reportedLimit(message: String): Int? {
        if (!isLengthRejection(message)) return null
        val nearLimit = Regex("(?i)(?:limit|max(?:imum)?|allowed length of)\\D{0,25}(\\d{3,6})")
            .find(message)?.groupValues?.get(1)?.toIntOrNull()
        if (nearLimit != null) return nearLimit
        return Regex("(?i)(?<!\\d)(\\d{3,6})\\s*(?:characters?|chars?|symbols?)\\b")
            .findAll(message).mapNotNull { it.groupValues[1].toIntOrNull() }.minOrNull()
    }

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
        // The reference line stands in for a written look it leaves out; a prompt with none had 95 characters added for nothing.
        val replacesLook = identityReferenceAvailable && chunks.any { identityText.containsMatchIn(it) }
        val must = chunks.filter { required.containsMatchIn(it) && !(identityReferenceAvailable && identityText.containsMatchIn(it)) } +
            if (replacesLook) listOf("Appearance: preserve the exact canonical identity from the supplied face/body reference images.") else emptyList()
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

    fun isLengthRejection(message: String): Boolean {
        val prompt = Regex("(?i)\\b(prompt|input|request)\\b").containsMatchIn(message)
        val length = Regex("(?i)\\b(length|characters?|chars?|symbols?)\\b").containsMatchIn(message)
        val limit = Regex("(?i)\\b(exceeds?|maximum|max|limit|too long|longer than|at most|more than)\\b").containsMatchIn(message)
        return prompt && length && limit
    }
}

class PromptTooLong(message: String) : IllegalArgumentException(message)
