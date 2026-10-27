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

    /**
     * ALT-01 (the user, 2026-10-27: «Не потрібні кнопки «Спробувати ще раз» і «Вибрати інший генератор» … «Створити» має бути активним
     * без правок»): a failed suggestion is the editable text with the reason, and «Створити» works as it is.
     */
    @Test
    fun aFailedSuggestionIsJustEditableTextAndCreateWorksUnedited() {
        compose.setContent { FlakTheme { dev.flak.ai.ui.chat.AlternativeBody("Prompt the generator refused", "Prompt the generator refused",
            "Seedream blocked this request through content moderation.") {} } }
        compose.onNodeWithTag("alternative-manual").assertExists()
        compose.onNodeWithTag("alternative-text").assertExists()
        compose.onNodeWithText("Спробувати ще раз").assertDoesNotExist()
        compose.onNodeWithText("Інший генератор").assertDoesNotExist()
        assertTrue("unedited", dev.flak.ai.ui.chat.canCreateAlternative("Prompt the generator refused", "Prompt the generator refused"))
        assertTrue("a ready suggestion, unedited", dev.flak.ai.ui.chat.canCreateAlternative("A covered version", "A covered version"))
        assertFalse("while it is written", dev.flak.ai.ui.chat.canCreateAlternative(null, ""))
        assertFalse("emptied", dev.flak.ai.ui.chat.canCreateAlternative("A covered version", "  "))
    }

    /** ALT-01 (the user: «підготовка надто довга»): the text shows as the model writes it, and nothing can be sent until it is done. */
    @Test
    fun theTextShowsAsItIsWritten() {
        compose.setContent { FlakTheme { AlternativeDialog(ChatViewModel.Alternative.Loading("m", "A covered version of the same"), {}, {}) } }
        compose.onNodeWithTag("alternative-partial").assertTextEquals("A covered version of the same")
        compose.onNodeWithTag("alternative-send").assertIsNotEnabled()
    }
}
