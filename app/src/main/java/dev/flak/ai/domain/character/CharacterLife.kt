package dev.flak.ai.domain.character

import java.time.LocalDate
import java.time.ZonedDateTime
import org.json.JSONObject

/** Optional saved background. A calendar entry is an intention, never evidence that anyone attended. */
data class CharacterLife(
    val routines: String = "",
    val people: String = "",
    val plans: String = "",
    val places: String = "",
    val wardrobe: String = "",
) {
    fun json() = JSONObject().apply {
        if (routines.isNotBlank()) put("routines", routines)
        if (people.isNotBlank()) put("people", people)
        if (plans.isNotBlank()) put("plans", plans)
        if (places.isNotBlank()) put("places", places)
        if (wardrobe.isNotBlank()) put("wardrobe", wardrobe)
    }

    fun visuals(): String = buildList {
        if (places.isNotBlank()) add("Familiar places: ${places.take(600)}")
        if (wardrobe.isNotBlank()) add("Usual wardrobe: ${wardrobe.take(600)}")
    }.joinToString("\n")

    private fun dated(line: String): Pair<LocalDate, String>? {
        val words = line.trim().split(Regex("\\s+"), limit = 2)
        if (words.size < 2) return null
        val date = runCatching { LocalDate.parse(words[0]) }.getOrNull() ?: return null
        return date to words[1].take(180)
    }

    fun invalidPlans() = plans.lineSequence().filter { it.isNotBlank() }.any { dated(it) == null }

    /** Local wall-clock appointments. A dated exception outranks work, then ordinary routines.
     * Times describe availability, never proof that a plan happened. Plain text stays valid. */
    internal fun day(now: ZonedDateTime, schedule: WorkSchedule = WorkSchedule()): CharacterDay {
        val today = now.toLocalDate()
        val appointments = plans.lineSequence().mapNotNull(::dated).filter { (date, _) ->
            date == today || date == today.minusDays(1) || date == today.plusDays(1)
        }.mapNotNull { (date, text) -> Window.parse(date, text, now) }.toList()
        val active = appointments.filter { it.contains(now) }.maxByOrNull { it.begin }
        val working = schedule.workingAt(now)
        if (active != null) return CharacterDay(true, "Scheduled now: ${active.text}. Allow a brief reply if occupied.")
        if (working) return CharacterDay(true, "On shift. A short reply between tasks can be enough.")
        val habits = routines.lines().map(String::trim).filter(String::isNotEmpty)
        val routine = habits.asSequence().flatMap { line ->
            sequenceOf(today, today.minusDays(1)).mapNotNull { Window.parse(it, line, now) }
        }.filter { it.contains(now) }.maxByOrNull { it.begin }
        if (routine != null) return CharacterDay(true, "Usual activity at this hour: ${routine.text}. It can change.")
        val next = appointments.filter { it.begin > now && it.begin <= now.plusHours(2) }.minByOrNull { it.begin }
        if (next != null) return CharacterDay(false, "Coming up within two hours: ${next.text}. Plans can change.")
        val last = appointments.filter { it.end <= now && it.end > now.minusHours(3) }.maxByOrNull { it.end }
        if (last != null) return CharacterDay(false, "Recently scheduled: ${last.text}. Outcome unknown unless the conversation established it.")
        // Pick a stable detail for the day, without inventing attendance or overriding the scene.
        val ordinary = habits.filterNot { TIME_RANGE.containsMatchIn(it) }
        if (ordinary.isEmpty()) return CharacterDay()
        val index = Math.floorMod(today.toEpochDay() + ordinary.hashCode(), ordinary.size.toLong()).toInt()
        return CharacterDay(false, "One possible detail of your day: ${ordinary[index].take(180)}. Use only if it fits.")
    }

    private data class Window(val begin: ZonedDateTime, val end: ZonedDateTime, val text: String) {
        fun contains(now: ZonedDateTime) = now >= begin && now < end

        companion object {
            fun parse(date: LocalDate, line: String, now: ZonedDateTime): Window? {
                val match = TIME_RANGE.matchEntire(line) ?: return null
                val (from, to, text) = match.destructured
                if (from == to) return null
                val start = date.atTime(java.time.LocalTime.parse(from)).atZone(now.zone)
                val finish = date.plusDays(if (to < from) 1 else 0).atTime(java.time.LocalTime.parse(to)).atZone(now.zone)
                return Window(start, finish, text.take(180))
            }
        }
    }

    fun context(now: ZonedDateTime, schedule: WorkSchedule = WorkSchedule()): String = buildList {
        if (routines.isNotBlank()) add("Usual routines: ${routines.take(500)}")
        if (people.isNotBlank()) add("People in your life: ${people.take(500)}")
        visuals().takeIf { it.isNotEmpty() }?.let { add(it) }
        val today = now.toLocalDate()
        val upcoming = plans.lineSequence().mapNotNull(::dated)
            .filter { (date, _) -> date >= today.minusDays(1) && date <= today.plusDays(7) }
            .sortedBy { (date, _) -> if (date < today) 1L else date.toEpochDay() - today.toEpochDay() }
            .take(4).toList()
        if (upcoming.isNotEmpty()) {
            add("Your plans (intentions only, the conversation can change them):")
            for ((date, text) in upcoming) {
                val whenDue = when (date) {
                    today.minusDays(1) -> "yesterday, outcome unknown"
                    today -> "today"
                    today.plusDays(1) -> "tomorrow"
                    else -> date.toString()
                }
                add("$whenDue — $text")
            }
        }
        if (isNotEmpty()) {
            day(now, schedule).detail.takeIf { it.isNotEmpty() }?.let { add(it) }
            add("Keep this background implicit unless relevant. Current conversation overrides plans. Never infer what the user did or assume they know these people.")
        }
    }.joinToString("\n")

    companion object {
        private const val CLOCK = "(?:[01][0-9]|2[0-3]):[0-5][0-9]"
        private val TIME_RANGE = Regex("""^($CLOCK)\s*[-–]\s*($CLOCK)\s+(.+)$""")

        fun parse(o: JSONObject?): CharacterLife {
            fun field(key: String) = o?.opt(key) as? String ?: ""
            return CharacterLife(field("routines"), field("people"), field("plans"), field("places"), field("wardrobe"))
        }
    }
}

internal data class CharacterDay(val busy: Boolean = false, val detail: String = "")
