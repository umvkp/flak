package dev.flak.ai

import android.app.NotificationManager
import android.content.Intent
import androidx.core.app.NotificationCompat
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
import dev.flak.ai.domain.background.NotificationReplies
import dev.flak.ai.domain.background.RunningJob
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var runtime: GenerationRuntime
    @Inject lateinit var visibility: AppVisibility
    @Inject lateinit var session: dev.flak.ai.data.Session
    @Inject lateinit var notices: dev.flak.ai.data.Notices
    @Inject lateinit var replies: NotificationReplies

    @Test fun foregroundServiceRunsOnlyWhileTheAppIsBackgrounded() {
        val first = dev.flak.ai.domain.background.RunningJob("one", "chat-a", GenerationJob.KIND_CHAT, "p", "m")
        val second = dev.flak.ai.domain.background.RunningJob("two", "chat-b", GenerationJob.KIND_IMAGE, "p", "m")
        assertFalse(dev.flak.ai.domain.background.shouldRunForegroundService(emptyList(), false, null))
        assertFalse(dev.flak.ai.domain.background.shouldRunForegroundService(listOf(first), true, "chat-a"))
        assertFalse(dev.flak.ai.domain.background.shouldRunForegroundService(listOf(first), true, "chat-b"))
        assertTrue(dev.flak.ai.domain.background.shouldRunForegroundService(listOf(first), false, "chat-a"))
        assertFalse(dev.flak.ai.domain.background.shouldRunForegroundService(listOf(first, second), true, "chat-a"))
    }

    @Test fun aVisibleRequestStartsItsServiceWhenTheActivityGoesToBackground() {
        visibility.started()
        runtime.begin(RunningJob("background-transition", "chat-a", GenerationJob.KIND_IMAGE, "OpenRouter", "image-model"))
        assertNull("visible app has no progress notification service", shadowOf(app).nextStartedService)
        visibility.stopped()
        runtime.ensureBackgroundService()
        assertEquals(GenerationService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        runtime.end("background-transition")
    }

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
        app.getSystemService(NotificationManager::class.java).cancelAll()
        TestServer.reset()
        JobLog.events.clear()
        while (shadowOf(app).nextStartedService != null) { /* discard prior test's pending starts */ }
        engine.networkRetryDelays = emptyList()
        engine.rateLimitRetryDelays = emptyList()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()).setHeadersDelay(imageDelaySeconds, java.util.concurrent.TimeUnit.SECONDS)
            else TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl())
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            // Session persists the open conversation to disk (survives process death on a real
            // device); Robolectric can reuse that file across test methods in this class, so without
            // this, a later test could inherit a stale non-null `session.current` from an earlier one.
            session.awaitRestored()
            session.open(null)
        }
    }

    @After
    fun tearDown() {
        // Leave the app "in background" for the next test.
        visibility.showingChat(null)
        while (visibility.visible.value) visibility.stopped()
        app.getSystemService(NotificationManager::class.java).cancelAll()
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
        // This test starts with no visible Activity, so the OS-required background service is requested.
        assertEquals(GenerationService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        assertTrue(manager().allNotifications.none { it.channelId == Notifications.TASKS })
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
        assertEquals("an untitled chat is shown as the app, never by id", "FlaK", posted.extras.getString("android.title"))
        assertEquals(AppLanguageSettings.text(app, R.string.notification_image_ready), posted.extras.getString("android.text"))
        val intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(Notifications.ACTION_OPEN_CHAT, intent.action)
        assertEquals(c.id, intent.getStringExtra(Notifications.EXTRA_CONVERSATION))
        assertEquals(done.id, intent.getStringExtra(Notifications.EXTRA_MESSAGE))
        assertTrue(runBlocking { jobs.forMessage(done.id)!! }.notified)
        assertEquals(1, JobLog.events.count { it.startsWith("NOTIFICATION_POSTED") })
    }

    @Test
    fun characterCompletionUsesConversationIdentityPreviewAndAvatar() {
        val character = Character(id = "notification-character2", name = "Character 2", avatar = "🌿")
        val c = Conversation.character(character)
        runBlocking { characters.save(character); dao.save(c) }
        finish(generate(c, "Привіт", image = false))
        val posted = results().single()
        assertEquals("Character 2", posted.extras.getString("android.title"))
        val message = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted)!!.messages.single()
        assertTrue(message.text.toString().isNotBlank())
        assertEquals("Character 2", message.person?.name)
        assertNotNull(message.person?.icon)
        assertEquals(c.id, shadowOf(posted.contentIntent).savedIntent.getStringExtra(Notifications.EXTRA_CONVERSATION))
    }

    /**
     * Pixel 10 (RC10): a background reply showed «FlaK — 1 нове повідомлення» with the user's own
     * request («Зараз зроби») as its line, so nothing said who wrote. Every result is titled with
     * its sender, carries the reply itself and opens exactly its chat; no text carries an id.
     */
    @Test
    fun everyResultNamesItsSenderShowsTheReplyAndOpensItsChat() {
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Вже роблю, сонце"), Fixtures.finish(), "[DONE]") }
        val character = Character(id = "sender-character", name = "Character 2")
        val agent = Agent(id = "sender-agent", name = "Планувальник", instruction = "Плануй.")
        val characterChat = Conversation.character(character)
        val agentChat = Conversation.agent(agent)
        val named = Conversation(title = "Похід у гори")
        val untitled = chat()
        runBlocking { characters.save(character); dao.save(agent); listOf(characterChat, agentChat, named).forEach { dao.save(it) } }
        val expected = mapOf(characterChat.id to "Character 2", agentChat.id to "Планувальник", named.id to "Похід у гори", untitled.id to "FlaK")
        expected.keys.forEach { id -> finish(generate(runBlocking { dao.conversation(id)!! }, "Зараз зроби", image = false)) }
        expected.forEach { (id, sender) ->
            val posted = results().single { shadowOf(it.contentIntent).savedIntent.getStringExtra(Notifications.EXTRA_CONVERSATION) == id }
            assertEquals(sender, posted.extras.getString("android.title"))
            val message = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted)!!.messages.single()
            assertEquals(sender, message.person?.name)
            assertEquals("the reply, not the user's request", "Вже роблю, сонце", message.text.toString())
            val tap = shadowOf(posted.contentIntent).savedIntent
            assertEquals(Notifications.ACTION_OPEN_CHAT, tap.action)
            assertEquals(answer(runBlocking { dao.conversation(id)!! }).id, tap.getStringExtra(Notifications.EXTRA_MESSAGE))
        }
        val shown = manager().allNotifications.flatMap { n -> listOf("android.title", "android.text", "android.subText", "android.summaryText").mapNotNull { n.extras.getCharSequence(it)?.toString() } } +
            manager().allNotifications.flatMap { n -> n.extras.getCharSequenceArray("android.textLines").orEmpty().map { it.toString() } }
        assertTrue(shown.none { line -> expected.keys.any { line.contains(it) } || line.contains("Зараз зроби") || line.contains("1 нове") })
        // Four chats are grouped under one summary whose lines say who wrote what.
        val lines = summary()!!.extras.getCharSequenceArray("android.textLines")!!.map { it.toString() }.toSet()
        assertEquals(expected.values.map { "$it: Вже роблю, сонце" }.toSet(), lines)
    }

    /** Several replies of one chat in the background stay together in its one notification. */
    @Test
    fun repliesOfOneChatAccumulateInItsNotificationUntilItIsOpened() {
        TestServer.handler = { r -> TestServer.sse(Fixtures.chunk(if (r.body.clone().readUtf8().contains("два")) "Друга відповідь" else "Перша відповідь"), Fixtures.finish(), "[DONE]") }
        val character = Character(id = "accumulating", name = "Character 2")
        val c = Conversation.character(character)
        runBlocking { characters.save(character); dao.save(c) }
        finish(generate(c, "раз", image = false))
        finish(generate(c, "два", image = false))
        val posted = results().single()
        assertEquals("Character 2", posted.extras.getString("android.title"))
        val messages = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted)!!.messages
        assertEquals(listOf("Перша відповідь", "Друга відповідь"), messages.map { it.text.toString() })
        assertTrue(messages.all { it.person?.name == "Character 2" })
        assertNull(summary())
        Notifications.cancelResult(app, c.id)
        assertTrue(results().isEmpty())
    }

    @Test
    fun theSenderIsNeverAnIdOrTheUntitledPlaceholder() {
        fun sender(owner: String?, title: String, app: String) = dev.flak.ai.domain.background.notificationSender(owner, title, app)
        assertEquals("Character 2", sender("Character 2", "Character 2", "FlaK"))
        assertEquals("a renamed chat of a character still shows the character", "Character 2", sender("Character 2", "Вечірня розмова", "FlaK"))
        assertEquals("Похід у гори", sender(null, "Похід у гори", "FlaK"))
        assertEquals("FlaK", sender(null, ConversationTitle.UNTITLED, "FlaK"))
        assertEquals("FlaK", sender("  ", "", "FlaK"))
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
    fun resultsArriveCollapsedOnAQuietChannelAndTheOldAlertingChannelIsGone() {
        finish(generate(chat(), "привіт", image = false))
        val channels = app.getSystemService(NotificationManager::class.java).notificationChannels
        // SystemUI expands the first alerting notification on its own; a silent one stays a single line.
        assertEquals(android.app.NotificationManager.IMPORTANCE_LOW, channels.single { it.id == Notifications.RESULTS }.importance)
        assertTrue("the alerting legacy channel is deleted", channels.none { it.id == "ai_results" })
        assertEquals(Notifications.RESULTS, results().single().channelId)
    }

    /** Only a reply that is really there is announced: a completed turn with nothing written posts nothing. */
    @Test
    fun aCompletedTurnWithNoWrittenReplyPostsNoNotification() {
        val c = chat()
        val empty = Message(conversationId = c.id, role = "assistant", text = "  ", status = dev.flak.ai.domain.GenerationState.Completed.name)
        runBlocking {
            dao.save(empty)
            runtime.finished(GenerationJob(id = "silent", conversationId = c.id, messageId = empty.id, kind = GenerationJob.KIND_CHAT, state = "COMPLETED"))
            runtime.finished(GenerationJob(id = "orphan", conversationId = c.id, messageId = "", kind = GenerationJob.KIND_CHAT, state = "COMPLETED"))
        }
        assertTrue("no reply, no notification", results().isEmpty())
    }

    /** Opening one chat rebuilds the summary of the others: that rebuild never alerts as if a reply came. */
    @Test
    fun theRebuiltSummaryNeverAlertsOnItsOwn() {
        val chats = List(3) { chat() }
        chats.forEach { finish(generate(it, "привіт", image = false)) }
        Notifications.cancelResult(app, chats[0].id)
        val group = summary()!!
        assertTrue(group.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(android.app.Notification.GROUP_ALERT_CHILDREN, group.groupAlertBehavior)
    }

    @Test
    fun openingAConversationClearsItsNotificationAndTheOrphanedSummary() {
        val c = chat()
        finish(generate(c, "привіт", image = false))
        assertEquals(1, results().size)
        Notifications.cancelResult(app, c.id)

        assertTrue("the conversation's own notification is gone", results().isEmpty())
        assertNull("no orphaned summary once the last child is cancelled", summary())
    }

    @Test
    fun oneChatIsNeverShownAsAnAnonymousSummary() {
        finish(generate(chat(), "привіт", image = false))
        assertEquals(1, results().size)
        assertNull("one chat needs no «FlaK — 1 нове повідомлення» summary", summary())
    }

    @Test
    fun completedTextNotificationSupportsOneInlineReplyAndReadAction() = runBlocking {
        val c = chat()
        finish(generate(c, "Привіт", image = false))
        val first = jobs.forConversation(c.id).last()
        assertEquals(2, results().single().actions.size)
        assertTrue(replies.send(c.id, first.id, "Як справи?"))
        withTimeout(20_000) {
            while (jobs.forConversation(c.id).firstOrNull { it.id != first.id }?.notified != true) {
                kotlinx.coroutines.delay(20)
            }
            engine.background.first { it == 0 }
        }
        assertFalse(replies.send(c.id, first.id, "Дубль"))
        assertEquals(1, dao.history(c.id).count { it.role == "user" && JSONObject(it.meta).optString("notificationReplyJobId") == first.id })
        GenerationActionReceiver().onReceive(app, Intent(app, GenerationActionReceiver::class.java)
            .setAction(GenerationActionReceiver.ACTION_READ).putExtra(Notifications.EXTRA_CONVERSATION, c.id))
        assertTrue(results().isEmpty())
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
        assertNull("one remaining chat shows as itself, not as a summary", summary())
    }

    @Test
    fun completionInForegroundStaysInTheChatWithoutASystemNotification() {
        visibility.started()
        val c = chat()
        visibility.showingChat(c.id)
        finish(generate(c, "намалюй кота на даху"))
        assertEquals(1, JSONArray(answer(c).images).length())
        assertTrue(results().isEmpty())
    }

    /**
     * While FlaK is in the foreground (on another chat, Library, Settings, or Image Viewer),
     * finished generation never posts a system notification into Android's notification shade;
     * when the user is on a different chat, an in-app notice offers to open the result.
     */
    @Test
    fun foregroundInADifferentChatGetsInAppNoticeAndNoSystemNotification() {
        val postedNotices = mutableListOf<dev.flak.ai.data.Notices.Notice>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val collectJob = scope.launch {
            notices.events.collect { postedNotices.add(it) }
        }
        try {
            visibility.started()
            val c1 = chat()
            val c2 = chat()
            session.open(c2.id)
            visibility.showingChat(c2.id)
            finish(generate(c1, "намалюй кота на даху"))
            assertEquals(1, JSONArray(answer(c1).images).length())
            assertTrue("no system shade notification while in-app", results().isEmpty())
            assertTrue("in-app banner announced the other chat's result", postedNotices.any { it.actionLabel != null })
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun foregroundInLibraryNeverPostsAShadeNotification() {
        visibility.started()
        val c = chat()
        session.open(c.id)
        visibility.showingChat(null) // Library, model picker, settings, or image viewer.
        finish(generate(c, "намалюй кота на даху"))
        assertTrue("no system shade notification while inside the app", results().isEmpty())
    }

    @Test
    fun configurationChangeKeepsAppVisibleWithoutStartingForegroundService() {
        visibility.activityStarted(101)
        assertTrue(visibility.visible.value)
        visibility.activityStopped(101, changingConfigurations = true)
        assertTrue("configuration change keeps foreground state", visibility.visible.value)
        visibility.activityDestroyed(101, changingConfigurations = true)
        assertTrue(visibility.visible.value)
        visibility.activityStarted(202)
        assertTrue(visibility.visible.value)
        assertFalse(dev.flak.ai.domain.background.shouldRunForegroundService(listOf(RunningJob("j1", "c1", GenerationJob.KIND_CHAT, "openrouter", "m")), visibility.visible.value, "c1"))
        visibility.activityStopped(202, changingConfigurations = false)
        assertFalse(visibility.visible.value)
    }

    @Test
    fun failureInBackgroundStaysInTheChatWithoutACompletionNotification() {
        TestServer.networkDown = true
        val c = chat()
        finish(generate(c, "намалюй кота на даху"))
        assertTrue(results().isEmpty())
        val job = runBlocking { jobs.forConversation(c.id) }.single()
        assertEquals("FAILED", job.state)
        assertEquals("NetworkError", JSONObject(job.error).getString("kind"))
        assertFalse(JSONObject(answer(c).meta).has("error"))
    }

    @Test
    fun generationNeverPublishesProgressButStopStillCancels() {
        imageDelaySeconds = 30
        val c = chat()
        visibility.started()
        visibility.showingChat(c.id)
        val job = generate(c, "намалюй кота")
        runBlocking { withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(20) } }
        assertNull("ordinary generation does not start a foreground service", shadowOf(app).nextStartedService)
        assertTrue("no progress notification while running", manager().allNotifications.none { it.channelId == Notifications.TASKS })
        engine.cancel(c.id)
        finish(job)
        // The Stop landed after the request reached the provider: AMBIGUOUS, not a confirmed cancel.
        assertEquals("Failed", answer(c).status)
        assertTrue(results().isEmpty())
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
        // Wait until the durable phase record proves the request reached the provider.
        runBlocking { withTimeout(10_000) { while (JSONObject(answer(c).meta).optString("imagePhase") != "PROVIDER_WAIT") kotlinx.coroutines.delay(10) } }
        GenerationActionReceiver().onReceive(app, Intent(GenerationActionReceiver.ACTION_CANCEL).putExtra(Notifications.EXTRA_CONVERSATION, c.id))
        finish(job)
        assertTrue("cancel does not wait for the provider", System.currentTimeMillis() - started < 5_000)
        val stopped = answer(c)
        // The Stop landed after the request reached the provider: AMBIGUOUS, not a confirmed cancel.
        assertEquals("Failed", stopped.status)
        assertEquals("[]", stopped.images)
        val stoppedFailure = JSONObject(stopped.meta).getJSONObject("imageFailure")
        assertEquals("Cancelled: ${stopped.meta}", "RecoveryRequired", stoppedFailure.getString("kind"))
        assertEquals("UNKNOWN", stoppedFailure.getString("remoteRequestState"))
        assertEquals("RECOVERY_REQUIRED", runBlocking { jobs.forConversation(c.id) }.single().state)
        assertTrue(results().isEmpty())
        assertTrue(runtime.running.value.isEmpty())
        assertTrue(c.id !in engine.active.value)
        // Later nothing arrives in that message.
        Thread.sleep(300)
        assertEquals("[]", answer(c).images)
        assertEquals(1, JobLog.events.count { it.startsWith("JOB_FAILED ") && it.contains("RECOVERY_REQUIRED") })
        assertTrue(JobLog.events.any { it.startsWith("PROVIDER_REQUEST_CANCELLED ") })
        assertTrue(JobLog.events.any { it.startsWith("RESOURCE_CLEANUP ") })
    }

    @Test
    fun cancelDuringImagePreparingIsNormalAndNeverStartsTheImagePost() {
        val c = chat()
        finish(generate(c, "намалюй кота"))
        val imagePostsBeforeEdit = TestServer.requests.count { it.path!!.contains("/images") }
        JobLog.events.clear()
        // The follow-up edit compiles a brief from the previous image. Hold that text request
        // so Stop lands in PREPARING, before this edit starts its billable image POST.
        TestServer.handler = { request ->
            if (request.path!!.contains("/images")) MockResponse().setBody("{}")
            else TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                .setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS)
        }
        val job = generate(c, "Зміни колір кота на чорний")
        val preparing = runBlocking { kotlinx.coroutines.withTimeoutOrNull(10_000) {
            while (JobLog.events.none { it.startsWith("IMAGE_PHASE ") && it.contains("phase=PREPARING") })
                kotlinx.coroutines.delay(10)
            true
        } } == true
        if (!preparing) {
            engine.cancel(c.id)
            finish(job)
            fail("Never entered image PREPARING: ${JobLog.events.joinToString(" | ")}")
        }
        engine.cancel(c.id)
        engine.cancel(c.id)
        finish(job)
        assertEquals("Cancelled", answer(c).status)
        assertEquals("[]", answer(c).images)
        assertEquals(JobState.CANCELLED.name, runBlocking { jobs.forConversation(c.id) }.single { it.jobState == JobState.CANCELLED }.state)
        assertEquals(imagePostsBeforeEdit, TestServer.requests.count { it.path!!.contains("/images") })
        assertEquals(1, JobLog.events.count { it.startsWith("CANCEL_REQUESTED ") })
        assertEquals(1, JobLog.events.count { it.startsWith("CANCEL_SIGNAL_SENT ") })
        assertEquals(1, JobLog.events.count { it.startsWith("IMAGE_PREPARATION_CANCELLED ") })
        assertEquals(1, JobLog.events.count { it.startsWith("JOB_CANCELLED ") })
        assertTrue(runtime.running.value.isEmpty())
        assertTrue(c.id !in engine.active.value)
    }

    /**
     * TEXT-429 (the user's screenshot, 2026-10-31: Ember-1 through OpenRouter, «Provider returned error», code 429, before a word
     * of the reply): a refused request is asked again after a wait, and the reply comes.
     */
    @Test
    fun aRateLimitedReplyIsAskedAgainAndComes() {
        engine.rateLimitRetryDelays = listOf(50L, 100L)
        val limited = java.util.concurrent.atomic.AtomicInteger(0)
        TestServer.handler = { r ->
            if (r.path!!.contains("/chat/completions") && limited.getAndIncrement() == 0)
                MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Provider returned error","code":429,"metadata":{"provider_name":null}}}""")
            else TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
        }
        val c = chat()
        finish(generate(c, "Привіт", image = false))
        assertEquals("Completed", answer(c).status)
        assertEquals("Готово.", answer(c).text)
        assertEquals(1, JobLog.events.count { it.startsWith("RATE_LIMIT_RETRY ") })
        assertEquals(1, runBlocking { dao.history(c.id) }.count { it.role == "assistant" })
    }

    /** TEXT-429: a provider that keeps refusing is asked a bounded number of times, then its refusal is shown as it is. */
    @Test
    fun aProviderThatKeepsRefusingIsAskedABoundedNumberOfTimes() {
        engine.rateLimitRetryDelays = listOf(50L, 100L)
        TestServer.handler = { r ->
            if (r.path!!.contains("/chat/completions")) MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Provider returned error","code":429}}""")
            else MockResponse().setResponseCode(404)
        }
        TestServer.requests.clear()
        val c = chat()
        finish(generate(c, "Привіт", image = false))
        assertEquals("Failed", answer(c).status)
        assertEquals("RateLimited", JSONObject(answer(c).meta).getJSONObject("error").getString("kind"))
        assertEquals(3, TestServer.requests.count { it.path!!.contains("/chat/completions") })
        assertEquals(2, JobLog.events.count { it.startsWith("RATE_LIMIT_RETRY ") })
    }

    /**
     * VEN-04: a model at capacity (503) before a word is asked again like a rate limit; the wait the provider names
     * (`x-ratelimit-reset-requests`, ms) is waited; a named wait past [ChatEngine.MAX_NAMED_WAIT_MS] is not, the refusal is shown.
     */
    @Test
    fun aBusyModelIsAskedAgainAfterTheWaitTheProviderNames() {
        engine.rateLimitRetryDelays = listOf(50L, 100L)
        engine.rateLimitJitter = 0.0
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        TestServer.handler = { r ->
            if (r.path!!.contains("/chat/completions") && calls.getAndIncrement() == 0)
                MockResponse().setResponseCode(503).setBody("""{"error":"The model is at capacity"}""")
                    .setHeader("x-ratelimit-reset-requests", (System.currentTimeMillis() + 700).toString())
            else TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
        }
        val c = chat()
        finish(generate(c, "Привіт", image = false))
        assertEquals("Completed", answer(c).status)
        val wait = JobLog.events.single { it.startsWith("RATE_LIMIT_RETRY ") }.substringAfter("waitMs=").substringBefore(' ').toLong()
        assertTrue("the provider's wait, not FlaK's 50 ms: $wait", wait in 500..700)
        assertTrue(engine.rateLimitJitter == 0.0)
        engine.rateLimitJitter = 0.15
    }

    @Test
    fun aNamedWaitTooLongIsNotWaitedOut() {
        engine.rateLimitRetryDelays = listOf(50L, 100L)
        TestServer.handler = { r ->
            if (r.path!!.contains("/chat/completions")) MockResponse().setResponseCode(429).setBody("""{"error":"Rate limit exceeded"}""")
                .setHeader("x-ratelimit-reset-requests", (System.currentTimeMillis() + 120_000).toString())
            else MockResponse().setResponseCode(404)
        }
        TestServer.requests.clear()
        val c = chat()
        finish(generate(c, "Привіт", image = false))
        assertEquals("Failed", answer(c).status)
        assertEquals(1, TestServer.requests.count { it.path!!.contains("/chat/completions") })
        assertEquals(0, JobLog.events.count { it.startsWith("RATE_LIMIT_RETRY ") })
    }

    /** PRE-SUBMIT transport failure: automatic retry exactly once, same model, new attempt id. */
    @Test
    fun preSubmitTransportFailureRetriesExactlyOnceAndCanSucceed() {
        engine.networkRetryDelays = listOf(100L)
        JobLog.events.clear()
        TestServer.networkDown = true
        val c = chat()
        val job = generate(c, "намалюй кота")
        runBlocking { withTimeout(15_000) { while (JobLog.events.none { it.startsWith("NETWORK_RETRY ") }) kotlinx.coroutines.delay(10) } }
        TestServer.networkDown = false
        finish(job)
        assertEquals("Completed", answer(c).status)
        assertEquals(1, JSONArray(answer(c).images).length())
        assertEquals(1, JobLog.events.count { it.startsWith("NETWORK_RETRY ") })
    }

    /** PRE-SUBMIT transport failure that stays down: exactly one retry, then a plain NetworkError
     * (delivery NOT_SENT, so this is not an ambiguous RecoveryRequired). */
    @Test
    fun preSubmitTransportFailureRetriesExactlyOnceThenFailsAsNetworkError() {
        engine.networkRetryDelays = listOf(100L)
        JobLog.events.clear()
        TestServer.networkDown = true
        val c = chat()
        val job = generate(c, "намалюй кота на даху")
        finish(job)
        assertEquals("Failed", answer(c).status)
        assertEquals("[]", answer(c).images)
        val failure = JSONObject(answer(c).meta).getJSONObject("imageFailure")
        assertEquals("NetworkError", failure.getString("kind"))
        assertEquals("NOT_SENT", failure.getString("remoteRequestState"))
        assertEquals("FAILED", runBlocking { jobs.forConversation(c.id) }.single().state)
        assertEquals(1, JobLog.events.count { it.startsWith("NETWORK_RETRY ") })
    }

    /** Post-submit transport failure: AMBIGUOUS, never automatically retried. */
    @Test
    fun postSubmitTransportFailureIsAmbiguousAndNeverAutomaticallyRetried() {
        val c = chat()
        TestServer.handler = { request ->
            if (request.path!!.contains("/images")) MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
            else TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
        }
        val job = generate(c, "намалюй кота")
        finish(job)
        assertEquals("Failed", answer(c).status)
        assertEquals("[]", answer(c).images)
        val failure = JSONObject(answer(c).meta).getJSONObject("imageFailure")
        assertEquals("RecoveryRequired", failure.getString("kind"))
        assertEquals("UNKNOWN", failure.getString("remoteRequestState"))
        assertEquals("RECOVERY_REQUIRED", runBlocking { jobs.forConversation(c.id) }.single().state)
        // The failed post-submit attempt was never resent: exactly one image POST reached the wire.
        assertEquals(1, TestServer.requests.count { it.path!!.contains("/images") })
    }

    @Test
    fun cancelImmediatelyAfterJobStartedStillFinishesOnce() {
        TestServer.handler = { _ -> TestServer.sse(Fixtures.chunk("late"), Fixtures.finish(), "[DONE]")
            .setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS) }
        val c = chat()
        val job = generate(c, "Поясни коротко", image = false)
        runBlocking { withTimeout(10_000) {
            while (JobLog.events.none { it.startsWith("JOB_STARTED ") }) kotlinx.coroutines.delay(10)
        } }
        engine.cancel(c.id)
        finish(job)
        assertEquals("Cancelled", answer(c).status)
        assertEquals(JobState.CANCELLED.name, runBlocking { jobs.forConversation(c.id) }.single().state)
        assertEquals(1, JobLog.events.count { it.startsWith("JOB_CANCELLED ") })
        assertEquals(1, JobLog.events.count { it.startsWith("ACTIVE_CHANGED end ") && it.contains("conversation=${c.id}") })
    }

    @Test
    fun cancelRacingWithSuccessfulImageReplyHasOneTerminalState() {
        imageDelaySeconds = 1
        val c = chat()
        val job = generate(c, "намалюй кота")
        runBlocking { withTimeout(10_000) {
            while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(10)
        } }
        engine.cancel(c.id)
        finish(job)
        val saved = runBlocking { jobs.forConversation(c.id) }.single()
        // The cancel is waited against the request already being on the wire, so a lost race is
        // AMBIGUOUS (RECOVERY_REQUIRED), never a confirmed remote cancel.
        assertTrue(saved.state in setOf(JobState.RECOVERY_REQUIRED.name, JobState.COMPLETED.name))
        assertEquals(if (saved.state == JobState.COMPLETED.name) "Completed" else "Failed", answer(c).status)
        if (saved.state != JobState.COMPLETED.name) assertEquals("[]", answer(c).images)
        assertEquals(1, JobLog.events.count { it.startsWith("JOB_CANCELLED ") || it.startsWith("JOB_COMPLETED ") || it.startsWith("JOB_FAILED ") })
        assertTrue(runtime.running.value.isEmpty())
        assertTrue(c.id !in engine.active.value)
    }

    @Test
    fun cancelRacingWithImageProviderFailureNeverPublishesSuccess() {
        val c = chat()
        TestServer.handler = { request ->
            if (request.path!!.contains("/images")) MockResponse().setResponseCode(500).setBody("provider failed")
                .setHeadersDelay(1, java.util.concurrent.TimeUnit.SECONDS)
            else TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
        }
        val job = generate(c, "намалюй кота")
        runBlocking { withTimeout(10_000) {
            while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(10)
        } }
        engine.cancel(c.id)
        finish(job)
        val saved = runBlocking { jobs.forConversation(c.id) }.single()
        // A cancel that lands before the provider's 500 arrives is AMBIGUOUS; if the explicit
        // provider response wins the race it stays a confirmed FAILED.
        assertTrue(saved.state in setOf(JobState.RECOVERY_REQUIRED.name, JobState.FAILED.name))
        assertEquals("Failed", answer(c).status)
        assertEquals("[]", answer(c).images)
        assertEquals(1, JobLog.events.count { it.startsWith("JOB_CANCELLED ") || it.startsWith("JOB_FAILED ") })
        assertTrue(runtime.running.value.isEmpty())
        assertTrue(c.id !in engine.active.value)
    }

    /**
     * P0 DEVICE FAIL: a real device reported FlaK crashing/exiting on a Cancel/Stop tap.
     * `GenerationActionReceiver.onReceive()` is a plain `BroadcastReceiver` callback — it runs on the
     * main thread, completely outside any coroutine's or lifecycle owner's own try/catch, unlike
     * `promote()`/`stop()` in the same file which already guard the analogous OEM/lifecycle throw. An
     * uncaught exception here (Hilt's entry point failing to resolve, or anything `cancel()` itself
     * does) crashes the whole app process on a plain STOP tap. A bare, never-attached `Application` as
     * the receiver's context reproduces exactly that failure at `context.applicationContext`
     * (`ContextWrapper.getApplicationContext()` on an unattached base throws `NullPointerException`) —
     * the receiver must swallow it, not let it propagate.
     */
    @Test
    fun cancelFromTheNotificationNeverCrashesTheAppEvenWhenTheEngineLookupFails() {
        val broken = android.app.Application()
        GenerationActionReceiver().onReceive(broken, Intent(GenerationActionReceiver.ACTION_CANCEL).putExtra(Notifications.EXTRA_CONVERSATION, "some-conversation"))
        assertTrue(JobLog.events.any { it.startsWith("CANCEL_FROM_NOTIFICATION_RECEIVER_FAILED") })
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
        // Both Stops landed after their requests reached the provider: AMBIGUOUS.
        assertEquals("Failed", answer(c1).status)
        assertEquals("Failed", answer(c2).status)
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
    fun cancelIsFireAndForgetAndNextRequestSerializesBehindCleanup() {
        imageDelaySeconds = 30
        val c = chat()
        val job1 = generate(c, "намалюй кота")
        runBlocking { withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(20) } }
        engine.cancel(c.id) // fire-and-forget: returns immediately, cleanup has not necessarily run yet
        assertTrue("the cancelled job's registry entry is still present right after cancel() returns", c.id in engine.active.value)
        imageDelaySeconds = 0
        val job2 = runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "ще"))
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = true))
        }
        assertNotNull("a new Send is queued behind the cancelled turn", job2)
        finish(job1)
        finish(job2!!)
        val assistants = runBlocking { dao.history(c.id).filter { it.role == "assistant" } }
        assertEquals("Failed", assistants.first().status)
        assertEquals("Completed", assistants.last().status)
        assertTrue(JobLog.events.any { it.startsWith("CANCEL_REQUESTED") && it.contains("conversation=${c.id}") })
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
        assertEquals("no loader after recovery", "Failed", image.status)
        val failure = NormalizedError.from(JSONObject(image.meta).getJSONObject("imageFailure"))!!
        assertEquals("Статус фото на сервері невідомий", FailurePresenter.present(failure, FailureOperation.IMAGE).title)
        val chatMessage = runBlocking { dao.message(text.id)!! }
        assertEquals("Failed", chatMessage.status)
        assertEquals("partial text is kept", "Частина відповіді", chatMessage.text)
        assertEquals("RECOVERY_REQUIRED", runBlocking { jobs.job("dead-image")!! }.state)
        assertEquals("INTERRUPTED", runBlocking { jobs.job("dead-chat")!! }.state)
        assertTrue("nothing is re-sent automatically", TestServer.requests.isEmpty())
        assertEquals(2, JobLog.events.count { it.startsWith("JOB_RECOVERED") })
        assertTrue(results().isEmpty())

        // A synchronous request might have reached the provider before process death. Retry is
        // blocked until the user starts a distinct request knowingly; no hidden duplicate POST.
        val warning = runBlocking { engine.retryImage(stuck.id) }
        assertTrue(warning.orEmpty().contains(appText(R.string.retry_maybe_accepted)))
        assertEquals(0, TestServer.requests.count { it.path!!.contains("/images") })
    }

    @Test
    fun acceptedStopSurvivesProcessDeathAsCancelledForTextAndImageChild() = runBlocking {
        val c = chat()
        val card = Message(conversationId = c.id, role = "assistant", status = "ToolCall", created = 1_001,
            meta = JSONObject().put("mode", "image").put("route", JSONObject().put("intent", "GENERATE_IMAGE")).toString())
        dao.save(card)
        jobs.save(GenerationJob(id = "stop-parent", conversationId = c.id, messageId = card.id,
            kind = GenerationJob.KIND_CHAT, childJobId = "stop-child", state = JobState.GENERATING.name,
            created = 1_000, updated = 1_000))
        jobs.save(GenerationJob(id = "stop-child", conversationId = c.id, messageId = card.id,
            kind = GenerationJob.KIND_IMAGE, parentJobId = "stop-parent", state = JobState.GENERATING.name,
            created = 1_001, updated = 1_001))
        assertEquals(2, jobs.requestCancel(c.id, System.currentTimeMillis()))
        assertEquals(0, jobs.requestCancel(c.id, System.currentTimeMillis()))
        engine.reconcileInterrupted()
        assertEquals("Cancelled", dao.message(card.id)!!.status)
        assertEquals(JobState.CANCELLED.name, jobs.job("stop-parent")!!.state)
        assertEquals(JobState.CANCELLED.name, jobs.job("stop-child")!!.state)
        engine.reconcileInterrupted()
        assertEquals(2, JobLog.events.count { it.startsWith("JOB_RECOVERED ") })
        assertTrue(TestServer.requests.isEmpty())
    }

    /** ENG-09 (audit 9.5.0): stopped after the photo left for the provider, then the process died — its delivery is unknown, never NOT_SENT. */
    @Test
    fun aStopAfterThePhotoWasSentSurvivesProcessDeathAsUnknownDelivery() = runBlocking {
        val c = chat()
        val card = Message(conversationId = c.id, role = "assistant", status = "ToolCall", created = 1_001,
            meta = JSONObject().put("mode", "image").put("imagePhase", "PROVIDER_WAIT").put("route", JSONObject().put("intent", "GENERATE_IMAGE")).toString())
        dao.save(card)
        jobs.save(GenerationJob(id = "sent-child", conversationId = c.id, messageId = card.id,
            kind = GenerationJob.KIND_IMAGE, state = JobState.GENERATING.name, created = 1_001, updated = 1_001))
        jobs.requestCancel(c.id, System.currentTimeMillis())
        engine.reconcileInterrupted()
        val failure = JSONObject(dao.message(card.id)!!.meta).getJSONObject("imageFailure")
        assertEquals("UNKNOWN", failure.getString("remoteRequestState"))
        assertTrue(TestServer.requests.isEmpty())
    }

    @Test
    fun interruptedImageChildOwnsTheSharedCardFailure() = runBlocking {
        val c = chat()
        val user = Message(conversationId = c.id, role = "user", text = "покажи фото", created = 1_000)
        val card = Message(conversationId = c.id, role = "assistant", status = "ToolCall", created = 1_001)
        dao.save(user); dao.save(card)
        jobs.save(GenerationJob(id = "dead-parent", conversationId = c.id, messageId = card.id,
            requestMessageId = user.id, kind = GenerationJob.KIND_CHAT, childJobId = "dead-child",
            state = JobState.GENERATING.name, created = 1_000, updated = 1_000))
        jobs.save(GenerationJob(id = "dead-child", conversationId = c.id, messageId = card.id,
            requestMessageId = user.id, kind = GenerationJob.KIND_IMAGE, parentJobId = "dead-parent",
            semanticRequestKind = "GENERATE_IMAGE", state = JobState.GENERATING.name, created = 1_001, updated = 1_001))
        engine.reconcileInterrupted()
        val recovered = dao.message(card.id)!!
        assertEquals("Failed", recovered.status)
        assertTrue(JSONObject(recovered.meta).has("imageFailure"))
        assertFalse(JSONObject(recovered.meta).has("error"))
        assertEquals(JobState.INTERRUPTED.name, jobs.job("dead-parent")!!.state)
        assertEquals(JobState.RECOVERY_REQUIRED.name, jobs.job("dead-child")!!.state)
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
    fun serviceHoldsAQuietOngoingNotificationWithCancelAndStopsWhenIdle() {
        // The ongoing notification is a system requirement, not a status surface: brand title,
        // empty body, CATEGORY_SERVICE, one shared "Скасувати" action. No progress bar, no
        // "Генерую зображення…" / "OpenRouter · gpt-image-2.5-flare" leak.
        val service = Robolectric.buildService(GenerationService::class.java).create().get()
        runtime.begin(RunningJob("j1", "conv-1", GenerationJob.KIND_IMAGE, "OpenRouter", "openai/gpt-image-2.5-flare"))
        service.onStartCommand(Intent(app, GenerationService::class.java), 0, 1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val shadow = shadowOf(service)
        val ongoing = shadow.lastForegroundNotification
        assertNotNull(ongoing)
        assertEquals(dev.flak.ai.data.AppLanguageSettings.text(app, R.string.app_name), ongoing.extras.getString("android.title"))
        val text = ongoing.extras.getString("android.text")
        assertTrue("Ongoing notification has no body text (was: '$text')", text.isNullOrEmpty())
        assertEquals(androidx.core.app.NotificationCompat.CATEGORY_SERVICE, ongoing.category)
        assertEquals(dev.flak.ai.data.AppLanguageSettings.text(app, R.string.common_cancel), ongoing.actions.single().title)
        assertEquals(Notifications.TASKS, ongoing.channelId)
        runtime.end("j1")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(shadow.isStoppedBySelf)
        assertTrue(shadow.isForegroundStopped)
    }

    /**
     * DEVICE FAIL: Android could simultaneously show a terminal result notification ("Зображення
     * готове") AND the stale ongoing "Генерую зображення… / Завдань: 2" — the ongoing notification
     * could stay up long after the real active-job count had already dropped. `end(id)` inside
     * [GenerationRuntime.finished] already removes a job from `_running` before any result
     * notification posts, so `_running` itself was never wrong; the desync lived in
     * [GenerationService]'s reaction to it: `promote()` built the ongoing notification OUTSIDE its
     * own try/catch, and the observer coroutine that keeps the notification in sync had no guard at
     * all — a single uncaught exception on any one update permanently ended that `collect`, freezing
     * the notification at whatever it last rendered while `_running` kept advancing correctly. These
     * four tests pin the actual, always-correct lifecycle: a job leaving `_running` for any terminal
     * reason (success/cancel/failure) is reflected immediately, and multiple concurrent jobs update
     * the shared notification's count on every step, not just the first and last.
     */
    private fun startedService(): android.app.Service {
        val service = Robolectric.buildService(GenerationService::class.java).create().get()
        service.onStartCommand(Intent(app, GenerationService::class.java), 0, 1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return service
    }

    @Test
    fun aSingleCompletedJobImmediatelyStopsCountingAsActiveAndTheServiceStops() {
        val c = chat()
        runtime.begin(RunningJob("j1", c.id, GenerationJob.KIND_IMAGE, "OpenRouter", "openai/gpt-image-2.5-flare"))
        val shadow = shadowOf(startedService())
        assertNotNull("ongoing notification is up while the job runs", shadow.lastForegroundNotification)

        runBlocking { runtime.finished(GenerationJob(id = "j1", conversationId = c.id, kind = GenerationJob.KIND_IMAGE, state = "COMPLETED")) }
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("a completed job must not still count as active", runtime.running.value.isEmpty())
        assertTrue("the ongoing notification must disappear with it", shadow.isForegroundStopped)
        assertTrue(shadow.isStoppedBySelf)
    }

    @Test
    fun aSingleCancelledJobImmediatelyStopsCountingAsActiveAndTheServiceStops() {
        val c = chat()
        runtime.begin(RunningJob("j1", c.id, GenerationJob.KIND_CHAT, "OpenRouter", "claude-opus"))
        val shadow = shadowOf(startedService())

        runBlocking { runtime.finished(GenerationJob(id = "j1", conversationId = c.id, kind = GenerationJob.KIND_CHAT, state = "CANCELLED")) }
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("a cancelled job must not still count as active", runtime.running.value.isEmpty())
        assertTrue(shadow.isForegroundStopped)
        assertTrue(shadow.isStoppedBySelf)
    }

    @Test
    fun aSingleFailedJobImmediatelyStopsCountingAsActiveAndTheServiceStops() {
        val c = chat()
        runtime.begin(RunningJob("j1", c.id, GenerationJob.KIND_IMAGE, "OpenRouter", "openai/gpt-image-2.5-flare"))
        val shadow = shadowOf(startedService())

        runBlocking { runtime.finished(GenerationJob(id = "j1", conversationId = c.id, kind = GenerationJob.KIND_IMAGE, state = "FAILED", error = JSONObject().put("kind", "NetworkError").toString())) }
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("a failed job must not still count as active", runtime.running.value.isEmpty())
        assertTrue(shadow.isForegroundStopped)
        assertTrue(shadow.isStoppedBySelf)
    }

    @Test
    fun twoActiveJobsDropToOneThenZeroAndTheOngoingNotificationStaysAccurateAtEveryStep() {
        // The ongoing notification is a system requirement, not a status surface. It does not carry
        // a per-job text; it disappears the moment the last job leaves _running, and reappears the
        // moment a new one starts. The contract the user sees: no "Генерую…" / "Завдань: 2" banner
        // while a job runs; one result notification when the chat completes, only if the user is off it.
        val c1 = chat()
        val c2 = chat()
        runtime.begin(RunningJob("j1", c1.id, GenerationJob.KIND_IMAGE, "OpenRouter", "openai/gpt-image-2.5-flare"))
        runtime.begin(RunningJob("j2", c2.id, GenerationJob.KIND_IMAGE, "OpenRouter", "openai/gpt-image-2.5-flare"))
        val shadow = shadowOf(startedService())
        assertEquals(2, runtime.running.value.size)
        // Service notification, not a progress / status surface.
        assertEquals(androidx.core.app.NotificationCompat.CATEGORY_SERVICE, shadow.lastForegroundNotification.category)

        // 2 -> 1: the service must stay foreground while a job is still running; never freeze a
        // stale count, never escalate to a status banner.
        runBlocking { runtime.finished(GenerationJob(id = "j1", conversationId = c1.id, kind = GenerationJob.KIND_IMAGE, state = "COMPLETED")) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(setOf("j2"), runtime.running.value.keys)
        assertEquals(androidx.core.app.NotificationCompat.CATEGORY_SERVICE, shadow.lastForegroundNotification.category)
        assertFalse(shadow.isForegroundStopped)

        // 1 -> 0: the ongoing notification and the foreground service must both end.
        runBlocking { runtime.finished(GenerationJob(id = "j2", conversationId = c2.id, kind = GenerationJob.KIND_IMAGE, state = "COMPLETED")) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(runtime.running.value.isEmpty())
        assertTrue(shadow.isForegroundStopped)
        assertTrue(shadow.isStoppedBySelf)
    }

    @Test
    fun destroyingServiceCancelsObserverWithoutLoggingObserverFailure() {
        val c = chat()
        runtime.begin(RunningJob("j-destroy", c.id, GenerationJob.KIND_CHAT, "OpenRouter", "claude-opus"))
        val controller = Robolectric.buildService(GenerationService::class.java).create()
        controller.get().onStartCommand(Intent(app, GenerationService::class.java), 0, 1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        JobLog.events.clear()

        controller.destroy()
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(
            "destroying the service must cancel its observer without logging SERVICE_OBSERVER_FAILED (was: ${JobLog.events})",
            JobLog.events.none { it.startsWith("SERVICE_OBSERVER_FAILED") },
        )
        runtime.end("j-destroy")
    }
}
