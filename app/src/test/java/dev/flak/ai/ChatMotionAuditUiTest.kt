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
import javax.inject.Inject
import kotlinx.coroutines.flow.first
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
 * The chat's motion contract, frame by frame on the real screen (docs/BEHAVIOR_CONTRACTS.md UI-15). The user, 2026-10-17:
 * «підійди системно, а не точково» — every scenario of a turn is recorded in every chat kind, and one rule holds in all of
 * them: while nobody touches the screen, what is on it moves only one way. The sent message never comes back down, nothing
 * shakes up and down, and no single frame throws the thread by more than a few lines.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatMotionAuditUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var engine: dev.flak.ai.domain.ChatEngine
    private var scenario: ActivityScenario<MainActivity>? = null
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        engine.networkRetryDelays = emptyList()
        runBlocking {
            session.awaitRestored(); session.open(null)
            Fixtures.seedProvider(dao, prefs)
            prefs.set("theme", "Light"); prefs.set("palette", "Default")
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        runBlocking { listOf("theme", "palette", "notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Повідомлення").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun history(c: Conversation, turns: Int = 6) = runBlocking {
        for (i in 1..turns) {
            dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i. " + "Довгий абзац. ".repeat(20), status = "Completed", created = 1001L + i * 2, model = "anthropic/claude-opus-5.5"))
        }
    }

    private fun stream(text: String, bytesPerTick: Long, tickMs: Long = 50) {
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                val words = text.split(Regex("(?<= )"))
                TestServer.sse(*words.map { Fixtures.chunk(it) }.toTypedArray(), Fixtures.finish(), "[DONE]").throttleBody(bytesPerTick, tickMs, TimeUnit.MILLISECONDS)
                    .setHeadersDelay(200, TimeUnit.MILLISECONDS)
            } else MockResponse().setResponseCode(404)
        }
    }

    private fun lastAssistant(c: Conversation) = runBlocking { dao.history(c.id) }.lastOrNull { it.role == "assistant" }

    private fun sentTop(text: String) = compose.onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("chat-list")), useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null } == null }
        .lastOrNull()?.boundsInRoot?.top

    /** Sends [text] and records the sent message's top in every frame until the reply has settled. */
    private fun sendAndRecord(c: Conversation, text: String): List<Float> {
        compose.onNodeWithContentDescription("Повідомлення").performTextInput(text)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Надіслати").performClick()
        val tops = mutableListOf<Float>()
        var settled = 0
        val deadline = System.currentTimeMillis() + 90_000
        while (settled < 60 && System.currentTimeMillis() < deadline) {
            Thread.sleep(4)
            compose.mainClock.advanceTimeByFrame()
            idle()
            sentTop(text)?.let { tops += it }
            if (lastAssistant(c)?.status == "Completed") settled++
        }
        compose.mainClock.autoAdvance = true
        assertEquals("the reply completed", "Completed", lastAssistant(c)?.status)
        return tops
    }

    /**
     * The one rule: after the first frame where it is drawn, the sent message never moves down (more than 2 px), and it never
     * moves more than [maxStep] px in one frame. Returns the trace for the failure message. A twenty-fourth of the screen is
     * about a line and a half: an eased rise starts with a sixth of its gap, and a row that comes at once on a short thread (a
     * new chat lays it out at the bottom) threw the message up by the row's height in one frame — 300 px when her writing row
     * was drawn as nothing while the turn was prepared (UI-55), under the quarter of the screen this rule allowed before.
     * Only a glide to the beginning of a reply taller than the screen moves further in its middle frames.
     */
    private fun assertOneWay(name: String, tops: List<Float>, maxStep: Float) {
        val trace = tops.withIndex().joinToString(" ") { (i, t) -> "$i:${t.toInt()}" }
        println("MOTION $name: $trace")
        assertTrue("$name: the sent message was never drawn", tops.isNotEmpty())
        val down = tops.zipWithNext().withIndex().filter { (_, p) -> p.second > p.first + 2f }
        assertTrue("$name: the sent message moved down in ${down.size} frames ${down.take(8).map { (i, p) -> "#$i ${p.first.toInt()}→${p.second.toInt()}" }}\n$trace", down.isEmpty())
        val jumps = tops.zipWithNext().withIndex().filter { (_, p) -> p.first - p.second > maxStep }
        assertTrue("$name: frames moved by more than ${maxStep.toInt()} px ${jumps.take(8).map { (i, p) -> "#$i ${p.first.toInt()}→${p.second.toInt()}" }}\n$trace", jumps.isEmpty())
    }

    private val longReply = (1..10).joinToString("\n\n") { "**$it.** " + "Довгий абзац відповіді з подробицями, щоб вона була вищою за екран. ".repeat(3) }
    private val screen get() = compose.onNodeWithTag("chat-list").fetchSemanticsNode().boundsInRoot

    /** Main chat (anchored turn): the message rises to the top and stays while a reply taller than the screen streams under it. */
    @Test fun mainChatLongReply() {
        val c = runBlocking { Conversation(title = "Основний", chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it) } }
        history(c); runBlocking { session.open(c.id) }
        stream(longReply, bytesPerTick = 120)
        launch()
        val tops = sendAndRecord(c, "Розкажи докладно")
        assertOneWay("main/long", tops, maxStep = screen.height / 24)
        assertEquals("main/long: it stays where it rose", tops.min(), tops.last(), 2f)
    }

    /** Main chat, a short reply: the same, with the blank page under it. */
    @Test fun mainChatShortReply() {
        val c = runBlocking { Conversation(title = "Основний", chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it) } }
        history(c); runBlocking { session.open(c.id) }
        stream("Гаразд, зроблю.", bytesPerTick = 40)
        launch()
        val tops = sendAndRecord(c, "Зроби коротко")
        assertOneWay("main/short", tops, maxStep = screen.height / 24)
    }

    /** A new main chat: its first message (the controller is created with it). */
    @Test fun newMainChatFirstMessage() {
        stream(longReply, bytesPerTick = 120)
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Перше питання")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Надіслати").performClick()
        val tops = mutableListOf<Float>()
        var settled = 0
        val deadline = System.currentTimeMillis() + 90_000
        fun conv() = runBlocking { dao.conversations().first().firstOrNull() }
        while (settled < 60 && System.currentTimeMillis() < deadline) {
            Thread.sleep(4)
            compose.mainClock.advanceTimeByFrame()
            idle()
            sentTop("Перше питання")?.let { tops += it }
            val c = conv()
            if (c != null && lastAssistant(c)?.status == "Completed") settled++
        }
        compose.mainClock.autoAdvance = true
        assertOneWay("main/new", tops, maxStep = screen.height / 24)
    }

    /** Character chat (messenger): the thread follows the end; the sent message only goes up, a line or two per frame. */
    @Test fun characterChatLongReply() {
        val ch = Character(id = "motion", name = "Character 1")
        val c = runBlocking { characters.save(ch); Conversation.character(ch).also { dao.save(it) } }
        history(c); runBlocking { session.open(c.id) }
        stream(longReply, bytesPerTick = 120)
        launch()
        val tops = sendAndRecord(c, "Розкажи мені")
        assertOneWay("character/long", tops, maxStep = screen.height / 12)
    }

    /** A new character chat (her menu's «Новий чат»): her first reply under the user's first message, a messenger's end. */
    @Test fun newCharacterChatFirstMessage() {
        val ch = Character(id = "motion-new", name = "Character 1")
        val c = runBlocking { characters.save(ch); Conversation.character(ch).also { dao.save(it) } }
        runBlocking { session.open(c.id) }
        stream("Тут я, чого ти?\n\nТільки не кажи, що знову щось серйозне — я ще з ліжка не вилізла.", bytesPerTick = 40)
        launch()
        val tops = sendAndRecord(c, "Аню")
        assertOneWay("character/new", tops, maxStep = screen.height / 24)
    }

    @Test fun characterChatShortReply() {
        val ch = Character(id = "motion-short", name = "Character 1")
        val c = runBlocking { characters.save(ch); Conversation.character(ch).also { dao.save(it) } }
        history(c); runBlocking { session.open(c.id) }
        stream("Та норм) а в тебе?", bytesPerTick = 40)
        launch()
        val tops = sendAndRecord(c, "як ти?")
        assertOneWay("character/short", tops, maxStep = screen.height / 24)
    }

    @Test fun characterChatMultilineSendOnShortHistory() {
        val ch = Character(id = "motion-multi-short", name = "Character 1")
        val c = runBlocking { characters.save(ch); Conversation.character(ch).also { dao.save(it) } }
        history(c, turns = 1); runBlocking { session.open(c.id) }
        stream("Та норм) а в тебе?", bytesPerTick = 40)
        launch()
        val text = "Перший рядок повідомлення\nДругий рядок для перевірки\nТретій рядок перед відправкою\nЧетвертий рядок ще"
        val tops = sendAndRecord(c, text)
        assertOneWay("character/multiline-short", tops, maxStep = screen.height / 24)
    }

    @Test fun characterChatMultilineSendOnLongHistory() {
        val ch = Character(id = "motion-multi-long", name = "Character 1")
        val c = runBlocking { characters.save(ch); Conversation.character(ch).also { dao.save(it) } }
        history(c, turns = 6); runBlocking { session.open(c.id) }
        stream("Та норм) а в тебе?", bytesPerTick = 40)
        launch()
        val text = "Перший рядок повідомлення\nДругий рядок для перевірки\nТретій рядок перед відправкою\nЧетвертий рядок ще"
        val tops = sendAndRecord(c, text)
        assertOneWay("character/multiline-long", tops, maxStep = screen.height / 24)
    }
}
