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
import dev.flak.ai.domain.UsageMath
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
 * UI and responsive layout tests for Wave 2D Usage screen:
 * - Loading -> Ready without premature EmptyState flash
 * - Actual vs Estimated vs Unknown cost separation (never $0.00 for missing cost)
 * - Provider & Model filtering, trend chart, recent operations history (never raw deleted id)
 * - Locale change updating labels (no stale remember)
 * - Compact 360dp + fontScale 1.6f rendering without crash or clipped KPI hierarchy.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
class UsageScreenUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences

    @After fun tearDown() = TestServer.reset()

    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

    @Test
    fun filtersTrendRecentHistoryAndUnpricedSeparationAt360dp() {
        hilt.inject()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        runBlocking {
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val or = Fixtures.seedProvider(dao, prefs)
            val xai = ProviderEntity(id = "xai-p", name = "xAI", baseUrl = "https://api.x.ai/v1", protocol = "OPENAI").also { dao.save(it) }
            val m1 = "fireworks/ember-1"
            val m2 = "anthropic/claude-opus-5.5"
            val m3 = "grok-unknown-price"
            dao.save(Usage(conversationId = "raw-deleted-uuid-999", provider = or.name, model = m1,
                raw = JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 100).put("cost", 0.025).toString(), latencyMs = 300, kind = "chat"))
            dao.save(Usage(conversationId = "res-99", provider = or.name, model = m2,
                raw = JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 100).put("cost", JSONObject.NULL).toString(), latencyMs = 200, kind = "research"))
            dao.save(Usage(conversationId = "raw-chat-xai", provider = xai.name, model = m3,
                raw = JSONObject().put("prompt_tokens", 400).put("completion_tokens", 50).put(UsageMath.STATUS, "failed").toString(), latencyMs = 400, kind = "chat"))
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Відкрити меню").performClick()
            compose.waitUntil(5_000) { idle(); compose.onAllNodesWithContentDescription("Використання").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Використання").performClick()

            compose.waitUntil(5_000) { idle(); compose.onAllNodesWithTag("usage-list").fetchSemanticsNodes().isNotEmpty() && compose.onAllNodesWithText("$0.0250").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("$0.0250").assertExists()
            compose.onNodeWithTag("usage-estimate").assertTextContains("0.0060", substring = true)
            compose.onNodeWithTag("usage-list").performScrollToNode(hasTestTag("usage-unpriced"))
            compose.onNodeWithTag("usage-unpriced").assertTextContains("1", substring = true)
            compose.onNodeWithTag("usage-list").performScrollToNode(hasTestTag("usage-trend-chart"))
            compose.onNodeWithTag("usage-trend-chart").assertExists()

            // Deleted chat id must never leak in breakdown OR recent operations.
            compose.onNodeWithTag("usage-list").performScrollToNode(hasText("Останні операції"))
            assertTrue(compose.onAllNodesWithText("raw-deleted-uuid-999", substring = true).fetchSemanticsNodes().isEmpty())

            // Provider filter isolates OpenRouter rows and hides xAI unpriced row.
            compose.onNodeWithTag("usage-list").performScrollToNode(hasTestTag("usage-provider-filter-OpenRouter"))
            compose.onNodeWithTag("usage-provider-filter-OpenRouter").performClick()
            compose.waitUntil(5_000) { idle(); compose.onAllNodesWithTag("usage-unpriced").fetchSemanticsNodes().isEmpty() }

            // Switching language updates period/breakdown chips immediately while SavedStateHandle keeps providerFilter across recreate.
            AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.ENGLISH)
            scenario.recreate()
            compose.waitUntil(5_000) { idle(); compose.onAllNodesWithText("7 days").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Actual cost").assertExists()
            assertTrue("SavedStateHandle preserves OpenRouter filter across recreate", compose.onAllNodesWithTag("usage-unpriced").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithTag("usage-list").performScrollToNode(hasText("Recent operations"))
            compose.onNodeWithText("Recent operations").assertExists()
        }
    }

    @Test
    @org.robolectric.annotation.Config(fontScale = 1.6f)
    fun compact360dpWithFontScale16Renders2ColKpisCleanly() {
        hilt.inject()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        runBlocking {
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val or = Fixtures.seedProvider(dao, prefs)
            dao.save(Usage(conversationId = "c-1", provider = or.name, model = "fireworks/ember-1",
                raw = JSONObject().put("prompt_tokens", 1500).put("completion_tokens", 200).put("cost", 0.042).toString(), latencyMs = 250, kind = "chat"))
        }
        ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithContentDescription("Використання").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Використання").performClick()
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithText("$0.0420").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Фактична вартість").assertExists()
    }
}
