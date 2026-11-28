package dev.flak.ai

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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
import dev.flak.ai.domain.proactive.ProactiveSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * «Ініціативні повідомлення» in Settings: the user sets the silence and the nights, and sees, per
 * character, when it may write and what the latest look did (Pixel 10: it never wrote, and nothing
 * on the phone said why).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProactiveSettingsUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var characters: CharacterDao
    private var scenario: ActivityScenario<MainActivity>? = null
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored(); session.open(null)
            prefs.removeWithPrefix("exp.proactive")
            Fixtures.seedProvider(dao, prefs)
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val character2 = Character(id = "character2", name = "Character 2", memoryMode = "OFF")
            characters.save(character2)
            val conv = Conversation.character(character2).also { dao.save(it) }
            val at = System.currentTimeMillis() - 30 * 60_000L
            dao.save(Message(conversationId = conv.id, role = "user", text = "Я в лісах", created = at))
            dao.save(Message(conversationId = conv.id, role = "assistant", text = "Ооо, ти в лісі.", created = at + 1000))
            ProactiveSettings.setCharacters(prefs, setOf("character2"))
            ProactiveSettings.setEnabled(prefs, true)
            // The test runs at any hour: with quiet nights the status could read «Вночі не пише».
            ProactiveSettings.setQuietNights(prefs, false)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        runBlocking { prefs.removeWithPrefix("exp.proactive") }
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun waitFor(timeout: Long = 10_000, condition: () -> Boolean) = compose.waitUntil(timeout) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
        condition()
    }

    private fun openExperimental() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        waitFor { compose.onAllNodesWithText("Провайдери").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Додаткові можливості (експериментально)"))
        compose.onAllNodesWithText("Додаткові можливості (експериментально)").onFirst().performClick()
        waitFor { compose.onAllNodesWithTag("proactive-status-character2").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun theSilenceTheNightsAndTheStatusAreOnTheScreen() {
        openExperimental()
        // Default: 2 h. The last message was 30 min ago: «Пауза до …».
        compose.onNodeWithTag("proactive-pause-2").assertExists()
        assertTrue(compose.onAllNodes(hasText("Пауза до", substring = true) and hasAnyAncestor(hasTestTag("proactive-status-character2"))).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("Перевірок ще не було").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("proactive-nights").assertIsOff()
        compose.onRoot().captureRoboImage("build/screens/proactive_settings.png")
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("proactive-pause-8"))
        compose.onNodeWithTag("proactive-pause-8").performClick()
        waitFor { runBlocking { ProactiveSettings.of(prefs.values.first()).pauseHours == 8 } }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("proactive-nights"))
        compose.onNodeWithTag("proactive-nights").performClick()
        waitFor { runBlocking { ProactiveSettings.of(prefs.values.first()).quietNights } }
        // The quiet window is the user's (system time picker): «З» and «До», 23:00–08:00 by default.
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("proactive-quiet-to"))
        compose.onNodeWithTag("proactive-quiet-from").assertExists()
        assertTrue(compose.onAllNodes(hasText("23:00", substring = true) and hasAnyAncestor(hasTestTag("proactive-quiet-from"))).fetchSemanticsNodes().isNotEmpty() ||
            compose.onAllNodes(hasText("23:00", substring = true)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("proactive-quiet-to").assertExists()
        assertEquals(setOf("character2"), runBlocking { ProactiveSettings.of(prefs.values.first()).characters })
        assertTrue(runBlocking { ProactiveSettings.of(prefs.values.first()).active })
    }
}
