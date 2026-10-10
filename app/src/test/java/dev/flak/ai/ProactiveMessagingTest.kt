package dev.flak.ai

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.proactive.ChatPulse
import dev.flak.ai.domain.proactive.ProactiveMessenger
import dev.flak.ai.domain.proactive.ProactivePolicy
import dev.flak.ai.domain.proactive.ProactiveScheduler
import dev.flak.ai.domain.proactive.ProactiveSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.theme.FlakTheme
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * «Ініціативні повідомлення» (experimental): a chosen character may write first after a natural
 * silence, as an ordinary message in its own chat with a notification. Mock provider only.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ProactiveMessagingTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var messenger: ProactiveMessenger

    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val hour = 3_600_000L
    private val noon get() = System.currentTimeMillis()
    @Volatile private var reply = "Привіт! Згадала, як ти казав про іспит — як пройшло?"

    private fun chatRequests() = TestServer.requests.filter { it.path!!.endsWith("/chat/completions") }

    @Before fun setUp() = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
            else MockResponse().setResponseCode(404)
        }
        // Preferences outlive a test in this process: start every test with the feature untouched.
        prefs.removeWithPrefix("exp.proactive")
        Fixtures.seedProvider(dao, prefs)
        Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun tearDown() = TestServer.reset()

    /** A character whose ordinary chat had the user's last message [awayHours] ago. */
    private suspend fun character(id: String, awayHours: Long, autonomy: String = "NORMAL"): Conversation {
        val c = Character(id = id, name = id.replaceFirstChar { it.uppercase() }, memoryMode = "OFF", autonomy = autonomy)
        characters.save(c)
        val conv = Conversation.character(c).also { dao.save(it) }
        val at = noon - awayHours * hour
        dao.save(Message(conversationId = conv.id, role = "user", text = "У мене завтра іспит", created = at))
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Ти впораєшся!", created = at + 1000))
        return conv
    }

    private suspend fun choose(vararg ids: String) {
        ProactiveSettings.setCharacters(prefs, ids.toSet())
        ProactiveSettings.setEnabled(prefs, true)
    }

    @Test fun offOrWithNobodyChosenNothingIsAsked() = runBlocking {
        character("yulia", awayHours = 12)
        assertEquals(ProactiveMessenger.Outcome.Off, messenger.runOnce(noon, 12))
        ProactiveSettings.setEnabled(prefs, true) // on, but nobody chosen
        assertEquals(ProactiveMessenger.Outcome.Off, messenger.runOnce(noon, 12))
        assertTrue(chatRequests().isEmpty())
    }

    @Test fun aChosenCharacterWritesAnOrdinaryMessageInItsOwnChatWithANotification() = runBlocking {
        val yulia = character("yulia", awayHours = 12)
        val other = character("ksenia", awayHours = 12)
        dao.save(Conversation.character(characters.character("yulia")!!).copy(incognito = true).also { dao.save(it) })
        choose("yulia")
        val outcome = messenger.runOnce(noon, 12) as ProactiveMessenger.Outcome.Sent
        assertEquals(yulia.id, outcome.conversationId)
        val sent = dao.history(yulia.id).last()
        assertEquals("assistant", sent.role)
        assertEquals(reply, sent.text)
        assertTrue(JSONObject(sent.meta).optBoolean(ProactiveMessenger.META))
        // Only the chosen character, never another one's chat or a temporary chat.
        assertEquals(2, dao.history(other.id).size)
        assertEquals(1, chatRequests().size)
        // The request: the character's own context, no tools, the reply protocol.
        val body = JSONObject(chatRequests().single().body.readUtf8())
        assertFalse(body.has("tools"))
        assertTrue(body.toString().contains("[SKIP]"))
        // A notification from the character that opens this chat.
        val shown = Shadows.shadowOf(context.getSystemService(android.app.NotificationManager::class.java)).allNotifications
        assertTrue(shown.any { it.extras.getString(androidx.core.app.NotificationCompat.EXTRA_TITLE) == "Yulia" })
    }

    @Test fun aCharacterWithAVoiceIsToldSoAndThatThisMessageIsText() = runBlocking {
        // Pixel 10: an old «send me a voice message» in the history made the character write first
        // «I can't send voice messages». A voiced character's request states its voice, as in a normal turn.
        val provider = dao.providers().first().first()
        val speech = JSONObject().put("id", "vendor/tts").put("name", "TTS")
            .put("architecture", JSONObject().put("output_modalities", org.json.JSONArray().put("speech")))
            .put("supported_voices", org.json.JSONArray().put("Kore"))
        dao.saveModels(listOf(ModelEntity(provider.id, "vendor/tts", "TTS", speech.toString())))
        val conv = character("voiced", awayHours = 12)
        characters.save(characters.character("voiced")!!.copy(
            voiceConfig = JSONObject().put("providerId", provider.id).put("modelId", "vendor/tts").put("voice", "Kore").toString()))
        dao.save(Message(conversationId = conv.id, role = "user", text = "Send me a voice message", created = noon - 11 * hour))
        choose("voiced")
        messenger.runOnce(noon, 12) as ProactiveMessenger.Outcome.Sent
        val body = chatRequests().single().body.readUtf8()
        assertTrue(body.contains("You have a voice in this chat"))
        assertTrue(body.contains("This message reaches them as text"))
    }

    /**
     * Section 6 (cost per message): the request that wrote the message is recorded once, as «proactive»,
     * for the message it became; a look that ends in [SKIP] keeps its row (it was billed) under the chat.
     */
    @Test fun theRequestBehindAProactiveMessageIsCountedForThatMessage() = runBlocking {
        val yulia = character("yulia", awayHours = 12)
        choose("yulia")
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), Fixtures.usage(9_000, 40, 0.03), "[DONE]")
            else MockResponse().setResponseCode(404)
        }
        val sent = messenger.runOnce(noon, 12) as ProactiveMessenger.Outcome.Sent
        val rows = kotlinx.coroutines.withTimeout(5_000) {
            var found = emptyList<Usage>()
            while (found.isEmpty()) { found = dao.usage().first().filter { it.conversationId == yulia.id }; kotlinx.coroutines.delay(20) }
            found
        }
        val row = rows.single()
        assertEquals(dev.flak.ai.domain.CallCost.PROACTIVE, row.kind)
        assertEquals(sent.messageId, JSONObject(row.raw).getString(dev.flak.ai.domain.UsageMath.TURN))
        assertEquals(0.03, JSONObject(row.raw).getDouble("cost"), 1e-9)
        assertEquals(1, dao.usageOfTurnTree(yulia.id, dev.flak.ai.domain.UsageMath.turnMarker(sent.messageId), dev.flak.ai.domain.UsageMath.rootMarker(sent.messageId)).size)
    }

    /** Concurrency audit: the user wrote while the message was being written — it is not sent into the live chat. */
    @Test fun aMessageWrittenWhileTheUserCameBackIsNotSent() = runBlocking {
        val yulia = character("yulia", awayHours = 12)
        choose("yulia")
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                // The user opens the chat and writes during the provider call.
                runBlocking { dao.save(Message(conversationId = yulia.id, role = "user", text = "Я тут!", created = System.currentTimeMillis())) }
                TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
            } else MockResponse().setResponseCode(404)
        }
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Skipped)
        assertTrue("no «you were away» message after the user's live line", dao.history(yulia.id).none { it.role == "assistant" && it.text == reply })
    }

    @Test fun theCharacterMayDecideNotToWriteAndThenWaits() = runBlocking {
        val yulia = character("yulia", awayHours = 12)
        choose("yulia")
        reply = "[SKIP]"
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Skipped)
        assertEquals(2, dao.history(yulia.id).size)
        // Right after a decision not to write, the next look does not ask again.
        assertEquals(ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon + 10 * 60_000, 12))
        assertEquals(1, chatRequests().size)
    }

    @Test fun limitsQuietHoursAndSilenceKeepItFromBecomingAReminderBot() = runBlocking {
        character("yulia", awayHours = 2)
        choose("yulia")
        assertEquals("too soon after the last message", ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon, 12))
        assertEquals("never at night", ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon + 20 * hour, 2))
        assertTrue(chatRequests().isEmpty())
        // After a long silence it may write; then at most MAX_UNANSWERED without an answer.
        val now = noon + 30 * hour
        assertTrue(messenger.runOnce(now, 12) is ProactiveMessenger.Outcome.Sent)
        reply = "Ти ще тут? Я трохи сумую."
        assertTrue(messenger.runOnce(now + 40 * hour, 13) is ProactiveMessenger.Outcome.Sent)
        reply = "Третє поспіль"
        assertEquals(ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(now + 90 * hour, 14))
        assertEquals(2, chatRequests().size)
    }

    @Test fun aDeletedCharacterLeavesTheListAndAnUnchosenOneIsNeverAsked() = runBlocking {
        character("yulia", awayHours = 12)
        character("ksenia", awayHours = 12)
        choose("yulia", "gone")
        messenger.runOnce(noon, 12)
        assertEquals(setOf("yulia"), ProactiveSettings.of(prefs.values.first()).characters)
        assertTrue(chatRequests().none { it.body.clone().readUtf8().contains("Ksenia") })
    }

    @Test fun turningItOffStopsTheLooksAndKeepsTheList() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        choose("yulia")
        ProactiveScheduler.sync(context, ProactiveSettings.of(prefs.values.first()))
        val wm = WorkManager.getInstance(context)
        assertEquals(WorkInfo.State.ENQUEUED, wm.getWorkInfosForUniqueWork(ProactiveScheduler.NAME).get().single().state)
        ProactiveSettings.setEnabled(prefs, false)
        ProactiveScheduler.sync(context, ProactiveSettings.of(prefs.values.first()))
        assertTrue(wm.getWorkInfosForUniqueWork(ProactiveScheduler.NAME).get().all { it.state == WorkInfo.State.CANCELLED })
        assertEquals(setOf("yulia"), ProactiveSettings.of(prefs.values.first()).characters)
        assertEquals(ProactiveMessenger.Outcome.Off, messenger.runOnce(noon, 12))
    }

    @Test fun thePolicyIsAboutSilenceNotASchedule() {
        val now = 100 * hour
        fun pulse(lastUser: Long, last: Long = lastUser, unanswered: Int = 0, today: Int = 0) = ChatPulse(lastUser, last, unanswered, today, 0)
        assertEquals(ProactivePolicy.Verdict.CONSIDER, ProactivePolicy.verdict(pulse(now - 9 * hour), "NORMAL", now, 12, 0))
        assertEquals(ProactivePolicy.Verdict.TOO_SOON, ProactivePolicy.verdict(pulse(now - 9 * hour), "LOW", now, 12, 0))
        assertEquals(ProactivePolicy.Verdict.CONSIDER, ProactivePolicy.verdict(pulse(now - 5 * hour), "HIGH", now, 12, 0))
        assertEquals(ProactivePolicy.Verdict.QUIET_HOURS, ProactivePolicy.verdict(pulse(now - 30 * hour), "NORMAL", now, 23, 0))
        assertEquals(ProactivePolicy.Verdict.DAILY_LIMIT, ProactivePolicy.verdict(pulse(now - 30 * hour, today = 2), "NORMAL", now, 12, 2))
        assertEquals(ProactivePolicy.Verdict.ALL_DAILY_LIMIT, ProactivePolicy.verdict(pulse(now - 30 * hour), "NORMAL", now, 12, 6))
        assertEquals(ProactivePolicy.Verdict.NO_ANSWER, ProactivePolicy.verdict(pulse(now - 60 * hour, unanswered = 2), "NORMAL", now, 12, 0))
        assertEquals(ProactivePolicy.Verdict.NO_CONVERSATION, ProactivePolicy.verdict(null, "NORMAL", now, 12, 0))
        // Irregular, never a fixed beat.
        val delays = (1..50).map { ProactivePolicy.nextDelayMinutes(kotlin.random.Random(it)) }.toSet()
        assertTrue(delays.size > 10 && delays.all { it in 40..110 })
    }

    /** First turn-on: every box empty; «Вибрати всіх» and «Готово» return the choice. */
    @Test fun theCharacterMenuStartsEmptyAndSelectsAll() {
        val all = listOf(Character(id = "a", name = "Юлія"), Character(id = "b", name = "Ксюша"))
        var done: Set<String>? = null
        compose.setContent { FlakTheme { dev.flak.ai.ui.settings.ProactiveCharacterPicker(all, emptySet(), onDone = { done = it }, dismiss = {}) } }
        compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("proactive-character-a"))).assertIsOff()
        compose.onNodeWithTag("proactive-done").performClick()
        assertEquals(emptySet<String>(), done)
        compose.onNodeWithTag("proactive-select-all").performClick()
        compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("proactive-character-b"))).assertIsOn()
        compose.onNodeWithTag("proactive-done").performClick()
        assertEquals(setOf("a", "b"), done)
    }
}
