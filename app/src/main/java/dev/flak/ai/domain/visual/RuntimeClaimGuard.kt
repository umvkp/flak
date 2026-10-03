package dev.flak.ai.domain.visual

import org.json.JSONArray
import org.json.JSONObject

/** A runtime claim is about an operation FlaK performed, not a description of a photograph. */
internal object RuntimeClaimGuard {
    private val completedAction = Regex(
        "(?iu)(?:(?:^|[^\\p{L}])(?:я|ми|i|we)(?![\\p{L}])[^.!?\\n]{0,90}(?:відредагувал[аи]|згенерувал[аи]|створил[аи]|надіслав|надіслала|зберегл[аи]|обробил[аи]|edited|generated|created|sent|saved|uploaded)(?![\\p{L}])|(?:фото|зображення|photo|image)[^.!?\\n]{0,70}(?:не проходить|не вдалось|не вдалося|failed|was blocked|could not be sent))"
    )

    fun candidates(prose: String): List<String> = prose.split(Regex("(?<=[.!?])\\s+|\\n+")).map(String::trim)
        .filter { it.isNotBlank() && completedAction.containsMatchIn(it) }

    /** The verifier may nominate exact spans only; never permit a model to erase the entire reply. */
    fun unsupportedSpans(prose: String, decision: JSONObject?, allowFailureClaims: Boolean = false): List<String> {
        val candidates = candidates(prose)
        if (decision == null || candidates.isEmpty() && !allowFailureClaims) return emptyList()
        val spans = decision.optJSONArray("unsupported_spans") ?: JSONArray()
        val nominated = (0 until spans.length()).mapNotNull { i ->
            val value = spans.optJSONObject(i)?.optString("text") ?: spans.optString(i)
            value.takeIf { it.isNotBlank() && prose.contains(it) && (allowFailureClaims || candidates.any { candidate -> candidate.contains(it) }) }
        }
        // Old verifier responses were Boolean. Narrow those to qualifying action sentences.
        return if (nominated.isNotEmpty()) nominated else if (decision.optBoolean("unsupported_runtime_claim", false)) candidates else emptyList()
    }

    fun suppress(prose: String, spans: List<String>, replacement: String = "Цю дію з фото не підтверджено."): String {
        var result = prose
        spans.distinct().sortedByDescending(String::length).forEach { span ->
            result = result.replaceFirst(span, replacement)
        }
        return result
    }
}
