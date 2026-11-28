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
 * «До останнього повідомлення» shows only after the user left the end, so at the end it never covers
 * the newest message, its action row or an error card. It floats above the composer; an opaque strip
 * added to the composer backdrop for it (rc.8) hid the end of the reply above it — with Gboard open a
 * dark block over the answer (Pixel 10, rc.9). The backdrop never grows, with or without the button.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JumpToLatestClearanceUiTest {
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
            val c = Conversation(title = "Кнопка", chatConfig = ChatConfig(tools = false).toJson())
            dao.save(c)
            for (i in 1..6) {
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i\n\n" + "Довгий абзац. ".repeat(30), status = "Completed", created = 1001L + i * 2, model = "anthropic/claude-opus-5.5", provider = provider.name))
            }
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

    private fun keyboard(heightPx: Int) {
        scenario!!.onActivity { a ->
            val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
            val insets = androidx.core.view.WindowInsetsCompat.Builder().setInsets(ime, androidx.core.graphics.Insets.of(0, 0, 0, heightPx)).setVisible(ime, heightPx > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(a.window.decorView, insets)
        }
        settle()
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun jumpShown() = compose.onAllNodesWithTag("chat-jump-to-latest", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The newest answer's action row: the lowest «Копіювати відповідь» on screen. */
    private fun newestActionBottom() = compose.onAllNodesWithContentDescription("Копіювати відповідь", useUnmergedTree = true)
        .fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }

    private fun assertJumpButtonAboveTheComposer() {
        val jump = bounds("chat-jump-to-latest")
        assertTrue("the button floats above the composer (button $jump, composer ${bounds("composer")})", jump.bottom <= bounds("composer").top + 1f)
    }

    /** Without the button the backdrop is only the fade above the composer: the end geometry is unchanged. */
    private fun assertNoStrip() {
        val fade = with(compose.onRoot().fetchSemanticsNode().layoutInfo.density) { 12 * density }
        assertEquals("no strip without the button", bounds("composer").top - fade, bounds("composer-backdrop").top, 1.5f)
    }

    @Test fun theJumpButtonNeverCoversTheNewestRow() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Копіювати відповідь", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        settle()
        // Negative: at the end there is no button and no strip for it.
        assertFalse("no jump button at the end", jumpShown())
        assertTrue("the newest action row is above the composer", newestActionBottom() <= bounds("composer").top + 1f)
        assertNoStrip()

        for (ime in listOf(0, 900)) {
            if (ime > 0) {
                compose.onNodeWithContentDescription("Повідомлення").performClick()
                keyboard(ime)
            }
            // The user drags towards older messages (past the follow slack): the newest row may still show.
            compose.onNodeWithTag("chat-list").performTouchInput { down(center); repeat(30) { moveBy(androidx.compose.ui.geometry.Offset(0f, 20f)) }; up() }
            settle()
            assertTrue("the button appears once the end is left (ime=$ime)", jumpShown())
            assertJumpButtonAboveTheComposer()
            // Only a larger arrow (the user, 2026-10-25): a 52 dp disc, no words beside it.
            val jump = bounds("chat-jump-to-latest")
            val dp = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
            assertEquals("a disc 52 dp wide (ime=$ime)", 52 * dp, jump.width, 1.5f)
            assertEquals("as tall as it is wide (ime=$ime)", jump.width, jump.height, 1.5f)
            compose.onRoot().captureRoboImage("build/outputs/jump-to-latest-ime$ime.png")
            // Negative: no opaque strip hides the reply above the composer while the button shows.
            assertNoStrip()
            compose.onNodeWithContentDescription("До останнього повідомлення").performClick()
            settle()
            assertFalse("the button leaves at the end (ime=$ime)", jumpShown())
            assertTrue("the newest action row is above the composer again (ime=$ime)", newestActionBottom() <= bounds("composer").top + 1f)
            assertNoStrip()
        }
    }
}
