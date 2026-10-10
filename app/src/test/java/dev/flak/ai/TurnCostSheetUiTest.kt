package dev.flak.ai

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import dev.flak.ai.data.Message
import dev.flak.ai.data.Usage
import dev.flak.ai.domain.UsageMath
import dev.flak.ai.domain.context.InputBreakdown
import dev.flak.ai.ui.chat.LocalTurnUsage
import dev.flak.ai.ui.chat.MessageInfoSheet
import dev.flak.ai.ui.chat.MessageMeta
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * «Деталі відповіді» (section 6): what the whole message cost — the reply, its background requests and
 * the agent run it delegated — and where its input tokens went, per context part, with shares.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class TurnCostSheetUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theSheetShowsTheWholeCostOfTheMessageAndWhereItsInputWent() {
        val input = linkedMapOf(InputBreakdown.INSTRUCTIONS to 3519, InputBreakdown.PROFILE to 495, InputBreakdown.STATE to 161,
            InputBreakdown.HISTORY to 1200, InputBreakdown.CURRENT to 16, InputBreakdown.TOOLS to 1165)
        val context = JSONObject().put("type", "Character").put("approxTokens", 5391).put("budget", 32000)
            .put("input", InputBreakdown.toJson(input))
        val usage = JSONObject().put("prompt_tokens", 16_000).put("completion_tokens", 150).put("cost", 0.05)
        val reply = Message(id = "reply-1", conversationId = "chat-1", role = "assistant", text = "Я тут.", status = "Completed",
            meta = JSONObject().put("usage", usage).put("context", context).toString())
        fun row(chat: String, kind: String, cost: Double) = Usage(conversationId = chat, provider = "OpenRouter", model = "m", latencyMs = 1, kind = kind,
            raw = JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 50).put("cost", cost).put(UsageMath.TURN, "reply-1").toString())
        val rows = listOf(row("chat-1", "chat", 0.05), row("chat-1", "extraction", 0.004), row("chat-1", "summary", 0.002),
            // An agent run this reply delegated, recorded in that agent's own chat.
            row("agent-chat", "chat", 0.003))
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalTurnUsage provides { _: Message -> rows }) {
                    MessageInfoSheet(reply, MessageMeta(reply.meta)) {}
                }
            }
        }
        compose.waitForIdle()
        // The turn's rows load in the sheet's own coroutine.
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Разом", substring = true).fetchSemanticsNodes().isNotEmpty() }
        // The amounts follow the device locale (uk: a decimal comma), like the rest of the sheet.
        compose.onNodeWithText("Разом: 4 запитів · $0,0590").assertExists()
        compose.onNodeWithText("Делеговані агенти").assertExists()
        compose.onNodeWithText("Пам'ять і стан").assertExists()
        compose.onNodeWithText("Куди пішли вхідні токени").assertExists()
        // 3519 of 6556 estimated tokens: the instructions are 54% of this request.
        compose.onNodeWithText("Інструкції").assertExists()
        compose.onNodeWithText("≈3519 · 54%").assertExists()
        compose.onNodeWithText("Опис інструментів").assertExists()
        compose.onNodeWithText("≈1165 · 18%").assertExists()
        compose.onNodeWithTag("input-breakdown").performScrollTo().assertExists()
    }
}
