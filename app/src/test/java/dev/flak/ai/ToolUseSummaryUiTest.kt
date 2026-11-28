package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TOOL-02 (backup 2026-10-26, main chat «Як думаєш вечеря творогом 350 гр 5% жирності + йогурт…», 23:34): the reply was
 * followed by four cards «Обчислюю: 3.5*16.5 + 1.8*4.3» — the model's working in technical form at its end. The tools a
 * reply used are one folded line above it; a device action keeps its card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolUseSummaryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun tool(id: String, name: String, arguments: String, result: String, status: String = "done") =
        Message(id = id, conversationId = "c", role = "tool", created = 2,
            text = JSONObject().put("tool", name).put("arguments", arguments).put("result", result).put("status", status).toString())

    private val reply = Message(id = "r", conversationId = "c", role = "assistant", status = "Completed", created = 1,
        text = "**Коротко:** так, це нормальна білкова вечеря, близько 530 ккал і 60 г білка.")

    private val calculations = listOf(
        tool("t1", "calculator", "{\"expression\": \"3.5*16.5 + 1.8*4.3\"}", "65.49"),
        tool("t2", "calculator", "{\"expression\": \"3.5*121 + 1.8*60\"}", "531.5"),
        tool("t3", "calculator", "{\"expression\": \"3.5*2.5 + 1.8*6\"}", "19.55"),
        tool("t4", "calculator", "{\"expression\": \"3.5*5 + 1.8*2.5\"}", "22"),
    )

    @Test fun theCalculationsAreOneFoldedLineAboveTheReply() {
        compose.setContent { FlakTheme { AssistantMessage(ChatItem.Assistant(reply, calculations, true), false, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Інструменти: калькулятор ×4").assertIsDisplayed()
        compose.onAllNodesWithText("3.5*16.5", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Обчислюю", substring = true).assertCountEquals(0)
        val line = compose.onNodeWithTag("tool-use-summary").fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithTag("assistant-content").fetchSemanticsNode().boundsInRoot
        assertTrue("the line is above the reply", line.bottom <= text.top + 1f)
        compose.onRoot().captureRoboImage("build/screens/tool_use_folded.png")
        compose.onNodeWithText("Інструменти: калькулятор ×4").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("3.5 × 16.5 + 1.8 × 4.3 = 65.49").assertIsDisplayed()
        compose.onNodeWithText("3.5 × 5 + 1.8 × 2.5 = 22").assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/screens/tool_use_open.png")
    }

    @Test fun aDeviceActionKeepsItsCardAndMixedToolsAreCounted() {
        val tools = listOf(tool("w", "web_search", "{\"query\":\"творог 5% БЖУ\"}", "[]"), calculations[0], calculations[1],
            tool("a", "set_alarm", "{\"hour\":10,\"minute\":0}", "{\"status\":\"SUCCESS\"}"))
        compose.setContent { FlakTheme { AssistantMessage(ChatItem.Assistant(reply, tools, true), false, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Інструменти: пошук в інтернеті, калькулятор ×2").assertIsDisplayed()
        assertTrue(compose.onAllNodes(hasTestTag("tool-use-summary")).fetchSemanticsNodes().size == 1)
        assertTrue("the alarm keeps its own card", compose.onAllNodesWithText("10", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    /**
     * Backup 2026-11-09, Персонаж 1 at 19:43, asked about her work: she looked up her shifts with `chat_history` and
     * «Інструменти: історія чату» stood over her words (the user: «не має зявлятися в чаті»). A character's reply is her words
     * only; a device action keeps its card there too.
     */
    @Test fun aCharacterReplyShowsNoToolLineButKeepsADeviceActionCard() {
        val tools = listOf(tool("h1", "chat_history", "{\"action\":\"search\",\"query\":\"вихідний\"}", "{\"matches\":13}"),
            tool("a", "set_alarm", "{\"hour\":10,\"minute\":0}", "{\"status\":\"SUCCESS\"}"))
        compose.setContent {
            FlakTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalToolWorkShown provides false, LocalReplyBubble provides true) {
                    AssistantMessage(ChatItem.Assistant(reply, tools, true), false, {}, {}, {}, {}, {})
                }
            }
        }
        compose.onAllNodes(hasTestTag("tool-use-summary")).assertCountEquals(0)
        compose.onAllNodesWithText("історія чату", substring = true).assertCountEquals(0)
        compose.onNodeWithTag("assistant-content").assertIsDisplayed()
        assertTrue("the alarm keeps its own card", compose.onAllNodesWithText("10", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun aStepThatOnlyMakesAFileSaysWhereTheFileStands() {
        var status by androidx.compose.runtime.mutableStateOf("running")
        compose.setContent {
            FlakTheme { AssistantMessage(ChatItem.Assistant(reply, listOf(tool("f", "create_file", "{\"format\":\"pdf\"}", "", status)), status != "running"), false, {}, {}, {}, {}, {}) }
        }
        compose.onNodeWithText("Створюю файл…").assertIsDisplayed()
        status = "done"
        compose.waitForIdle()
        compose.onNodeWithText("Файл створено").assertIsDisplayed()
        status = "failed"
        compose.waitForIdle()
        compose.onNodeWithText("Не вдалося створити файл").assertIsDisplayed()
        compose.onAllNodesWithText("Інструменти", substring = true).assertCountEquals(0)
    }

    /** Pixel 10, 8.1.6: two files under one reply read «Файл створено». */
    @Test fun twoFilesAreCounted() {
        val files = listOf(tool("x", "create_file", "{\"format\":\"xlsx\"}", ""), tool("p", "create_file", "{\"format\":\"pdf\"}", ""))
        compose.setContent { FlakTheme { AssistantMessage(ChatItem.Assistant(reply, files, true), false, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Створено 2 файли").assertIsDisplayed()
        compose.onAllNodesWithText("Файл створено").assertCountEquals(0)
    }

    @Test fun chatHistoryIsNeverShownInMainChatEither() {
        val tools = listOf(tool("h1", "chat_history", "{\"action\":\"search\",\"query\":\"кава\"}", "{\"matches\":4}"))
        compose.setContent { FlakTheme { AssistantMessage(ChatItem.Assistant(reply, tools, true), false, {}, {}, {}, {}, {}) } }
        compose.onAllNodes(hasTestTag("tool-use-summary")).assertCountEquals(0)
        compose.onAllNodesWithText("історія чату", substring = true).assertCountEquals(0)
        compose.onNodeWithTag("assistant-content").assertIsDisplayed()
    }

    @Test fun aCalculationReadsAsAPersonWritesIt() {
        assertEquals("3.5 × 16.5 + 1.8 × 4.3 = 65.49", readableCalculation("{\"expression\": \"3.5*16.5 + 1.8*4.3\"}", "65.49"))
        assertEquals("(350 ÷ 100) × 16.5 = 57.75", readableCalculation("{\"expression\":\"(350/100)*16.5\"}", "57.75"))
        assertEquals("2 × 3", readableCalculation("{\"expression\":\"2*3\"}", ""))
    }
}
