package dev.flak.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.WorkSchedule
import dev.flak.ai.ui.characters.WorkScheduleGroup
import dev.flak.ai.ui.theme.FlakTheme
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CHR-38: the schedule is set in her profile in a few taps and is a whole schedule at every step (never a half-filled one). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h923dp")
class WorkScheduleUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theUserSetsShiftsOrWeekdaysAndEveryStepIsAWholeSchedule() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val schedule = mutableStateOf(WorkSchedule())
        compose.setContent {
            FlakTheme { Column(Modifier.width(411.dp).verticalScroll(rememberScrollState())) { WorkScheduleGroup(schedule.value) { schedule.value = it } } }
        }
        compose.onNodeWithText(app.getString(R.string.char_schedule_group)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.char_schedule_hint)).assertIsDisplayed()

        compose.onNodeWithTag("schedule-rotation").performClick()
        compose.waitForIdle()
        assertEquals(WorkSchedule(WorkSchedule.Kind.ROTATION, on = 2, off = 2, start = LocalDate.now(), from = LocalTime.of(9, 0), to = LocalTime.of(18, 0)), schedule.value)
        assertTrue("2/2 from today is a whole schedule at once", schedule.value.isSet)
        compose.onNodeWithTag("schedule-on-more").performClick()
        compose.waitForIdle()
        assertEquals(3, schedule.value.on)
        compose.onNodeWithTag("schedule-off-less").performClick()
        compose.onNodeWithTag("schedule-off-less").performClick()
        compose.waitForIdle()
        assertEquals(0, schedule.value.off)
        compose.onNodeWithTag("schedule-off-less").assertIsNotEnabled()
        compose.onNodeWithTag("schedule-start").assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/outputs/work-schedule-shifts.png")

        compose.onNodeWithTag("schedule-weekly").performClick()
        compose.waitForIdle()
        assertEquals(setOf(1, 2, 3, 4, 5), schedule.value.days)
        compose.onNodeWithTag("schedule-day-1").performClick()
        compose.onNodeWithTag("schedule-day-6").performClick()
        compose.waitForIdle()
        assertEquals(setOf(2, 3, 4, 5, 6), schedule.value.days)
        // What the editor made is what the profile keeps.
        assertEquals(schedule.value, CharacterProfile.parse(CharacterProfile(workSchedule = schedule.value).toJson().toString()).workSchedule)
        compose.onRoot().captureRoboImage("build/outputs/work-schedule-weekdays.png")

        compose.onNodeWithTag("schedule-none").performClick()
        compose.waitForIdle()
        assertEquals(WorkSchedule(), schedule.value)
    }
}
