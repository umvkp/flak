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
enum class ExperimentalFeature(val key: String, @androidx.annotation.StringRes val titleRes: Int, @androidx.annotation.StringRes val descriptionRes: Int,
    /** What the feature is when the user never chose (no stored value). */
    val defaultOn: Boolean = false) {
    PROACTIVE_MESSAGES("exp.proactive.enabled", R.string.exp_proactive_title, R.string.exp_proactive_description),

    /**
     * The chat's keyboard after ChatGPT (docs/MAIN_CHAT_CHATGPT_ANALYSIS.md § 7): the composer rides the keyboard as a layer
     * and the list takes the keyboard's target height once, instead of being measured again in every frame of its motion;
     * the field keeps its text in a TextFieldState.
     */
    SMOOTH_KEYBOARD("exp.composer.smoothKeyboard", R.string.exp_smooth_keyboard_title, R.string.exp_smooth_keyboard_description),

    /**
     * The reply's prose drawn by Compose and parsed in the frame it shows (ComposeProse), as ChatGPT draws it. On by default since
     * 2026-10-19: only this path fades each new word in (the user: «плавна поява тексту як у Claude, Grok чи Gemini»); the
     * TextView path parsed off the main thread and showed the reveal a parse later, in jerks (Pixel 10 recording 04:47).
     */
    COMPOSE_TEXT("exp.chat.composeText", R.string.exp_compose_text_title, R.string.exp_compose_text_description, defaultOn = true),

    /** Shared chats of several characters and the user (docs/CHARACTER_ROOM_DESIGN.md): the drawer offers «Нова кімната». */
    CHARACTER_ROOMS("exp.rooms.enabled", R.string.exp_rooms_title, R.string.exp_rooms_description),

    /**
     * Stage 4 (an ordinary user's chat): «Промпт ⌄» under each photo — the inspector of what the generator got — is a tool for
     * whoever tunes prompts, not for everyone; off until turned on in Settings → «Розробник».
     */
    PHOTO_PROMPT("chat.photoPrompt.visible", R.string.dev_photo_prompt_visible, R.string.dev_photo_prompt_visible_hint);

    fun enabled(values: Map<String, String>) = values[key]?.let { it == "true" } ?: defaultOn
}

/**
 * What the user chose for «Ініціативні повідомлення»: on/off, the characters allowed to write first,
 * how long a silence comes first ([pauseHours]) and whether nights are quiet.
 */
