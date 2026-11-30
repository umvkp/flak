package dev.flak.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.flak.ai.domain.ReleaseNote
import dev.flak.ai.ui.settings.WhatsNewDialog
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Pixel 10, RC3: notes longer than the dialog opened scrolled to their end, hiding the first item. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class WhatsNewDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longNotesOpenAtTheirFirstItem() {
        val lines = (1..12).map { "- Пункт $it: " + "довгий опис зміни, що переноситься на кілька рядків. ".repeat(3) }
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { WhatsNewDialog(ReleaseNote("FlaK", lines), "2.0.0-rc.3", {}, {}) } } }
        compose.waitForIdle()
        val first = compose.onNodeWithText(lines.first().removePrefix("- ").trim()).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("2.0.0-rc.3", substring = true).fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("first item starts below the title, not scrolled under it: $first vs $title", first.top >= title.bottom)
    }

    @Test fun outsideClickDoesNotDismissWhileBackAndButtonsUseSeparateCallbacks() {
        var dismissed = 0
        var allClicked = 0
        var backed = 0
        compose.setContent {
            FlakTheme {
                Box(Modifier.size(411.dp, 923.dp)) {
                    WhatsNewDialog(
                        note = ReleaseNote("FlaK", listOf("- Пункт 1")),
                        version = "9.3.20",
                        onDismiss = { dismissed++ },
                        onAll = { allClicked++ },
                        onBack = { backed++ },
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("whats-new").assertIsDisplayed()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("WhatsNewDialog must create a platform Dialog", dialog)

        compose.runOnUiThread {
            for (action in listOf(
                android.view.MotionEvent.ACTION_OUTSIDE,
                android.view.MotionEvent.ACTION_DOWN,
                android.view.MotionEvent.ACTION_UP,
            )) {
                val ev = android.view.MotionEvent.obtain(0L, 0L, action, -20f, -20f, 0)
                try {
                    dialog!!.onTouchEvent(ev)
                } finally {
                    ev.recycle()
                }
            }
        }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(0, allClicked)
        assertEquals(0, backed)
        compose.onNodeWithTag("whats-new").assertIsDisplayed()

        compose.runOnUiThread {
            when (dialog) {
                is androidx.activity.ComponentDialog -> dialog.onBackPressedDispatcher.onBackPressed()
                else -> @Suppress("DEPRECATION") dialog!!.onBackPressed()
            }
        }
        compose.waitForIdle()
        assertEquals(1, backed)
        assertEquals(0, dismissed)
        assertEquals(0, allClicked)

        compose.onNodeWithTag("whats-new-close").performClick()
        assertEquals(1, dismissed)
        assertEquals(1, backed)
        assertEquals(0, allClicked)
    }
}
