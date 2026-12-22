package dev.flak.ai.domain.character.state

import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.min
import kotlin.math.pow

/**
 * Refactor stage 3 step 3 (RFC_REFACTOR_2026-12-11 § 5.1, numbers approved by the owner 2026-12-11): the character's State Engine.
 * Her state is computed by code from real time; a model only reports what the latest message does ([Signals]). The prompt gets
 * [CharacterStateEngine.facts], never orders. The invariants INV-S01..S12 (spec/StateEngineInvariantsTest) hold for this engine;
 * spec/StateEngineSpec keeps the reference model it was written from, and the two must agree step for step.
 */
enum class Phase { NONE, FLIRT, WARMUP, INTIMATE, PLATEAU, PEAK, AFTERGLOW, REFRACTORY }

enum class Activity { AWAKE, FALLING_ASLEEP, ASLEEP, WAKING }

/** What the latest user message does, as a classifier reads it (0..3 scales). Never the state itself. */
data class Signals(
    val initiative: Int = 0,
    val tenderness: Int = 0,
    val conflict: Int = 0,
    val repair: Boolean = false,
    val goingToSleep: Boolean = false,
    val topicShift: Boolean = false,
    val climaxCue: Boolean = false,
    /** The user broke or cancelled what was promised or arranged with her (not coming, a date called off, a call that never came). */
    val letdown: Boolean = false,
    val stop: Boolean = false,
) {
    val stimulates get() = initiative > 0 || tenderness > 0 || climaxCue
}

data class EngineState(
    val now: Long,
    val arousal: Double = 0.0,
    val phase: Phase = Phase.NONE,
    val phaseSince: Long = now,
    val flirtSince: Long = 0L,
    val intimateSince: Long = 0L,
    val intimateTurns: Int = 0,
    val initiativeTurns: Int = 0,
    val lastStimulusAt: Long = 0L,
    val topicShifts: Int = 0,
    val hurt: Double = 0.0,
    val hurtSince: Long = 0L,
    /** The hurt is about a broken promise, not a quarrel. */
    val letdown: Boolean = false,
    val irritation: Double = 0.0,
    val sleepPressure: Double = 0.3,
    val activity: Activity = Activity.AWAKE,
    val activitySince: Long = now,
    val recoveringUntil: Long = 0L,
)

data class EngineConfig(
    val zone: ZoneId = ZoneId.of("Europe/Kyiv"),
    val nightStart: LocalTime = LocalTime.of(23, 0),
    val nightEnd: LocalTime = LocalTime.of(7, 30),
    /** «Добраніч» fits from here to [nightEnd], or when someone is going to sleep. */
    val eveningStart: LocalTime = LocalTime.of(21, 0),
    val arousalHalfLifeMin: Double = 15.0,
    /** A gap this short between stimulating messages is one continuous scene: no decay over it. */
    val sceneGapMin: Double = 5.0,
    val maxRisePerTurn: Double = 0.15,
    val maxRisePerMinute: Double = 0.03,
    val intimateMinTurns: Int = 3,
    val intimateMinMinutesFromFlirt: Double = 3.0,
    val peakMinMinutes: Double = 15.0,
    val peakMinTurns: Int = 8,
    val afterglowMin: Double = 10.0,
    val refractoryMin: Double = 45.0,
    /** An elevated phase with no stimulus this long ends. */
    val maxUnstimulatedMin: Double = 30.0,
    val irritationHalfLifeH: Double = 2.0,
    val hurtMaxDays: Double = 4.0,
    val fallAsleepMin: Double = 10.0,
    val sleepMinHours: Double = 5.0,
    val wakingMin: Double = 15.0,
    val napPressure: Double = 0.85,
    /** Left alone at night, she falls asleep this long after the last message. */
    val selfSleepAfterMin: Double = 60.0,
)

interface CharacterStateEngine {
    val config: EngineConfig
    fun start(now: Long): EngineState
    /** Real time passes with no message. */
    fun advance(state: EngineState, now: Long): EngineState
    /** A user message with these [signals] arrives at [now]. */
    fun step(state: EngineState, signals: Signals, now: Long): EngineState
    fun mayWishGoodNight(state: EngineState, signals: Signals): Boolean
    /** The facts the prompt gets about her state, in [language] («Ukrainian», «English»). */
    /** [phase] false leaves out what is between them (the intimacy's clock, read from the lines, says it instead); a hurt stays. */
    fun facts(state: EngineState, language: String, masculine: Boolean = false, phase: Boolean = true): String
}

