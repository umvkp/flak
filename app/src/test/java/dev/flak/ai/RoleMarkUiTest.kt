package dev.flak.ai

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.LocalModelOwnMark
import dev.flak.ai.ui.chat.LocalRoleMark
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A reply FlaK holds to be the model (Lina's in-role teasing was judged so, 2026-10-10) is said so in a
 * character chat and can be marked back as the character's words; a refusal FlaK missed can be marked
 * as the model's. Outside a character chat nothing of this shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk")
class RoleMarkUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aJudgedReplyIsSaidSoAndCanBeMarkedAsTheCharactersWords() {
        val marks = mutableListOf<Boolean>()
        val judged = Message(conversationId = "c", role = "assistant", text = "Ти забагато думаєш 😏",
            meta = JSONObject().put(dev.flak.ai.domain.OUT_OF_ROLE_META, "extraction").toString())
        compose.setContent {
            FlakTheme { CompositionLocalProvider(LocalRoleMark provides { _, model -> marks += model }) {
                AssistantMessage(ChatItem.Assistant(judged, emptyList(), true), false, {}, {}, {}, {}, {})
            } }
        }
        // Diagnostics, not a caption under the character's words (2026-10-13).
        compose.onNodeWithTag("out-of-role-caption").assertDoesNotExist()
        compose.onNodeWithContentDescription("Більше дій").performClick()
        compose.onNodeWithText("Це слова персонажа").performClick()
        assertEquals(listOf(false), marks)
    }

    @Test fun aMissedRefusalCanBeMarkedAsTheModels() {
        val marks = mutableListOf<Boolean>()
        val missed = Message(conversationId = "c", role = "assistant", text = "Бо це моя межа, Олег.")
        compose.setContent {
            FlakTheme { CompositionLocalProvider(LocalRoleMark provides { _, model -> marks += model }) {
                AssistantMessage(ChatItem.Assistant(missed, emptyList(), true), false, {}, {}, {}, {}, {})
            } }
        }
        compose.onNodeWithTag("out-of-role-caption").assertDoesNotExist()
        compose.onNodeWithContentDescription("Більше дій").performClick()
        compose.onNodeWithText("Модель вийшла з ролі").performClick()
        assertEquals(listOf(true), marks)
    }

    @Test fun outsideACharacterChatNothingShows() {
        val judged = Message(conversationId = "c", role = "assistant", text = "Відповідь",
            meta = JSONObject().put(dev.flak.ai.domain.OUT_OF_ROLE_META, "extraction").toString())
        compose.setContent { FlakTheme { AssistantMessage(ChatItem.Assistant(judged, emptyList(), true), false, {}, {}, {}, {}, {}) } }
        compose.onNodeWithTag("out-of-role-caption").assertDoesNotExist()
        compose.onNodeWithContentDescription("Більше дій").performClick()
        compose.onNodeWithText("Це слова персонажа").assertDoesNotExist()
    }

    /** The model's own addition (docs/CHARACTER_OWN_ADDITIONS_AUDIT.md) is said so and can be kept as the character's development. */
    @Test fun aModelsOwnAdditionIsSaidSoAndCanBeKeptAsDevelopment() {
        val kept = mutableListOf<String>()
        val added = Message(conversationId = "c", role = "assistant", text = "Сідаю... ти ж знаєш, як я тебе кохаю 💕",
            meta = JSONObject().put(dev.flak.ai.domain.MODEL_OWN_META, "extraction").toString())
        compose.setContent {
            FlakTheme { CompositionLocalProvider(LocalRoleMark provides { _, _ -> }, LocalModelOwnMark provides { m -> kept += m.id }) {
                AssistantMessage(ChatItem.Assistant(added, emptyList(), true), false, {}, {}, {}, {}, {})
            } }
        }
        compose.onNodeWithTag("model-own-caption").assertDoesNotExist()
        compose.onNodeWithText("Модель додала це від себе", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Більше дій").performClick()
        compose.onNodeWithText("Це розвиток персонажа").performClick()
        assertEquals(listOf(added.id), kept)
    }

    @Test fun outsideACharacterChatNoAdditionMarkShows() {
        val added = Message(conversationId = "c", role = "assistant", text = "Відповідь",
            meta = JSONObject().put(dev.flak.ai.domain.MODEL_OWN_META, "extraction").toString())
        compose.setContent { FlakTheme { AssistantMessage(ChatItem.Assistant(added, emptyList(), true), false, {}, {}, {}, {}, {}) } }
        compose.onNodeWithTag("model-own-caption").assertDoesNotExist()
    }

    /**
     * «Модель додала це від себе: не стає рисою персонажа» under a tender line of a scene (Character 1, Pixel 10, 2026-10-13): the
     * mark is FlaK's diagnostics, in the reply's model sheet (tap the model name), never in the chat.
     */
    @Test fun theMarkIsInTheModelSheetNotUnderTheReply() {
        val added = Message(conversationId = "c", role = "assistant", text = "У мене теж не рівно стукає", model = "deepseek/deepseek-v4.1-flash", provider = "OpenRouter",
            meta = JSONObject().put(dev.flak.ai.domain.MODEL_OWN_META, "extraction").toString())
        compose.setContent {
            FlakTheme { CompositionLocalProvider(LocalRoleMark provides { _, _ -> }, LocalModelOwnMark provides { _ -> }) {
                AssistantMessage(ChatItem.Assistant(added, emptyList(), true), false, {}, {}, {}, {}, {})
            } }
        }
        compose.onNodeWithText("Модель додала це від себе", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("assistant-model").performClick()
        compose.onNodeWithTag("model-identity-flak-mark", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Модель додала це від себе", substring = true).assertExists()
    }
}
