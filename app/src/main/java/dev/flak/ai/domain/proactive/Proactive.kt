package dev.flak.ai.domain.proactive

import dev.flak.ai.R
import dev.flak.ai.data.Autonomy
import dev.flak.ai.data.Preferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/**
 * «Додаткові можливості (експериментально)»: features that are off unless the user turns them on.
 * A new experiment is one more entry here and one more row in that Settings section.
 */
enum class ExperimentalFeature(val key: String, @androidx.annotation.StringRes val titleRes: Int, @androidx.annotation.StringRes val descriptionRes: Int) {
    PROACTIVE_MESSAGES("exp.proactive.enabled", R.string.exp_proactive_title, R.string.exp_proactive_description);

    fun enabled(values: Map<String, String>) = values[key] == "true"
}

/** What the user chose for «Ініціативні повідомлення»: on/off and the characters allowed to write first. */
data class ProactiveSettings(val enabled: Boolean, val characters: Set<String>) {
    /** Effective only with at least one chosen character. */
    val active get() = enabled && characters.isNotEmpty()

    companion object {
        const val CHARACTERS_KEY = "exp.proactive.characters"
        /** Per character: when it last considered writing (JSON id → epoch ms). */
        const val CONSIDERED_KEY = "exp.proactive.considered"

        fun of(values: Map<String, String>) = ProactiveSettings(
            ExperimentalFeature.PROACTIVE_MESSAGES.enabled(values),
            runCatching { JSONArray(values[CHARACTERS_KEY].orEmpty().ifBlank { "[]" }) }.getOrDefault(JSONArray())
                .let { a -> (0 until a.length()).map { a.getString(it) }.toSet() },
        )

        fun flow(prefs: Preferences): Flow<ProactiveSettings> = prefs.values.map(::of)

        /** The list is kept when the feature is turned off, for the next time it is turned on. */
        suspend fun setEnabled(prefs: Preferences, enabled: Boolean) = prefs.set(ExperimentalFeature.PROACTIVE_MESSAGES.key, enabled.toString())

        suspend fun setCharacters(prefs: Preferences, ids: Set<String>) = prefs.set(CHARACTERS_KEY, JSONArray(ids.sorted()).toString())

        /** Deleted characters leave the list. */
        suspend fun prune(prefs: Preferences, existing: Set<String>) {
            val current = of(prefs.values.first())
            if (!existing.containsAll(current.characters)) setCharacters(prefs, current.characters intersect existing)
        }

        suspend fun considered(prefs: Preferences): JSONObject = runCatching { JSONObject(prefs.values.first()[CONSIDERED_KEY].orEmpty().ifBlank { "{}" }) }.getOrDefault(JSONObject())

        suspend fun markConsidered(prefs: Preferences, characterId: String, at: Long) =
            prefs.set(CONSIDERED_KEY, considered(prefs).put(characterId, at).toString())
    }
}

/** What a character's chat looks like right now, for [ProactivePolicy]. */
data class ChatPulse(
    val lastUserAt: Long,
    val lastMessageAt: Long,
    /** Character messages written first, after the user's last message (no answer yet). */
    val unanswered: Int,
    /** Messages this character wrote first in the last 24 h. */
    val sentToday: Int,
    val lastConsideredAt: Long,
)

/**
 * When a character may consider writing first. No schedule: it gives the character a chance
 * only after a natural silence (longer for a reserved character), never at night, never as a
 * chain of reminders, within daily limits. Whether it actually writes is its own decision.
 */
object ProactivePolicy {
    const val PER_CHARACTER_PER_DAY = 2
    const val ALL_PER_DAY = 6
    const val MAX_UNANSWERED = 2
    const val QUIET_FROM = 23
    const val QUIET_TO = 8
    private const val HOUR = 3_600_000L

    /** Silence before the character may write: a reserved character waits longer. */
    fun silenceHours(autonomy: String) = when (runCatching { Autonomy.valueOf(autonomy) }.getOrNull()) {
        Autonomy.LOW -> 20
        Autonomy.HIGH -> 4
        else -> 8
    }

    enum class Verdict { CONSIDER, QUIET_HOURS, TOO_SOON, DAILY_LIMIT, ALL_DAILY_LIMIT, NO_ANSWER, CONSIDERED_RECENTLY, NO_CONVERSATION }

    fun verdict(pulse: ChatPulse?, autonomy: String, now: Long, localHour: Int, sentTodayAll: Int): Verdict {
        if (pulse == null || pulse.lastUserAt == 0L) return Verdict.NO_CONVERSATION
        if (localHour >= QUIET_FROM || localHour < QUIET_TO) return Verdict.QUIET_HOURS
        if (sentTodayAll >= ALL_PER_DAY) return Verdict.ALL_DAILY_LIMIT
        if (pulse.sentToday >= PER_CHARACTER_PER_DAY) return Verdict.DAILY_LIMIT
        if (pulse.unanswered >= MAX_UNANSWERED) return Verdict.NO_ANSWER
        val silence = silenceHours(autonomy) * HOUR * (if (pulse.unanswered > 0) 2 else 1)
        if (now - pulse.lastMessageAt < silence) return Verdict.TOO_SOON
        // A character that chose not to write waits half its silence before considering again.
        if (now - pulse.lastConsideredAt < silence / 2) return Verdict.CONSIDERED_RECENTLY
        return Verdict.CONSIDER
    }

    /** Minutes until the next look: irregular on purpose, so nothing arrives on a fixed beat. */
    fun nextDelayMinutes(random: kotlin.random.Random = kotlin.random.Random.Default) = 40L + random.nextLong(71)
}
