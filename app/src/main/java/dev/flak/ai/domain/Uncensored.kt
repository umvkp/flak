package dev.flak.ai.domain

import org.json.JSONArray

/** Explicit content policy classification derived strictly from provider metadata for video (and Venice) models. */
enum class ContentPolicyStatus {
    UNCENSORED,
    PROVIDER_FILTERED,
    UNKNOWN,
}

/**
 * VEN-02 (the user, 2026-11-14: «У списку моделей позначай uncensored-моделі значком відкритого замка … Визначення має бути
 * централізованим і покритим тестами … Невідому модель вважай звичайною, доки немає підтвердження»): the one answer to «is this model
 * uncensored?», for every provider. Only what a provider or the user confirms counts, in this order:
 *
 * 1. the provider's own flag: Venice's `model_spec.uncensored` or an uncensored trait (`VeniceCatalog.BLOCK`);
 * 2. the model a provider names as its `most_uncensored` (Venice's `GET /models/traits`, stamped on the entry at catalog time);
 * 3. for chat/image models only: the word «uncensored» (or «abliterated») in the model's own id/name/description;
 *    for video models ([ModelApi.VIDEOS]), NEVER infer from name/description — only provider API metadata counts;
 * 4. [OVERRIDES], FlaK's local list for a model whose provider says nothing; read before the others, it can also say «no».
 *
 * The mark never changes where a model is listed: the picker's order is its own.
 */
object Uncensored {
    /** Local overrides by model id (lower case): true marks a model, false unmarks one. Empty until a provider is found wanting. */
    val OVERRIDES: Map<String, Boolean> = emptyMap()

    private const val WORDS = "uncensored|abliterated"
    private val WHOLE = Regex("(?i)(?<![\\p{L}\\p{N}])($WORDS)(?![\\p{L}\\p{N}])")
    private val NEGATED = Regex("(?i)(?<![\\p{L}\\p{N}])(not|no|non|never|isn't|is not)[\\s-]+(an?\\s+)?($WORDS)(?![\\p{L}\\p{N}])")
    private val TRAITS = setOf("uncensored", "most_uncensored")
    private val FILTERED_MODERATION = setOf("filtered", "moderated", "provider", "provider-filtered", "provider_filtered", "strict")

    private fun hasUncensoredTrait(arr: JSONArray?): Boolean =
        arr != null && (0 until arr.length()).any { arr.optString(it).trim().lowercase() in TRAITS }

    fun policyStatus(info: ModelInfo, overrides: Map<String, Boolean> = OVERRIDES): ContentPolicyStatus {
        overrides[info.id.lowercase()]?.let { return if (it) ContentPolicyStatus.UNCENSORED else ContentPolicyStatus.PROVIDER_FILTERED }
        val venice = info.raw.optJSONObject("venice")
        val spec = info.raw.optJSONObject("model_spec")
        val confirmedUncensored =
            (venice != null && (venice.optBoolean("uncensored") ||
                hasUncensoredTrait(venice.optJSONArray("traits")) ||
                venice.optString("uncensoredBy").isNotBlank())) ||
                (spec != null && (spec.optBoolean("uncensored") || hasUncensoredTrait(spec.optJSONArray("traits")))) ||
                (info.raw.has("uncensored") && info.raw.optBoolean("uncensored"))
        if (confirmedUncensored) return ContentPolicyStatus.UNCENSORED

        val veniceExplicitFalse = venice != null &&
            (venice.optBoolean("uncensored_known") || (!venice.has("uncensored_known") && venice.has("uncensored"))) &&
            !venice.optBoolean("uncensored")
        val specExplicitFalse = spec != null && spec.has("uncensored") && !spec.isNull("uncensored") && !spec.optBoolean("uncensored")
        val rawExplicitFalse = info.raw.has("uncensored") && !info.raw.isNull("uncensored") && !info.raw.optBoolean("uncensored")
        val moderatedFlag = venice?.optBoolean("moderated") == true || spec?.optBoolean("moderated") == true ||
            info.raw.optBoolean("provider_filtered") || info.raw.optBoolean("moderated") ||
            venice?.optString("moderation")?.trim()?.lowercase() in FILTERED_MODERATION ||
            spec?.optString("moderation")?.trim()?.lowercase() in FILTERED_MODERATION
        if (veniceExplicitFalse || specExplicitFalse || rawExplicitFalse || moderatedFlag) {
            return ContentPolicyStatus.PROVIDER_FILTERED
        }
        return ContentPolicyStatus.UNKNOWN
    }

    fun of(info: ModelInfo, overrides: Map<String, Boolean> = OVERRIDES): Boolean {
        if (info.api == ModelApi.VIDEOS) {
            return policyStatus(info, overrides) == ContentPolicyStatus.UNCENSORED
        }
        overrides[info.id.lowercase()]?.let { return it }
        if (policyStatus(info, overrides) == ContentPolicyStatus.UNCENSORED) return true
        val id = info.id.substringAfterLast('/')
        if (WHOLE.containsMatchIn(id.replace('-', ' ').replace('_', ' ')) || WHOLE.containsMatchIn(info.name)) return true
        val description = info.description
        return WHOLE.containsMatchIn(description) && !NEGATED.containsMatchIn(description)
    }
}

/** VEN-02: see [Uncensored]. */
val ModelInfo.uncensored: Boolean get() = Uncensored.of(this)
