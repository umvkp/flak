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
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.onNodeWithTag
import dev.flak.ai.ui.chat.ComposerMode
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
    /** A character chat keeps the field and the keyboard for the next line (RC6). */
    @Test fun repeatedSendsKeepTheSameFocusedField() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var draft by mutableStateOf("hello")
        var generation by mutableIntStateOf(0)
        val actions = ComposerActions({ draft = it }, { draft = ""; generation++ }, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        val character = dev.flak.ai.data.Conversation(type = dev.flak.ai.data.ConversationType.CHARACTER.name)
        compose.setContent { FlakTheme { Composer(ChatUiState(conversation = character), draft, generation, actions) } }
        val field = compose.onNodeWithContentDescription(app.getString(R.string.chat_message_field))
        field.performClick().assertIsFocused()
        val fieldId = field.fetchSemanticsNode().id
        repeat(10) { index ->
            compose.onNodeWithContentDescription(app.getString(R.string.chat_send)).performClick()
            compose.waitForIdle()
            field.assertIsFocused().assertTextEquals("")
            assertEquals(fieldId, field.fetchSemanticsNode().id)
            if (index < 9) field.performTextInput("next $index")
        }
    }
    /**
     * A project or an agent chat lets the keyboard go after Send, as the main chat does (UI-16, the user: «щоб всюди однотипно було»);
     * a character chat and a room keep it. How the main chat lets it go is checked on the whole screen (`SendScrollUiTest`): a bare
     * composer has nothing else to give the focus to.
     */
    @Test fun aProjectAndAnAgentChatLetTheKeyboardGoAfterSend() {
        listOf(null, dev.flak.ai.data.ConversationType.MAIN, dev.flak.ai.data.ConversationType.PROJECT, dev.flak.ai.data.ConversationType.AGENT)
            .forEach { assertTrue("$it", letsKeyboardGoAfterSend(it)) }
        listOf(dev.flak.ai.data.ConversationType.CHARACTER, dev.flak.ai.data.ConversationType.ROOM)
            .forEach { assertFalse("$it", letsKeyboardGoAfterSend(it)) }
    }
    /** Web is switched in the chat settings sheet only; the composer shows no "Web ×" chip in any chat type. */
    @Test fun composerHasNoWebChipWhileWebIsOn() {
        val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) { Composer(ChatUiState(web = true, canWeb = true, reasoning = "high"), "", 0, actions) } } }
        compose.onAllNodesWithText("Web", substring = false).assertCountEquals(0)
        compose.onAllNodesWithText("Веб", substring = false).assertCountEquals(0)
        compose.onNodeWithText("high", substring = true, ignoreCase = true).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/composer-no-web-chip.png")
    }
    @Test fun unchangedPromptStillDisplaysAndCopiesFinalText() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        compose.setContent { FlakTheme { Surface { PromptInspectorPanel(PromptInspection("Original prompt", null, "", "Original prompt", emptyMap()), true) } } }
        compose.onNodeWithTag("final-prompt-text").assertTextEquals("Original prompt").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.chat_pi_copy_final)).performClick()
        assertEquals("Original prompt", app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
    }
    @Test fun longFinalPromptRemainsVisibleAndCopiesExactly() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val prompt = (1..100).joinToString("\n") { "Scene detail $it: natural daylight and accurate hands." }
        compose.setContent { FlakTheme { Surface { PromptInspectorPanel(PromptInspection("Short request", null, "", prompt, mapOf("FACE" to 1)), true) } } }
        compose.onNodeWithTag("final-prompt-text").assertExists()
        compose.onNodeWithText(app.getString(R.string.chat_pi_copy_final)).performScrollTo().performClick()
        assertEquals(prompt, app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
    }
    /**
     * The inspector sheet must size itself from the dialog's own constraints, never from Activity
     * configuration: a configuration-derived cap that ignores the dialog's real (IME-shrunk) height
     * fed height -> anchor -> offset -> inset back into Material's measurement and made the open
     * sheet oscillate vertically on device. Bounded + identical across consecutive idle passes.
     */
    @Test fun inspectorSheetStaysBoundedAndStillAcrossIdlePasses() {
        val prompt = (1..120).joinToString("\n") { "Scene detail $it: natural daylight and accurate hands." }
        compose.setContent { FlakTheme { Surface { PromptInspectorPanel(PromptInspection("Short request", null, "", prompt, emptyMap()), true) } } }
        compose.waitForIdle()
        val inspector = compose.onNodeWithTag("prompt-inspector")
        val first = inspector.fetchSemanticsNode().boundsInRoot
        assertTrue("sheet content must fit the 923dp test window", first.height <= 923f + 1f)
        repeat(3) {
            compose.waitForIdle()
            val again = inspector.fetchSemanticsNode().boundsInRoot
            assertEquals("sheet must not move without input", first.top, again.top, 0.5f)
            assertEquals(first.height, again.height, 0.5f)
        }
        compose.onNodeWithTag("final-prompt-text").assertExists()
    }
    @Test fun inspectorUsesPromptActuallySentRatherThanAnEarlierAdaptation() {
        val visual = org.json.JSONObject().put("rawRequest", "user request")
            .put("prompt", "final provider prompt")
            .put("adaptation", org.json.JSONObject().put("adapted", "older adaptation"))
            .put("referenceTags", org.json.JSONObject().put("FACE", 1))
        val inspection = PromptInspection.from(visual, null)!!
        assertEquals("final provider prompt", inspection.final)
        assertEquals(1, inspection.referenceCount)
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
        val actions = ComposerActions({ inserted = it }, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, { chosen = it })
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
    /** «Модель чату» is the first tool, shows the current model and opens the per-chat text picker. */
    @Test fun chatModelIsTheFirstToolAndOpensTheTextModelPicker() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var chosen = ""; var dismissed = false
        val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, { chosen = it })
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { ToolsSheet(ChatUiState(), actions, { dismissed = true }) } } }
        val chatModel = compose.onNodeWithText(app.getString(R.string.tools_chat_model)).assertIsDisplayed()
        val modelTop = compose.onNodeWithText(app.getString(R.string.tools_chat_model)).fetchSemanticsNode().boundsInRoot.top
        val imageTop = compose.onNodeWithText(app.getString(R.string.tools_create_image)).fetchSemanticsNode().boundsInRoot.top
        assertTrue("Модель чату comes before Створити зображення", modelTop < imageTop)
        compose.onNodeWithText(app.getString(R.string.chat_pick_text_model)).assertIsDisplayed()
        chatModel.performClick()
        compose.waitForIdle()
        assertEquals("text", chosen); assertTrue(dismissed)
    }

    /** Menu design system: the active tool is marked selected; the others are not. */
    @Test fun theActiveToolRowIsVisiblySelected() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { ToolsSheet(ChatUiState(mode = ComposerMode.RESEARCH), actions, {}) } } }
        compose.onNodeWithTag("tool-card-${app.getString(R.string.tools_deep_research)}").assertIsSelected()
        compose.onNodeWithTag("tool-card-${app.getString(R.string.tools_create_image)}").assertIsNotSelected()
        compose.onNodeWithTag("tool-card-${app.getString(R.string.tools_chat_model)}").assertIsNotSelected()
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
    /**
     * Pixel 10 rc.9: the sheet's height was frozen at the collapsed layout, so the opened presets
     * got a sliver — «Автоматично» in view, the other presets and «Deep Research» under the edge.
     * Opened, the sheet grows to show every preset (it is far below 85% of the screen), and it
     * settles: two later measurements agree.
     */
    @Test fun openedPresetsAreAllInViewAndTheSheetSettles() {
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) {
            ToolsSheet(ChatUiState(imageRoutingMode = dev.flak.ai.data.ImageRoutingMode.SEPARATE_GENERATOR),
                ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {}), {})
        } } }
        compose.waitForIdle()
        val before = compose.onNodeWithTag("tools-scroll").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("image-tool-config").performClick()
        compose.waitForIdle()
        val sheet = compose.onNodeWithTag("tools-scroll").fetchSemanticsNode().boundsInRoot
        assertTrue("the sheet grew for the presets (${before.height} → ${sheet.height})", sheet.height > before.height + 100f)
        val content = compose.onNodeWithTag("image-tool-config-content").fetchSemanticsNode().boundsInRoot
        assertTrue("every preset is inside the sheet: content ${content.bottom} ≤ sheet ${sheet.bottom}", content.bottom <= sheet.bottom + 1f)
        assertTrue("and inside the window", sheet.bottom <= 923f * compose.density.density + 1f)
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val settled = compose.onNodeWithTag("tools-scroll").fetchSemanticsNode().boundsInRoot
        assertEquals(sheet.height, settled.height, 1f)
        compose.onRoot().captureRoboImage("build/outputs/rc10-tools-presets-open.png")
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
