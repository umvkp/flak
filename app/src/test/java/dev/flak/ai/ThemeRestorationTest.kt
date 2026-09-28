package dev.flak.ai

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.ui.theme.LocalUserBubbleColors
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeRestorationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun historicalMintPaletteKeepsItsUserBubble() {
        val bubble = AtomicReference<Color>()
        compose.setContent {
            FlakTheme(mode = "Dark", palette = "Mint") {
                bubble.set(LocalUserBubbleColors.current.background)
            }
        }
        compose.waitForIdle()
        assertEquals(Color(0xFF032B23), bubble.get())
    }
}