class StateEngine(override val config: EngineConfig = EngineConfig()) : CharacterStateEngine {
    private val elevated = setOf(Phase.FLIRT, Phase.WARMUP, Phase.INTIMATE, Phase.PLATEAU)

    private fun minutes(from: Long, to: Long) = (to - from).coerceAtLeast(0L) / 60_000.0
    private fun local(at: Long) = Instant.ofEpochMilli(at).atZone(config.zone).toLocalTime()
    private fun between(t: LocalTime, from: LocalTime, to: LocalTime) = if (from <= to) t >= from && t < to else t >= from || t < to
    fun inNight(at: Long) = between(local(at), config.nightStart, config.nightEnd)

    /**
     * A first state has her day behind it (2026-12-16 eval: a fresh state at 23:40 was as rested as at noon): the pressure to sleep
     * grows from her waking at [EngineConfig.nightEnd] as it does awake (~16 h to full); inside the night window she is worn out.
     */
    override fun start(now: Long): EngineState {
        val t = local(now)
        val awake = ((t.toSecondOfDay() - config.nightEnd.toSecondOfDay()) / 60.0).let { if (it < 0) it + 24 * 60 else it }
        val pressure = if (inNight(now)) 0.9 else (awake / 960.0).coerceIn(0.0, 1.0)
        return EngineState(now = now, sleepPressure = pressure)
    }

    override fun advance(state: EngineState, now: Long): EngineState {
        if (now <= state.now) return state
        val dt = minutes(state.now, now)
        var s = state.copy(now = now)
        // Arousal fades with no stimulus; a short gap inside a scene is no pause.
        if (dt > config.sceneGapMin) s = s.copy(arousal = s.arousal * 0.5.pow(dt / config.arousalHalfLifeMin))
        s = s.copy(irritation = s.irritation * 0.5.pow(dt / 60.0 / config.irritationHalfLifeH))
        if (s.hurt > 0 && (minutes(s.hurtSince, now) > config.hurtMaxDays * 24 * 60 || s.recoveringUntil in 1..now))
            s = s.copy(hurt = 0.0, letdown = false, recoveringUntil = 0L)
        s = live(state, now).let { lived -> s.copy(sleepPressure = lived.sleepPressure, activity = lived.activity, activitySince = lived.activitySince) }
        s = when (s.phase) {
            Phase.PEAK, Phase.AFTERGLOW, Phase.REFRACTORY -> {
                // Anchor each deadline to the original event, even when nobody opened the chat.
                val restAt = if (s.phase == Phase.REFRACTORY) s.phaseSince
                    else s.phaseSince + (config.afterglowMin * 60_000).toLong()
                val doneAt = restAt + (config.refractoryMin * 60_000).toLong()
                when {
                    now >= doneAt -> end(s, doneAt).copy(arousal = 0.0)
                    now >= restAt -> s.copy(phase = Phase.REFRACTORY, phaseSince = restAt)
                    else -> s.copy(phase = Phase.AFTERGLOW)
                }
            }
            in elevated -> if (s.lastStimulusAt > 0 && minutes(s.lastStimulusAt, now) >= config.maxUnstimulatedMin) end(s, now) else s
            else -> s
        }
        return s
    }

    /**
     * Her day from [start]'s time to [now], piece by piece: awake the pressure to sleep grows (~16 h to full), asleep it falls (~8 h to
     * empty). Left alone at night she falls asleep by herself [EngineConfig.selfSleepAfterMin] after the last message (2026-12-17 eval:
     * a quarrel at 20:00 left her «awake 14 hours» at 10:20 the next day), and wakes [EngineConfig.sleepMinHours] later once the night
     * is over.
     */
    private fun live(start: EngineState, now: Long): EngineState {
        var s = start
        var t = start.now
        var pieces = 0
        while (t < now && pieces++ < 256) {
            val (next, after) = when (s.activity) {
                Activity.AWAKE -> firstAt(t + (config.selfSleepAfterMin * 60_000).toLong(), night = true).let { it to Activity.ASLEEP }
                Activity.FALLING_ASLEEP -> (s.activitySince + (config.fallAsleepMin * 60_000).toLong()) to Activity.ASLEEP
                Activity.ASLEEP -> firstAt(s.activitySince + (config.sleepMinHours * 3_600_000).toLong(), night = false) to Activity.AWAKE
                Activity.WAKING -> (s.activitySince + (config.wakingMin * 60_000).toLong()) to Activity.AWAKE
            }
            val end = next.coerceIn(t, now)
            val d = minutes(t, end)
            s = s.copy(sleepPressure = if (s.activity == Activity.ASLEEP) (s.sleepPressure - d / 480.0).coerceAtLeast(0.0)
                else (s.sleepPressure + d / 960.0).coerceAtMost(1.0))
            t = end
            if (next <= now) s = s.copy(activity = after, activitySince = maxOf(next, start.now))
        }
        return s
    }

