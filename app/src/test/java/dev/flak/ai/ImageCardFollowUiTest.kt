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
 * The user, 2026-10-18 (two screenshots, «як є і як має бути»): in Emiliia's chat «Скинь фото зай» left the generation card
 * under the composer — its status «Очікую відповідь генератора…» hidden and the jump button up — where it belongs above the
 * composer, whole, with its status in view. A character chat follows its end (anchorTurns = false); the card must end there.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageCardFollowUiTest {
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
    private lateinit var provider: ProviderEntity

    private val seedream = org.json.JSONObject(
        """{"id":"bytedance-seed/seedream-4.5","name":"ByteDance Seed: Seedream 4.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","9:16"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
           "supports_streaming":false,"_api":"images"}""")

    private fun png(size: Int): ByteArray {
        val b = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject()
        .put("message", org.json.JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        TestServer.semanticFixture = true
        engine.networkRetryDelays = emptyList()
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                // The generator takes its time, as Seedream does: the card waits on the screen.
                r.path!!.contains("/images") -> MockResponse().setBody(org.json.JSONObject().put("data", org.json.JSONArray().put(org.json.JSONObject().put("b64_json", b64))).toString())
                    .setBodyDelay(20, TimeUnit.SECONDS)
                body.contains("CHARACTER_SCENE_BRIEF") -> plain("""{"photo_type":"PORTRAIT","location":"at home on the couch","composition":"three-quarter from the side","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}""")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Ось."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            session.awaitRestored(); session.open(null)
            provider = Fixtures.seedProvider(dao, prefs)
            dao.saveModels(listOf(ModelEntity(provider.id, seedream.getString("id"), seedream.getString("name"), seedream.toString(), true)))
            prefs.set("theme", "Dark"); prefs.set("palette", "Default")
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        runBlocking { listOf("theme", "palette", "notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))

    @Test fun theGenerationCardEndsAboveTheComposerWithItsStatusInView() {
        val ch = Character(id = "emilia", name = "Емілія", memoryMode = "OFF")
        val c = runBlocking {
            characters.save(ch)
            Conversation.character(ch).copy(chatConfig = ChatConfig(imageModel = "${provider.id}|bytedance-seed/seedream-4.5").toJson()).also { dao.save(it) }
        }
        runBlocking {
            for (i in 1..6) {
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i. " + "Довгий абзац. ".repeat(12), status = "Completed", created = 1001L + i * 2))
            }
            session.open(c.id)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Повідомлення").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Скинь фото зай")
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Надіслати").performClick()
        var seenFrames = 0
        var statusBottom = Float.NaN
        var fieldTop = Float.NaN
        val trace = StringBuilder()
        val deadline = System.currentTimeMillis() + 60_000
        while (seenFrames < 90 && System.currentTimeMillis() < deadline) {
            Thread.sleep(4)
            compose.mainClock.advanceTimeByFrame()
            idle()
            val status = compose.onAllNodesWithTag("image-stage-status", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull() ?: continue
            statusBottom = status.boundsInRoot.bottom
            fieldTop = compose.onNodeWithContentDescription("Повідомлення").fetchSemanticsNode().boundsInRoot.top
            if (seenFrames % 10 == 0) trace.append("${seenFrames}:${statusBottom.toInt()}/${fieldTop.toInt()} ")
            seenFrames++
        }
        compose.mainClock.autoAdvance = true
        println("IMAGE-CARD $trace")
        assertTrue("the generation card was shown", seenFrames > 0)
        assertTrue("the card's status ends above the composer: status bottom $statusBottom, composer field top $fieldTop; $trace", statusBottom <= fieldTop)
    }

    @Test fun theGenerationCardGlidesIntoViewEvenAfterFollowWasOff() {
        val ch = Character(id = "emilia-2", name = "Анюшка en", memoryMode = "OFF")
        val c = runBlocking {
            characters.save(ch)
            Conversation.character(ch).copy(chatConfig = ChatConfig(imageModel = "${provider.id}|bytedance-seed/seedream-4.5").toJson()).also { dao.save(it) }
        }
        val now = System.currentTimeMillis()
        val pendingId = "pending-photo-turn"
        runBlocking {
            for (i in 1..6) {
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i. " + "Довгий абзац. ".repeat(14), status = "Completed", created = 1001L + i * 2))
            }
            dao.save(Message(id = "user-photo-turn", conversationId = c.id, role = "user", text = "Покажи фото", created = now - 500))
            dao.save(Message(id = pendingId, conversationId = c.id, role = "assistant", text = "", status = "Preparing", created = now - 400))
            session.open(c.id)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Повідомлення").fetchSemanticsNodes().isNotEmpty() }
        // Simulate the in-place transition of the pending assistant turn into a photo card (mode=image),
        // even if follow had been dropped while reading above or after a long previous reply.
        runBlocking {
            val pending = dao.message(pendingId)!!
            dao.save(pending.copy(status = "ToolCall", model = "Seedream V5.5", meta = """{"mode":"image"}"""))
        }
        compose.mainClock.autoAdvance = false
        var seenFrames = 0
        var statusBottom = Float.NaN
        var fieldTop = Float.NaN
        while (seenFrames < 60) {
            Thread.sleep(4)
            compose.mainClock.advanceTimeByFrame()
            idle()
            val status = compose.onAllNodesWithTag("image-stage-status", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull() ?: continue
            statusBottom = status.boundsInRoot.bottom
            fieldTop = compose.onNodeWithContentDescription("Повідомлення").fetchSemanticsNode().boundsInRoot.top
            seenFrames++
        }
        compose.mainClock.autoAdvance = true
        assertTrue("the generation card was shown", seenFrames > 0)
        assertTrue("the in-place generation card glides its status above the composer: $statusBottom <= $fieldTop", statusBottom <= fieldTop)
    }

    /**
     * 9.3.8 turned following back on for any card of a fresh turn — also after the user had scrolled up to read: the card
     * took the list back from the user. A drag after the turn began keeps the user where they are (AGENTS: following stops
     * when the user scrolls up).
     */
    @Test fun aCardOfAFreshTurnLeavesTheUserWhereTheyScrolled() {
        val ch = Character(id = "emilia-3", name = "Character 2", memoryMode = "OFF")
        val c = runBlocking {
            characters.save(ch)
            Conversation.character(ch).copy(chatConfig = ChatConfig(imageModel = "${provider.id}|bytedance-seed/seedream-4.5").toJson()).also { dao.save(it) }
        }
        val now = System.currentTimeMillis()
        val pendingId = "pending-photo-turn-3"
        runBlocking {
            for (i in 1..6) {
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i. " + "Довгий абзац. ".repeat(14), status = "Completed", created = 1001L + i * 2))
            }
            dao.save(Message(id = "user-photo-turn-3", conversationId = c.id, role = "user", text = "Покажи фото", created = now - 500))
            dao.save(Message(id = pendingId, conversationId = c.id, role = "assistant", text = "", status = "Preparing", created = now - 400))
            session.open(c.id)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // The thread itself must be laid out before it is dragged: under the full suite's load the composer came a frame ahead of it.
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Повідомлення").fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodesWithTag("chat-list").fetchSemanticsNodes().isNotEmpty() && compose.onAllNodesWithText("Покажи фото").fetchSemanticsNodes().isNotEmpty() }
        // The user reads above: a drag up the thread.
        compose.onNodeWithTag("chat-list").performTouchInput { swipeDown(startY = centerY - 300f, endY = centerY + 600f) }
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithTag("chat-jump-to-latest").fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            val pending = dao.message(pendingId)!!
            dao.save(pending.copy(status = "ToolCall", model = "Seedream V5.5", meta = """{"mode":"image"}"""))
        }
        compose.mainClock.autoAdvance = false
        repeat(60) { Thread.sleep(4); compose.mainClock.advanceTimeByFrame(); idle() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val fieldTop = compose.onNodeWithContentDescription("Повідомлення").fetchSemanticsNode().boundsInRoot.top
        val status = compose.onAllNodesWithTag("image-stage-status", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        assertTrue("the list stayed where the user scrolled: the card's status is not pulled into view (${status?.boundsInRoot}, field top $fieldTop)",
            status == null || status.boundsInRoot.top >= fieldTop)
        assertTrue("the jump button still offers the end", compose.onAllNodesWithTag("chat-jump-to-latest").fetchSemanticsNodes().isNotEmpty())
    }
}
