package dev.flak.ai

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The composer's field on a TextFieldState (ExperimentalFeature.SMOOTH_KEYBOARD, after ChatGPT's composer): what is typed
 * reaches the draft, a draft set from outside reaches the field, Send keeps the same focused field (RC6, UI-16 for characters).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class StateFieldComposerTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun typingReachesTheDraftAndSendKeepsTheSameFocusedField() {
        var draft by mutableStateOf("")
        var generation by mutableIntStateOf(0)
        val sent = mutableListOf<String>()
        val actions = ComposerActions({ draft = it }, { sent += draft; draft = ""; generation++ }, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        val character = dev.flak.ai.data.Conversation(type = dev.flak.ai.data.ConversationType.CHARACTER.name)
        compose.setContent { FlakTheme { Composer(ChatUiState(conversation = character), draft, generation, actions, stateField = true) } }
        val field = compose.onNodeWithContentDescription(app.getString(R.string.chat_message_field))
        field.performClick().assertIsFocused()
        val fieldId = field.fetchSemanticsNode().id
        repeat(5) { index ->
            field.performTextInput("line $index")
            compose.waitForIdle()
            assertEquals("line $index", draft)
            compose.onNodeWithContentDescription(app.getString(R.string.chat_send)).performClick()
            compose.waitForIdle()
            field.assertIsFocused().assertTextEquals("")
            assertEquals(fieldId, field.fetchSemanticsNode().id)
        }
        assertEquals((0 until 5).map { "line $it" }, sent)
    }

    @Test fun aDraftFromOutsideReachesTheField() {
        var draft by mutableStateOf("")
        val actions = ComposerActions({ draft = it }, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        compose.setContent { FlakTheme { Composer(ChatUiState(), draft, 0, actions, stateField = true) } }
        draft = "Голосом надиктовано"
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.chat_message_field)).assertTextEquals("Голосом надиктовано")
    }
}
