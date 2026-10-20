package dev.flak.ai

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ROOM-06 (Pixel 10 rc.15): an empty shared chat said «Юля, Ксюша готовий до роботи», offered «Оберіть текстову модель»
 * (each member speaks with her own model; a room sends without one), «Запитайте Юля, Ксюша» and an empty avatar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class RoomLandingUiTest {
    @get:Rule val compose = createComposeRule()
    private val actions = ComposerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, null, {})
    private val callbacks = ChatCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {})

    private fun show(state: ChatUiState, flow: RoomFlow? = null, draft: String = "") = compose.setContent { FlakTheme {
        androidx.compose.runtime.CompositionLocalProvider(LocalRoomFlow provides flow) {
            Box(Modifier.size(411.dp, 923.dp)) { ChatScreen(state, draft, 0, actions, callbacks, {}, {}, { _, _ -> }, {}, {}, { _, _ -> }) }
        }
    } }

    private val room = Conversation(id = "r", title = "Юля, Ксюша", type = ConversationType.ROOM.name,
        chatConfig = dev.flak.ai.data.ChatConfig(room = dev.flak.ai.data.RoomSetup(listOf("y", "k"), autonomous = true)).toJson())
    private fun said(text: String) = dev.flak.ai.data.Message(id = "m", conversationId = "r", role = "assistant", text = text, status = "Completed",
        meta = org.json.JSONObject().put(dev.flak.ai.domain.ROOM_SPEAKER_META, org.json.JSONObject().put("id", "y").put("name", "Юля")).toString())

    /** ROOM-12: «Зупинити чат» is in sight while they talk, above the composer, and stops them. */
    @Test fun whileTheyTalkTheStopButtonIsInSight() {
        var stopped = false
        show(ChatUiState(conversation = room, ownerType = ConversationType.ROOM, agentName = "Юля, Ксюша", messages = listOf(said("Ну привіт"))),
            RoomFlow(talking = true, stop = { stopped = true }, resume = {}))
        compose.onNodeWithTag("room-stop").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(stopped) }
        val button = compose.onNodeWithTag("room-stop").fetchSemanticsNode().boundsInRoot
        val composer = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("above the composer: $button / $composer", button.bottom <= composer.top + 1)
    }

    /** ROOM-12: stopped on a member's line, the room can go on; nothing when it waits for the user. */
    @Test fun stoppedTheyCanGoOn() {
        var resumed = false
        show(ChatUiState(conversation = room, ownerType = ConversationType.ROOM, agentName = "Юля, Ксюша", messages = listOf(said("Ну привіт"))),
            RoomFlow(talking = false, stop = {}, resume = { resumed = true }))
        val at = compose.onNodeWithTag("room-resume").assertExists().fetchSemanticsNode().let { it.boundsInRoot.toString() + " " + it.size }
        assertTrue("shown: $at", compose.onNodeWithTag("room-resume").fetchSemanticsNode().size.height > 0)
        compose.onNodeWithTag("room-resume").performClick()
        compose.runOnIdle { assertTrue(resumed) }
    }

    /** ROOM-10: the user writes while a member types: Send, not Stop. */
    @Test fun theUserWritesWhileAMemberTypes() {
        // A member typing runs the writing row's endless animation: frames by hand, or the test never sees the screen settle.
        compose.mainClock.autoAdvance = false
        show(ChatUiState(conversation = room, ownerType = ConversationType.ROOM, agentName = "Юля, Ксюша", running = true, messages = listOf(said("Ну"))),
            RoomFlow(talking = true, stop = {}, resume = {}), draft = "а я тут")
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Send").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("Stop generating").assertDoesNotExist()
    }

    @Test fun anEmptyRoomNamesItsMembersAndAsksForNoModel() {
        show(ChatUiState(conversation = Conversation(id = "r", title = "Юля, Ксюша", type = ConversationType.ROOM.name),
            ownerType = ConversationType.ROOM, agentName = "Юля, Ксюша", model = null))
        compose.onNodeWithText("In the room: Юля, Ксюша").assertIsDisplayed()
        compose.onNodeWithText("Юля, Ксюша is ready", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("landing-pick-model").assertDoesNotExist()
        compose.onNodeWithTag("landing-model").assertDoesNotExist()
        compose.onNodeWithText("Write to the room").assertIsDisplayed()
        compose.onNodeWithTag("active-context-pill").assertIsDisplayed()
    }

    @Test fun aCharacterChatWithoutAModelStillOffersTheChoice() {
        show(ChatUiState(conversation = Conversation(id = "c", title = "Юля", type = ConversationType.CHARACTER.name, ownerId = "o"),
            ownerType = ConversationType.CHARACTER, agentName = "Юля", model = null))
        compose.onNodeWithTag("landing-pick-model").assertIsDisplayed()
        compose.onNodeWithText("In the room", substring = true).assertDoesNotExist()
    }
}
