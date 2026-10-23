package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.flak.ai.ui.chat.AlternativeDialog
import dev.flak.ai.ui.chat.ChatViewModel
import dev.flak.ai.ui.theme.FlakTheme
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The alternative is the user's to edit; only their confirmation sends anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlternativeDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun whileLoadingNothingCanBeSent() {
        compose.setContent { FlakTheme { AlternativeDialog(ChatViewModel.Alternative.Loading("m"), {}, {}) } }
        compose.onNodeWithTag("alternative-send").assertIsNotEnabled()
    }

    /** The dialog window itself (Robolectric does not settle a text field inside it) is DEVICE-ONLY. */
    @Test
    fun theWordingIsEditableBeforeAnythingIsSent() {
        var text by androidx.compose.runtime.mutableStateOf("Нічний Київ з даху")
        compose.setContent { FlakTheme { dev.flak.ai.ui.chat.AlternativeBody("Нічний Київ з даху", text) { text = it } } }
        compose.onNodeWithTag("alternative-text").performTextReplacement("Нічний Київ з даху, акварель")
        compose.waitForIdle()
        assertEquals("Нічний Київ з даху, акварель", text)
        compose.onRoot().captureRoboImage("build/outputs/rc27-alternative.png")
    }

    /** The user, 2026-10-23: «Недоступна кнопка створити. Який сенс в альтернативі…» — a suggestion that failed offers a way on. */
    @Test
    fun aFailedSuggestionOffersAnotherTryAndAnotherGenerator() {
        var retried = 0
        var otherGenerator = 0
        compose.setContent { FlakTheme { dev.flak.ai.ui.chat.AlternativeContent("Prompt the generator refused", "Prompt the generator refused",
            "Seedream blocked this request through content moderation.", onRetry = { retried++ }, onOtherGenerator = { otherGenerator++ }) {} } }
        compose.onNodeWithTag("alternative-retry").performClick()
        compose.onNodeWithTag("alternative-other-generator").performClick()
        assertEquals(1, retried)
        assertEquals(1, otherGenerator)
    }

    @Test
    fun aReadySuggestionShowsNoFailureActions() {
        compose.setContent { FlakTheme { dev.flak.ai.ui.chat.AlternativeContent("A covered version", "A covered version", null, onRetry = {}, onOtherGenerator = {}) {} } }
        compose.onNodeWithTag("alternative-text").assertExists()
        compose.onNodeWithTag("alternative-retry").assertDoesNotExist()
    }
}
