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
import org.robolectric.annotation.Config

/**
 * A character's temporary chat (nothing goes to its memory or state). The shell could make one for any owner, but since
 * `bebcd54` nothing on the chat screen called it: the drawer's long press makes only a main temporary chat, so a
 * character had none (Pixel 10, 2026-10-13: a before/after measurement had to use full copies of Character 2 instead).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class CharacterTemporaryChatUiTest {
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
            session.awaitRestored()
            Fixtures.seedProvider(dao, prefs)
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun waitFor(timeout: Long = 10_000, condition: () -> Boolean) = compose.waitUntil(timeout) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
        condition()
    }

    @Test fun aCharacterChatOpensATemporaryChatOfTheSameCharacter() {
        val conv = runBlocking {
            val c = Character(id = "character2", name = "Character 2", memoryMode = "AUTOMATIC")
            characters.save(c)
            Conversation.character(c).also { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "Привіт")) }
        }
        session.open(conv.id)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Дії з чатом").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        waitFor { compose.onAllNodesWithTag("chat-new-temporary").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat-new-temporary").performClick()
        waitFor { runBlocking { dao.incognitoConversations().isNotEmpty() } }
        val temporary = runBlocking { dao.incognitoConversations() }.single()
        assertEquals(ConversationType.CHARACTER, temporary.kind)
        assertEquals("character2", temporary.ownerId)
        assertNotEquals(conv.id, temporary.id)
        // Inside it the menu offers to close it, not another temporary chat.
        waitFor { compose.onAllNodesWithContentDescription("Дії з чатом").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        waitFor { compose.onAllNodesWithText("Закрити тимчасовий чат").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithTag("chat-new-temporary").fetchSemanticsNodes().isEmpty())
    }

    @Test fun theMainChatKeepsItsTemporaryChatInTheDrawer() {
        val main = runBlocking { Conversation(title = "Звичайний").also { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "Привіт")) } }
        session.open(main.id)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Дії з чатом").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        waitFor { compose.onAllNodesWithText("Налаштування чату").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithTag("chat-new-temporary").fetchSemanticsNodes().isEmpty())
    }
}
