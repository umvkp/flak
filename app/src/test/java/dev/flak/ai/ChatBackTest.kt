package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-27 (the user, on Character 1's chat: «Отут не працює свайп назад»; then, of a history of chats: «багато чатів і хуй вийдеш з
 * додатку»; chosen: the chat list, then leave). Every chat is one destination, so Back left FlaK from any chat at once. Back in
 * a chat shows the chat list; Back on that list leaves FlaK — two steps from any chat, however many chats there are. A list the
 * user opened closes on Back as before.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatBackTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        runBlocking {
            session.awaitRestored()
            Fixtures.seedProvider(dao, prefs)
            prefs.set("notificationsAsked", "true")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            for ((id, text) in listOf("a" to "Рядок першого чату", "b" to "Рядок другого чату", "c" to "Рядок третього чату")) {
                dao.save(Conversation(id = id, title = "Чат $id"))
                dao.save(Message(conversationId = id, role = "user", text = text, status = "Completed"))
            }
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { prefs.set("currentConversation", "") }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() }
    }

    private fun waitFor(timeout: Long = 8000, condition: () -> Boolean) =
        compose.waitUntil(timeout) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            condition()
        }

    private fun shows(text: String) = waitFor { compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    /** The drawer keeps its rows composed while closed: what counts is whether they are on screen. */
    private fun displayed(text: String) = runCatching { compose.onAllNodesWithText(text).onFirst().assertIsDisplayed() }.isSuccess

    /** The chat list (the drawer) is on screen. */
    private fun listShown() = runCatching { compose.onNodeWithTag("drawer-title").assertIsDisplayed() }.isSuccess

    private fun back() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun left(): Boolean {
        var finishing = false
        scenario!!.onActivity { finishing = it.isFinishing }
        return finishing || scenario!!.state == Lifecycle.State.DESTROYED
    }

    @Test
    fun backInAChatShowsTheChatListAndBackOnItLeaves() {
        session.open("a")
        launch()
        shows("Рядок першого чату")
        back()
        waitFor { listShown() }
        assertFalse("the first Back stays in FlaK", left())
        assertEquals("a", session.current.value)
        back()
        assertTrue("Back on the list leaves FlaK", left())
    }

    /** However many chats were opened, two Backs leave: Back never walks through earlier chats. */
    @Test
    fun manyChatsStillLeaveInTwoSteps() {
        session.open("a")
        launch()
        for (id in listOf("b", "c", "a", "b")) {
            compose.onNodeWithContentDescription("Відкрити меню").performClick()
            waitFor { listShown() && displayed("Чат $id") }
            compose.onAllNodesWithText("Чат $id").onFirst().performClick()
            waitFor { session.current.value == id && !listShown() }
        }
        shows("Рядок другого чату")
        back()
        waitFor { listShown() }
        assertEquals("Back changes no chat", "b", session.current.value)
        back()
        assertTrue(left())
    }

    @Test
    fun aChatPickedFromTheListIsShownAndBackStartsAgain() {
        session.open("a")
        launch()
        back()
        waitFor { listShown() && displayed("Чат c") }
        compose.onAllNodesWithText("Чат c").onFirst().performClick()
        waitFor { session.current.value == "c" && !listShown() }
        shows("Рядок третього чату")
        back()
        waitFor { listShown() }
        assertFalse("a list closed by a pick is no list on the way out", left())
    }

    @Test
    fun aListTheUserOpenedClosesOnBack() {
        session.open("a")
        launch()
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        waitFor { listShown() }
        back()
        waitFor { !listShown() }
        assertFalse(left())
        assertEquals("a", session.current.value)
    }

    /** Left from the list, FlaK comes back to the chat, not to the list. */
    @Test
    fun comingBackAfterLeavingShowsTheChat() {
        session.open("a")
        launch()
        back()
        waitFor { listShown() }
        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        waitFor { !listShown() }
        shows("Рядок першого чату")
    }

    /** Back in another screen still returns to the chat (the navigation's own step). */
    @Test
    fun backInAScreenReturnsToTheChat() {
        session.open("a")
        launch()
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        waitFor { listShown() }
        compose.onNodeWithContentDescription("Налаштування").performClick()
        waitFor { !listShown() && compose.onAllNodesWithText("Рядок першого чату", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        back()
        shows("Рядок першого чату")
        assertFalse(left())
        assertFalse("Back from a screen is no Back in a chat", listShown())
    }
}
