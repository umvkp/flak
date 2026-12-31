package dev.flak.ai.domain.character.state

import org.json.JSONObject

/**
 * Refactor stage 3 step 4 (RFC § 5.1): the State Engine in a chat turn, behind [StateExperiment]. The service call that already reads
 * her words' moment and the intimacy's start ([dev.flak.ai.domain.character.AdultMoment]) also reports what the user's newest line does
 * ([Signals]); code steps her stored state by real time and the prompt gets [CharacterStateEngine.facts] in place of the intimacy clock.
 */
object StateExperiment {
    /**
     * On in the app since the owner's choice of 2026-12-17 (behaviour eval 49973655397: better where time matters — an unrepaired
     * quarrel the next morning 3.0→4.0, woken at 02:40 4.3→5.0, tired at 22:50 4.7→5.0; +0.35 s a reply). The behaviour eval's arm
     * «off» (EVAL_STATE_ARMS) still runs the path before it, for comparison.
     */
    @Volatile var on: Boolean = true
}

object StateTurn {
    /** Where her reply keeps the state after it (inside `contextSubstagesMs`, like the intimacy's start). */
    const val META_KEY = "stateEngine"

    /** Her day in the phone's time zone as it is now, read on every use (a zone fixed once said the wrong hour after a change of zone). */
    val engine: CharacterStateEngine get() = StateEngine(EngineConfig(zone = java.time.ZoneId.systemDefault()))

    /** The request added to the service prompt: one more line of the answer. */
    const val PROMPT = "Then, on one more line, report what the user's newest line does, as SIGNALS: initiative=<0-3> tenderness=<0-3> " +
        "conflict=<0-3> repair=<yes|no> sleep=<yes|no> topic_shift=<yes|no> climax=<yes|no> letdown=<yes|no> stop=<yes|no> — stop: either person declines, withdraws or asks to end physical contact now (including a change of mind); this overrides any earlier cues. initiative: how strongly the user starts or " +
        "pushes sexual intimacy (0 none); tenderness: warmth and affection (0 none); conflict: a real quarrel, cruel insult or deliberate hurt (0 none — playful teasing, cheeky intimate wishes between partners, or factual feedback about a generated photo are 0, never conflict; 3 a cruel " +
        "insult); repair: an apology or making up after a quarrel; sleep: someone says they are going to sleep or says good night; " +
        "topic_shift: the user turns to an unrelated everyday topic; climax: the user says the sexual act is reaching its climax; " +
        "letdown: the user cancels, puts off or breaks what they promised or arranged with the character (coming over, a date, a call), or the lines " +
        "before a pause show the user promised to come, call or write by a time that has passed and the newest line shows they did not."

    // Only direct commands. A quote, a negated command or a story needs the semantic reading.
    private val withdrawal = Regex(
        """(?iu)^\s*(?:(?:будь ласка|пожалуйста|please)[, ]+)?(?:стоп|зупинись|зупинися|припини|не продовжуй|не чіпай мене|остановись|прекрати|не продолжай|не трогай меня|stop|stop now|don['’]t touch me|i changed my mind)(?:[.!?,…]|$)"""
    )
    fun explicitStop(text: String) = withdrawal.containsMatchIn(text.trim())

    private val LINE = Regex("(?i)SIGNALS\\s*:(.*)")
    private val PAIR = Regex("(?i)([a-z_]+)\\s*=\\s*([a-z0-9]+)")