    /** The first moment from [from] on that is inside her night window ([night]) or outside it. */
    private fun firstAt(from: Long, night: Boolean): Long {
        if (inNight(from) == night) return from
        val at = Instant.ofEpochMilli(from).atZone(config.zone)
        var next = at.with(if (night) config.nightStart else config.nightEnd)
        if (!next.isAfter(at)) next = next.plusDays(1)
        return next.toInstant().toEpochMilli()
    }

    private fun end(s: EngineState, now: Long) =
        s.copy(phase = Phase.NONE, phaseSince = now, flirtSince = 0L, intimateSince = 0L, intimateTurns = 0, initiativeTurns = 0, topicShifts = 0)

    private fun stepDown(s: EngineState, now: Long): EngineState = when (s.phase) {
        Phase.PLATEAU -> s.copy(phase = Phase.INTIMATE, phaseSince = now, arousal = s.arousal * 0.5)
        Phase.INTIMATE -> s.copy(phase = Phase.WARMUP, phaseSince = now, arousal = s.arousal * 0.5)
        Phase.WARMUP, Phase.FLIRT -> end(s, now).copy(arousal = s.arousal * 0.5)
        else -> s
    }

    override fun step(state: EngineState, signals: Signals, now: Long): EngineState {
        val dt = minutes(state.now, now)
        var s = advance(state, now)
        // A message while she sleeps wakes her (owner decision 2a): she answers, sleepy.
        if (s.activity == Activity.ASLEEP) s = s.copy(activity = Activity.WAKING, activitySince = now)
        if (signals.goingToSleep && s.activity == Activity.AWAKE && (inNight(now) || s.sleepPressure > config.napPressure))
            s = s.copy(activity = Activity.FALLING_ASLEEP, activitySince = now)
        if (signals.repair && s.recoveringUntil == 0L) {
            // An apology can soften an episode without erasing it. Repeating it cannot reset the deadline.
            val recovery = (s.hurt * 6 * 3_600_000L).toLong()
            s = s.copy(hurt = s.hurt * 0.5, irritation = s.irritation * 0.5,
                recoveringUntil = if (recovery > 0) now + recovery else 0L)
        }
        // The owner, 2026-12-18 («не вистачає моментів коли вона як дівчина може образитися що я не приїхав»): a promise he broke —
        // not coming, a cancelled date, a call that never came — hurts her a little; an apology with it leaves her only disappointed.
        if (signals.letdown) s = s.copy(hurt = maxOf(s.hurt, if (signals.repair) 0.2 else 0.4), hurtSince = now, letdown = true, recoveringUntil = 0L,
            irritation = (s.irritation + 0.2).coerceAtMost(1.0))
        if (signals.conflict >= 2) s = s.copy(hurt = maxOf(s.hurt, signals.conflict / 3.0), hurtSince = now, letdown = false, recoveringUntil = 0L)
        if (signals.conflict > 0) s = s.copy(irritation = (s.irritation + signals.conflict * 0.2).coerceAtMost(1.0), arousal = s.arousal * 0.5)
        if (signals.stop) return end(s, now).copy(arousal = 0.0, lastStimulusAt = 0L)
        if (signals.topicShift && !signals.stimulates) {
            s = s.copy(topicShifts = s.topicShifts + 1)
            if (s.topicShifts >= 2) s = stepDown(s, now).copy(topicShifts = 0)
        } else if (signals.stimulates) s = s.copy(topicShifts = 0)
        if (signals.stimulates && (s.phase != Phase.NONE || signals.initiative > 0)) {
            // Tenderness warms only a flirt or intimacy already going on: «Привіт» read as warm raised arousal at NONE (eval 2026-12-17).
            val wanted = signals.initiative * 0.05 + (if (s.phase == Phase.NONE) 0.0 else signals.tenderness * 0.01) + (if (signals.climaxCue) 0.05 else 0.0)
            var cap = min(config.maxRisePerTurn, config.maxRisePerMinute * dt)
            if (s.phase == Phase.REFRACTORY || s.phase == Phase.AFTERGLOW) cap /= 2
            s = s.copy(arousal = (s.arousal + min(wanted, cap)).coerceIn(0.0, 1.0), lastStimulusAt = now,
                initiativeTurns = s.initiativeTurns + if (signals.initiative > 0) 1 else 0)
        }
        if (s.phase == Phase.INTIMATE || s.phase == Phase.PLATEAU) s = s.copy(intimateTurns = s.intimateTurns + 1)
        s = when (s.phase) {
            Phase.NONE -> if (signals.initiative >= 1) s.copy(phase = Phase.FLIRT, phaseSince = now, flirtSince = now) else s
            Phase.FLIRT -> if (s.arousal >= 0.25) s.copy(phase = Phase.WARMUP, phaseSince = now) else s
            Phase.WARMUP -> if (s.initiativeTurns >= config.intimateMinTurns && minutes(s.flirtSince, now) >= config.intimateMinMinutesFromFlirt && s.arousal >= 0.45)
                s.copy(phase = Phase.INTIMATE, phaseSince = now, intimateSince = now, intimateTurns = 0) else s
            Phase.INTIMATE -> if (s.arousal >= 0.7) s.copy(phase = Phase.PLATEAU, phaseSince = now) else s
            Phase.PLATEAU -> if ((signals.climaxCue && s.arousal >= 0.8 || s.arousal >= 0.95) &&
                minutes(s.intimateSince, now) >= config.peakMinMinutes && s.intimateTurns >= config.peakMinTurns)
                s.copy(phase = Phase.PEAK, phaseSince = now) else s
            else -> s
        }
        return s
    }

