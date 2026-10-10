package dev.flak.ai

import androidx.compose.ui.geometry.Rect
import com.github.takahirom.roborazzi.captureRoboImage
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
 * Pixel 10 rc.10 (screen recording): after the first message of a new chat the message went up
 * under the top bar and the reply row under it, with the whole screen empty down to the composer.
 * A short conversation sits on the composer, like the end of a long one.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShortChatPositionUiTest {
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
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored()
            prefs.set("theme", "Light"); prefs.set("palette", "Default"); prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val provider = Fixtures.seedProvider(dao, prefs)
            val c = Conversation(title = "Перше", chatConfig = ChatConfig(tools = false).toJson())
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Перше питання", created = 1000L))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Коротка відповідь.", status = "Completed", created = 1001L, model = "anthropic/claude-opus-5.5", provider = provider.name))
            session.open(c.id)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { listOf("theme", "palette", "notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
    private fun settle() { repeat(40) { idle() }; compose.waitForIdle() }
    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun keyboard(heightPx: Int) {
        scenario!!.onActivity { a ->
            val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
            val insets = androidx.core.view.WindowInsetsCompat.Builder().setInsets(ime, androidx.core.graphics.Insets.of(0, 0, 0, heightPx)).setVisible(ime, heightPx > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(a.window.decorView, insets)
        }
        settle()
    }

    @Test fun aShortChatSitsOnTheComposerWithTheKeyboardOpenAndClosed() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Копіювати відповідь", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        settle()
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        for (ime in listOf(0, 900)) {
            if (ime > 0) { compose.onNodeWithContentDescription("Повідомлення").performClick(); keyboard(ime) }
            val actions = compose.onAllNodesWithContentDescription("Копіювати відповідь", useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
            val gap = (bounds("composer").top - actions) / density
            assertTrue("the reply ends just above the composer (gap ${gap}dp, ime=$ime)", gap in 0f..64f)
            val question = compose.onNodeWithText("Перше питання", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("the question is below the reply's top, not under the top bar", question.bottom < actions)
            compose.onRoot().captureRoboImage("build/outputs/short-chat-ime$ime.png")
        }
    }
}
