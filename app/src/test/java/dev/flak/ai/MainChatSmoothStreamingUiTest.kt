package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.github.takahirom.roborazzi.captureRoboImage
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
 * The real chat screen, 4.2.0-rc.12: a main-chat reply streamed in throttled portions by the mock provider is
 * shown by SmoothMarkdown and ends as the whole reply; Stop shows everything received at once and leaves the
 * stored text; a character chat keeps its own rendering (the even pace is the main chat's only).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainChatSmoothStreamingUiTest {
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

    private val reply = "Ось **короткий** план.\n\n" + (1..6).joinToString("\n") { "$it. Крок номер $it з поясненням, що саме треба зробити і чому це важливо." } +
        "\n\nПісля цього " + "перевірте результат на реальних даних і запишіть, що змінилося. ".repeat(6) + "Готово."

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

    private fun waitFor(timeout: Long = 10_000, condition: () -> Boolean) = compose.waitUntil(timeout) {
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
        condition()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Повідомлення").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun shownText(): String {
        val out = mutableListOf<String>()
        scenario!!.onActivity { a ->
            fun walk(v: android.view.View) {
                if (v is android.widget.TextView && v.isShown && (v.javaClass == android.widget.TextView::class.java || v is dev.flak.ai.ui.chat.ChatTextView)) out += v.text.toString()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(a.window.decorView)
        }
        out += compose.composeProseTexts()
        return out.joinToString(" ").replace("▍", "").replace(Regex("\\s+"), " ").trim()
    }

    private fun lastAssistant(c: Conversation) = runBlocking { dao.history(c.id) }.lastOrNull { it.role == "assistant" }

    private fun send(text: String) {
        compose.onNodeWithContentDescription("Повідомлення").performTextInput(text)
        compose.onNodeWithContentDescription("Надіслати").performClick()
    }

    private fun streamReply(text: String, bytesPerTick: Long = 512, tickMs: Long = 100) {
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                val words = text.split(Regex("(?<= )"))
                TestServer.sse(*words.map { Fixtures.chunk(it) }.toTypedArray(), Fixtures.finish(), "[DONE]").throttleBody(bytesPerTick, tickMs, TimeUnit.MILLISECONDS)
            } else MockResponse().setResponseCode(404)
        }
    }

    @Test fun aMainChatReplyStreamsEvenlyAndEndsWhole() {
        val c = runBlocking { Conversation(title = "Основний", chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it); session.open(it.id) } }
        streamReply(reply, bytesPerTick = 160, tickMs = 100)
        launch()
        send("Склади план")
        waitFor(20_000) { lastAssistant(c)?.status == "Streaming" }
        val samples = mutableListOf<String>()
        val stored = mutableListOf<Int>()
        var smooth = false
        while (lastAssistant(c)?.status == "Streaming") {
            smooth = smooth || compose.onAllNodesWithTag("assistant-text-smooth").fetchSemanticsNodes().isNotEmpty()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40))
            compose.waitForIdle()
            samples += shownText()
            stored += (lastAssistant(c)?.text?.length ?: -1)
            if (samples.size == 40) compose.onRoot().captureRoboImage("build/screens/main_chat_smooth_streaming.png")
        }
        assertTrue("the main chat reply is shown by SmoothMarkdown", smooth)
        waitFor(20_000) { lastAssistant(c)?.status == "Completed" }
        assertEquals("the stored reply is the provider's text", reply, lastAssistant(c)!!.text)
        waitFor { shownText().contains("Готово.") }
        val whole = shownText()
        assertTrue("the finished reply is shown whole", whole.contains("короткий план") && whole.contains("Крок номер 6") && whole.endsWith("Готово."))
        // What was shown while it streamed was always a beginning of the finished reply (no raw Markdown, no jumps back).
        val reply0 = whole.substringAfter("Склади план").trim()
        samples.map { it.substringAfter("Склади план").trim() }.filter { it.isNotEmpty() }.forEach { shown ->
            assertTrue("«$shown» is not a beginning of the reply", reply0.startsWith(shown))
        }
        // How evenly it grows is SmoothStreamingUiTest's (frame by frame); here Robolectric's clock and the mock
        // server's real-time throttle do not move together, so only what was shown is checked.
        assertTrue("a part of the reply was shown while it streamed: $stored / ${samples.map { it.length }}",
            samples.any { it.substringAfter("Склади план").trim().let { shown -> shown.isNotEmpty() && shown.length < reply0.length } })
    }

    /**
     * FlaK's own waiting mark (from FlaK Desktop) in the main chat's writing row, never in a character's (the user, 2026-10-15).
     * It is no taller than the status text beside it: the bubble keeps its height when the first line comes.
     */
    @Test fun theMainChatWaitsWithFlaksMarkAndTheRowKeepsItsHeight() {
        runBlocking { Conversation(title = "Основний", chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it); session.open(it.id) } }
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]").setHeadersDelay(3, TimeUnit.SECONDS)
            else MockResponse().setResponseCode(404)
        }
        launch()
        send("Привіт")
        waitFor(10_000) { compose.onAllNodesWithTag("assistant-writing", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val mark = compose.onAllNodesWithTag("flak-activity", useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("FlaK's mark waits in the main chat", 1, mark.size)
        val row = compose.onNodeWithTag("assistant-writing", useUnmergedTree = true).fetchSemanticsNode().size.height
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        assertTrue("the mark ($row px row) is no taller than a line of status text", row <= (24 * density).toInt())
        compose.onRoot().captureRoboImage("build/screens/main_chat_waiting_mark.png")
    }

    @Test fun stopShowsEverythingReceivedAndKeepsIt() {
        val c = runBlocking { Conversation(title = "Основний", chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it); session.open(it.id) } }
        streamReply(reply + " " + "ще слово ".repeat(200), bytesPerTick = 256, tickMs = 150)
        launch()
        send("Склади план")
        waitFor(20_000) { lastAssistant(c)?.status == "Streaming" && lastAssistant(c)!!.text.length > 200 }
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        waitFor { lastAssistant(c)?.status == "Cancelled" }
        val stored = lastAssistant(c)!!.text
        repeat(3) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); compose.waitForIdle() }
        val words = stored.replace(Regex("[*]"), "").split(Regex("\\s+")).filter { it.isNotBlank() }
        assertTrue("everything received is shown at once after Stop", shownText().replace(Regex("\\d+\\. "), "").contains(words.takeLast(3).joinToString(" ")))
        compose.onNodeWithContentDescription("Надіслати").assertExists()
        val after = lastAssistant(c)!!.text
        repeat(10) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
        assertEquals("nothing more arrives after Stop", after, lastAssistant(c)!!.text)
    }

    /** 4.2.0-rc.14: every chat shows its reply at an even pace, a character's too. */
    @Test fun aCharacterChatShowsItsReplyTheSameWay() {
        val conv = runBlocking {
            val ch = Character(id = "smooth-test", name = "Character 2")
            characters.save(ch)
            Conversation.character(ch).also {
                dao.save(it)
                dao.save(Message(conversationId = it.id, role = "user", text = "Привіт", created = 1000))
                dao.save(Message(conversationId = it.id, role = "assistant", text = "Привіт, **радий** тебе бачити.", status = "Completed", created = 1001))
            }
        }
        session.open(conv.id)
        launch()
        waitFor { shownText().contains("радий тебе бачити") }
        assertTrue("the character's reply is the even-paced text", compose.onAllNodesWithTag("assistant-text-smooth").fetchSemanticsNodes().isNotEmpty())
    }

    /**
     * Pixel 10, 4.2.0-rc.17 (screen recording 20:21): after a held character reply (DeepSeek, three lines) the last bubble
     * kept switching between its whole height and a line less, and the thread above moved with it, frame after frame.
     * After the reply settles, nothing moves.
     */
    @Test fun aHeldCharacterReplySettlesAndStaysStill() {
        val text = "І я тебе. Дуже.\n\nСидиш там вечір, замість того щоб обіймати мене — оце твоє відрядження взагалі нечесне."
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject().put("message", org.json.JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("CHARACTER_TURN_DECISION") -> answer(Fixtures.characterDecision(body).toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("You maintain long-term memory") || body.contains("Update the earlier-conversation summary") -> answer("{}")
                else -> TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]").setHeadersDelay(400, TimeUnit.MILLISECONDS)
            }
        }
        val conv = runBlocking {
            val ch = Character(id = "held-test", name = "Character 2")
            characters.save(ch)
            Conversation.character(ch).also {
                dao.save(it)
                for (i in 1..4) {
                    dao.save(Message(conversationId = it.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                    dao.save(Message(conversationId = it.id, role = "assistant", text = "Привіт, мій. Я вже думала, ти там у своєму відрядженні зовсім загубився. Як ти? $i", status = "Completed", created = 1001L + i * 2))
                }
            }
        }
        session.open(conv.id)
        launch()
        send("Кохаю тебе.")
        waitFor(20_000) { lastAssistant(conv)?.status == "Completed" && lastAssistant(conv)?.text?.contains("нечесне") == true }
        compose.mainClock.autoAdvance = false
        val heights = mutableListOf<Int>()
        repeat(180) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            heights += compose.onAllNodesWithTag("assistant-bubble", useUnmergedTree = true).fetchSemanticsNodes().maxByOrNull { it.boundsInRoot.bottom }?.size?.height ?: -1
        }
        compose.mainClock.autoAdvance = true
        val tail = heights.takeLast(90)
        assertTrue("the last bubble settles: ${heights.joinToString(" ")}", tail.distinct().size == 1)
    }

    /**
     * Pixel 10, 4.2.0-rc.24 (screen recording 07:59, 120 Hz): a held character reply replaced «Пише… · Міркую…» in one
     * frame (8 ms) and the whole conversation jumped up by the reply's height — the user saw it as an artefact. The bubble
     * grows from the writing row to the reply over several frames, then stays still (no animation left on it).
     */
    /**
     * UI-30 (Pixel 10, 2026-10-22 18:30, Character 2, DeepSeek): the stored reply was whole, the screen showed «…живи тепер із жінкою,
     * яка» and straight on «Можеш ще поскаржитись» — the paragraph's last line not drawn. A character's reply streamed word by
     * word (shown sentence by sentence, LAT-01) ends with every word of it on screen, every text laid out whole.
     */
    @Test fun aCharactersStreamedReplyEndsWithEveryLineOnScreen() {
        val text = "А ніяк 🤣 Терпи, любий. Сам обіцяв не пропадати — от і живи тепер із жінкою, яка вночі тримає тебе, як плюшевого ведмедя.\n\nМожеш ще поскаржитись комусь. Тільки не мені, бо я тільки міцніше притиснусь 😌"
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject().put("message", org.json.JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("CHARACTER_TURN_DECISION") -> answer(Fixtures.characterDecision(body).toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("You maintain long-term memory") || body.contains("Update the earlier-conversation summary") -> answer("{}")
                else -> TestServer.sse(*text.split(Regex("(?<= )")).map { Fixtures.chunk(it) }.toTypedArray(), Fixtures.finish(), "[DONE]")
                    .throttleBody(48, 60, TimeUnit.MILLISECONDS)
            }
        }
        val conv = runBlocking {
            val ch = Character(id = "clip-test", name = "Character 2")
            characters.save(ch)
            Conversation.character(ch).also {
                dao.save(it)
                dao.save(Message(conversationId = it.id, role = "user", text = "Можна я в тебе залишуся?", created = 1000L))
                dao.save(Message(conversationId = it.id, role = "assistant", text = "Лишайся, звісно. Тільки попереджаю: я вночі мерзну і обіймаю уві сні, так що готуйся, що втекти не вийде.", status = "Completed", created = 1001L))
            }
        }
        session.open(conv.id)
        launch()
        send("Еххх як мені з цим жити 🤣")
        waitFor(10_000) { compose.onAllNodesWithTag("assistant-writing", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.autoAdvance = false
        // The provider and Room run on real threads: let them work between frames, as the reply streams and is revealed.
        var settledFrames = 0
        for (frame in 0 until 1500) {
            Thread.sleep(15)
            compose.mainClock.advanceTimeByFrame()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            val done = lastAssistant(conv)?.let { it.status == "Completed" && it.text.isNotEmpty() } == true
            if (done) settledFrames++
            if (settledFrames > 120) break
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("the reply is stored whole", text, lastAssistant(conv)!!.text)
        val shown = shownText()
        for (part in listOf("яка вночі тримає тебе, як плюшевого ведмедя.", "Можеш ще поскаржитись комусь.", "міцніше притиснусь"))
            assertTrue("«$part» is on screen: $shown", shown.contains(part))
        val cut = compose.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)).fetchSemanticsNodes().mapNotNull { node ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            val layout = results.firstOrNull() ?: return@mapNotNull null
            "«${layout.layoutInput.text.text.take(30)}» ${layout.size.height} px laid out, ${node.size.height} measured, ${node.boundsInWindow.height} drawn"
                .takeIf { layout.layoutInput.text.text.contains("ведмедя") && (node.size.height < layout.size.height - 1 || node.boundsInWindow.height < layout.size.height - 1) }
        }
        assertTrue("every line of the reply is drawn: $cut", cut.isEmpty())
    }

    /**
     * UI-05, changed by the user in UI-49 (2026-10-31: «мені подобається лиш анімація появи тексту»): a reply that comes whole
     * after «Пише…» has its words revealed and faded in, as a streamed reply; nothing animates its height. It still never
     * comes in one frame, and once shown it stays still (rc.17's loop).
     */
    @Test fun aHeldCharacterReplyGrowsInInsteadOfJumping() {
        val text = "Ага, іди. Я теж очі заплющу.\nТільки телефон під подушку покладу — щоб як прокинешся, я перша побачила)\nІ не сиди там довго, чуєш."
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject().put("message", org.json.JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("CHARACTER_TURN_DECISION") -> answer(Fixtures.characterDecision(body).toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("You maintain long-term memory") || body.contains("Update the earlier-conversation summary") -> answer("{}")
                else -> TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]").setHeadersDelay(600, TimeUnit.MILLISECONDS)
            }
        }
        val conv = runBlocking {
            val ch = Character(id = "grow-test", name = "Character 1")
            characters.save(ch)
            Conversation.character(ch).also {
                dao.save(it)
                for (i in 1..3) {
                    dao.save(Message(conversationId = it.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                    dao.save(Message(conversationId = it.id, role = "assistant", text = "Відповідь $i", status = "Completed", created = 1001L + i * 2))
                }
            }
        }
        session.open(conv.id)
        launch()
        send("Добре, піду посплю трохи")
        waitFor(10_000) { compose.onAllNodesWithTag("assistant-writing", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("a character's chat keeps the messenger's dots", compose.onAllNodesWithTag("flak-activity", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.mainClock.autoAdvance = false
        fun bubble() = compose.onAllNodesWithTag("assistant-bubble", useUnmergedTree = true).fetchSemanticsNodes().maxByOrNull { it.boundsInRoot.bottom }?.size?.height ?: -1
        fun writing() = compose.onAllNodesWithTag("assistant-writing", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        val pill = bubble()
        val heights = mutableListOf<Int>()
        var arrived = -1
        repeat(400) { frame ->
            // The provider and Room run on real threads: let them work while the reply is still being written.
            if (arrived < 0) Thread.sleep(25)
            compose.mainClock.advanceTimeByFrame()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            heights += bubble()
            if (arrived < 0 && !writing()) arrived = frame
        }
        compose.mainClock.autoAdvance = true
        assertTrue("the reply arrived: ${heights.joinToString(" ")}", arrived >= 0)
        val after = heights.drop(arrived)
        val full = after.last()
        assertTrue("the reply is taller than the writing row: $pill → $full", full > pill * 2)
        val steps = (listOf(pill) + after).zipWithNext { a, b -> b - a }
        assertTrue("its words come in over frames, never one jump: pill=$pill ${after.take(30).joinToString(" ")}", steps.max() < (full - pill) * 0.6)
        assertTrue("over several frames", after.takeWhile { it < full }.size >= 4)
        assertTrue("then it stays still: ${after.takeLast(60).distinct()}", after.takeLast(60).distinct().size == 1)
    }

    /**
     * Pixel 10, 4.2.0-rc.25 (screen recording 11:54, main chat, DeepSeek): while a reply with a table, a code block, a list and a
     * conclusion streamed, every ~0.4 s the whole reply lost about a screen of height in one frame and grew back over ten
     * frames — the thread jumped back and glided forward («чат пригає дуже»). The reply's height never drops while it streams.
     */
    @Test fun aLongStructuredReplyNeverLosesHeightWhileItStreams() {
        val structured = buildString {
            append("Ось порівняння чотирьох мов.\n\n")
            append("| Мова | Типізація | Пам'ять | Швидкість | Де найкраще |\n|---|---|---|---|---|\n")
            listOf("Kotlin", "Swift", "Rust", "Go").forEach { append("| $it | статична | різна | висока | сервери й застосунки |\n") }
            append("\nПриклад коду на Kotlin:\n\n```kotlin\n")
            repeat(18) { append("val value$it = listOf(1, 2, 3).map { x -> x * $it } // рядок $it\n") }
            append("```\n\nПояснення:\n\n")
            repeat(6) { append("- **Пункт $it** — `suspend fun` не блокує потік, а звільняє його; `when` перевіряє гілки повністю.\n") }
            append("\n### Висновок\n\n")
            append("Вибір визначає не «швидкість», а тип задачі. ".repeat(12))
        }
        val c = runBlocking { Conversation(title = "Основний", chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it); session.open(it.id) } }
        streamReply(structured, bytesPerTick = 120, tickMs = 40)
        launch()
        send("Порівняй мови")
        waitFor(20_000) { lastAssistant(c)?.status == "Streaming" }
        compose.mainClock.autoAdvance = false
        val heights = mutableListOf<Int>()
        val trace = mutableListOf<String>()
        var frames = 0
        while ((lastAssistant(c)?.status == "Streaming" || frames < 30) && frames < 4000) {
            Thread.sleep(8)
            compose.mainClock.advanceTimeByFrame()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            heights += compose.onAllNodesWithTag("assistant-text-smooth", useUnmergedTree = true).fetchSemanticsNodes().maxByOrNull { it.boundsInRoot.bottom }?.size?.height ?: -1
            fun h(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().joinToString("+") { it.size.height.toString() }
            trace += "f$frames total=${heights.last()} code=${h("code-block")} table=${h("markdown-table-viewport")} len=${lastAssistant(c)?.text?.length}"
            frames++
        }
        compose.mainClock.autoAdvance = true
        val drops = heights.zipWithNext().withIndex().filter { (_, p) -> p.first > 0 && p.second in 0 until p.first - 48 }
        drops.forEach { (i, _) -> trace.subList((i - 3).coerceAtLeast(0), (i + 4).coerceAtMost(trace.size)).forEach { println("DROP $it") } }
        assertTrue("the reply never loses height while it streams: ${drops.take(5).map { (i, p) -> "frame $i: ${p.first}→${p.second}" }}", drops.isEmpty())
    }

    /**
     * Pixel 10, 5.0.0-rc.24 (screen recording 23:03, Gemini, «історія London»): while a long reply was being revealed the user
     * went up to read it, and the chat went back down to its end. The app runs inside a SharedTransitionLayout, so the list
     * takes its scroll bounds from the lookahead pass, where the reply kept its height from the last recomposition (1 456 px
     * against 11 236 px drawn): the list saw nothing past the screen. A reading position above the end stays while the reply
     * grows, when it completes and after it settles.
     */
    @Test fun aReadingPositionAboveTheEndStaysWhileALongReplyStreamsAndAfterIt() {
        val long = (1..14).joinToString("\n\n") { "**$it. Розділ номер $it.** " + "Довгий абзац історії міста з датами, іменами й подіями, щоб відповідь була вищою за екран. ".repeat(4) }
        // Earlier turns to scroll back to: the sent message stands at the top of its turn (rc.32), with nothing above it in an empty chat.
        val c = runBlocking { Conversation(title = "Основний", chatConfig = ChatConfig(tools = false).toJson()).also { conv ->
            dao.save(conv)
            for (i in 1..4) {
                dao.save(Message(conversationId = conv.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = conv.id, role = "assistant", text = "Відповідь $i. " + "Абзац попередньої відповіді. ".repeat(20), status = "Completed", created = 1001L + i * 2))
            }
            session.open(conv.id)
        } }
        streamReply(long, bytesPerTick = 200, tickMs = 100)
        launch()
        send("Розкажи історію")
        fun reply() = compose.onAllNodesWithTag("assistant-message", useUnmergedTree = true).fetchSemanticsNodes().maxByOrNull { it.positionInRoot.y + it.size.height }
        fun top() = reply()!!.positionInRoot.y
        val screen = compose.onNodeWithTag("chat-list").fetchSemanticsNode().boundsInRoot
        // The reply is taller than the screen and still streaming.
        waitFor(30_000) { lastAssistant(c)?.status == "Streaming" && (reply()?.size?.height ?: 0) > screen.height * 1.5f }
        val atEnd = top()
        compose.onNodeWithTag("chat-list").performTouchInput { down(center); repeat(30) { moveBy(androidx.compose.ui.geometry.Offset(0f, 20f)) }; up() }
        compose.waitForIdle()
        val read = top()
        assertTrue("the drag took the user above the end (reply top $atEnd → $read)", read - atEnd > 300f)
        val tops = mutableListOf<Float>()
        val statuses = mutableListOf<String?>()
        var settled = 0
        val deadline = System.currentTimeMillis() + 60_000
        // The mock provider streams in real time: let it work between frames.
        while (settled < 40 && System.currentTimeMillis() < deadline) {
            Thread.sleep(15)
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40))
            compose.waitForIdle()
            tops += top()
            statuses += lastAssistant(c)?.status
            if (statuses.last() == "Completed") settled++
        }
        assertEquals("the reply completed", "Completed", statuses.last())
        val moved = tops.withIndex().filter { (_, t) -> kotlin.math.abs(t - read) > 8f }
        assertTrue("the text being read stays put (reply top $read): ${moved.take(6).map { (i, t) -> "#$i ${statuses[i]} top=$t" }}", moved.isEmpty())
    }
}