data class ProactiveSettings(
    val enabled: Boolean,
    val characters: Set<String>,
    val pauseHours: Int = ProactivePolicy.DEFAULT_PAUSE_HOURS,
    val quietNights: Boolean = true,
    /** The quiet window, minutes of the day; [quietFrom] after [quietTo] crosses midnight (23:00–08:00 by default). */
    val quietFrom: Int = ProactivePolicy.DEFAULT_QUIET_FROM,
    val quietTo: Int = ProactivePolicy.DEFAULT_QUIET_TO,
) {
    /** Effective only with at least one chosen character. */
    val active get() = enabled && characters.isNotEmpty()

    companion object {
        const val CHARACTERS_KEY = "exp.proactive.characters"
        /** Per character: when it last considered writing (JSON id → epoch ms). */
        const val CONSIDERED_KEY = "exp.proactive.considered"
        const val PAUSE_KEY = "exp.proactive.pauseHours"
        const val QUIET_NIGHTS_KEY = "exp.proactive.quietNights"
        /** The quiet window's start and end, minutes of the day (one window for every character). */
        const val QUIET_FROM_KEY = "exp.proactive.quietFrom"
        const val QUIET_TO_KEY = "exp.proactive.quietTo"
        /** The latest look ([ProactiveLook]): a release build has no job log, and the user sees why nothing came. */
        const val LAST_KEY = "exp.proactive.last"

        fun of(values: Map<String, String>) = ProactiveSettings(
            ExperimentalFeature.PROACTIVE_MESSAGES.enabled(values),
            runCatching { JSONArray(values[CHARACTERS_KEY].orEmpty().ifBlank { "[]" }) }.getOrDefault(JSONArray())
                .let { a -> (0 until a.length()).map { a.getString(it) }.toSet() },
            values[PAUSE_KEY]?.toIntOrNull()?.takeIf { it in ProactivePolicy.PAUSE_CHOICES } ?: ProactivePolicy.DEFAULT_PAUSE_HOURS,
            values[QUIET_NIGHTS_KEY] != "false",
            values[QUIET_FROM_KEY]?.toIntOrNull()?.takeIf { it in 0 until ProactivePolicy.DAY_MINUTES } ?: ProactivePolicy.DEFAULT_QUIET_FROM,
            values[QUIET_TO_KEY]?.toIntOrNull()?.takeIf { it in 0 until ProactivePolicy.DAY_MINUTES } ?: ProactivePolicy.DEFAULT_QUIET_TO,
        )

        fun flow(prefs: Preferences): Flow<ProactiveSettings> = prefs.values.map(::of)

        /** The list is kept when the feature is turned off, for the next time it is turned on. */
        suspend fun setEnabled(prefs: Preferences, enabled: Boolean) = prefs.set(ExperimentalFeature.PROACTIVE_MESSAGES.key, enabled.toString())

        suspend fun setCharacters(prefs: Preferences, ids: Set<String>) = prefs.set(CHARACTERS_KEY, JSONArray(ids.sorted()).toString())

        suspend fun setPause(prefs: Preferences, hours: Int) = prefs.set(PAUSE_KEY, hours.toString())

        suspend fun setQuietNights(prefs: Preferences, quiet: Boolean) = prefs.set(QUIET_NIGHTS_KEY, quiet.toString())

        suspend fun setQuietWindow(prefs: Preferences, from: Int, to: Int) {
            prefs.set(QUIET_FROM_KEY, from.coerceIn(0, ProactivePolicy.DAY_MINUTES - 1).toString())
            prefs.set(QUIET_TO_KEY, to.coerceIn(0, ProactivePolicy.DAY_MINUTES - 1).toString())
        }

        /** Deleted characters leave the list. */
        suspend fun prune(prefs: Preferences, existing: Set<String>) {
            val current = of(prefs.values.first())
            if (!existing.containsAll(current.characters)) setCharacters(prefs, current.characters intersect existing)
        }

        suspend fun considered(prefs: Preferences): JSONObject = runCatching { JSONObject(prefs.values.first()[CONSIDERED_KEY].orEmpty().ifBlank { "{}" }) }.getOrDefault(JSONObject())

        suspend fun markConsidered(prefs: Preferences, characterId: String, at: Long) =
            prefs.set(CONSIDERED_KEY, considered(prefs).put(characterId, at).toString())

        suspend fun record(prefs: Preferences, look: ProactiveLook) = prefs.set(LAST_KEY, look.json())
    }
}

/**
 * What the latest look did. [characterId] is empty when nobody was due ([result] NOBODY_DUE) or the
 * look failed before a character was chosen. [detail] is the error class and its first words, never a reply.
 */
data class ProactiveLook(val at: Long, val characterId: String, val result: Result, val detail: String = "") {
    enum class Result { SENT, CHARACTER_SKIPPED, REPEAT, CHAT_CHANGED, NO_MODEL, FAILED, NOBODY_DUE }

    fun json(): String = JSONObject().put("at", at).put("character", characterId).put("result", result.name).put("detail", detail).toString()

