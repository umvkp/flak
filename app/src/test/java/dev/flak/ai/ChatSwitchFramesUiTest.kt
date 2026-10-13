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
import org.robolectric.annotation.GraphicsMode

/**
 * Switching chats frame by frame (Chat UI audit U9/U12, docs/CHARACTER_SYSTEM_5_PLAN.md): the open chat's rows came in a
 * combine with the open chat's id, so the rows of the chat open before could be shown under the new one, and an empty
 * moment showed the landing greeting of an empty chat.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatSwitchFramesUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var a: Conversation
    private lateinit var b: Conversation

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored()
            prefs.set("theme", "Light"); prefs.set("palette", "Default"); prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val provider = Fixtures.seedProvider(dao, prefs)
            a = Conversation(title = "Чат Альфа").also { dao.save(it) }
            b = Conversation(title = "Чат Бета").also { dao.save(it) }
            for ((c, word) in listOf(a to "Альфа", b to "Бета")) for (i in 1..4) {
                dao.save(Message(conversationId = c.id, role = "user", text = "$word питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "$word відповідь $i", status = "Completed", created = 1001L + i * 2, model = "anthropic/claude-opus-5.5", provider = provider.name))
            }
            session.open(a.id)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { listOf("theme", "palette", "notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
    private fun shows(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun aSwitchNeverShowsTheOtherChatsRowsNorTheEmptyChatGreeting() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); shows("Альфа питання 4") }
        repeat(2) { round ->
            val (to, from) = if (round == 0) b to "Альфа" else a to "Бета"
            val word = if (round == 0) "Бета" else "Альфа"
            compose.mainClock.autoAdvance = false
            runBlocking { session.open(to.id) }
            val trace = StringBuilder()
            var arrived = false
            repeat(40) { frame ->
                compose.mainClock.advanceTimeByFrame()
                idle()
                val old = shows("$from питання")
                val new = shows("$word питання")
                val landing = compose.onAllNodesWithTag("landing", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                trace.append(" $frame:${if (old) "old" else ""}${if (new) "new" else ""}${if (landing) "landing" else ""}")
                arrived = arrived || new
                assertFalse("frame $frame: the empty-chat greeting showed while «${to.title}» loaded:$trace", landing)
                if (arrived) assertFalse("frame $frame: «$from» rows after «$word» rows:$trace", old)
                assertFalse("frame $frame: both chats' rows at once:$trace", old && new)
            }
            compose.mainClock.autoAdvance = true
            compose.waitUntil(10_000) { idle(); shows("$word питання 4") }
            assertFalse("only «$word» stays", shows("$from питання"))
        }
    }
}