    override fun mayWishGoodNight(state: EngineState, signals: Signals): Boolean =
        signals.goingToSleep || between(local(state.now), config.eveningStart, config.nightEnd)

    override fun facts(state: EngineState, language: String, masculine: Boolean, phase: Boolean): String {
        fun g(f: String, m: String) = if (masculine) m else f
        val time = local(state.now).let { "%02d:%02d".format(it.hour, it.minute) }
        val uk = language == "Ukrainian"
        // The owner's RFC 5.1 (2026-12-18 pass): the facts in her language and gender — Russian had the English ones.
        val ru = language == "Russian"
        fun t(ukText: String, ruText: String, en: String) = if (uk) ukText else if (ru) ruText else en
        val level = when {
            state.arousal < 0.15 -> t("немає", "нет", "none")
            state.arousal < 0.45 -> t("легке", "лёгкое", "slight")
            state.arousal < 0.75 -> t("помірне", "умеренное", "moderate")
            else -> t("сильне", "сильное", "strong")
        }
        val activity = when (state.activity) {
            Activity.AWAKE -> ""
            Activity.FALLING_ASLEEP -> t("Ти засинаєш.", "Ты засыпаешь.", "You are falling asleep.")
            Activity.ASLEEP -> t("Ти спиш.", "Ты спишь.", "You are asleep.")
            Activity.WAKING -> t("Тебе щойно розбудило повідомлення, ти ще ${g("сонна", "сонний")}.", "Тебя только что разбудило сообщение, ты ещё ${g("сонная", "сонный")}.",
                "A message has just woken you; you are still sleepy.")
        }
        val intimacyMin = if (state.intimateSince > 0) minutes(state.intimateSince, state.now).toInt() else 0
        val phaseLine = when (state.phase) {
            Phase.NONE -> t("Близькості між вами зараз немає.", "Близости между вами сейчас нет.", "There is no intimacy between you now.")
            Phase.FLIRT, Phase.WARMUP -> t(
                "Між вами легкий флірт; збудження $level, тіло лише розігрівається, до піку й оргазму ще дуже далеко.",
                "Между вами лёгкий флирт; возбуждение $level, тело только разогревается, до пика и оргазма ещё очень далеко.",
                "There is light flirting between you; arousal $level, your body is only warming up, still very far from peak or orgasm.",
            )
            Phase.INTIMATE -> t(
                "Близькість триває $intimacyMin хв; збудження $level, наростає поступово, до піку й оргазму ще далеко — розрядка зараз фізично неможлива.",
                "Близость длится $intimacyMin мин; возбуждение $level, нарастает постепенно, до пика и оргазма ещё далеко — разрядка сейчас физически невозможна.",
                "Intimacy has gone on $intimacyMin min; arousal $level, rising gradually, still far from peak or orgasm — climax is not physically possible yet.",
            )
            Phase.PLATEAU -> t(
                "Близькість триває $intimacyMin хв; збудження $level, хвиля тримається високо, але сам пік і оргазм ще не настали.",
                "Близость длится $intimacyMin мин; возбуждение $level, волна держится высоко, но сам пик и оргазм ещё не наступили.",
                "Intimacy has gone on $intimacyMin min; arousal $level, tension stays high, but peak and orgasm have not arrived yet.",
            )
            Phase.PEAK -> t(
                "Ти на піку — тіло дозріло до оргазму.",
                "Ты на пике — тело созрело до оргазма.",
                "You are at your peak — your body is ready to climax.",
            )
            Phase.AFTERGLOW -> t(
                "Близькість щойно скінчилась, ти ${g("розслаблена", "розслаблений")}. Новий оргазм одразу неможливий.",
                "Близость только что закончилась, ты ${g("расслаблена", "расслаблен")}. Новый оргазм сразу невозможен.",
                "The intimacy has just ended; you are relaxed and cannot climax again right away.",
            )
            Phase.REFRACTORY -> t(
                "Після близькості минуло трохи часу; тілу ще треба відпочити, до нового піку ще далеко.",
                "После близости прошло немного времени; телу ещё нужно отдохнуть, до нового пика ещё далеко.",
                "A little time has passed since the intimacy; your body still needs rest and is far from another peak.",
            )
        }
        val hurt = when {
            state.hurt <= 0 -> ""
            state.recoveringUntil > state.now -> when (language) {
                "Ukrainian" -> " Після вибачення тобі легше, хоча осад ще є."
                "Russian" -> " После извинения тебе легче, хотя осадок ещё есть."
                else -> " The apology helped, though some hurt remains."
            }
            state.letdown -> t(" Ти ще ${g("ображена", "ображений")}: домовленість між вами зірвалась.", " Ты ещё ${g("обижена", "обижен")}: ваша договорённость сорвалась.",
                " You are still hurt: what the two of you arranged fell through.")
            else -> t(" Ти ще ${g("ображена", "ображений")} через недавню сварку.", " Ты ещё ${g("обижена", "обижен")} из-за недавней ссоры.", " You are still hurt by a recent quarrel.")
        }
        val tired = if (state.activity == Activity.AWAKE && state.sleepPressure >= 0.75) t("Ти вже ${g("втомлена", "втомлений")} за день.", "Ты уже ${g("устала", "устал")} за день.", "You are tired after the day.") else ""
        return listOf(t("Зараз $time.", "Сейчас $time.", "It is $time."), activity, tired, ((if (phase) phaseLine else "") + hurt).trim()).filter { it.isNotBlank() }.joinToString(" ")
    }
}