    companion object {
        fun of(values: Map<String, String>): ProactiveLook? = runCatching {
            val o = JSONObject(values[ProactiveSettings.LAST_KEY] ?: return null)
            ProactiveLook(o.getLong("at"), o.optString("character"), Result.valueOf(o.getString("result")), o.optString("detail"))
        }.getOrNull()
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
 * only after the silence the user chose (longer for a reserved character), not at night unless the
 * user allowed it, never as a chain of reminders, within daily limits. Whether it actually writes is
 * its own decision.
 */
object ProactivePolicy {
    const val PER_CHARACTER_PER_DAY = 2
    const val ALL_PER_DAY = 6
    const val MAX_UNANSWERED = 2
    const val DAY_MINUTES = 24 * 60
    /** 23:00–08:00 unless the user set another window (Settings → «Не писати вночі»). */
    const val DEFAULT_QUIET_FROM = 23 * 60
    const val DEFAULT_QUIET_TO = 8 * 60

    /**
     * What the user's «Дати шанс написати зараз» passes: the silence, the time since the last decision and the quiet hours.
     * Not the day's limits nor two messages already unanswered: a chance, never a chain the button could make.
     */
    val FORCE_PASSES = setOf(Verdict.CONSIDER, Verdict.QUIET_HOURS, Verdict.TOO_SOON, Verdict.CONSIDERED_RECENTLY)
    /**
     * The silence before a character with ordinary autonomy may write. Until 4.2.0-rc.7 it was a fixed
     * 8 h (20 h for a reserved one) plus the nights: on Pixel 10 a user who talks every day never had
     * such a gap between 08:00 and 23:00, and no character ever wrote first.
     */
    const val DEFAULT_PAUSE_HOURS = 2
    val PAUSE_CHOICES = listOf(1, 2, 4, 8, 12)
    private const val HOUR = 3_600_000L
    private const val MINUTE = 60_000L

    /** Silence before the character may write: a reserved character waits longer, an outgoing one less; attachment modulates timing. */
    fun silence(autonomy: String, pauseHours: Int = DEFAULT_PAUSE_HOURS, attachmentStyle: String = ""): Long {
        val base = when (runCatching { Autonomy.valueOf(autonomy) }.getOrNull()) {
            Autonomy.LOW -> pauseHours * HOUR * 5 / 2
            Autonomy.HIGH -> pauseHours * HOUR / 2
            else -> pauseHours * HOUR
        }
        return when (attachmentStyle.trim().lowercase()) {
            "anxious" -> base * 3 / 4
            "avoidant" -> base * 3 / 2
            else -> base
        }
    }

    enum class Verdict { CONSIDER, QUIET_HOURS, TOO_SOON, DAILY_LIMIT, ALL_DAILY_LIMIT, NO_ANSWER, CONSIDERED_RECENTLY, NO_CONVERSATION }

    /** Whether [minuteOfDay] is in the window; a window whose start is after its end crosses midnight; an empty one is never. */
    fun quietAt(minuteOfDay: Int, from: Int = DEFAULT_QUIET_FROM, to: Int = DEFAULT_QUIET_TO): Boolean = when {
        from == to -> false
        from < to -> minuteOfDay in from until to
        else -> minuteOfDay >= from || minuteOfDay < to
    }

    fun quiet(localHour: Int) = quietAt(localHour * 60)

    private fun wait(pulse: ChatPulse, autonomy: String, pauseHours: Int, attachmentStyle: String = "") =
        silence(autonomy, pauseHours, attachmentStyle) * (if (pulse.unanswered > 0) 2 else 1)

    fun verdict(pulse: ChatPulse?, autonomy: String, now: Long, localHour: Int, sentTodayAll: Int,
        pauseHours: Int = DEFAULT_PAUSE_HOURS, quietNights: Boolean = true,
        localMinute: Int = localHour * 60, quietFrom: Int = DEFAULT_QUIET_FROM, quietTo: Int = DEFAULT_QUIET_TO,
        attachmentStyle: String = ""): Verdict {
        if (pulse == null || pulse.lastUserAt == 0L) return Verdict.NO_CONVERSATION
        // The limits come before the hours: the user's «now» passes the hours, never the limits (they hid behind the night).
        if (sentTodayAll >= ALL_PER_DAY) return Verdict.ALL_DAILY_LIMIT
        if (pulse.sentToday >= PER_CHARACTER_PER_DAY) return Verdict.DAILY_LIMIT
        if (pulse.unanswered >= MAX_UNANSWERED) return Verdict.NO_ANSWER
        if (quietNights && quietAt(localMinute, quietFrom, quietTo)) return Verdict.QUIET_HOURS
        val silence = wait(pulse, autonomy, pauseHours, attachmentStyle)
        if (now - pulse.lastMessageAt < silence) return Verdict.TOO_SOON
        // A character that chose not to write waits half its silence before considering again.
        if (now - pulse.lastConsideredAt < silence / 2) return Verdict.CONSIDERED_RECENTLY
        return Verdict.CONSIDER
    }

    /**
     * When the silence and the last decision allow the next look, or null when that depends on the user
     * (no conversation, unanswered messages) or on the day's count. [outsideQuiet] moves a moment out of
     * the quiet hours when they apply.
     */
    fun readyAt(pulse: ChatPulse?, autonomy: String, verdict: Verdict, pauseHours: Int, attachmentStyle: String = "", outsideQuiet: (Long) -> Long): Long? {
        if (pulse == null || verdict in setOf(Verdict.NO_CONVERSATION, Verdict.NO_ANSWER, Verdict.DAILY_LIMIT, Verdict.ALL_DAILY_LIMIT)) return null
        val silence = wait(pulse, autonomy, pauseHours, attachmentStyle)
        return outsideQuiet(maxOf(pulse.lastMessageAt + silence, pulse.lastConsideredAt + silence / 2))
    }

    fun readyAt(pulse: ChatPulse?, autonomy: String, verdict: Verdict, pauseHours: Int, outsideQuiet: (Long) -> Long): Long? =
        readyAt(pulse, autonomy, verdict, pauseHours, "", outsideQuiet)

    /**
     * Value-driven zero-cost local pre-gate before calling a flagship model just to return `[SKIP]`.
     */
    fun shouldSkipLocally(
        autonomy: String,
        pulse: ChatPulse,
        snapshot: dev.flak.ai.domain.character.StateSnapshot,
        hasOpenPromiseOrConflict: Boolean,
        physicallyTogether: Boolean,
    ): Boolean {
        if (snapshot.willingness == "declining") return true
        if (snapshot.energy < 0.25 && snapshot.stress >= 0.65 && !hasOpenPromiseOrConflict) return true
        if (physicallyTogether && pulse.unanswered > 0) return true
        if (autonomy == Autonomy.LOW.name && pulse.unanswered > 0 && !hasOpenPromiseOrConflict) return true
        return false
    }

    /** The first moment at or after [t] outside the quiet window [from]–[to] (minutes of the day) in [zone]. */
    fun outsideQuiet(t: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault(), from: Int = DEFAULT_QUIET_FROM, to: Int = DEFAULT_QUIET_TO): Long {
        val c = java.util.Calendar.getInstance(zone).apply { timeInMillis = t }
        val minute = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        if (!quietAt(minute, from, to)) return t
        // The window ends today at [to], or tomorrow when it crossed midnight and it is still before midnight.
        if (from > to && minute >= from) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
        c.set(java.util.Calendar.HOUR_OF_DAY, to / 60); c.set(java.util.Calendar.MINUTE, to % 60)
        c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    /**
     * Minutes until the next look: at the moment the earliest character may write ([readyIn], at least
     * 15 min, at most 3 h so a new chat is noticed), or 40–110 min when nobody's moment is known. Irregular
     * on purpose, so nothing arrives on a fixed beat.
     */
    fun nextDelayMinutes(readyIn: Long? = null, random: kotlin.random.Random = kotlin.random.Random.Default): Long =
        if (readyIn == null) 40L + random.nextLong(71)
        else (readyIn / MINUTE).coerceIn(15L, 180L) + random.nextLong(16)
}
