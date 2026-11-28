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
import dev.flak.ai.domain.agent.AgentSchedules
import dev.flak.ai.domain.agent.TaskRepeat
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

/**
 * Global menu stage 2b: the agent's task form, the project settings and the character's state tab
 * work on SettingsKit (radio rows, actions in the card) as the chips and buttons did before.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class Menu2bUiTest {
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
            Fixtures.seedProvider(dao, prefs)
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            prefs.set(AgentSchedules.KEY, "")
        }
    }

    @After fun tearDown() {
        scenario?.close()
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun waitFor(timeout: Long = 10_000, condition: () -> Boolean) = compose.waitUntil(timeout) { condition() }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun open(destination: String) {
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.onNodeWithText(destination).performClick()
    }

    @Test fun aScheduledTaskIsAddedThroughTheForm() {
        runBlocking { dao.save(Agent(id = "ag", name = "Аналітик", instruction = "Аналізуй.")) }
        launch()
        open("Агенти")
        waitFor { compose.onAllNodesWithText("Аналітик").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Аналітик").onFirst().performClick()
        // The editor loads the agent from Room first; «Запуски» appears for a saved agent only.
        waitFor { compose.onAllNodesWithTag("agent-open-runs").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("agent-open-runs").performClick()
        waitFor { compose.onAllNodesWithTag("agent-task-add").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("agent-task-add").performClick()
        compose.onNodeWithTag("agent-task-text").performTextInput("Зведи новини за день")
        compose.onNodeWithTag("agent-task-repeat-DAILY").performScrollTo().performClick()
        compose.onNodeWithTag("agent-task-save").performScrollTo().performClick()
        compose.waitForIdle()
        waitFor { runBlocking { AgentSchedules.parse(prefs.values.first()[AgentSchedules.KEY]).isNotEmpty() } }
        val saved = runBlocking { AgentSchedules.parse(prefs.values.first()[AgentSchedules.KEY]) }.single()
        assertEquals("Зведи новини за день", saved.instruction)
        assertEquals(TaskRepeat.DAILY, saved.repeat)
        waitFor { compose.onAllNodesWithTag("agent-task-${saved.id}").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun projectInstructionsAreSavedFromTheSettingsTab() {
        runBlocking { dao.save(Project(id = "pr", name = "Ремонт", instructions = "Пиши коротко.")) }
        launch()
        open("Проєкти")
        waitFor { compose.onAllNodesWithText("Ремонт").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Ремонт").onFirst().performClick()
        compose.onNode(hasText("Налаштування") and hasAnyAncestor(hasScrollAction())).performScrollTo().performClick()
        compose.onNodeWithText("Зберегти інструкції").assertIsNotEnabled()
        compose.onNodeWithText("Пиши коротко.").performTextReplacement("Пиши коротко й з цифрами.")
        compose.onNodeWithText("Зберегти інструкції").assertIsEnabled().performClick()
        waitFor { runBlocking { dao.project("pr")?.instructions == "Пиши коротко й з цифрами." } }
    }

    @Test fun theStateTabShowsValuesAndItsActions() {
        runBlocking { characters.save(Character(id = "ch", name = "Character 5", instructions = "Ти Character 5.")) }
        launch()
        open("Персонажі")
        waitFor { compose.onAllNodesWithText("Character 5").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Character 5").onFirst().performClick()
        waitFor { compose.onAllNodesWithText("Стан").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Стан").performScrollTo().performClick()
        compose.onNodeWithText("Поточний стан").assertExists()
        compose.onNodeWithText("Настрій").assertExists()
        compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("Скинути стан"))
        compose.onNodeWithText("Переглянути ефективний контекст").assertHasClickAction()
        compose.onNodeWithText("Скинути стан").performClick()
        assertTrue(compose.onAllNodesWithText("Скинути стан?").fetchSemanticsNodes().isNotEmpty())
    }
}
