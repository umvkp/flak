package dev.flak.ai

import androidx.annotation.StringRes
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The app's main destinations on Android itself. Every text is read from the app's resources: the device's language decides which
 * one is drawn (System resolves Ukrainian, Russian, else English), and the 0.9 texts these steps once named («Що дослідимо
 * сьогодні?», «API-провайдери») are gone — an empty main chat shows only FlaK's mark (UI-44).
 */
class NavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun s(@StringRes id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @Before fun started() {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
    }

    private fun openDrawerTo(@StringRes destination: Int) {
        compose.onNodeWithContentDescription(s(R.string.chat_open_menu)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(s(destination)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(s(destination)).onFirst().performClick()
    }

    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun landingShowsTheMarkAndTheDrawerOpensSettings() {
        compose.onNodeWithTag("landing-mark").assertIsDisplayed()
        compose.onNodeWithContentDescription(s(R.string.chat_open_menu)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(s(R.string.shell_settings)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription(s(R.string.shell_settings)).onFirst().performClick()
        waitForText(s(R.string.settings_title))
    }

    @Test
    fun aProjectIsCreatedAndItsTabsOpen() {
        openDrawerTo(R.string.shell_projects)
        compose.onNodeWithText(s(R.string.project_new_project), useUnmergedTree = true).performClick()
        compose.onNodeWithText(s(R.string.project_name)).performTextInput("QA project")
        compose.onNodeWithText(s(R.string.project_save)).performScrollTo().performClick()
        waitForText("QA project")
        compose.onAllNodesWithText(s(R.string.project_files)).onFirst().performClick()
        compose.onAllNodesWithText(s(R.string.projects_tab_overview)).onFirst().performClick()
        compose.onAllNodesWithText("QA project").onFirst().assertExists()
    }

    /**
     * dev.17 Issue 4: tapping a distant tab of the character editor works, and a draft typed on one tab survives going to another
     * tab and back (the edited character lives above the pager).
     */
    @Test
    fun characterEditorTabsNavigateAndPreserveDraft() {
        openDrawerTo(R.string.shell_characters)
        compose.onNodeWithText(s(R.string.char_new_character), useUnmergedTree = true).performClick()
        compose.onNodeWithTag("character-name").performTextInput("Ada")
        compose.onNodeWithTag("character-create").performScrollTo().performClick()
        waitForText(s(R.string.char_short_description))
        compose.onNodeWithText(s(R.string.char_short_description)).performTextInput("QA draft description")
        compose.onNodeWithText(s(R.string.e9_character_tab_state)).performScrollTo().performClick()
        waitForText(s(R.string.e9_character_current_state))
        compose.onNodeWithText(s(R.string.e9_character_tab_profile)).performScrollTo().performClick()
        waitForText("QA draft description")
    }

    @Test
    fun drawerOpensUsageAndShowsPeriods() {
        compose.onNodeWithContentDescription(s(R.string.chat_open_menu)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(s(R.string.shell_usage)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription(s(R.string.shell_usage)).onFirst().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(s(R.string.usage_period_today), substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(s(R.string.usage_period_7_days)).onFirst().assertExists()
        compose.onAllNodesWithText(s(R.string.usage_period_30_days)).onFirst().assertExists()
        compose.onAllNodesWithText(s(R.string.usage_period_all_time)).onFirst().assertExists()
    }
}
