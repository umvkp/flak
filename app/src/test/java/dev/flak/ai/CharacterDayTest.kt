package dev.flak.ai

import dev.flak.ai.domain.character.CharacterLife
import dev.flak.ai.domain.character.WorkSchedule
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.Stance
import dev.flak.ai.domain.character.StanceBook
import dev.flak.ai.domain.character.StanceKind
import java.time.LocalTime
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class CharacterDayTest {
    private val now = ZonedDateTime.parse("2026-12-21T18:00:00+02:00[Europe/Kyiv]")

    @Test fun aWeekOfIndependentDaysRetainsPreferencesWithoutReplayingOldIntentions() {
        val life = CharacterLife(routines = "reading\npiano", plans = "2026-12-22 18:00-20:00 recital")
        val start = now.toInstant().toEpochMilli()
        val plans = listOf(
            Stance(StanceKind.INTENTION, "recital", "play tomorrow", updated = start, conversationId = "a"),
            Stance(StanceKind.PREFERENCE, "tea", "green", updated = start, conversationId = "a"))
        var relationship = Relationship()
        repeat(7) { i ->
            val today = now.plusDays(i.toLong())
            val at = today.toInstant().toEpochMilli()
            val restored = CharacterLife.parse(life.json())
            assertEquals(i == 1, restored.day(today).busy)
            if (i > 2) assertFalse(restored.context(today).contains("recital"))
            val visible = StanceBook.visible(plans, "a", at) { null }
            assertTrue(visible.any { it.topic == "tea" })
            assertTrue(StanceBook.visible(plans, "b", at) { null }.isEmpty())
            val cue = StanceBook.render(visible, at)
            assertEquals(i <= 3, cue.contains("outcome unknown"))
            if (i <= 3) assertTrue(cue.contains(java.time.Instant.ofEpochMilli(start).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()))
            relationship = Relationship.parse(relationship.afterInteraction(86_400_000L).toJson().toString())
        }
        assertTrue(relationship.familiarity > Relationship().familiarity)
        assertEquals(Relationship().trust, relationship.trust, 0.0)
    }

    @Test fun aRoutineHasBoundariesAndDatedPlansTakePriority() {
        val life = CharacterLife(routines = "18:00–20:00 спорт", plans = "2026-12-21 18:30-19:00 кіно")
        assertFalse(life.day(now.minusMinutes(1)).busy)
        assertTrue(life.day(now).busy)
        assertTrue(life.day(now.plusMinutes(30)).detail.contains("кіно"))
        assertTrue(life.day(now.plusHours(1)).detail.contains("спорт"))
        assertFalse(life.day(now.plusHours(2)).busy)
    }

    @Test fun overnightPlansDoNotRepeatAndDoNotClaimAttendance() {
        val life = CharacterLife(plans = "2026-12-21 23:00-01:00 concert")
        assertTrue(life.day(now.plusHours(4)).detail.contains("Coming up"))
        val early = CharacterLife(plans = "2026-12-22 00:30-01:30 train")
        assertTrue(early.day(now.plusHours(5)).detail.contains("Coming up"))
        assertTrue(life.day(now.plusHours(6)).busy)
        assertFalse(life.day(now.plusHours(7)).busy)
        assertTrue(life.day(now.plusHours(7)).detail.contains("unknown"))
        assertFalse(life.day(now.plusHours(30)).busy)
    }

    @Test fun openTimeIsStableWithinADayAndWorkOverridesOrdinaryHabits() {
        val life = CharacterLife(routines = "pottery\nreading")
        assertEquals(life.day(now), life.day(now.plusHours(1)))
        assertNotEquals(life.day(now), life.day(now.plusDays(1)))
        val work = WorkSchedule(kind = WorkSchedule.Kind.WEEKLY, days = setOf(1),
            from = LocalTime.of(16, 0), to = LocalTime.of(20, 0))
        assertTrue(life.day(now, work).busy)
        assertFalse(CharacterLife(routines = "90:00-99:00 typo").day(now).busy)
        assertFalse(CharacterLife(plans = "2026-12-21 picnic").day(now).busy)
        assertEquals("", CharacterLife().context(now))
    }
}
