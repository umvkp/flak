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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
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
 * Pixel 10, 3.0.0-rc.1 (a279661): «Згенерувати ще раз» replaced the reply, the list's insertion
 * effect called `scrollToItem` while the list was mid-layout and the app died with
 * «layout state is not idle before measure starts». This drives the real chat screen through
 * Regenerate with a streamed (throttled) reply while the list follows the end, with and without the
 * keyboard open, and checks the list ends at the new reply each time.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RegenerateUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: dev.flak.ai.domain.ChatEngine

    private var scenario: ActivityScenario<MainActivity>? = null
    private val completions = AtomicInteger(0)

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext(),
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        TestServer.reset()
        engine.networkRetryDelays = emptyList()
        runBlocking {
            session.awaitRestored()
            session.open(null)
            prefs.set("theme", "Light")
            prefs.set("palette", "Default")
            prefs.set("notificationsAsked", "true")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        // The preferences file outlives this class.
        runBlocking { listOf("theme", "palette", "notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
        waitFor(15_000) {
            compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodes(isRoot()).fetchSemanticsNodes().any { it.children.isNotEmpty() && it.size.height > 0 }
        }
        compose.waitForIdle()
    }

    private fun waitFor(timeout: Long = 8000, condition: () -> Boolean) =
        compose.waitUntil(timeout) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            condition()
        }

    private fun keyboard(heightPx: Int) {
        scenario!!.onActivity { a ->
            val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
            val insets = androidx.core.view.WindowInsetsCompat.Builder().setInsets(ime, androidx.core.graphics.Insets.of(0, 0, 0, heightPx)).setVisible(ime, heightPx > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(a.window.decorView, insets)
        }
        repeat(4) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
        compose.waitForIdle()
    }

    /** Reply prose: a TextView, or Compose text (ComposeProse). */
    private fun shownTexts(): List<String> {
        val out = mutableListOf<String>()
        scenario!!.onActivity { a ->
            fun walk(v: android.view.View) {
                if (v is android.widget.TextView && v.isShown) out += v.text.toString()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(a.window.decorView)
        }
        return out + compose.composeProseTexts()
    }

    private fun composerTop() = compose.onNodeWithTag("composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top

    private fun lastAssistantBottom() = compose.onAllNodesWithTag("assistant-message").fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }

    private fun history(c: Conversation) = runBlocking { dao.history(c.id) }

    private fun lastAssistant(c: Conversation) = history(c).lastOrNull { it.role == "assistant" }

    /** «Більше дій» of the newest reply (the one nearest the composer), then «Згенерувати ще раз». */
    private fun regenerate() {
        compose.waitForIdle()
        val menus = compose.onAllNodesWithContentDescription("Більше дій")
        val nodes = menus.fetchSemanticsNodes()
        val newest = nodes.indices.maxBy { nodes[it].boundsInRoot.bottom }
        menus[newest].performClick()
        waitFor { compose.onAllNodesWithText("Згенерувати ще раз").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Згенерувати ще раз").onFirst().performClick()
    }

    private fun assertEndsAtTheNewReply(c: Conversation, marker: String) {
        waitFor(20_000) { lastAssistant(c)?.status == "Completed" && lastAssistant(c)!!.text.contains(marker) }
        repeat(5) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        waitFor { shownTexts().any { it.contains(marker) } }
        waitFor { lastAssistantBottom() <= composerTop() }
        val turns = history(c)
        assertEquals("history keeps every user turn", 7, turns.count { it.role == "user" })
        assertEquals("the reply is replaced, not stacked", 7, turns.count { it.role == "assistant" })
        assertEquals("one reply after the last user turn", 1, turns.drop(turns.indexOfLast { it.role == "user" } + 1).size)
        assertTrue("older replies stay", turns.any { it.text.startsWith("Відповідь 0") })
        assertTrue(c.id !in engine.active.value)
    }

    @Test
    fun regenerateWhileFollowingStreamsTheNewReplyAndEndsAtItWithoutALayoutCrash() {
        val c = Conversation(title = "Регенерація", chatConfig = ChatConfig(tools = false).toJson())
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.save(c)
            repeat(6) { i ->
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i\n\n" + "Довгий абзац відповіді. ".repeat(30), status = "Completed", created = 1001L + i * 2))
            }
            dao.save(Message(conversationId = c.id, role = "user", text = "Останнє питання", created = 2000L))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "СТАРА ВІДПОВІДЬ", status = "Completed", created = 2001L, model = "anthropic/claude-opus-5.5", provider = "OpenRouter"))
            session.open(c.id)
        }
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                val n = completions.incrementAndGet()
                TestServer.sse(Fixtures.chunk("НОВА $n\n\n"), *Array(150) { Fixtures.chunk("слово ") }, Fixtures.chunk("\n\nКІНЕЦЬ $n"), Fixtures.finish(), "[DONE]")
                    .throttleBody(512, 100, TimeUnit.MILLISECONDS)
            } else MockResponse().setResponseCode(404)
        }
        launch()
        waitFor { shownTexts().any { it.contains("СТАРА ВІДПОВІДЬ") } }

        // 1: following the end, keyboard closed.
        regenerate()
        waitFor(20_000) { lastAssistant(c)?.status == "Streaming" && lastAssistant(c)!!.text.length > 100 }
        waitFor { lastAssistantBottom() <= composerTop() }
        assertEndsAtTheNewReply(c, "КІНЕЦЬ 1")
        assertFalse(history(c).any { it.text == "СТАРА ВІДПОВІДЬ" })

        // 2: the keyboard open (bottomInset changes while the reply is replaced and streams).
        compose.onNodeWithContentDescription("Повідомлення").performClick()
        keyboard(900)
        regenerate()
        waitFor(20_000) { lastAssistant(c)?.status == "Streaming" }
        keyboard(0)
        keyboard(900)
        assertEndsAtTheNewReply(c, "КІНЕЦЬ 2")

        // 3: the keyboard closes and regenerate runs once more.
        keyboard(0)
        regenerate()
        assertEndsAtTheNewReply(c, "КІНЕЦЬ 3")
        assertEquals("one request per Regenerate", 3, completions.get())
    }
}
