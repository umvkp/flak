package dev.flak.ai

import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.github.takahirom.roborazzi.captureRoboImage

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class ChatSurfaceRc6Test {
    @get:Rule val compose = createComposeRule()
    @Test fun sendReplacesDraftConnectionWithoutLosingInputFocus() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var draft by mutableStateOf("hello")
        var generation by mutableIntStateOf(0)
        val actions = ComposerActions({ draft = it }, { draft = ""; generation++ }, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        compose.setContent { FlakTheme { Composer(ChatUiState(), draft, generation, actions) } }
        val field = compose.onNodeWithContentDescription(app.getString(R.string.chat_message_field))
        field.performClick().assertIsFocused()
        compose.onNodeWithContentDescription(app.getString(R.string.chat_send)).performClick()
        compose.waitForIdle()
        field.assertIsFocused().assertTextEquals("")
        field.performTextInput("next")
        field.assertIsFocused().assertTextEquals("next")
    }
    @Test fun unchangedPromptStillDisplaysAndCopiesFinalText() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        compose.setContent { FlakTheme { Surface { PromptInspectorPanel(PromptInspection("Original prompt", null, "", "Original prompt", emptyMap()), true) } } }
        compose.onNodeWithTag("final-prompt-text").assertTextEquals("Original prompt").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.chat_pi_copy_final)).performClick()
        assertEquals("Original prompt", app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
    }
    @Test fun imageHasOneModelCaptionAndItNeverOverlapsActionButtons() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val file = java.io.File(app.cacheDir, "rc6-caption.png")
        val bitmap = android.graphics.Bitmap.createBitmap(6, 4, android.graphics.Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        val message = dev.flak.ai.data.Message(conversationId = "c", role = "assistant", created = 1,
            images = org.json.JSONArray(listOf("image/png|${file.path}")).toString(),
            model = "bytedance-seed/seedream-very-long-model-version-2026", provider = "OpenRouter",
            meta = """{"mode":"image","imageModel":"bytedance-seed/seedream-very-long-model-version-2026","imageProvider":"OpenRouter"}""")
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) {
            AssistantMessage(ChatItem.Assistant(message, emptyList(), true), false, {}, {}, {}, {}, {})
        } } }
        compose.onAllNodesWithTag("assistant-model").assertCountEquals(1)
        val model = compose.onNodeWithTag("assistant-model").fetchSemanticsNode().boundsInRoot
        val parent = compose.onNodeWithTag("assistant-message").fetchSemanticsNode().boundsInRoot
        val more = compose.onNodeWithContentDescription(app.getString(R.string.chat_more_actions)).fetchSemanticsNode().boundsInRoot
        assertTrue("model should precede image actions", model.bottom < more.top)
        assertTrue("model exceeds document width", model.right <= parent.right)
        compose.onRoot().captureRoboImage("build/outputs/rc7-image-label.png")
        file.delete()
    }
    @Test fun toolsSelectSlotsWithoutInsertingToolNames() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var chosen = ""; var inserted = ""; var dismissed = false
        val actions = ComposerActions({ inserted = it }, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, { chosen = it })
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { ToolsSheet(ChatUiState(), actions, { dismissed = true }) } } }
        val image = app.getString(R.string.tools_create_image)
        val video = app.getString(R.string.tools_create_video)
        val research = app.getString(R.string.tools_deep_research)
        compose.onNodeWithText(image).assertIsDisplayed()
        compose.onNodeWithText(video).assertIsDisplayed()
        compose.onNodeWithText(research).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals("research", chosen); assertEquals("", inserted); assertTrue(dismissed)
    }
    @Test fun videoHasOneBoundedModelLabelAboveResultAndDetailsRemainClickable() {
        val message = dev.flak.ai.data.Message(conversationId = "c", role = "assistant", created = 1,
            model = "vendor/very-long-video-model-name-".repeat(8), provider = "OpenRouter",
            meta = """{"mode":"video","video":"video/mp4|/missing-fixture.mp4"}""")
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) {
            AssistantMessage(ChatItem.Assistant(message, emptyList(), true), false, {}, {}, {}, {}, {})
        } } }
        compose.onAllNodesWithTag("assistant-model").assertCountEquals(1)
        val label = compose.onNodeWithTag("assistant-model").fetchSemanticsNode().boundsInRoot
        val result = compose.onNodeWithTag("generated-video").fetchSemanticsNode().boundsInRoot
        val parent = compose.onNodeWithTag("assistant-message").fetchSemanticsNode().boundsInRoot
        assertTrue(label.bottom <= result.top); assertTrue(label.right <= parent.right)
        compose.onRoot().captureRoboImage("build/outputs/rc7-video-label.png")
        compose.onNodeWithTag("assistant-model").performClick()
        compose.onNodeWithText("OpenRouter", substring = true).assertExists()
    }
    @Test fun expandingPresetsKeepsToolsSheetHeightStable() {
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) {
            ToolsSheet(ChatUiState(), ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {}), {})
        } } }
        val before = compose.onNodeWithTag("tools-scroll").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("image-tool-config").performClick()
        compose.waitForIdle()
        val after = compose.onNodeWithTag("tools-scroll").fetchSemanticsNode().boundsInRoot
        assertEquals(before.top, after.top, 1f); assertEquals(before.height, after.height, 1f)
        compose.onNodeWithTag("image-tool-config-content").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/rc7-tools-expanded.png")
    }
    @Test fun textHasOneShortModelLabelAboveAnswer() {
        val message = dev.flak.ai.data.Message(conversationId = "c", role = "assistant", created = 1,
            model = "vendor/short-model", provider = "OpenRouter", text = "A selectable answer")
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) {
            AssistantMessage(ChatItem.Assistant(message, emptyList(), true), false, {}, {}, {}, {}, {})
        } } }
        compose.onAllNodesWithTag("assistant-model").assertCountEquals(1)
        compose.onNodeWithTag("assistant-model").assertTextEquals("short-model")
        val label = compose.onNodeWithTag("assistant-model").fetchSemanticsNode().boundsInRoot
        val answer = compose.onNodeWithTag("assistant-content").fetchSemanticsNode().boundsInRoot
        assertTrue(label.bottom <= answer.top)
        compose.onRoot().captureRoboImage("build/outputs/rc7-text-label.png")
    }
}
