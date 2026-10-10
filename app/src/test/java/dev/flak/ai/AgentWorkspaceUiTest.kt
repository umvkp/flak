package dev.flak.ai

import android.content.ClipboardManager
import android.content.Context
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The agent chat's menu offers the workspace actions; «Копіювати результат» copies RESULT.md; other chats do not show them. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class AgentWorkspaceUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored()
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            Fixtures.seedProvider(dao, prefs)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        runBlocking { listOf("notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))

    private fun open(c: Conversation) {
        runBlocking { session.open(c.id) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Дії з чатом", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        repeat(20) { idle() }
        compose.waitForIdle()
    }

    @Test fun anAgentChatCopiesItsResult() {
        val chat = runBlocking {
            val agent = Agent(id = "ui-ws", name = "Kirk", instruction = "Research.").also { dao.save(it) }
            Conversation.agent(agent).copy(title = "Звіт").also { c ->
                dao.save(c)
                dao.save(Message(conversationId = c.id, role = "user", text = "Зроби звіт", created = 1))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Готовий звіт: усе гаразд.", status = "Completed", created = 2))
            }
        }
        open(chat)
        for (label in listOf("Копіювати контекст", "Копіювати роботу", "Копіювати результат", "Експортувати результат", "Експортувати все (ZIP)"))
            compose.onNodeWithText(label).assertExists()
        compose.onNodeWithText("Копіювати результат").performClick()
        compose.waitUntil(10_000) {
            idle()
            val clip = (ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            clip?.getItemAt(0)?.text?.contains("Готовий звіт: усе гаразд.") == true
        }
        val copied = (ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(copied, copied.startsWith("# Звіт — результат"))
    }

    @Test fun anOrdinaryChatHasNoWorkspaceActions() {
        val chat = runBlocking { Conversation(title = "Звичайний").also { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "Привіт")) } }
        open(chat)
        compose.onNodeWithText("Поділитися Markdown").assertExists()
        compose.onAllNodesWithText("Копіювати результат").assertCountEquals(0)
    }
}
