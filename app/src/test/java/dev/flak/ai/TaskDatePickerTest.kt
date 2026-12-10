package dev.flak.ai

import dev.flak.ai.ui.agents.localDayAsUtcMidnight
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** BGA-08 (audit 9.5.0): the task's day opens in the date picker as the same day, in Kyiv too. */
class TaskDatePickerTest {
    @Test fun aLocalMidnightInKyivOpensAsTheSameDay() {
        val kyiv = TimeZone.getTimeZone("Europe/Kyiv")
        val tenth = Calendar.getInstance(kyiv).apply { clear(); set(2026, Calendar.DECEMBER, 10, 0, 0, 0) }.timeInMillis
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = localDayAsUtcMidnight(tenth, kyiv) }
        assertEquals(10, utc.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, utc.get(Calendar.HOUR_OF_DAY))
    }
}
