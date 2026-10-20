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

    private fun show(state: ChatUiState) = compose.setContent { FlakTheme {
        Box(Modifier.size(411.dp, 923.dp)) { ChatScreen(state, "", 0, actions, callbacks, {}, {}, { _, _ -> }, {}, {}, { _, _ -> }) }
    } }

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