    /** The signals of an answer; null when it has no readable SIGNALS line (the turn then only lets time pass). */
    fun parse(answer: String?): Signals? {
        val line = LINE.find(answer.orEmpty())?.groupValues?.get(1) ?: return null
        val values = PAIR.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2].lowercase() }
        if (values.isEmpty()) return null
        fun scale(key: String) = values[key]?.toIntOrNull()?.coerceIn(0, 3) ?: 0
        fun yes(key: String) = values[key] == "yes" || values[key] == "true"
        return Signals(
            initiative = scale("initiative"), tenderness = scale("tenderness"), conflict = scale("conflict"),
            repair = yes("repair"), goingToSleep = yes("sleep"), topicShift = yes("topic_shift"), climaxCue = yes("climax"), letdown = yes("letdown"), stop = yes("stop"),
        )
    }

    /**
     * Whether this turn is worth the service call for her state: her stored state is still moving (a flirt or intimacy, a hurt or
     * irritation, sleep), or the latest lines speak of a quarrel, an apology, sleep or desire. Words only decide whether to ask, never
     * what the signals are (AGENTS); an everyday line only lets time pass, so an ordinary turn stays one paid request.
     */
    fun worthAsking(lines: List<String>, previous: String?, now: Long): Boolean {
        if (previous != null) {
            val s = engine.advance(EngineStateCodec.decode(previous, now), now)
            if (s.phase != Phase.NONE || s.hurt > 0 || s.irritation > 0.1 || s.activity != Activity.AWAKE) return true
        }
        return lines.takeLast(2).any { STATE_CUE.containsMatchIn(it) }
    }

    /** Extra analysis applies only to state. Explicit language settings and ongoing interaction checks stay in force. */
    fun needsReading(mode: String, lines: List<String>, previous: String?, now: Long, promiseBeforePause: Boolean): Boolean =
        when (mode) {
            "detailed" -> true
            "economy" -> promiseBeforePause || lines.takeLast(2).any { STATE_CUE.containsMatchIn(it) } ||
                (previous != null && engine.advance(EngineStateCodec.decode(previous, now), now).phase != Phase.NONE)
            else -> promiseBeforePause || worthAsking(lines, previous, now)
        }

    private val STATE_CUE = Regex(
        "(?iu)(?<![\\p{L}])(" +
            "спат\\p{L}*|сплю|спиш|засина\\p{L}*|(на)?добраніч|спокійної\\s+ночі|солодких\\s+снів|спокойной\\s+ночи|сладких\\s+снов|" +
            "вибач\\p{L}*|пробач\\p{L}*|прости|извини\\p{L}*|мир|помирим\\p{L}*|" +
            "сварк\\p{L}*|ссор\\p{L}*|образ\\p{L}*|обид\\p{L}*|ненавид\\p{L}*|бісиш|бесишь|набридл\\p{L}*|задовбал\\p{L}*|достал\\p{L}*|" +
            "відчепи\\p{L}*|отстань|неможливо|невозможно|не\\s+слухаєш|не\\s+слушаешь|дурн\\p{L}*|дура|дурак|ідіот\\p{L}*|идиот\\p{L}*|" +
            "не\\s+(приїду|приїжджу|прийду|зможу|вийде|встигну|встиг|получится|приеду|приду|смогу|успею|успел)|забу(в|ла|ли)|забыл\\p{L}*|" +
            "передума\\p{L}*|скасу\\p{L}*|відмін(ив|ила|или|яю|яємо)|перенес\\p{L}*|отмен\\p{L}*|" +
            "сумую|скучаю|хочу\\s+тебе|хочу\\s+тебя|цілу\\p{L}*|целу\\p{L}*|обійм\\p{L}*|обним\\p{L}*|" +
            "гол(а|е|ий|у|ою|ої|ій|им|еньк\\p{L}*)|оголен\\p{L}*|роздяг\\p{L}*|разде\\p{L}*|секс\\p{L}*|сексуальн\\p{L}*|" +
            "naked|nude|sexy|undress\\p{L}*|"+
            "can'?t\\s+(come|make\\s+it)|won'?t\\s+(come|make\\s+it)|cancel\\p{L}*|forgot|" +
            "sleep\\p{L}*|good\\s*night|sorry|forgive|hate|annoying|leave\\s+me|miss\\s+you|want\\s+you|kiss\\p{L}*|hug\\p{L}*" +
            ")(?![\\p{L}])|[\\x{1F60F}\\x{1F618}\\x{1F608}\\x{1F525}\\x{1F48B}\\x{1F975}]"
    )

    /**
     * The user promised to come, call, write or meet (the owner, 2026-12-18: «образитися що я не приїхав»). Read only in his lines
     * before a pause, to decide whether the first line after it gets them with their times; whether he kept it is the model's call.
     */
    private val PROMISE = Regex(
        "(?iu)(?<![\\p{L}])(" +
            "приїду|приїжджу|приїдемо|прийду|заїду|зайду|буду\\s+(о|в|за|через|ввечері|вечором|завтра|скоро)|подзвоню|наберу|напишу|" +
            "приеду|приду|заеду|зайду|буду\\s+(в|через|вечером|завтра|скоро)|позвоню|наберу|напишу|" +
            "i'?ll\\s+(come|be\\s+there|call|text|pick\\s+you)|see\\s+you\\s+(at|tonight|tomorrow)" +
            ")(?![\\p{L}])"
    )

    fun promises(userLine: String): Boolean = PROMISE.containsMatchIn(userLine)

    /** The state her latest reply recorded, if any. */
    fun recorded(meta: String): String? =
        runCatching { JSONObject(meta.ifBlank { "{}" }).optJSONObject("contextSubstagesMs")?.optString(META_KEY) }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Read-only projection for a photo or an unsolicited message. Reading it must never wake the character. */
    fun project(previous: String?, now: Long, schedule: dev.flak.ai.domain.character.WorkSchedule): EngineState? {
        if (!StateExperiment.on || previous == null) return null
        val e = engine
        val before = EngineStateCodec.decode(previous, now)
        return e.advance(before, now).onDuty(schedule, e.config.zone, before)
    }

    private fun EngineState.onDuty(schedule: dev.flak.ai.domain.character.WorkSchedule?, zone: java.time.ZoneId, before: EngineState): EngineState {
        val start = schedule?.shiftStart(java.time.Instant.ofEpochMilli(now).atZone(zone))?.toInstant()?.toEpochMilli() ?: return this
        // No sleep credit while working. Count only time since the last recorded turn within this shift.
        val worked = (now - maxOf(start, before.now)).coerceAtLeast(0L)
        val pressure = (if (before.now >= start) before.sleepPressure else 0.0) + worked / 57_600_000.0
        return copy(activity = Activity.AWAKE, activitySince = if (activity == Activity.AWAKE) activitySince else start,
            sleepPressure = maxOf(sleepPressure, pressure.coerceAtMost(1.0)))
    }

    /**
     * The state after the user's newest line at [now]: [previous] (stored JSON) stepped by [signals]. With none stored, she starts at
     * the chat's message before this one ([lastAt]) and lives the time since — at 03:05 after a «good night» at 00:26 she is asleep,
     * not a fresh state at 03:05 (eval 2026-12-17, E11).
     */
    fun step(previous: String?, signals: Signals?, now: Long, lastAt: Long? = null,
             schedule: dev.flak.ai.domain.character.WorkSchedule? = null, conflictStyle: String = ""): EngineState {
        val e = engine
        val before = when {
            previous != null -> EngineStateCodec.decode(previous, now)
            lastAt != null && lastAt in 1 until now -> e.start(lastAt)
            else -> e.start(now)
        }
        // A message arrives either way: unread ([signals] null) it moves nothing, yet it still wakes her if she sleeps.
        val next = e.step(before, signals ?: Signals(), now).onDuty(schedule, e.config.zone, before)
        if (before.recoveringUntil == next.recoveringUntil || next.recoveringUntil <= now) return next
        val factor = when (conflictStyle) {
            "quick_repair" -> 0.5
            "withdraw" -> 1.5
            else -> 1.0
        }
        return next.copy(recoveringUntil = now + ((next.recoveringUntil - now) * factor).toLong())
    }

    /** Use a saved tendency only in the situation it describes. Silence and disagreement remain possible. */
    fun voice(state: EngineState, conflictStyle: String, humorStyle: String): String {
        if (state.hurt > 0 || state.irritation > 0.5) return when (conflictStyle) {
            "direct" -> "You tend to name the specific thing that bothered you plainly."
            "withdraw" -> "You tend to need space before talking things through. A brief reply can be enough."
            "sarcastic" -> "A dry aside sometimes slips out when hurt, without belittling anyone."
            "quick_repair" -> "You tend to seek common ground early while keeping your own position."
            else -> ""
        }
        if (state.activity != Activity.AWAKE) return ""
        return when (humorStyle) {
            "dry" -> "When amused, your humor is understated and deadpan."
            "warm" -> "When amused, you share the joke with the other person."
            "teasing" -> "Playful teasing, cheeky banter and warm humor come naturally to you when the mood is good."
            "earnest" -> "You tend to say what you mean without a punchline."
            else -> "Keep a light, engaging playful spark when the moment is warm."
        }
    }
}
