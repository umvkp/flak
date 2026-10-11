package dev.flak.ai

import androidx.compose.ui.text.input.KeyboardCapitalization
import dev.flak.ai.ui.components.ChatTextKeyboardOptions
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * BUG1 (device report): after a period the keyboard never switched to sentence mode (no
 * auto-capitalize/auto-space), because the chat/prompt [androidx.compose.foundation.text.BasicTextField]s
 * left `keyboardOptions` at its default (`capitalization = None`). Real IME auto-cap behavior only
 * shows up with a physical keyboard on a device — Compose's `performTextInput` injects text
 * directly and never exercises it — so this only guards the wiring: the shared sentence-mode
 * options exist and every free-form chat/prompt text field actually passes them.
 */
class ChatTextKeyboardOptionsTest {
    @Test
    fun sharedOptionsRequestSentenceCapitalizationAndAutocorrect() {
        assertEquals(KeyboardCapitalization.Sentences, ChatTextKeyboardOptions.capitalization)
        assertEquals(true, ChatTextKeyboardOptions.autoCorrectEnabled)
    }

    @Test
    fun everyChatOrPromptTextFieldUsesTheSharedSentenceModeOptions() {
        val fields =
            mapOf(
                "ui/chat/Composer.kt" to "R.string.chat_message_field",
                "ui/images/Images.kt" to "R.string.images_prompt_field",
            )
        fields.forEach { (path, contentDescription) ->
            val src = File("src/main/java/dev/flak/ai/$path").readText()
            val i = src.indexOf(contentDescription)
            assertTrue("$path: didn't find the $contentDescription field", i >= 0)
            val call = src.substring(i, minOf(src.length, i + 2600))
            assertTrue(
                "$path's $contentDescription field must pass ChatTextKeyboardOptions (sentence capitalization/autocorrect), " +
                    "not BasicTextField's default (capitalization = None)",
                call.contains("ChatTextKeyboardOptions"),
            )
        }
    }
}
