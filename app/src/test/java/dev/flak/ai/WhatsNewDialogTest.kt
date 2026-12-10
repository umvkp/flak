package dev.flak.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import dev.flak.ai.domain.ReleaseNote
import dev.flak.ai.ui.settings.WhatsNewDialog
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pixel 10, RC3: notes longer than the dialog opened scrolled to their end, hiding the first item. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class WhatsNewDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longNotesOpenAtTheirFirstItem() {
        val lines = (1..12).map { "- Пункт $it: " + "довгий опис зміни, що переноситься на кілька рядків. ".repeat(3) }
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { WhatsNewDialog(listOf(ReleaseNote("FlaK", lines)), "2.0.0-rc.3", {}, {}) } } }
        compose.waitForIdle()
        val first = compose.onNodeWithText(lines.first().removePrefix("- ").trim()).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("2.0.0-rc.3", substring = true).fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("first item starts below the title, not scrolled under it: $first vs $title", first.top >= title.bottom)
    }
}
