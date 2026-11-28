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
import dev.flak.ai.testing.composeProseTexts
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

    private fun proseTexts(): List<String> {
        val found = mutableListOf<String>()
        scenario!!.onActivity { activity ->
            fun walk(v: android.view.View) {
                if (v is android.widget.TextView && v.isShown) found += v.text.toString()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(activity.window.decorView)
        }
        return found + compose.composeProseTexts()
    }

    /**
     * U11 (Chat UI audit): a long reply not yet parsed (a chat opened after the app started) had an empty text view for
     * its first frames and then popped to full height, moving the conversation. Its text is there in the frame its row
     * first shows.
     */
    @Test fun aLongReplyHasItsTextInTheFirstFrameItShows() {
        val long = "ДОВГА-ВІДПОВІДЬ " + "Це довге речення відповіді, щоб абзац був більшим за поріг синхронного розбору. ".repeat(40)
        val c = Conversation(title = "Чат Довгий").also { runBlocking {
            dao.save(it)
            dao.save(Message(conversationId = it.id, role = "user", text = "Довге питання", created = 5000L))
            dao.save(Message(conversationId = it.id, role = "assistant", text = long, status = "Completed", created = 5001L, model = "anthropic/claude-opus-5.5"))
        } }
        assertTrue(long.length > 1500)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); shows("Альфа питання 4") }
        compose.mainClock.autoAdvance = false
        runBlocking { session.open(c.id) }
        val trace = StringBuilder()
        repeat(40) { frame ->
            compose.mainClock.advanceTimeByFrame()
            idle()
            // The new chat's rows are on screen once the old chat's are gone and a reply bubble is there (the long reply,
            // whole, can push its own question above the screen).
            if (!shows("Альфа питання") && compose.onAllNodesWithTag("assistant-bubble", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
                val reply = proseTexts().any { it.startsWith("ДОВГА-ВІДПОВІДЬ") }
                trace.append(" $frame:${if (reply) "text" else "empty"}")
                assertTrue("frame $frame: the long reply's row showed without its text:$trace", reply)
            }
        }
        compose.mainClock.autoAdvance = true
        assertTrue("its rows showed:$trace", trace.isNotEmpty())
    }
}
