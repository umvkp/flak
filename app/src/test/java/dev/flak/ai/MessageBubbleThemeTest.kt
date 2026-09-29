package dev.flak.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.flak.ai.domain.theme.ThemeSpec
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.ui.theme.LocalAssistantBubbleColors
import dev.flak.ai.ui.theme.LocalThemeShapes
import dev.flak.ai.ui.theme.LocalUserBubbleColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MessageBubbleThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun importedColorsAndShapeApplyImmediatelyAndBuiltInsRestore() {
        val imported = ThemeSpec(
            id = "telegram.dark", name = "Telegram Dark", author = "Test", version = "1",
            description = "", themeMode = "dark", capabilities = setOf("colors", "shapes"),
            colors = mapOf("userMessage" to "#134A83", "assistantMessage" to "#242B34"),
            typography = emptyMap(), shapes = mapOf("messageBubble" to 18f),
            metrics = emptyMap(), icons = emptyMap(), preview = emptyMap(),
        )
        var palette by mutableStateOf("Default")
        var user = Color.Unspecified
        var assistant = Color.Unspecified
        var radius = 0.dp
        compose.setContent {
            FlakTheme(mode = "Dark", palette = palette, imported = imported) {
                user = LocalUserBubbleColors.current.background
                assistant = LocalAssistantBubbleColors.current.background
                radius = LocalThemeShapes.current.messageBubble
            }
        }
        compose.waitForIdle()
        val builtInUser = user
        val builtInAssistant = assistant
        palette = "telegram.dark"
        compose.waitForIdle()
        assertEquals(Color(0xFF134A83), user)
        assertEquals(Color(0xFF242B34), assistant)
        assertEquals(18.dp, radius)
        palette = "Mint"
        compose.waitForIdle()
        assertNotEquals(Color(0xFF134A83), user)
        assertNotEquals(Color(0xFF242B34), assistant)
        palette = "Default"
        compose.waitForIdle()
        assertEquals(builtInUser, user)
        assertEquals(builtInAssistant, assistant)
    }
}
