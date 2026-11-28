package dev.flak.ai

import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.flak.ai.ui.chat.LocalImeBottom
import dev.flak.ai.ui.chat.rememberImeSafeOpener
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pixel 10 recording (2026-10-09 10:54): with the keyboard open, the voice card's «⋮» closed the
 * keyboard (the list moved), and dismissing the menu gave focus back to the composer (the keyboard
 * opened and the list moved again). A message menu clears the composer's focus for good (forced,
 * so the popup's dismissal has nothing to restore) and opens once the keyboard is down.
 * Robolectric has no touch mode, so the focus manager is recorded rather than the TextField.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImeSafeMenuTest {
    @get:Rule val compose = createComposeRule()

    private class Recorder : FocusManager {
        val clears = mutableListOf<Boolean>()
        override fun clearFocus(force: Boolean) { clears += force }
        override fun moveFocus(focusDirection: FocusDirection) = false
    }

    @Test fun aMenuOpenedOverTheKeyboardClearsFocusForGoodAndWaitsForTheKeyboard() {
        val ime = mutableIntStateOf(800)
        val focus = Recorder()
        var opened = 0
        compose.setContent {
            CompositionLocalProvider(LocalImeBottom provides ime, LocalFocusManager provides focus) {
                val open = rememberImeSafeOpener { opened++ }
                IconButton(open, Modifier.testTag("more")) { Text("⋮") }
            }
        }
        compose.onNodeWithTag("more").performClick()
        compose.runOnIdle {
            assertEquals(listOf(true), focus.clears)
            assertEquals("the menu waits while the keyboard is still up", 0, opened)
            ime.intValue = 0
        }
        compose.waitUntil(2_000) { opened == 1 }
    }

    @Test fun withoutTheKeyboardTheMenuOpensAtOnceAndFocusIsLeftAlone() {
        val ime = mutableIntStateOf(0)
        val focus = Recorder()
        var opened = 0
        compose.setContent {
            CompositionLocalProvider(LocalImeBottom provides ime, LocalFocusManager provides focus) {
                val open = rememberImeSafeOpener { opened++ }
                IconButton(open, Modifier.testTag("more")) { Text("⋮") }
            }
        }
        compose.onNodeWithTag("more").performClick()
        compose.runOnIdle { assertEquals(1, opened); assertEquals(emptyList<Boolean>(), focus.clears) }
    }

    @Test fun aKeyboardThatNeverReportsClosedStillLetsTheMenuOpen() {
        val ime = mutableIntStateOf(800)
        var opened = 0
        compose.setContent {
            CompositionLocalProvider(LocalImeBottom provides ime) {
                val open = rememberImeSafeOpener { opened++ }
                IconButton(open, Modifier.testTag("more")) { Text("⋮") }
            }
        }
        compose.onNodeWithTag("more").performClick()
        compose.waitUntil(3_000) { opened == 1 }
    }
}
