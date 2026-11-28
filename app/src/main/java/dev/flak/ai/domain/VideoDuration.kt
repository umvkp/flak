package dev.flak.ai.domain

/**
 * Video length is a dedicated API parameter (`duration` in OpenRouter `POST /videos`), not prompt
 * text the model may ignore. The allowed values always come from the model's own catalog entry
 * (`supported_durations` from `/videos/models`), never from a per-model table here.
 */
object VideoDuration {
    // "20 секунд", "20 сек", "20с", "20-секундне", "20 seconds", "20 sec", "20s". The trailing
    // look-ahead keeps "20 сторінок" or "20 слів" from matching the bare "с" form.
    private val seconds = Regex(
        """(\d{1,3})\s*-?\s*(?:секунд\p{L}*|сек\.?|с|seconds?|secs?|s)(?![\p{L}\d])""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /** Seconds explicitly asked for in [text], or null when the request names no length. */
    fun requested(text: String): Int? =
        seconds.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    /**
     * The duration to send: the requested one when the model supports it, otherwise the closest
     * supported value (the shorter one on a tie); without a request, the model's shortest length.
     */
    fun pick(supported: List<Int>, requested: Int?): Int? {
        val allowed = supported.filter { it > 0 }.distinct().sorted()
        if (allowed.isEmpty()) return null
        if (requested == null) return allowed.firstOrNull { it >= 4 } ?: allowed.first()
        return allowed.minWith(compareBy<Int> { kotlin.math.abs(it - requested) }.thenBy { it })
    }

    enum class Limit { MAX, MIN, NEAREST }

    /** A requested length the model cannot honour exactly: what is sent instead, and why. */
    data class Adjustment(val requested: Int, val sent: Int, val limit: Limit)

    /** Null when nothing was asked or the asked length is sent as is; [pick] decides the value. */
    fun adjustment(supported: List<Int>, requested: Int?): Adjustment? {
        if (requested == null) return null
        val sent = pick(supported, requested) ?: return null
        if (sent == requested) return null
        val allowed = supported.filter { it > 0 }
        val limit = when {
            requested > allowed.max() -> Limit.MAX
            requested < allowed.min() -> Limit.MIN
            else -> Limit.NEAREST
        }
        return Adjustment(requested, sent, limit)
    }
}
