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
 * Pixel 10 recording (2026-10-09 19:34): after Send the new message appeared under the visible end
 * and a frame or two later the whole thread jumped up. In every frame after Send — with the keyboard
 * open, for short and long messages and three quick sends in a row — the user's new message is
 * either not composed yet or already above the composer; the field keeps focus (keyboard stays).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendScrollUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: dev.flak.ai.domain.ChatEngine
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        engine.networkRetryDelays = emptyList()
        TestServer.handler = { r ->
            // A provider takes a moment: the row is seen waiting («Пише…») before the reply, as on a phone.
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Гаразд."), Fixtures.finish(), "[DONE]").setHeadersDelay(250, java.util.concurrent.TimeUnit.MILLISECONDS)
            else okhttp3.mockwebserver.MockResponse().setResponseCode(404)
        }
        runBlocking {
            session.awaitRestored()
            prefs.set("theme", "Light"); prefs.set("palette", "Default"); prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val provider = Fixtures.seedProvider(dao, prefs)
            val c = Conversation(title = "Ривок", chatConfig = ChatConfig(tools = false).toJson())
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

    private fun keyboard(heightPx: Int) {
        scenario!!.onActivity { a ->
            val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
            val insets = androidx.core.view.WindowInsetsCompat.Builder().setInsets(ime, androidx.core.graphics.Insets.of(0, 0, 0, heightPx)).setVisible(ime, heightPx > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(a.window.decorView, insets)
        }
        repeat(4) { idle() }
        compose.waitForIdle()
    }

    private fun composerTop() = compose.onNodeWithTag("composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top

    /** Sends [text] and checks every frame until the reply settles. */
    private fun sendAndWatch(text: String) {
        // While a reply streams the button is Stop: the next send is as soon as Send is back.
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithContentDescription("Надіслати").fetchSemanticsNodes().isNotEmpty() || !engine.active.value.any() }
        val field = compose.onNodeWithContentDescription("Повідомлення")
        field.performTextInput(text)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Надіслати").performClick()
        var seen = false
        var previousBottom = Float.NaN
        val trace = StringBuilder()
        repeat(90) { frame ->
            compose.mainClock.advanceTimeByFrame()
            idle()
            val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().filter { n ->
                n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null } == null }
            nodes.lastOrNull()?.let { n ->
                seen = true
                val b = n.boundsInRoot
                // Measured against the composer: it shrinks after a multi-line message and the thread rightly sits on it.
                val bottom = b.bottom - composerTop()
                trace.append(" $frame:${bottom.toInt()}")
                // It glides up from under the composer (4.2.0-rc.17): never down, never a jump of most of its height in one
                // frame (the late pin of 2026-10-09, the pin in the insertion's own pass and the composer repin all lifted it
                // in one frame), and above the composer within half a second.
                // The message's own glide (its first frames); the reply row appearing under it moves the thread as in rc.16
                // (the rc.17 hold of that step looped on Pixel 10 and was taken out in rc.19).
                if (!previousBottom.isNaN() && frame < 20) {
                    assertTrue("frame $frame: «${text.take(20)}» moved down:$trace", bottom <= previousBottom + 48f)
                    assertTrue("frame $frame: «${text.take(20)}» jumped ${previousBottom - bottom}px of ${b.height}:$trace", previousBottom - bottom <= maxOf(b.height * 0.6f, 64f))
                }
                previousBottom = bottom
                if (frame >= 30) assertTrue("frame $frame: «${text.take(20)}» is still below the composer:$trace", bottom <= 1f)
            }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("the message was shown", seen)
    }

    @Test fun theNewMessageNeverAppearsUnderTheEndAndTheFieldKeepsFocus() = sends()

    /**
     * FlaK Graphite (the user, 2026-10-16: «анімації смикаються, особливо коли надсилаєш повідомлення»): its one-row composer
     * widened the field and moved the list frame after frame once the microphone came back after Send. Graphite has Mint's
     * composer now, and every send moves the same way as in Mint.
     */
    @Test fun inFlakGraphiteTheSameAsInMint() {
        runBlocking { prefs.set("theme", "Dark"); prefs.set("palette", "Graphite") }
        sends()
    }

    private fun sends() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithTag("composer").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Повідомлення").performClick()
        keyboard(900)
        sendAndWatch("Так?")
        compose.waitUntil(10_000) { idle(); !engine.active.value.any() }
        sendAndWatch("Довге повідомлення: " + "слово ".repeat(60).trim())
        compose.waitUntil(10_000) { idle(); !engine.active.value.any() }
        // Three quick sends in a row.
        listOf("Раз", "Два", "Три").forEach { sendAndWatch(it) }
        compose.waitUntil(15_000) { idle(); !engine.active.value.any() }
        compose.onNodeWithContentDescription("Повідомлення").assertIsFocused()
    }
}
