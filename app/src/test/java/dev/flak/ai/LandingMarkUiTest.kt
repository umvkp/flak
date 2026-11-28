package dev.flak.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.ConversationType
import dev.flak.ai.ui.chat.ChatCallbacks
import dev.flak.ai.ui.chat.ChatUiState
import dev.flak.ai.ui.chat.LANDING_OPTICAL_CENTER
import dev.flak.ai.ui.chat.Landing
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** UI-44: a new main chat opens on FlaK's mark, dim and centred, as Grok's does; every new chat, a character's, an agent's, a project's or a room's too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandingMarkUiTest {
    @get:Rule val compose = createComposeRule()

    private fun show(state: ChatUiState) {
        compose.setContent {
            FlakTheme(mode = "Dark") {
                Box(Modifier.size(411.dp, 800.dp).background(MaterialTheme.colorScheme.background)) {
                    Landing(state, ChatCallbacks(null, {}, {}, {}, {}, {}, {}, {}, {}, {}), { _, _ -> })
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun aNewMainChatShowsTheMarkCentredAndNoGreeting() {
        show(ChatUiState(hasProviders = true))
        val mark = compose.onNodeWithTag("landing-mark").fetchSemanticsNode().boundsInRoot
        val d = compose.density.density
        assertEquals("centred across the screen", 411f / 2, (mark.left + mark.right) / 2 / d, 1f)
        assertEquals("at the landing's optical centre", 800 * LANDING_OPTICAL_CENTER, (mark.top + mark.bottom) / 2 / d, 2f)
        // UI-45: the user, 2026-10-31: «лого в чаті зроби більшим».
        assertEquals("96 dp tall", 96f, (mark.bottom - mark.top) / d, 1f)
        compose.onAllNodesWithText("Привіт", substring = true).assertCountEquals(0)
        compose.onRoot().captureRoboImage("build/outputs/landing-mark-dark.png")
    }

    // The user, 2026-10-30, of Character 1's new chat («Привіт / Character 1 на звʼязку») beside Grok's: «чому бляха немає логотипа в чатах».
    @Test fun everyNewChatShowsTheMarkAndNoWords() {
        val states = listOf(
            ChatUiState(hasProviders = true, agentName = "Character 1", ownerType = ConversationType.CHARACTER),
            ChatUiState(hasProviders = true, agentName = "Марк", ownerType = ConversationType.AGENT),
            ChatUiState(hasProviders = true, agentName = "Character 2, Character 1", ownerType = ConversationType.ROOM),
            ChatUiState(hasProviders = true, projectName = "Лабораторія"),
        )
        val shown = androidx.compose.runtime.mutableStateOf(states.first())
        compose.setContent {
            FlakTheme(mode = "Dark") { Landing(shown.value, ChatCallbacks(null, {}, {}, {}, {}, {}, {}, {}, {}, {}), { _, _ -> }) }
        }
        states.forEach { state ->
            compose.runOnIdle { shown.value = state }
            compose.waitForIdle()
            compose.onAllNodesWithTag("landing-mark").assertCountEquals(1)
            listOf("Character 1", "Марк", "Лабораторія", "Привіт").forEach { compose.onAllNodesWithText(it, substring = true).assertCountEquals(0) }
        }
    }
}
