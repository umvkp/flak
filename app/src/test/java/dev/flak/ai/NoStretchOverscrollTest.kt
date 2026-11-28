package dev.flak.ai

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.ui.test.junit4.createComposeRule
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-43: pulling past a list's end never stretches the text (the user's recording of «Про застосунок», 2026-10-30: the page grew
 * by 2.4 % and every line moved by a different amount). The stretch is drawn, not laid out, so the test reads its one source: every
 * list, pager and scroll inside FlakTheme takes its overscroll from this local, and none is given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NoStretchOverscrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun noListInsideTheThemeStretchesPastItsEnd() {
        var factory: OverscrollFactory? = null
        var read = false
        compose.setContent { FlakTheme { factory = LocalOverscrollFactory.current; read = true } }
        compose.waitForIdle()
        assertTrue(read)
        assertNull(factory)
    }
}
