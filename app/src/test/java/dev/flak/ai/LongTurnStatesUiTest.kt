package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A long turn tells what is going on (after ChatGPT's «Still working on it…», «Thought for N s», «Stopped thinking»),
 * on the lines FlaK already has: the writing row and the model's name. Nothing new is added above or below the reply.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class LongTurnStatesUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** In the main chat, as its screen provides it (the chat shows what the model does, UI-26); [character]: a character's chat. */
    private fun show(message: Message, running: Boolean, character: Boolean = false) {
        compose.setContent {
            FlakTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalBrandedWaiting provides !character, LocalReplyBubble provides character) {
                    AssistantMessage(ChatItem.Assistant(message, emptyList(), true), running, {}, {}, {}, {}, {})
                }
            }
        }
    }

    private fun reply(status: String, text: String = "", created: Long = System.currentTimeMillis(), meta: JSONObject = JSONObject()) =
        Message(id = "reply", conversationId = "test", role = "assistant", text = text, status = status, created = created,
            model = "deepseek/deepseek-v4.1-flash", provider = "OpenRouter", meta = meta.toString())

    @Test fun aLongWaitSaysItIsStillWorking() {
        compose.mainClock.autoAdvance = false
        show(reply("Thinking"), running = true)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Міркую…", substring = true).assertExists()
        compose.mainClock.advanceTimeBy(STILL_WORKING_AFTER_MS + 1_000)
        compose.onNodeWithText("Ще працюю…", substring = true).assertExists()
        compose.onNodeWithText("Міркую…", substring = true).assertDoesNotExist()
    }

    @Test fun aWaitThatWasAlreadyLongWhenShownSaysSoAtOnce() {
        show(reply("Thinking", created = System.currentTimeMillis() - STILL_WORKING_AFTER_MS - 5_000), running = true)
        compose.onNodeWithText("Ще працюю…", substring = true).assertExists()
    }

    @Test fun theModelLineTellsHowLongItReasoned() {
        show(reply("Completed", "Відповідь: 4.", meta = JSONObject().put("reasoning", true).put("thoughtMs", 12_400)), running = false)
        compose.onNodeWithTag("assistant-model").assertTextContains("міркування 12 с", substring = true)
    }

    /** UI-28: in a character chat a person writes — her label names the model only and stays within her bubble. */
    @Test fun aCharactersLabelTellsNoReasoningTime() {
        show(reply("Completed", "Тут я, зай.", meta = JSONObject().put("reasoning", true).put("thoughtMs", 1_200)), running = false, character = true)
        compose.onNodeWithText("міркування", substring = true).assertDoesNotExist()
    }

    @Test fun aLongReasoningIsInMinutes() {
        show(reply("Completed", "Готово.", meta = JSONObject().put("reasoning", true).put("thoughtMs", 95_000)), running = false)
        compose.onNodeWithTag("assistant-model").assertTextContains("міркування 1 хв 35 с", substring = true)
    }

    @Test fun noReasoningNoLabel() {
        show(reply("Completed", "Привіт."), running = false)
        compose.onNodeWithText("міркування", substring = true).assertDoesNotExist()
    }

    @Test fun stoppedWhileReasoningSaysTheReasoningStopped() {
        show(reply("Cancelled", meta = JSONObject().put("reasoning", true)), running = false)
        compose.onNodeWithText("Міркування зупинено").assertExists()
        compose.onNodeWithText("Генерацію зупинено").assertDoesNotExist()
    }

    @Test fun stoppedWhileWritingStaysGenerationStopped() {
        show(reply("Cancelled", "Початок відповіді", meta = JSONObject().put("reasoning", true)), running = false)
        compose.onNodeWithText("Генерацію зупинено").assertExists()
    }

    @Test fun aStreamBrokenAfterPartOfTheReplyOffersToContinue() {
        val error = JSONObject().put("kind", "Network").put("message", "Connection lost")
        show(reply("Failed", "Перший крок плану", meta = JSONObject().put("error", error)), running = false)
        compose.onNodeWithTag("failure-continue").assertExists()
        compose.onNodeWithTag("failure-retry").assertExists()
    }

    @Test fun aFailureBeforeAnyTextOffersOnlyRetry() {
        val error = JSONObject().put("kind", "Network").put("message", "Connection lost")
        show(reply("Failed", meta = JSONObject().put("error", error)), running = false)
        compose.onNodeWithTag("failure-continue").assertDoesNotExist()
    }

    @Test fun aShortReasoningIsSaidInWords() {
        show(reply("Completed", "Так.", meta = JSONObject().put("reasoning", true).put("thoughtMs", 900)), running = false)
        compose.onNodeWithTag("assistant-model").assertTextContains("міркування секунду", substring = true)
    }

    @Test fun aFewSecondsOfReasoningAreSaidInWords() {
        show(reply("Completed", "Так.", meta = JSONObject().put("reasoning", true).put("thoughtMs", 3_200)), running = false)
        compose.onNodeWithTag("assistant-model").assertTextContains("міркування кілька секунд", substring = true)
    }
}
