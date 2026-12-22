package dev.flak.ai.domain.character

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * CHR-38 (the user, 2026-11-21: «персонаж часто плутає години … відчуття часу виправ в системі персонажів», «Так, додай графік»): her
 * work schedule as the user sets it in her profile, and the one owner of «is today her workday, and where is she in it now».
 *
 * Her request replayed at Saturday 07:47 told the model the date, the hour and her instructions' «2-days-on / 2-days-off schedule from
 * 9:00 to 19:00»; asked whether she works today, DeepSeek V4.1 Flash said «працюю» 5 times and «вихідний» 3 times in 8 — a rotation
 * with no first day cannot be computed, and a model does not count days reliably. FlaK computes it from the user's own setting and
 * says the fact beside the local time, each turn. It says a fact, never a rule of how she should behave.
 */
data class WorkSchedule(
    val kind: Kind = Kind.NONE,
    /** ISO days of the week, 1 (Monday) .. 7 (Sunday), for [Kind.WEEKLY]. */
    val days: Set<Int> = emptySet(),
    /** Days on and days off of a [Kind.ROTATION], counted from [start], her first workday. */
    val on: Int = 0,
    val off: Int = 0,
    val start: LocalDate? = null,
    /** Her hours; both or neither. A shift whose end is not after its start runs past midnight. */
    val from: LocalTime? = null,
    val to: LocalTime? = null,
) {
    enum class Kind { NONE, WEEKLY, ROTATION }

    val isSet: Boolean
        get() = when (kind) {
            Kind.NONE -> false
            Kind.WEEKLY -> days.any { it in 1..7 }
            Kind.ROTATION -> on > 0 && off >= 0 && start != null
        }

    private val hours: Pair<LocalTime, LocalTime>? get() = if (from != null && to != null && from != to) from to to else null
    private val overnight: Boolean get() = hours?.let { (f, t) -> !t.isAfter(f) } == true

    fun isWorkday(date: LocalDate): Boolean = when (kind) {
        Kind.NONE -> false
        Kind.WEEKLY -> date.dayOfWeek.value in days
        Kind.ROTATION -> dayOfCycle(date)?.let { it < on } == true
    }

    /** End is exclusive. After midnight the shift belongs to the previous workday. */
    fun workingAt(now: ZonedDateTime): Boolean = shiftStart(now) != null

    internal fun shiftStart(now: ZonedDateTime): ZonedDateTime? {
        val (begin, end) = hours ?: return null
        val day = now.toLocalDate()
        val time = now.toLocalTime()
        val started = when {
            overnight && time < end -> day.minusDays(1)
            time >= begin && (overnight || time < end) -> day
            else -> return null
        }
        return started.takeIf(::isWorkday)?.atTime(begin)?.atZone(now.zone)
    }

    /** The 0-based day of a rotation's cycle; before [start] the cycle runs backwards. */
    private fun dayOfCycle(date: LocalDate): Int? {
        val first = start ?: return null
        val cycle = on + off
        if (on <= 0 || cycle <= 0) return null
        return Math.floorMod(ChronoUnit.DAYS.between(first, date), cycle.toLong()).toInt()
    }

    private fun nextWorkday(after: LocalDate): LocalDate? = (1..400L).asSequence().map { after.plusDays(it) }.firstOrNull { isWorkday(it) }

    /** The line her per-turn state carries, or null when no schedule is set. [now] is the device's local time. */
    fun describe(name: String, now: ZonedDateTime): String? {
        if (!isSet) return null
        val today = now.toLocalDate()
        val clock = now.toLocalTime().format(HM)
        val b = StringBuilder("Work schedule (set by the user): ").append(summary()).append(". ")
        b.append("Today, ").append(day(today)).append(", is ")
        val yesterday = today.minusDays(1)
        val stillYesterdays = overnight && isWorkday(yesterday) && now.toLocalTime().isBefore(hours!!.second)
        if (isWorkday(today)) {
            b.append("a workday for ").append(name)
            if (kind == Kind.ROTATION && on > 1) b.append(" (day ").append(dayOfCycle(today)!! + 1).append(" of ").append(on).append(")")
            val (f, t) = hours ?: return b.append('.').toString()
            val time = now.toLocalTime()
            b.append("; it is ").append(clock).append(", ")
            when {
                stillYesterdays -> b.append("during the shift (").append(range(f, t)).append("), which began on ")
                    .append(yesterday.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH))
                overnight && !time.isBefore(f) -> b.append("during the shift (").append(range(f, t)).append(")")
                overnight -> b.append("before the shift, which starts at ").append(f.format(HM))
                time.isBefore(f) -> b.append("before the shift, which starts at ").append(f.format(HM))
                time.isBefore(t) -> b.append("during the shift (").append(range(f, t)).append(")")
                else -> b.append("after the shift, which ended at ").append(t.format(HM))
            }
            return b.append('.').toString()
        }
        b.append("a day off for ").append(name)
        if (stillYesterdays) {
            val (f, t) = hours!!
            b.append("; it is ").append(clock).append(", during the shift (").append(range(f, t)).append("), which began on ")
                .append(yesterday.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH))
        }
        nextWorkday(today)?.let { b.append("; the next workday is ").append(day(it)) }
        return b.append('.').toString()
    }

    private fun summary(): String {
        val time = hours?.let { (f, t) -> ", " + range(f, t) }.orEmpty()
        return when (kind) {
            Kind.WEEKLY -> days.filter { it in 1..7 }.sorted().joinToString(", ") { DayOfWeek.of(it).getDisplayName(TextStyle.FULL, Locale.ENGLISH) } + time
            Kind.ROTATION -> "$on ${if (on == 1) "day" else "days"} on, $off ${if (off == 1) "day" else "days"} off, counted from " +
                start!!.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)) + time
            Kind.NONE -> ""
        }
    }

    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).apply {
        if (kind == Kind.WEEKLY) put("days", JSONArray(days.sorted()))
        if (kind == Kind.ROTATION) { put("on", on); put("off", off); start?.let { put("start", it.toString()) } }
        hours?.let { (f, t) -> put("from", f.format(HM)); put("to", t.format(HM)) }
    }

    companion object {
        private val HM = DateTimeFormatter.ofPattern("HH:mm")
        private fun day(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH))
        private fun range(f: LocalTime, t: LocalTime) = f.format(HM) + "–" + t.format(HM)

        /** A broken or partial value is no schedule: it never breaks the profile around it. */
        fun parse(o: JSONObject?): WorkSchedule {
            if (o == null) return WorkSchedule()
            val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrDefault(Kind.NONE)
            fun time(key: String) = o.optString(key).takeIf { it.isNotBlank() }?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
            val days = o.optJSONArray("days")?.let { a -> (0 until a.length()).mapNotNull { a.optInt(it, 0).takeIf { d -> d in 1..7 } }.toSet() }.orEmpty()
            val parsed = WorkSchedule(
                kind = kind,
                days = if (kind == Kind.WEEKLY) days else emptySet(),
                on = if (kind == Kind.ROTATION) o.optInt("on", 0) else 0,
                off = if (kind == Kind.ROTATION) o.optInt("off", 0) else 0,
                start = if (kind == Kind.ROTATION) o.optString("start").takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() } else null,
                from = time("from"),
                to = time("to"),
            )
            return if (parsed.isSet) parsed else WorkSchedule()
        }
    }
}
