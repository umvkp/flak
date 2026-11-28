package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * «Використання» counts the same rows as the agents' `flak_usage`: by character and by chat, and a
 * request without a provider-reported cost gets FlaK's catalog estimate shown apart from the cost.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class UsageBreakdownUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var characters: CharacterDao

    @After fun tearDown() = TestServer.reset()

    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

    @Test fun byCharacterByChatAndASeparateEstimate() {
        hilt.inject()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        runBlocking {
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val provider = Fixtures.seedProvider(dao, prefs)
            val character2 = Character(id = "yu", name = "Character 2", instructions = "")
            characters.save(character2)
            val chat = Conversation.character(character2).copy(title = "Вечір з Галею")
            dao.save(chat)
            fun raw(p: Int, c: Int, cost: Double?, turn: String) = JSONObject().put("prompt_tokens", p).put("completion_tokens", c)
                .put(dev.flak.ai.domain.UsageMath.TURN, turn).apply { cost?.let { put("cost", it) } }.toString()
            // Message «m1»: its reply and the summary it paid for; message «m2» in a chat deleted since.
            dao.save(Usage(conversationId = chat.id, provider = provider.name, model = "fireworks/ember-1", raw = raw(16_000, 150, 0.0556, "m1"), latencyMs = 1, kind = "chat"))
            dao.save(Usage(conversationId = chat.id, provider = provider.name, model = "anthropic/claude-opus-5.5", raw = raw(1_000, 100, null, "m1"), latencyMs = 1, kind = "summary"))
            // A deleted chat's usage stays: it is named, never shown as its id.
            dao.save(Usage(conversationId = "gone-chat-id", provider = provider.name, model = "fireworks/ember-1", raw = raw(500, 10, 0.001, "m2"), latencyMs = 1, kind = "chat"))
        }
        ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithContentDescription("Використання").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Використання").performClick()
        // Opus 5.5 catalog price: 1000 × $4/M + 100 × $20/M = $0.0060, for one request without a reported cost.
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithTag("usage-estimate").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("usage-estimate").assertTextContains("0.0060", substring = true).assertTextContains("1", substring = true)
        compose.onNodeWithText("$0.0566").assertExists()
        // Per message (section 6): 2 messages, 1.5 requests each; the reported cost and the estimate are averaged apart.
        compose.onNodeWithTag("usage-per-message").performScrollTo().assertTextContains("(повідомлень: 2)", substring = true)
            .assertTextContains("запитів 1.5", substring = true).assertTextContains("$0.0283", substring = true).assertTextContains("≈$0.0030", substring = true)
        compose.onNodeWithText("За персонажем").performScrollTo().performClick()
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithText("Character 2").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Без персонажа").assertExists()
        compose.onNodeWithText("За чатом").performScrollTo().performClick()
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithText("Вечір з Галею").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Видалений чат").assertExists()
        assertTrue(compose.onAllNodesWithText("gone-chat-id", substring = true).fetchSemanticsNodes().isEmpty())
    }
}
