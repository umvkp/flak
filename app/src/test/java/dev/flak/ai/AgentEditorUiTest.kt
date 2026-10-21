package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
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
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The agent editor is built from the settings design system (SettingsKit) like every settings screen:
 * labelled groups, one row per option, explanations as footers, every visible text from resources.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentEditorUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        hilt.inject()
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored(); session.open(null)
            Fixtures.seedProvider(dao, prefs)
            prefs.set("theme", "Light"); prefs.set("palette", "Default"); prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            dao.save(Agent(id = "ed", name = "Аналітик", instruction = "Рахуй точно.", tools = "calculator"))
        }
    }

    @After fun tearDown() {
        scenario?.close()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
    }

    private fun idle() { repeat(5) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }; compose.waitForIdle() }
    private fun ready(matcher: SemanticsMatcher) = compose.waitUntil(15_000) {
        idle(); compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun open(menu: String, agents: String) {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() }
        // The startup marker leaves before the landing/menu transition finishes. A node in the unmerged tree is not
        // yet an interactive menu (the first test raced this transition in full runs and when run alone, rc.5–rc.7).
        ready(hasContentDescription(menu))
        compose.onNodeWithContentDescription(menu).performClick(); idle()
        ready(hasText(agents))
        compose.onNodeWithText(agents).performClick(); idle()
        ready(hasText("Аналітик"))
        compose.onAllNodesWithText("Аналітик").onFirst().performClick(); idle()
        ready(hasTestTag("agent-editor"))
    }

    private fun scrollTo(text: String) = compose.onNodeWithTag("agent-editor").performScrollToNode(hasText(text))

    @Test fun groupsRowsAndAToolThatIsSaved() {
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        open("Відкрити меню", "Агенти")
        listOf("Інструкції", "Модель", "Міркування", "Виконання", "Інструменти", "Дії на пристрої", "Контекст чату", "Довготривала пам’ять").forEach { label ->
            scrollTo(label); compose.onAllNodesWithText(label).onFirst().assertExists()
        }
        // A project tool says why it does not work here.
        scrollTo("Пошук у проєкті")
        compose.onAllNodesWithText("Працює лише в агенті, прив’язаному до проєкту").onFirst().assertExists()
        // Checking a tool is one row tap, saved with the agent.
        scrollTo("Читання сторінки чи документа")
        compose.onNodeWithText("Читання сторінки чи документа").performClick(); idle()
        // The row took the tap before Save is asked: a timeout below then means the save, not the tap.
        compose.onNode(hasText("Читання сторінки чи документа") and isToggleable()).assertIsOn()
        compose.onNodeWithText("Зберегти").performClick(); idle()
        // The save runs on the main thread: the looper is let run while waiting, as `ready` does (waited without it, the save
        // came only when 250 ms of idle() were enough, and under the full suite's load they were not).
        runCatching { compose.waitUntil(10_000) { idle(); runBlocking { dao.agent("ed")!!.tools.split(',').contains("url_reader") } } }
            .onFailure { throw AssertionError("not saved in 10 s: tools=${runBlocking { dao.agent("ed")?.tools }}", it) }
        assertTrue(runBlocking { dao.agent("ed")!!.tools }.contains("calculator"))
    }

    /** AGT-13: «Перевіряти відповідь» in the agent's «Виконання» is one switch, saved in its settings. */
    @Test fun theAnswerCheckIsASwitchSavedWithTheAgent() {
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        open("Відкрити меню", "Агенти")
        scrollTo("Перевіряти відповідь")
        compose.onNodeWithText("Перевіряти відповідь").performClick(); idle()
        compose.onNodeWithText("Зберегти").performClick(); idle()
        compose.waitUntil(10_000) { idle(); runBlocking { org.json.JSONObject(dao.agent("ed")!!.config).optBoolean(dev.flak.ai.domain.agent.AgentVerification.CONFIG_KEY) } }
    }

    /** AGT-14: «Бюджет запуску, $» is saved with the agent; a comma reads as the decimal point. */
    @Test fun theRunBudgetIsSavedWithTheAgent() {
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        open("Відкрити меню", "Агенти")
        compose.onNodeWithTag("agent-editor").performScrollToNode(hasTestTag("agent-budget"))
        compose.onNodeWithTag("agent-budget").performTextInput("0,5"); idle()
        compose.onNodeWithText("Зберегти").performClick(); idle()
        compose.waitUntil(10_000) { idle(); runBlocking { org.json.JSONObject(dao.agent("ed")!!.config).optDouble(dev.flak.ai.domain.agent.AgentBudget.CONFIG_KEY) == 0.5 } }
    }

    @Test fun theEditorFollowsTheAppLanguage() {
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.ENGLISH)
        open("Open menu", "Agents")
        listOf("Instructions", "Model", "Reasoning", "Tools", "Long-term memory").forEach { label ->
            scrollTo(label); compose.onAllNodesWithText(label).onFirst().assertExists()
        }
        scrollTo("Read a page or document")
        compose.onNodeWithText("Read a page or document").assertExists()
        assertTrue(compose.onAllNodesWithText("Інструменти").fetchSemanticsNodes().isEmpty())
    }
}
