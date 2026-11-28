package dev.flak.ai

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.Message
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class ChatHeaderRegressionTest {
    @get:Rule val compose = createComposeRule()
    private val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
    private val callbacks = ChatCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {})

    @Test fun headerIsCompactAndMessagesAndComposerRemainVisibleAfterSwitch() {
        val character = Conversation(id = "c", title = "Character 2", type = "CHARACTER", ownerId = "owner")
        var state by mutableStateOf(ChatUiState(conversation = character, ownerType = ConversationType.CHARACTER,
            messages = listOf(Message(id = "m", conversationId = "c", role = "assistant", text = "Visible history"))))
        compose.setContent { FlakTheme {
            Box(Modifier.size(411.dp, 923.dp)) {
                ChatScreen(state, "", 0, actions, callbacks, {}, {}, { _, _ -> }, {}, {}, { _, _ -> })
            }
        } }
        compose.onNodeWithTag("active-context-pill").assertIsDisplayed()
        // Markdown uses a native selectable TextView, not a Compose Text semantics node.
        compose.onNodeWithTag("assistant-bubble").assertIsDisplayed()
        val finishedBubble = compose.onNodeWithTag("assistant-bubble").fetchSemanticsNode().boundsInRoot
        assertTrue("Assistant bubble should hug its text: $finishedBubble", finishedBubble.height < 200f)
        compose.runOnIdle { state = state.copy(messages = listOf(Message(id = "m", conversationId = "c", role = "assistant",
            text = "Visible history", status = GenerationState.Streaming.name))) }
        compose.onNodeWithTag("assistant-bubble").assertIsDisplayed()
        val streamingBubble = compose.onNodeWithTag("assistant-bubble").fetchSemanticsNode().boundsInRoot
        assertTrue("Streaming bubble should hug its text: $streamingBubble", streamingBubble.height < 200f)
        compose.onNodeWithTag("composer").assertIsDisplayed()
        val header = compose.onNodeWithTag("chat-header").fetchSemanticsNode().boundsInRoot
        val composer = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("Header expanded into viewport: $header", header.height < 200f)
        assertTrue("Header centered: $header", header.top < 200f)
        assertTrue(composer.top > header.bottom)
        compose.runOnIdle { state = state.copy(conversation = Conversation(id = "main"), ownerType = ConversationType.MAIN) }
        compose.onNodeWithTag("active-context-pill").assertDoesNotExist()
        compose.onNodeWithTag("composer").assertIsDisplayed()
    }
    /**
     * UI-29 (the user, 2026-10-22, Pixel 10: «частина повідомлення перекривається верхньою панеллю»), changed by UI-59 (the user's
     * ChatGPT screenshot, 2026-11-02: the controls float over the text): the list runs from the screen's top under the bar, its first
     * message starts below the bar, and what scrolls under the bar fades out 20 dp under it — no hard edge cuts a line. Only when
     * there are messages.
     */
    @Test fun theListRunsUnderTheFloatingBarAndFadesBelowIt() {
        var state by mutableStateOf(ChatUiState(conversation = Conversation(id = "c", title = "Character 1", type = "CHARACTER", ownerId = "o"),
            ownerType = ConversationType.CHARACTER, messages = (1..30).map { Message(id = "m$it", conversationId = "c", role = if (it % 2 == 0) "assistant" else "user",
                text = "Рядок $it: Ти просто перевіряєш, чи я не зникла? Я тут, нікуди не ділась.", created = it.toLong()) }))
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp)) { ChatScreen(state, "", 0, actions, callbacks, {}, {}, { _, _ -> }, {}, {}, { _, _ -> }) } } }
        compose.waitForIdle()
        val header = compose.onNodeWithTag("chat-header").fetchSemanticsNode().boundsInRoot
        val list = compose.onNodeWithTag("chat-list").fetchSemanticsNode().boundsInRoot
        val fade = compose.onNodeWithTag("list-top-fade", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the list runs under the bar: header=$header list=$list", list.top <= header.top)
        // The controls are 44 dp; the row may be a touch target taller (the character's pill), its extra height transparent.
        assertTrue("the fade covers the bar and runs on under it: header=$header fade=$fade", fade.bottom >= header.bottom + 12f * compose.density.density)
        assertTrue(fade.top <= header.top)
        // At the conversation's beginning its first line is below the bar, never under it.
        compose.onNodeWithTag("chat-list").performScrollToIndex(0)
        compose.waitForIdle()
        val first = compose.onNodeWithText("Рядок 1:", substring = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the first message starts below the bar: header=$header first=$first", first.top >= header.bottom)
        compose.runOnIdle { state = state.copy(messages = emptyList()) }
        compose.onNodeWithTag("list-top-fade", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun compactContextPillHugsShortNameAndGenerationCanvasRestoresApprovedSize() {
        val state = ChatUiState(
            conversation = Conversation(id = "c", title = "Character 2", type = "CHARACTER", ownerId = "owner"),
            ownerType = ConversationType.CHARACTER,
        )
        var panelSide = 0.dp
        compose.setContent {
            FlakTheme {
                Box(Modifier.size(411.dp, 923.dp)) {
                    ChatScreen(state, "", 0, actions, callbacks, {}, {}, { _, _ -> }, {}, {}, { _, _ -> })
                    panelSide = rememberImagePanelSide(379.dp)
                }
            }
        }
        compose.waitForIdle()
        val density = compose.density.density
        val pill = compose.onNodeWithTag("active-context-pill").fetchSemanticsNode().boundsInRoot
        val actionsSurface = compose.onNodeWithTag("chat-header-actions-surface").fetchSemanticsNode().boundsInRoot
        assertTrue("short pill width should hug name (<170dp), got ${pill.width / density}dp", pill.width < 170f * density)
        assertTrue("compact pill height <= 44dp, got ${pill.height / density}dp", pill.height <= 44f * density + 1f)
        assertTrue("pill should leave gap before header actions: pillRight=${pill.right} actionsLeft=${actionsSurface.left}",
            pill.right < actionsSurface.left - 16f * density)
        assertEquals("the approved panel × 0.8 on 411x923 (UI-77)", 288f, panelSide.value, 0.5f)
    }

    @Test fun generationCanvasRestoresApprovedSizeAcrossScreenSizesAndDpis() {
        var screenW by mutableIntStateOf(411)
        var screenH by mutableIntStateOf(923)
        var densityScale by mutableFloatStateOf(3f)
        var measuredSide = 0.dp
        compose.setContent {
            val baseConfig = androidx.compose.ui.platform.LocalConfiguration.current
            val customConfig = remember(screenW, screenH) {
                android.content.res.Configuration(baseConfig).apply {
                    screenWidthDp = screenW
                    screenHeightDp = screenH
                }
            }
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalConfiguration provides customConfig,
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(densityScale),
            ) {
                FlakTheme {
                    Box(Modifier.wrapContentSize(unbounded = true)) {
                        BoxWithConstraints(Modifier.requiredWidth((screenW - 32).dp)) {
                            measuredSide = rememberImagePanelSide(maxWidth)
                            GenerationCanvas(GenerationPhase.GENERATING, measuredSide)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        // 1. Standard Pixel-class screen (411x923 @ 3x): 288x384 dp portrait 3:4 canvas (UI-77).
        val standardBounds = compose.onNodeWithTag("generation-canvas").fetchSemanticsNode().boundsInRoot
        assertEquals(288f, measuredSide.value, 0.5f)
        assertEquals("portrait 3:4 generation canvas at 3x DPI", 0.75f, standardBounds.width / standardBounds.height, 0.02f)
        assertEquals(288f * 3f, standardBounds.width, 2f)
        assertEquals(384f * 3f, standardBounds.height, 2f)

        // 2. Compact phone (360x640 @ 2x): scales safely to height * 0.42f * 0.8f while keeping 3:4 portrait ratio.
        compose.runOnIdle { screenW = 360; screenH = 640; densityScale = 2f }
        compose.waitForIdle()
        val compactBounds = compose.onNodeWithTag("generation-canvas").fetchSemanticsNode().boundsInRoot
        assertEquals(640f * 0.42f * 0.8f, measuredSide.value, 0.5f)
        assertEquals("portrait 3:4 generation canvas at 2x DPI", 0.75f, compactBounds.width / compactBounds.height, 0.02f)

        // 3. Large tablet (800x1200 @ 2.5x): caps cleanly at 360dp × 0.8 in 3:4 portrait aspect.
        compose.runOnIdle { screenW = 800; screenH = 1200; densityScale = 2.5f }
        compose.waitForIdle()
        val tabletBounds = compose.onNodeWithTag("generation-canvas").fetchSemanticsNode().boundsInRoot
        assertEquals(288f, measuredSide.value, 0.5f)
        assertEquals("portrait 3:4 generation canvas at 2.5x DPI", 0.75f, tabletBounds.width / tabletBounds.height, 0.02f)
    }

    /**
     * UI-77 (9.3.16): balanced 80 % chat photo width (288×384 dp for portrait 3:4 on 411×923) matching the generation canvas without layout jumps.
     */
    @Test fun aChatPhotoIsSeventyPercentOfTheApprovedPanel() {
        val file = java.io.File.createTempFile("portrait", ".png").apply { deleteOnExit() }
        val bmp = android.graphics.Bitmap.createBitmap(300, 400, android.graphics.Bitmap.Config.ARGB_8888)
        file.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        compose.setContent { FlakTheme { Box(Modifier.size(411.dp, 923.dp).padding(16.dp)) { GeneratedGrid(listOf("image/png|${file.absolutePath}"), {}) } } }
        compose.waitUntil(timeoutMillis = 5_000L) {
            val b = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
            b.height > 0f && kotlin.math.abs(b.width / b.height - 0.75f) <= 0.02f
        }
        val density = compose.density.density
        val b = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
        assertEquals("width 360 × 0.8", 288f, b.width / density, 1f)
        assertEquals("height 480 × 0.8", 384f, b.height / density, 1f)
    }

    @Test fun generatedGridMatchesExactImageAspectRatiosWithoutSideBars() {
        fun writePng(name: String, w: Int, h: Int): String {
            val file = java.io.File.createTempFile(name, ".png")
            file.deleteOnExit()
            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            file.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            return "image/png|${file.absolutePath}"
        }
        val portrait = writePng("portrait", 300, 400)
        val landscape = writePng("landscape", 400, 300)
        val square = writePng("square", 300, 300)
        var current by mutableStateOf(listOf(portrait))
        compose.setContent {
            FlakTheme {
                Box(Modifier.size(411.dp, 923.dp).padding(16.dp)) {
                    GeneratedGrid(current, {})
                }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000L) {
            val b = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
            b.height > 0f && kotlin.math.abs(b.width / b.height - 0.75f) <= 0.02f
        }
        val pBounds = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
        assertEquals("portrait 3:4 renders with exact 3:4 box ratio (no side bars)", 0.75f, pBounds.width / pBounds.height, 0.02f)

        compose.runOnIdle { current = listOf(landscape) }
        compose.waitUntil(timeoutMillis = 5_000L) {
            val b = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
            b.height > 0f && kotlin.math.abs(b.width / b.height - 4f / 3f) <= 0.02f
        }
        val lBounds = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
        assertEquals("landscape 4:3 renders with exact 4:3 box ratio (no top/bottom bars)", 4f / 3f, lBounds.width / lBounds.height, 0.02f)

        compose.runOnIdle { current = listOf(square) }
        compose.waitUntil(timeoutMillis = 5_000L) {
            val b = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
            b.height > 0f && kotlin.math.abs(b.width / b.height - 1f) <= 0.02f
        }
        val sBounds = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
        assertEquals("square 1:1 renders with exact 1:1 box ratio", 1f, sBounds.width / sBounds.height, 0.02f)
    }
}
