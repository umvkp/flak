package dev.flak.ai

import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.WorkSchedule
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CHR-38 (the user, 2026-11-21: «персонаж часто плутає години зараз сказала що на роботі але зараз 7 43 а вона сказала що з 8 працює вже»,
 * «відчуття часу виправ в системі персонажів», «Так, додай графік»). Her request replayed at Saturday 07:47 told the model the date and
 * the hour, and her instructions «2-days-on / 2-days-off schedule from 9:00 to 19:00»: asked «Ти сьогодні працюєш?», DeepSeek V4.1
 * Flash said «працюю» 5 times and «вихідний» 3 times (8 samples) — a rotation with no first day cannot be computed. FlaK computes it.
 */
class WorkScheduleTest {
    private val zone = ZoneId.of("Europe/Kiev")
    private fun at(date: String, time: String) = ZonedDateTime.of(LocalDate.parse(date), LocalTime.parse(time), zone)
    private val twoOnTwoOff = WorkSchedule(WorkSchedule.Kind.ROTATION, on = 2, off = 2, start = LocalDate.parse("2026-11-20"),
        from = LocalTime.of(9, 0), to = LocalTime.of(19, 0))

    @Test fun aRotationCountsItsDaysFromTheFirstWorkdayBothWays() {
        // 20 Fri work, 21 Sat work, 22 Sun off, 23 Mon off, 24 Tue work …; before the start the cycle runs backwards.
        val days = (16..26).map { twoOnTwoOff.isWorkday(LocalDate.of(2026, 11, it)) }
        assertEquals(listOf(true, true, false, false, true, true, false, false, true, true, false), days)
    }

    @Test fun beforeHerShiftSheIsNotAtWork() {
        val line = twoOnTwoOff.describe("Персонаж 3", at("2026-11-21", "07:47"))!!
        assertTrue(line, line.contains("Today, Saturday 21 November, is a workday for Персонаж 3 (day 2 of 2)"))
        assertTrue(line, line.contains("it is 07:47, before the shift, which starts at 09:00"))
        assertFalse(line, line.contains("during"))
    }

    @Test fun duringAndAfterHerShift() {
        assertTrue(twoOnTwoOff.describe("Персонаж 3", at("2026-11-20", "12:10"))!!.contains("it is 12:10, during the shift (09:00–19:00)"))
        assertTrue(twoOnTwoOff.describe("Персонаж 3", at("2026-11-20", "19:30"))!!.contains("it is 19:30, after the shift, which ended at 19:00"))
    }

    @Test fun aDayOffNamesTheNextWorkday() {
        val line = twoOnTwoOff.describe("Персонаж 3", at("2026-11-22", "10:00"))!!
        assertTrue(line, line.contains("Today, Sunday 22 November, is a day off for Персонаж 3; the next workday is Tuesday 24 November"))
    }

    @Test fun weekdaysAndAShiftAcrossMidnight() {
        val nights = WorkSchedule(WorkSchedule.Kind.WEEKLY, days = setOf(1, 2, 3, 4, 5), from = LocalTime.of(22, 0), to = LocalTime.of(6, 0))
        // Friday 22:30: her Friday night shift; Saturday 03:00: still Friday's shift though Saturday is no workday.
        assertTrue(nights.describe("Character 3", at("2026-11-20", "22:30"))!!.contains("during the shift (22:00–06:00)"))
        val saturday = nights.describe("Character 3", at("2026-11-21", "03:00"))!!
        assertTrue(saturday, saturday.contains("during the shift (22:00–06:00), which began on Friday"))
        assertTrue(nights.describe("Character 3", at("2026-11-21", "12:00"))!!.contains("is a day off for Character 3; the next workday is Monday 23 November"))
        assertTrue(nights.describe("Character 3", at("2026-11-23", "20:00"))!!.contains("before the shift, which starts at 22:00"))
    }

    @Test fun withoutHoursOnlyTheDayIsSaid() {
        val days = WorkSchedule(WorkSchedule.Kind.WEEKLY, days = setOf(6))
        val line = days.describe("Character 3", at("2026-11-21", "07:47"))!!
        assertTrue(line, line.contains("Today, Saturday 21 November, is a workday for Character 3.") && !line.contains("shift"))
    }

    @Test fun noScheduleSaysNothingAndCostsNothing() {
        assertNull(WorkSchedule().describe("Character 3", at("2026-11-21", "07:47")))
        assertNull(WorkSchedule(WorkSchedule.Kind.ROTATION, on = 2, off = 2).describe("Character 3", at("2026-11-21", "07:47")))
        assertFalse(CharacterProfile().toJson().has("workSchedule"))
    }

    @Test fun theScheduleTravelsInTheProfileAndBack() {
        val profile = CharacterProfile(identity = "Майстриня манікюру", workSchedule = twoOnTwoOff)
        val back = CharacterProfile.parse(profile.toJson().toString())
        assertEquals(twoOnTwoOff, back.workSchedule)
        val weekly = WorkSchedule(WorkSchedule.Kind.WEEKLY, days = setOf(1, 3, 5), from = LocalTime.of(8, 30), to = LocalTime.of(17, 0))
        assertEquals(weekly, CharacterProfile.parse(CharacterProfile(workSchedule = weekly).toJson().toString()).workSchedule)
        // A broken value never breaks the profile.
        assertEquals(WorkSchedule(), CharacterProfile.parse("""{"identity":"x","workSchedule":{"kind":"ROTATION","start":"не дата","on":"два"}}""").workSchedule)
    }
}
