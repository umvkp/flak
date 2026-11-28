package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.LocalBrandedWaiting
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FLAK-01 (the user, 2026-10-22: «Якщо відмову повертає зовнішня модель, покажи це як обмеження провайдера. Не приписуй його самому
 * Flak»; «Не маскуй обмеження провайдера під технічну помилку Flak»). A reply the provider ended with its own refusal or safety
 * finish said so only in «Деталі»: under a cut answer the main chat showed nothing, and the cut read as FlaK's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class ProviderLimitCaptionUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun reply(finish: String) = Message(id = "r-$finish", conversationId = "c", role = "assistant", text = "Ось що я можу сказати про це", status = "Completed",
        created = 1, meta = JSONObject().put("finishReason", finish).put("servedBy", "DeepInfra").toString())

    private fun show(message: Message, mainChat: Boolean) = compose.setContent {
        FlakTheme { CompositionLocalProvider(LocalBrandedWaiting provides mainChat) { AssistantMessage(ChatItem.Assistant(message, emptyList(), true), false, {}, {}, {}, {}, {}) } }
    }

    @Test fun aProviderRefusalIsSaidAsTheProvidersLimitInTheMainChat() {
        show(reply("content_filter"), mainChat = true)
        compose.waitForIdle()
        compose.onNodeWithTag("provider-stopped").assertTextContains("не FlaK", substring = true)
        compose.onNodeWithTag("provider-stopped").assertTextContains("content_filter · DeepInfra", substring = true)
    }

    @Test fun aCharactersReplyAndAnOrdinaryFinishGetNoCaption() {
        show(reply("content_filter"), mainChat = false)
        compose.waitForIdle()
        assertTrue("a character's stays in its model sheet", compose.onAllNodesWithTag("provider-stopped").fetchSemanticsNodes().isEmpty())
    }

    @Test fun anOrdinaryFinishGetsNoCaption() {
        show(reply("stop"), mainChat = true)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("provider-stopped").fetchSemanticsNodes().isEmpty())
    }
}
