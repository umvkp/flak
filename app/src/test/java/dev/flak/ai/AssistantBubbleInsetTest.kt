package dev.flak.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.chat.ChatSurfaceTokens
import dev.flak.ai.ui.chat.assistantBubbleWidth
import dev.flak.ai.ui.chat.userBubbleWidth
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pixel 10 screenshot (2026-10-09): a long assistant reply stopped well short of the right edge
 * (88% cap) while its left edge sat at the side inset. A long reply now reaches the column's end,
 * so both margins are the same; a short reply stays content-sized; the user bubble is unchanged.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class AssistantBubbleInsetTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aLongReplyHasEqualMarginsAndAShortOneStaysContentSized() {
        val inset = 16.dp
        compose.setContent {
            Box(Modifier.fillMaxWidth().padding(horizontal = inset).testTag("column")) {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
                    Text("Довга відповідь. ".repeat(40), Modifier.assistantBubbleWidth().testTag("long"))
                    Text("Так", Modifier.assistantBubbleWidth().testTag("short"))
                    Text("Довге повідомлення користувача. ".repeat(20), Modifier.userBubbleWidth().testTag("user"))
                }
            }
        }
        val column = compose.onNodeWithTag("column").fetchSemanticsNode().boundsInRoot
        val long = compose.onNodeWithTag("long").fetchSemanticsNode().boundsInRoot
        val rootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.right
        val left = long.left
        val right = rootWidth - long.right
        assertEquals("right margin equals left margin", left, right, 1.5f)
        assertTrue("a short reply is content-sized", compose.onNodeWithTag("short").fetchSemanticsNode().boundsInRoot.width < long.width / 3)
        val user = compose.onNodeWithTag("user").fetchSemanticsNode().boundsInRoot
        assertEquals("the user bubble keeps its cap", (column.width - 0f) * ChatSurfaceTokens.userBubbleMaxWidthFraction, user.width, 2f)
    }
}
