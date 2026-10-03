package dev.flak.ai

import androidx.compose.ui.graphics.Color
import dagger.hilt.android.testing.HiltTestApplication
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.LocalReadAloud
import dev.flak.ai.domain.theme.ThemeSpec
import dev.flak.ai.ui.chat.ChatUiState
import dev.flak.ai.ui.chat.Composer
import dev.flak.ai.ui.chat.ComposerActions
import dev.flak.ai.ui.chat.ComposerMode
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
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk")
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

    private val imported = ThemeSpec(
        id = "test.controls", name = "Controls", author = "Test", version = "1", description = "",
        themeMode = "dark", capabilities = setOf("icons", "shapes", "motion"), colors = emptyMap(),
        typography = emptyMap(), shapes = mapOf("input" to 32f), metrics = emptyMap(),
        icons = mapOf("send" to "send", "stop" to "stopCircle", "attach" to "attachFile"),
        preview = emptyMap(), motionPreset = "none",
    )

    @Test fun importedGlyphsKeepComposerSendStopAndAttachmentCallbacks() {
        var sends = 0
        var stops = 0
        var files = 0
        var state by mutableStateOf(ChatUiState())
        val actions = ComposerActions({}, { sends++ }, { stops++ }, {}, {}, { files++ }, {}, {}, {}, {}, {}, null, {})
        compose.setContent {
            FlakTheme(mode = "Dark", palette = imported.id, imported = imported) {
                Composer(state, if (state.running) "" else "hello", if (state.running) 1 else 0, actions)
            }
        }
        compose.onNodeWithContentDescription("Надіслати").performClick()
        assertEquals(1, sends)
        compose.onNodeWithContentDescription("Додати файл, фото або вміст буфера").performClick()
        compose.onNodeWithText("Файли").performClick()
        assertEquals(1, files)
        compose.runOnIdle { state = ChatUiState(running = true) }
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        assertEquals(1, stops)
    }

    @Test fun importedGlyphsKeepImageAndCharacterComposerSendAction() {
        var sends = 0
        val actions = ComposerActions({}, { sends++ }, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        compose.setContent {
            FlakTheme(mode = "Dark", palette = imported.id, imported = imported) {
                Composer(ChatUiState(mode = ComposerMode.IMAGE, ownerType = dev.flak.ai.data.ConversationType.CHARACTER), "portrait", 0, actions)
            }
        }
        compose.onNodeWithContentDescription("Створити зображення").performClick()
        assertEquals(1, sends)
    }

    @Test fun importedGlyphsKeepMessageActionsAndReadAloudCallbacks() {
        var reads = 0
        var retries = 0
        var branches = 0
        val message = Message(conversationId = "test", role = "assistant", text = "Готово")
        compose.setContent {
            FlakTheme(mode = "Dark", palette = imported.id, imported = imported) {
                CompositionLocalProvider(LocalReadAloud provides { _, _ -> reads++ }) {
                    AssistantMessage(ChatItem.Assistant(message, emptyList(), true), false, { retries++ }, {}, { branches++ }, {}, {})
                }
            }
        }
        compose.onNodeWithContentDescription("Читати вголос").performClick()
        assertEquals(1, reads)
        compose.onNodeWithContentDescription("Копіювати відповідь").assertExists()
        compose.onNodeWithContentDescription("Більше дій").performClick()
        compose.onNodeWithText("Згенерувати ще раз").performClick()
        assertEquals(1, retries)
        compose.onNodeWithContentDescription("Більше дій").performClick()
        compose.onNodeWithText("Гілка з цієї відповіді").performClick()
        assertEquals(1, branches)
    }
}
