package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.github.takahirom.roborazzi.captureRoboImage
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.web.WebService
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings → «Веб-пошук»: the engine, its own key, the page reader and where chats search. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebSearchSettingsUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    private var scenario: ActivityScenario<MainActivity>? = null
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored(); session.open(null)
            Fixtures.seedProvider(dao, prefs)
            prefs.removeWithPrefix("searchBackend", "searchEndpoint", "webReader", "webSearchVia", "web.")
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        runBlocking { prefs.removeWithPrefix("searchBackend", "searchEndpoint", "webReader", "webSearchVia", "web.") }
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun waitFor(timeout: Long = 10_000, condition: () -> Boolean) = compose.waitUntil(timeout) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
        condition()
    }

    private fun scrollTo(tag: String) = compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag(tag))

    @Test fun theUserPicksAnEngineSavesItsKeyAndChoosesHowPagesAreRead() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        waitFor { compose.onAllNodesWithText("Провайдери").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Веб-пошук"))
        compose.onAllNodesWithText("Веб-пошук").onFirst().performClick()
        waitFor { compose.onAllNodesWithTag("web-engine").fetchSemanticsNodes().isNotEmpty() }
        // DuckDuckGo by default: no key card.
        compose.onNodeWithTag("web-engine-DuckDuckGo").assertIsSelected()
        assertTrue(compose.onAllNodesWithTag("web-card-DuckDuckGo").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithTag("web-engine-TinyFish").performClick()
        waitFor { runBlocking { prefs.values.first()["searchBackend"] } == "TinyFish" }
        waitFor { compose.onAllNodesWithTag("web-card-TinyFish").fetchSemanticsNodes().isNotEmpty() }
        scrollTo("web-secret-TinyFish")
        compose.onNodeWithTag("web-secret-TinyFish").performTextInput("tf-key-1234")
        compose.onNodeWithTag("web-secret-save").performClick()
        waitFor { credentials.get(WebService.TINYFISH.secretId) == "tf-key-1234" }
        waitFor { compose.onAllNodesWithText("API-ключ пошуку · збережено ••••1234").fetchSemanticsNodes().isNotEmpty() }
        compose.onRoot().captureRoboImage("build/screens/web_search_settings.png")

        scrollTo("web-reader-Firecrawl")
        // After typing the key the IME and the «saved» notice may cover the row: click through semantics, not a touch.
        compose.onNodeWithTag("web-reader-Firecrawl").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor { runBlocking { prefs.values.first()[WebService.READER_KEY] } == "Firecrawl" }
        waitFor { compose.onAllNodesWithTag("web-card-Firecrawl").fetchSemanticsNodes().isNotEmpty() }

        scrollTo("web-via-flak")
        compose.onNodeWithTag("web-via-flak").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor { runBlocking { prefs.values.first()[WebService.VIA_KEY] } == WebService.VIA_FLAK }
    }
}
