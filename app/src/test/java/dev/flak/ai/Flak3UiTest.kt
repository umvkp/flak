package dev.flak.ai

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.domain.Mention
import dev.flak.ai.domain.Mentions
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FlaK 3.0 UI at the reference viewport: «@» completion (E5) and the content-sized Tools sheet (E6). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class Flak3UiTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun typingAtSuggestsNamesAndACompletionKeepsTypingAfterTheName() {
        var draft by mutableStateOf("")
        val actions = ComposerActions({ draft = it }, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        val state = ChatUiState(mentionables = listOf(
            Mentions.Candidate(Mention.AGENT, "a1", "Researcher"),
            Mentions.Candidate(Mention.CHARACTER, "c1", "Юля"),
        ))
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) { Composer(state, draft, 0, actions) } } }
        val field = compose.onNodeWithContentDescription(app.getString(R.string.chat_message_field))
        field.performClick()
        compose.onNodeWithTag("mention-suggestions").assertDoesNotExist()
        field.performTextInput("Привіт @Re")
        compose.waitForIdle()
        compose.onNodeWithTag("mention-a1").assertIsDisplayed()
        compose.onNodeWithTag("mention-c1").assertDoesNotExist()
        compose.onRoot().captureRoboImage("build/outputs/flak3-mention-suggestions.png")
        compose.onNodeWithTag("mention-a1").performClick()
        compose.waitForIdle()
        assertEquals("Привіт @Researcher ", draft)
        compose.onNodeWithTag("mention-suggestions").assertDoesNotExist()
        field.performTextInput("знайди")
        compose.waitForIdle()
        assertEquals("the caret was at the end", "Привіт @Researcher знайди", draft)
        field.assertTextEquals("Привіт @Researcher знайди")
    }

    @Test fun theToolsSheetIsAsTallAsItsToolsWithoutBlankSpace() {
        val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { ToolsSheet(ChatUiState(), actions, {}) } } }
        compose.waitForIdle()
        val sheet = compose.onNodeWithTag("tools-scroll").fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithTag("tool-card-${app.getString(R.string.tools_deep_research)}").fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        assertTrue("no blank space under the last tool: ${(sheet.bottom - last.bottom) / density}dp",
            (sheet.bottom - last.bottom) / density <= 24f)
        assertTrue("shorter than the old fixed 65% (${sheet.height / density}dp)", sheet.height / density < 923 * 0.65f - 24)
        compose.onRoot().captureRoboImage("build/outputs/flak3-tools-sheet.png")
    }

    private fun callbacks(pick: (String) -> Unit = {}) = ChatCallbacks(null, {}, pick, {}, {}, {}, {}, {}, {}, {})

    private fun greetingCenter(state: ChatUiState): Float {
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 800.dp)) { Landing(state, callbacks(), { _, _ -> }) } } }
        compose.waitForIdle()
        val b = compose.onNodeWithTag("landing-greeting").fetchSemanticsNode().boundsInRoot
        return (b.top + b.bottom) / 2 / compose.density.density
    }

    @Test fun theGreetingSitsAtTheOpticalCentreWhateverIsBelowIt() {
        val noProvider = greetingCenter(ChatUiState(hasProviders = false))
        assertEquals("42% of 800dp", 800 * LANDING_OPTICAL_CENTER, noProvider, 2f)
        compose.onRoot().captureRoboImage("build/outputs/flak3-landing-provider.png")
    }

    @Test fun theGreetingDoesNotMoveWithTheSuggestions() {
        assertEquals(800 * LANDING_OPTICAL_CENTER, greetingCenter(ChatUiState(hasProviders = true, model = null)), 2f)
    }
}
