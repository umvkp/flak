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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pixel 10, 2026-10-09: «Створити зображення» and «Deep Research» on the start screen seemed to do
 * nothing: the mode changed only the grey hint. Each now shows its mode on the highlighted Tools
 * button (state description) and in the hint, puts the cursor in the field, and the request goes the
 * mode's own way. No card appears inside the composer (the in-input mode card was removed in the 1.0
 * chat/image pass and again in rc.13): its height stays the same in every mode.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class LandingModesTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences

    @After fun tearDown() = TestServer.reset()

    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

    private fun start(imageModel: Boolean = true) {
        hilt.inject()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        TestServer.reset()
        TestServer.handler = { r ->
            when {
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("{\"plan\":[]}"), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            prefs.set("theme", "Light")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            Fixtures.seedProvider(dao, prefs)
            if (!imageModel) prefs.set("imageModel", "")
        }
        ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) {
            idle()
            compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag("landing-research").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun toolsMode(): String? = compose.onNodeWithTag("composer-tools", useUnmergedTree = true).fetchSemanticsNode().config
        .let { c -> if (c.contains(androidx.compose.ui.semantics.SemanticsProperties.StateDescription)) c[androidx.compose.ui.semantics.SemanticsProperties.StateDescription] else null }

    private fun composerHeight() = compose.onNodeWithTag("composer").fetchSemanticsNode().size.height

    /** The 1.0 rule: no mode card inside the composer, whatever its tag or wording. */
    private fun noInInputCard() {
        assertTrue(compose.onAllNodesWithTag("composer-mode-chip").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText(" · ", substring = true) and hasAnyAncestor(hasTestTag("composer")), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    private fun field() = compose.onNodeWithContentDescription("Повідомлення")

    @Test fun deepResearchTurnsTheModeOnVisiblyAndSendsAResearchRequest() {
        start()
        val chatHeight = composerHeight()
        compose.onNodeWithTag("landing-research").performClick()
        compose.waitUntil(5_000) { toolsMode() == "Deep Research" }
        compose.onNodeWithText("Що дослідити?").assertExists()
        noInInputCard()
        assertEquals("no extra row inside the composer", chatHeight, composerHeight())
        field().assertIsFocused()
        field().performTextInput("Порівняй ціни на електрокари в Україні")
        compose.onNodeWithContentDescription("Створити план дослідження").performClick()
        compose.waitUntil(10_000) {
            idle()
            runBlocking { dao.conversations().first().firstOrNull()?.let { c -> dao.history(c.id).any { JSONObject(it.meta.ifBlank { "{}" }).optString("researchId").isNotBlank() } } == true }
        }
        // After sending, the composer is back to an ordinary chat.
        compose.waitUntil(5_000) { toolsMode() == null }
    }

    @Test fun createImageTurnsImageModeOnAndTheToolsRadioLeavesIt() {
        start()
        val chatHeight = composerHeight()
        compose.onNodeWithTag("landing-image").performClick()
        compose.waitUntil(5_000) { toolsMode() == "Зображення" }
        compose.onNodeWithText("Опишіть зображення").assertExists()
        noInInputCard()
        assertEquals("no extra row inside the composer", chatHeight, composerHeight())
        field().assertIsFocused()
        compose.onNodeWithContentDescription("Створити зображення").assertExists()
        compose.onNodeWithTag("composer-tools").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("tool-radio-image").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool-radio-image").performClick()
        compose.waitUntil(5_000) { idle(); toolsMode() == null }
        compose.onNodeWithContentDescription("Надіслати").assertExists()
    }

    @Test fun withoutAnImageGeneratorTheChoiceOpensFirst() {
        start(imageModel = false)
        compose.onNodeWithTag("landing-image").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Модель").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithText("Генератор зображень", substring = true).fetchSemanticsNodes().isNotEmpty() }
        noInInputCard()
    }
}