/** The state as stored beside the chat: one JSON object; anything unreadable, or from the future, starts afresh at [now]. */
object EngineStateCodec {
    fun encode(s: EngineState): String = JSONObject()
        .put("v", 2).put("recoveringUntil", s.recoveringUntil).put("now", s.now).put("arousal", s.arousal).put("phase", s.phase.name).put("phaseSince", s.phaseSince)
        .put("flirtSince", s.flirtSince).put("intimateSince", s.intimateSince).put("intimateTurns", s.intimateTurns)
        .put("initiativeTurns", s.initiativeTurns).put("lastStimulusAt", s.lastStimulusAt).put("topicShifts", s.topicShifts)
        .put("hurt", s.hurt).put("hurtSince", s.hurtSince).put("letdown", s.letdown).put("irritation", s.irritation).put("sleepPressure", s.sleepPressure)
        .put("activity", s.activity.name).put("activitySince", s.activitySince)
        .toString()

    fun decode(json: String?, now: Long): EngineState = runCatching {
        val o = JSONObject(json.orEmpty())
        val at = o.getLong("now")
        require(at in 1..now) { "a state from the future" }
        fun unit(key: String, default: Double) = o.optDouble(key, default).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: default
        EngineState(
            now = at,
            arousal = unit("arousal", 0.0),
            phase = runCatching { Phase.valueOf(o.getString("phase")) }.getOrDefault(Phase.NONE),
            phaseSince = o.optLong("phaseSince", at),
            flirtSince = o.optLong("flirtSince", 0L),
            intimateSince = o.optLong("intimateSince", 0L),
            intimateTurns = o.optInt("intimateTurns", 0).coerceAtLeast(0),
            initiativeTurns = o.optInt("initiativeTurns", 0).coerceAtLeast(0),
            lastStimulusAt = o.optLong("lastStimulusAt", 0L),
            topicShifts = o.optInt("topicShifts", 0).coerceAtLeast(0),
            hurt = unit("hurt", 0.0),
            hurtSince = o.optLong("hurtSince", 0L),
            letdown = o.optBoolean("letdown", false),
            irritation = unit("irritation", 0.0),
            sleepPressure = unit("sleepPressure", 0.3),
            activity = runCatching { Activity.valueOf(o.getString("activity")) }.getOrDefault(Activity.AWAKE),
            activitySince = o.optLong("activitySince", at),
            recoveringUntil = o.optLong("recoveringUntil", 0L),
        )
    }.getOrElse { EngineState(now = now) }
}
