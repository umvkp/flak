package dev.flak.ai

import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.background.AppVisibility
import dev.flak.ai.domain.background.GenerationActionReceiver
import dev.flak.ai.domain.background.GenerationRuntime
import dev.flak.ai.domain.background.GenerationService
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.domain.background.RunningJob
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Background execution: persistent job record, foreground service, notification policy
 * (foreground → none, background → exactly one), cancel from the notification, recovery after
 * process death, and controlled retry over a short network loss. Runs through the real engine and
 * HTTP stack; Android lifecycle is simulated with Robolectric (see docs/TESTING.md for the
 * real-device matrix).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class BackgroundExecutionTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var runtime: GenerationRuntime
    @Inject lateinit var visibility: AppVisibility

    private val app get() = ApplicationProvider.getApplicationContext<HiltTestApplication>()
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    @Volatile private var imageDelaySeconds = 0L

    private val b64 by lazy {
        val bitmap = android.graphics.Bitmap.createBitmap(6, 4, android.graphics.Bitmap.Config.ARGB_8888)
        java.util.Base64.getEncoder().encodeToString(java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        JobLog.events.clear()
        engine.networkRetryDelays = emptyList()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()).setHeadersDelay(imageDelaySeconds, java.util.concurrent.TimeUnit.SECONDS)
            else TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl())
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    @After
    fun tearDown() {
        // Leave the app "in background" for the next test.
        while (visibility.visible.value) visibility.stopped()
    }

    private fun manager() = shadowOf(app.getSystemService(NotificationManager::class.java))

    // Group-summary notifications also live on the RESULTS channel; exclude them so `results()`
    // keeps meaning "the per-conversation notifications", as every existing assertion expects.
    private fun results() = manager().allNotifications.filter { it.channelId == Notifications.RESULTS && it.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 }

    private fun summary() = manager().allNotifications.singleOrNull { it.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0 }

    private fun chat(): Conversation = Conversation().also { runBlocking { dao.save(it) } }

    private fun generate(c: Conversation, text: String, image: Boolean = true): kotlinx.coroutines.Job = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = image))!!
    }

    private fun finish(job: kotlinx.coroutines.Job) = runBlocking {
        withTimeout(20_000) {
            job.join()
            engine.background.first { it == 0 }
        }
    }

    private fun answer(c: Conversation) = runBlocking { dao.history(c.id).last { it.role == "assistant" } }

    @Test
    fun oneRequestIsOnePersistedJobWithEverythingABackgroundRunNeeds() {
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        val job = runBlocking { jobs.forConversation(c.id) }.single()
        val user = runBlocking { dao.history(c.id) }.single { it.role == "user" }
        assertEquals(GenerationJob.KIND_IMAGE, job.kind)
        assertEquals("COMPLETED", job.state)
        assertEquals(answer(c).id, job.messageId)
        assertEquals(user.id, job.requestMessageId)
        assertEquals("намалюй кота на даху", job.prompt)
        assertEquals("OpenRouter", job.provider)
        assertEquals("openai/gpt-image-2.5-flare", job.model)
        assertEquals("", job.remoteJobId)
        // Started as a foreground service at the user's action.
        assertEquals(GenerationService::class.java.name, shadowOf(app).nextStartedService.component?.className)
        val trail = JobLog.events.map { it.substringBefore(' ') }
        assertEquals(listOf("JOB_CREATED", "JOB_STARTED", "PROVIDER_REQUEST_STARTED", "JOB_COMPLETED"), trail.filter { it in setOf("JOB_CREATED", "JOB_STARTED", "PROVIDER_REQUEST_STARTED", "JOB_COMPLETED") })
        assertTrue("nothing secret in the log", JobLog.events.none { it.contains("sk-") || it.contains("base64") || it.contains(b64.take(12)) })
        assertTrue(runtime.running.value.isEmpty())
    }

    @Test
    fun completionInBackgroundPostsOneNotificationThatOpensTheRightChatAndResult() {
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        val done = answer(c)
        assertEquals(1, JSONArray(done.images).length())
        val posted = results().single()
        assertEquals("Зображення готове", posted.extras.getString("android.title"))
        val intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(Notifications.ACTION_OPEN_CHAT, intent.action)
        assertEquals(c.id, intent.getStringExtra(Notifications.EXTRA_CONVERSATION))
        assertEquals(done.id, intent.getStringExtra(Notifications.EXTRA_MESSAGE))
        assertTrue(runBlocking { jobs.forMessage(done.id)!! }.notified)
        assertEquals(1, JobLog.events.count { it.startsWith("NOTIFICATION_POSTED") })
    }

    @Test
    fun repeatedAnswersInTheSameConversationUpdateOneNotificationInsteadOfStacking() {
        val c = chat()
        finish(generate(c, "перше", image = false))
        assertEquals(1, results().size)
        finish(generate(c, "друге", image = false))
        finish(generate(c, "третє", image = false))
        // Still exactly one child notification for this conversation — Android updated it in place,
        // even though three separate jobs (three separate ids) completed.
        assertEquals(1, results().size)
        assertEquals(3, JobLog.events.count { it.startsWith("NOTIFICATION_POSTED") })
    }

    @Test
    fun twoConversationsGetTwoGroupedNotificationsPlusOneSummary() {
        val c1 = chat()
        val c2 = chat()
        finish(generate(c1, "перше", image = false))
        finish(generate(c2, "друге", image = false))
        val posted = results()
        assertEquals(2, posted.size)
        assertTrue("every child carries the stable group key", posted.all { it.group == Notifications.GROUP_AI_MESSAGES })
        val ids = setOf(Notifications.resultId(c1.id), Notifications.resultId(c2.id))
        assertEquals(2, ids.size)
        val group = summary()
        assertNotNull("a real group-summary notification exists once children are posted", group)
        assertEquals(Notifications.GROUP_AI_MESSAGES, group!!.group)
        assertEquals(Notifications.RESULTS, group.channelId)
    }

    @Test
    fun openingAConversationClearsItsNotificationAndTheOrphanedSummary() {
        val c = chat()
        finish(generate(c, "привіт", image = false))
        assertEquals(1, results().size)
        assertNotNull("summary exists while a child is posted", summary())

        Notifications.cancelResult(app, c.id)

        assertTrue("the conversation's own notification is gone", results().isEmpty())
        assertNull("no orphaned summary once the last child is cancelled", summary())
    }

    @Test
    fun openingOneOfTwoConversationsKeepsTheOtherAndRefreshesTheSummary() {
        val c1 = chat()
        val c2 = chat()
        finish(generate(c1, "перше", image = false))
        finish(generate(c2, "друге", image = false))
        assertEquals(2, results().size)

        Notifications.cancelResult(app, c1.id)

        assertEquals("c2's notification stays untouched", 1, results().size)
        assertNotNull("summary is refreshed, not removed, while one child remains", summary())
    }

    @Test
    fun completionInForegroundStaysInTheChatWithoutASystemNotification() {
        visibility.started()
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        assertEquals(1, JSONArray(answer(c).images).length())
        assertTrue(results().isEmpty())
    }

    @Test
    fun failureInBackgroundIsOneNotificationWithTheRootCause() {
        TestServer.networkDown = true
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        val posted = results().single()
        assertEquals("Не вдалося створити зображення", posted.extras.getString("android.title"))
        assertEquals("Немає з’єднання з OpenRouter", posted.extras.getString("android.text"))
        val job = runBlocking { jobs.forConversation(c.id) }.single()
        assertEquals("FAILED", job.state)
        assertEquals("NetworkError", JSONObject(job.error).getString("kind"))
        assertFalse(JSONObject(answer(c).meta).has("error"))
    }

    @Test
    fun deniedNotificationPermissionChangesNothingButTheNotification() {
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        assertEquals(1, JSONArray(answer(c).images).length())
        assertEquals("COMPLETED", runBlocking { jobs.forConversation(c.id) }.single().state)
        assertTrue(results().isEmpty())
        assertTrue(JobLog.events.any { it.startsWith("NOTIFICATION_SKIPPED") })
    }

    @Test
    fun cancelFromTheNotificationStopsTheRequestAndNeverShowsALateResult() {
        imageDelaySeconds = 30
        val c = chat()
        val job = generate(c, "намалюй кота на даху")
        runBlocking { withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(20) } }
        val started = System.currentTimeMillis()
        GenerationActionReceiver().onReceive(app, Intent(GenerationActionReceiver.ACTION_CANCEL).putExtra(Notifications.EXTRA_CONVERSATION, c.id))
        finish(job)
        assertTrue("cancel does not wait for the provider", System.currentTimeMillis() - started < 5_000)
        val stopped = answer(c)
        assertEquals("Cancelled", stopped.status)
        assertEquals("[]", stopped.images)
        assertEquals("Cancelled", JSONObject(stopped.meta).getJSONObject("imageFailure").getString("kind"))
        assertEquals("CANCELLED", runBlocking { jobs.forConversation(c.id) }.single().state)
        assertTrue(results().isEmpty())
        assertTrue(runtime.running.value.isEmpty())
        assertTrue(c.id !in engine.active.value)
        // Later nothing arrives in that message.
        Thread.sleep(300)
        assertEquals("[]", answer(c).images)
    }

    /**
     * dev.15 DEVICE FAIL: with several jobs running at once, the shared ongoing notification's single
     * "Скасувати" action targeted only `jobs.firstOrNull()`'s conversation — one tap cancelled one job
     * while the notification kept reporting "Завдань: N-1", which looked like Cancel had failed. The
     * action must now cancel every job the notification currently represents.
     */
    @Test
    fun cancelFromTheSharedNotificationStopsEveryJobItRepresentsNotJustTheFirst() {
        imageDelaySeconds = 30
        val c1 = chat()
        val c2 = chat()
        val job1 = generate(c1, "намалюй кота")
        val job2 = generate(c2, "намалюй собаку")
        runBlocking { withTimeout(10_000) { while (TestServer.requests.count { it.path!!.contains("/images") } < 2) kotlinx.coroutines.delay(20) } }
        val notification = Notifications.ongoing(app, runtime.running.value.values)
        val intent = shadowOf(notification.actions.single().actionIntent).savedIntent
        GenerationActionReceiver().onReceive(app, intent)
        finish(job1)
        finish(job2)
        assertEquals("Cancelled", answer(c1).status)
        assertEquals("Cancelled", answer(c2).status)
        assertTrue(runtime.running.value.isEmpty())
        assertTrue(c1.id !in engine.active.value)
        assertTrue(c2.id !in engine.active.value)
    }

    /**
     * dev.15 device follow-up: `cancel()` (used by the in-chat STOP button and the notification's
     * "Скасувати" — both fire-and-forget, unlike `cancelAndJoin`) marks the job `Cancelling` but does
     * not wait for its `finally` block (the actual terminal write + `finishJob`) to run. `generate()`/
     * `retryImageAsync()` only refused a NEW request while the old `Job.isActive` was true — but
     * `isActive` already flips to false the instant `cancel()` is called, before that cleanup runs.
     * A second request landing in this window registered a NEW job for the SAME conversation while
     * the old one was still mid-cleanup, letting two coroutines race to write the same message/job row.
     */
    @Test
    fun cancelIsFireAndForgetSoANewRequestMustNotStartWhileTheOldOneIsStillCleaningUp() {
        imageDelaySeconds = 30
        val c = chat()
        val job1 = generate(c, "намалюй кота")
        runBlocking { withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(20) } }
        engine.cancel(c.id) // fire-and-forget: returns immediately, cleanup has not necessarily run yet
        assertTrue("the cancelled job's registry entry is still present right after cancel() returns", c.id in engine.active.value)
        val job2 = runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "ще"))
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = true))
        }
        assertNull("a second job must not start for a conversation whose previous job is still cleaning up", job2)
        finish(job1)
        assertEquals("Cancelled", answer(c).status)
        assertTrue(c.id !in engine.active.value)
    }

    @Test
    fun afterProcessDeathAnUnfinishedJobBecomesInterruptedNotAnEndlessLoader() {
        val c = chat()
        val user = Message(conversationId = c.id, role = "user", text = "намалюй кота на даху", created = 1_000)
        val stuck = Message(conversationId = c.id, role = "assistant", status = "ToolCall", created = 1_001, meta = JSONObject().put("mode", "image").put("route", JSONObject().put("intent", "GENERATE_IMAGE").put("count", 1).put("selfContained", true)).toString())
        val text = Message(conversationId = c.id, role = "assistant", status = "Streaming", text = "Частина відповіді", created = 1_002)
        runBlocking {
            dao.save(user)
            dao.save(stuck)
            dao.save(text)
            jobs.save(GenerationJob(id = "dead-image", conversationId = c.id, messageId = stuck.id, requestMessageId = user.id, kind = GenerationJob.KIND_IMAGE, provider = "OpenRouter", state = "GENERATING", created = 1_000, updated = 1_000))
            jobs.save(GenerationJob(id = "dead-chat", conversationId = c.id, messageId = text.id, kind = GenerationJob.KIND_CHAT, provider = "OpenRouter", state = "GENERATING", created = 1_000, updated = 1_000))
            engine.reconcileInterrupted()
        }
        val image = runBlocking { dao.message(stuck.id)!! }
        assertEquals("no loader after recovery", "Completed", image.status)
        val failure = NormalizedError.from(JSONObject(image.meta).getJSONObject("imageFailure"))!!
        assertEquals("Генерацію перервано", FailurePresenter.present(failure, FailureOperation.IMAGE).title)
        val chatMessage = runBlocking { dao.message(text.id)!! }
        assertEquals("Failed", chatMessage.status)
        assertEquals("partial text is kept", "Частина відповіді", chatMessage.text)
        assertEquals("INTERRUPTED", runBlocking { jobs.job("dead-image")!! }.state)
        assertEquals("INTERRUPTED", runBlocking { jobs.job("dead-chat")!! }.state)
        assertTrue("nothing is re-sent automatically", TestServer.requests.isEmpty())
        assertEquals(2, JobLog.events.count { it.startsWith("JOB_RECOVERED") })
        assertTrue(results().isEmpty())

        // The user retries the interrupted image: same message, same job id, attempt 2.
        runBlocking { withTimeout(20_000) { engine.retryImageAsync(stuck.id, c.id) {}!!.join() } }
        val done = runBlocking { dao.message(stuck.id)!! }
        assertEquals(1, JSONArray(done.images).length())
        val job = runBlocking { jobs.job("dead-image")!! }
        assertEquals("COMPLETED", job.state)
        assertEquals(2, job.attempt)
        assertEquals(1, TestServer.requests.count { it.path!!.contains("/images") })
    }

    @Test
    fun aShortNetworkLossIsRetriedWithBackoffAndTheImageStillArrives() {
        engine.networkRetryDelays = listOf(50L, 100L)
        TestServer.lookupFailures.set(2)
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        val done = answer(c)
        assertEquals(1, JSONArray(done.images).length())
        assertFalse(JSONObject(done.meta).has("imageFailure"))
        assertEquals(2, JobLog.events.count { it.startsWith("NETWORK_RETRY") })
        assertEquals("COMPLETED", runBlocking { jobs.forConversation(c.id) }.single().state)
        assertEquals("one request reached the provider", 1, TestServer.requests.count { it.path!!.contains("/images") })
    }

    @Test
    fun retriesAreBoundedAndEndInOneFailure() {
        engine.networkRetryDelays = listOf(20L, 20L)
        TestServer.networkDown = true
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        assertEquals(2, JobLog.events.count { it.startsWith("NETWORK_RETRY") })
        assertTrue(JSONObject(answer(c).meta).has("imageFailure"))
        assertEquals(1, runBlocking { dao.history(c.id) }.count { it.role == "assistant" })
    }

    @Test
    fun serviceHoldsAnOngoingNotificationWithCancelAndStopsWhenIdle() {
        val service = Robolectric.buildService(GenerationService::class.java).create().get()
        runtime.begin(RunningJob("j1", "conv-1", GenerationJob.KIND_IMAGE, "OpenRouter", "openai/gpt-image-2.5-flare"))
        service.onStartCommand(Intent(app, GenerationService::class.java), 0, 1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val shadow = shadowOf(service)
        val ongoing = shadow.lastForegroundNotification
        assertNotNull(ongoing)
        assertEquals("FlaK — Генерую зображення…", ongoing.extras.getString("android.title"))
        assertEquals("OpenRouter · gpt-image-2.5-flare", ongoing.extras.getString("android.text"))
        assertEquals("Скасувати", ongoing.actions.single().title)
        assertEquals(Notifications.TASKS, ongoing.channelId)
        runtime.end("j1")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(shadow.isStoppedBySelf)
        assertTrue(shadow.isForegroundStopped)
    }
}
