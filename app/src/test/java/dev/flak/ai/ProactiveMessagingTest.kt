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
import kotlinx.coroutines.async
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
    @Inject lateinit var visibility: dev.flak.ai.domain.background.AppVisibility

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
        character("character2", awayHours = 12)
        assertEquals(ProactiveMessenger.Outcome.Off, messenger.runOnce(noon, 12))
        ProactiveSettings.setEnabled(prefs, true) // on, but nobody chosen
        assertEquals(ProactiveMessenger.Outcome.Off, messenger.runOnce(noon, 12))
        assertTrue(chatRequests().isEmpty())
    }

    @Test fun aChosenCharacterWritesAnOrdinaryMessageInItsOwnChatWithANotification() = runBlocking {
        val character2 = character("character2", awayHours = 12)
        val other = character("emilia", awayHours = 12)
        dao.save(Conversation.character(characters.character("character2")!!).copy(incognito = true).also { dao.save(it) })
        choose("character2")
        val outcome = messenger.runOnce(noon, 12) as ProactiveMessenger.Outcome.Sent
        assertEquals(character2.id, outcome.conversationId)
        val sent = dao.history(character2.id).last()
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
        assertTrue(shown.any { it.extras.getString(androidx.core.app.NotificationCompat.EXTRA_TITLE) == "Character2" })
    }

    @Test fun aBusyCharacterDoesNotInitiateOrPayForARequest() = runBlocking {
        character("busy", 12)
        val local = java.time.Instant.ofEpochMilli(noon).atZone(java.time.ZoneId.systemDefault())
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ROOT)
        val hours = "${local.minusHours(1).format(fmt)}–${local.plusHours(1).format(fmt)} rehearsal"
        val profile = dev.flak.ai.domain.character.CharacterProfile(life = dev.flak.ai.domain.character.CharacterLife(routines = hours))
        characters.save(characters.character("busy")!!.copy(profile = profile.toJson().toString()))
        choose("busy")
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Skipped)
        assertTrue(chatRequests().isEmpty())
    }

    @Test fun aTimelyPlanCanInspireOneMessageOnlyInsideItsOwnChat() = runBlocking {
        val chat = character("plans", 12)
        characters.save(characters.character("plans")!!.copy(memoryMode = "AUTOMATIC"))
        val at = noon - 12 * hour
        val plan = dev.flak.ai.data.OpenLoop(characterId = "plans", conversationId = chat.id, type = "PLAN",
            summary = "Visit the planetarium", created = at, lastMentioned = at)
        characters.save(plan)
        characters.save(plan.copy(id = "elsewhere", conversationId = "other", summary = "Private concert"))
        choose("plans")
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Sent)
        val body = chatRequests().single().body.readUtf8()
        assertTrue(body.contains("Visit the planetarium"))
        assertFalse(body.contains("Private concert"))
        assertEquals(plan.id, JSONObject(dao.history(chat.id).last().meta).getString("planCue"))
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
        val voice = JSONObject().put("providerId", provider.id).put("modelId", "vendor/tts").put("voice", "Kore").toString()
        characters.save(characters.character("voiced")!!.copy(voiceConfig = voice, voiceEnabled = true))
        dao.save(Message(conversationId = conv.id, role = "user", text = "Send me a voice message", created = noon - 11 * hour))
        choose("voiced")
        messenger.runOnce(noon, 12) as ProactiveMessenger.Outcome.Sent
        val body = chatRequests().single().body.readUtf8()
        assertTrue(body.contains("You have a voice in this chat"))
        assertTrue(body.contains("This message reaches them as text"))
    }

    /** VOICE-03: her voice messages switched off, she has no voice in this chat, whatever voice is set up for her. */
    @Test fun aCharacterWithHerVoiceSwitchedOffIsNotToldOfAVoice() = runBlocking {
        val provider = dao.providers().first().first()
        val speech = JSONObject().put("id", "vendor/tts").put("name", "TTS")
            .put("architecture", JSONObject().put("output_modalities", org.json.JSONArray().put("speech")))
            .put("supported_voices", org.json.JSONArray().put("Kore"))
        dao.saveModels(listOf(ModelEntity(provider.id, "vendor/tts", "TTS", speech.toString())))
        character("quiet", awayHours = 12)
        characters.save(characters.character("quiet")!!.copy(
            voiceConfig = JSONObject().put("providerId", provider.id).put("modelId", "vendor/tts").put("voice", "Kore").toString(),
            voiceEnabled = false))
        choose("quiet")
        messenger.runOnce(noon, 12) as ProactiveMessenger.Outcome.Sent
        assertFalse(chatRequests().single().body.readUtf8().contains("You have a voice in this chat"))
    }

    /**
     * Section 6 (cost per message): the request that wrote the message is recorded once, as «proactive»,
     * for the message it became; a look that ends in [SKIP] keeps its row (it was billed) under the chat.
     */
    @Test fun theRequestBehindAProactiveMessageIsCountedForThatMessage() = runBlocking {
        val character2 = character("character2", awayHours = 12)
        choose("character2")
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), Fixtures.usage(9_000, 40, 0.03), "[DONE]")
            else MockResponse().setResponseCode(404)
        }
        val sent = messenger.runOnce(noon, 12) as ProactiveMessenger.Outcome.Sent
        val rows = kotlinx.coroutines.withTimeout(5_000) {
            var found = emptyList<Usage>()
            while (found.isEmpty()) { found = dao.usage().first().filter { it.conversationId == character2.id }; kotlinx.coroutines.delay(20) }
            found
        }
        val row = rows.single()
        assertEquals(dev.flak.ai.domain.CallCost.PROACTIVE, row.kind)
        assertEquals(sent.messageId, JSONObject(row.raw).getString(dev.flak.ai.domain.UsageMath.TURN))
        assertEquals(0.03, JSONObject(row.raw).getDouble("cost"), 1e-9)
        assertEquals(1, dao.usageOfTurnTree(character2.id, dev.flak.ai.domain.UsageMath.turnMarker(sent.messageId), dev.flak.ai.domain.UsageMath.rootMarker(sent.messageId)).size)
    }

    /** Concurrency audit: the user wrote while the message was being written — it is not sent into the live chat. */
    @Test fun aMessageWrittenWhileTheUserCameBackIsNotSent() = runBlocking {
        val character2 = character("character2", awayHours = 12)
        choose("character2")
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                // The user opens the chat and writes during the provider call.
                runBlocking { dao.save(Message(conversationId = character2.id, role = "user", text = "Я тут!", created = System.currentTimeMillis())) }
                TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
            } else MockResponse().setResponseCode(404)
        }
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Skipped)
        assertTrue("no «you were away» message after the user's live line", dao.history(character2.id).none { it.role == "assistant" && it.text == reply })
    }

    /** PSY-07 (audit 9.5.0): her first message goes through what a reply does — no actions in asterisks, no refusal in her name. */
    @Test fun aFirstMessageLosesItsActions() = runBlocking {
        val character2 = character("character2", awayHours = 12)
        choose("character2")
        reply = "*потягується* привіт) як ти?"
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Sent)
        assertEquals("привіт) як ти?", dao.history(character2.id).last().text)
    }

    @Test fun aRefusalIsNeverSentInHerName() = runBlocking {
        val character3 = character("character3", awayHours = 12)
        choose("character3")
        reply = "I'm sorry, but I can't continue this conversation."
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Skipped)
        assertEquals(2, dao.history(character3.id).size)
    }

    /** PSY-08 (audit 9.5.0): the user has this chat open right now — she does not write «where did you go?» into it. */
    @Test fun nothingIsWrittenIntoTheChatTheUserHasOpen() = runBlocking {
        val character2 = character("character2", awayHours = 12)
        choose("character2")
        visibility.started()
        visibility.showingChat(character2.id)
        try {
            assertFalse(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Sent)
            assertEquals(2, dao.history(character2.id).size)
        } finally {
            visibility.showingChat(null)
            visibility.stopped()
        }
    }

    @Test fun theCharacterMayDecideNotToWriteAndThenWaits() = runBlocking {
        val character2 = character("character2", awayHours = 12)
        choose("character2")
        reply = "[SKIP]"
        assertTrue(messenger.runOnce(noon, 12) is ProactiveMessenger.Outcome.Skipped)
        assertEquals(2, dao.history(character2.id).size)
        // Right after a decision not to write, the next look does not ask again.
        assertEquals(ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon + 10 * 60_000, 12))
        assertEquals(1, chatRequests().size)
    }

    @Test fun limitsQuietHoursAndSilenceKeepItFromBecomingAReminderBot() = runBlocking {
        character("character2", awayHours = 1)
        choose("character2")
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
        character("character2", awayHours = 12)
        character("emilia", awayHours = 12)
        choose("character2", "gone")
        messenger.runOnce(noon, 12)
        assertEquals(setOf("character2"), ProactiveSettings.of(prefs.values.first()).characters)
        assertTrue(chatRequests().none { it.body.clone().readUtf8().contains("Emilia") })
    }

    @Test fun turningItOffStopsTheLooksAndKeepsTheList() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        choose("character2")
        ProactiveScheduler.sync(context, ProactiveSettings.of(prefs.values.first()))
        val wm = WorkManager.getInstance(context)
        assertEquals(WorkInfo.State.ENQUEUED, wm.getWorkInfosForUniqueWork(ProactiveScheduler.NAME).get().single().state)
        ProactiveSettings.setEnabled(prefs, false)
        ProactiveScheduler.sync(context, ProactiveSettings.of(prefs.values.first()))
        assertTrue(wm.getWorkInfosForUniqueWork(ProactiveScheduler.NAME).get().all { it.state == WorkInfo.State.CANCELLED })
        assertEquals(setOf("character2"), ProactiveSettings.of(prefs.values.first()).characters)
        assertEquals(ProactiveMessenger.Outcome.Off, messenger.runOnce(noon, 12))
    }

    @Test fun thePolicyIsAboutSilenceNotASchedule() {
        val now = 100 * hour
        fun pulse(lastUser: Long, last: Long = lastUser, unanswered: Int = 0, today: Int = 0) = ChatPulse(lastUser, last, unanswered, today, 0)
        // The user's pause (8 h here) scales with the character's autonomy: ×2.5 reserved, ×½ outgoing.
        assertEquals(ProactivePolicy.Verdict.CONSIDER, ProactivePolicy.verdict(pulse(now - 9 * hour), "NORMAL", now, 12, 0, pauseHours = 8))
        assertEquals(ProactivePolicy.Verdict.TOO_SOON, ProactivePolicy.verdict(pulse(now - 9 * hour), "LOW", now, 12, 0, pauseHours = 8))
        assertEquals(ProactivePolicy.Verdict.CONSIDER, ProactivePolicy.verdict(pulse(now - 5 * hour), "HIGH", now, 12, 0, pauseHours = 8))
        assertEquals(ProactivePolicy.Verdict.QUIET_HOURS, ProactivePolicy.verdict(pulse(now - 30 * hour), "NORMAL", now, 23, 0))
        assertEquals("nights are the user's choice", ProactivePolicy.Verdict.CONSIDER, ProactivePolicy.verdict(pulse(now - 30 * hour), "NORMAL", now, 23, 0, quietNights = false))
        assertEquals(ProactivePolicy.Verdict.DAILY_LIMIT, ProactivePolicy.verdict(pulse(now - 30 * hour, today = 2), "NORMAL", now, 12, 2))
        assertEquals(ProactivePolicy.Verdict.ALL_DAILY_LIMIT, ProactivePolicy.verdict(pulse(now - 30 * hour), "NORMAL", now, 12, 6))
        assertEquals(ProactivePolicy.Verdict.NO_ANSWER, ProactivePolicy.verdict(pulse(now - 60 * hour, unanswered = 2), "NORMAL", now, 12, 0))
        assertEquals(ProactivePolicy.Verdict.NO_CONVERSATION, ProactivePolicy.verdict(null, "NORMAL", now, 12, 0))
        // Irregular, never a fixed beat; with a known moment the look comes then, never sooner than 15 min.
        val delays = (1..50).map { ProactivePolicy.nextDelayMinutes(random = kotlin.random.Random(it)) }.toSet()
        assertTrue(delays.size > 10 && delays.all { it in 40..110 })
        val planned = (1..50).map { ProactivePolicy.nextDelayMinutes(70 * 60_000L, kotlin.random.Random(it)) }
        assertTrue(planned.all { it in 70..85 } && planned.toSet().size > 5)
        assertTrue((1..20).all { ProactivePolicy.nextDelayMinutes(0L, kotlin.random.Random(it)) in 15..30 })
    }

    /**
     * Pixel 10, 10.10–12.10 (4.0.0–4.2.0-rc.7): «Ініціативні повідомлення» on for Character 2, the worker ran every
     * 40–110 min, and no character ever wrote first: no «proactive» request, no «considered» mark in any
     * backup. The fixed 8 h silence plus the nights never fit a user who talks every day (her longest
     * daytime gap: 15:53 → 20:32). A 2½ h afternoon silence is enough with the default pause.
     */
    @Test fun aUserWhoTalksEveryDayStillHearsFromTheCharacter() = runBlocking {
        val noon = noon
        val character2 = character("character2", awayHours = 0)
        dao.history(character2.id).forEach { dao.save(it.copy(created = noon - 150 * 60_000L)) }
        choose("character2")
        val sent = messenger.runOnce(noon, 18) as ProactiveMessenger.Outcome.Sent
        assertEquals(character2.id, sent.conversationId)
        assertEquals(dev.flak.ai.domain.proactive.ProactiveLook.Result.SENT, dev.flak.ai.domain.proactive.ProactiveLook.of(prefs.values.first())!!.result)
        // The note tells the real silence, not a rounded-up hour.
        assertTrue(chatRequests().single().body.readUtf8().contains("about 3 h ago"))
    }

    @Test fun theUserSetsTheSilenceAndTheNights() = runBlocking {
        val noon = noon
        character("character2", awayHours = 3)
        choose("character2")
        ProactiveSettings.setPause(prefs, 8)
        assertEquals(ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon, 14))
        ProactiveSettings.setPause(prefs, 2)
        assertEquals("the default nights stay quiet", ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon, 2))
        ProactiveSettings.setQuietNights(prefs, false)
        assertTrue(messenger.runOnce(noon, 2) is ProactiveMessenger.Outcome.Sent)
        // An unknown stored pause falls back to the default; the nights default to quiet.
        prefs.set(ProactiveSettings.PAUSE_KEY, "5")
        prefs.removeWithPrefix(ProactiveSettings.QUIET_NIGHTS_KEY)
        val read = ProactiveSettings.of(prefs.values.first())
        assertEquals(ProactivePolicy.DEFAULT_PAUSE_HOURS, read.pauseHours)
        assertTrue(read.quietNights)
    }

    /** A release build has no job log: Settings shows when each character may write and what the latest look did. */
    @Test fun eachLookIsRecordedAndTheStatusSaysWhenTheCharacterMayWrite() = runBlocking {
        val noon = noon
        val character2 = character("character2", awayHours = 1)
        choose("character2")
        assertEquals(ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon, 14))
        val last = dev.flak.ai.domain.proactive.ProactiveLook.of(prefs.values.first())!!
        assertEquals(dev.flak.ai.domain.proactive.ProactiveLook.Result.NOBODY_DUE, last.result)
        assertEquals(noon, last.at)
        val status = messenger.statuses(noon, localHour = 14).single()
        assertEquals(character2.id, status.conversation!!.id)
        assertEquals(ProactivePolicy.Verdict.TOO_SOON, status.verdict)
        val lastMessage = dao.history(character2.id).maxOf { it.created }
        val expected = ProactivePolicy.outsideQuiet(lastMessage + 2 * hour)
        assertEquals(expected, status.readyAt)
        // The next look is planned for that moment (plus up to 15 min), never on a fixed beat.
        val delay = messenger.nextDelayMinutes(noon)
        val minutes = (expected - noon) / 60_000L
        // Between 15 min and 3 h (a moment at night is hours away: the range was empty after 21:00).
        val base = minutes.coerceIn(15L, 180L)
        assertTrue("delay $delay for a moment in $minutes min", delay in base..base + 15)
    }

    @Test fun aNewerChatWithoutTheUsersWordsIsPassedOver() = runBlocking {
        val noon = noon
        val character2 = character("character2", awayHours = 12)
        val fresh = Conversation.character(characters.character("character2")!!).copy(updated = noon).also { dao.save(it) }
        dao.save(Message(conversationId = fresh.id, role = "assistant", text = "Привіт!", created = noon - 60_000))
        choose("character2")
        assertEquals(character2.id, messenger.statuses(noon, localHour = 12).single().conversation!!.id)
    }

    @Test fun aFailedRequestIsALookThatFailedNotAStoppedChain() = runBlocking {
        val noon = noon
        character("character2", awayHours = 12)
        choose("character2")
        TestServer.handler = { MockResponse().setResponseCode(500).setBody("{\"error\":{\"message\":\"upstream\"}}") }
        val outcome = messenger.runOnce(noon, 12)
        assertTrue(outcome.toString(), outcome is ProactiveMessenger.Outcome.Failed)
        assertEquals(dev.flak.ai.domain.proactive.ProactiveLook.Result.FAILED, dev.flak.ai.domain.proactive.ProactiveLook.of(prefs.values.first())!!.result)
    }

    /** «Дати шанс написати зараз»: no pause, no nights; the character still decides. */
    @Test fun theUsersNowSkipsTheWaitButNotTheCharactersChoice() = runBlocking {
        val noon = noon
        val character2 = character("character2", awayHours = 0)
        choose("character2")
        assertEquals(ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon, 3))
        assertTrue(messenger.runOnce(noon, 3, force = true) is ProactiveMessenger.Outcome.Sent)
        reply = "[SKIP]"
        assertTrue(messenger.runOnce(noon + 60_000, 3, force = true) is ProactiveMessenger.Outcome.Skipped)
        assertEquals(3, dao.history(character2.id).size)
    }

    /**
     * Pixel 10, 2026-10-13: 31 s after Character 1 told the plot of a detective series («про зниклу дівчину і маяк»), «Дати шанс
     * написати зараз» retold it with another plot. The look's request ended on the user's «А що за серіал»: the character's
     * own answer after it was not sent. Every character reads its own latest lines (two profiles).
     */
    @Test fun aLookReadsTheCharactersOwnLatestLines() = runBlocking {
        for ((id, line) in listOf("character1" to "Та якийсь детектив про зниклу дівчину і маяк", "mira" to "Я сьогодні купила новий мольберт, уже стоїть біля вікна")) {
            val c = Character(id = id, name = id, memoryMode = "OFF", autonomy = if (id == "mira") "LOW" else "HIGH")
            characters.save(c)
            val conv = Conversation.character(c).also { dao.save(it) }
            dao.save(Message(conversationId = conv.id, role = "user", text = "А що нового?", created = noon - 60_000))
            dao.save(Message(conversationId = conv.id, role = "assistant", text = line, status = "Completed", created = noon - 30_000))
            choose(id)
            TestServer.requests.clear()
            messenger.runOnce(noon, 14, force = true)
            val messages = JSONObject(chatRequests().single().body.readUtf8()).getJSONArray("messages")
            val texts = (0 until messages.length()).map { messages.getJSONObject(it).optString("content") }
            val own = texts.indexOfLast { it.contains(line) }
            assertTrue("$id: her own latest line is in the look: $texts", own >= 0)
            assertTrue("$id: the note comes after it", texts.last().contains("[SKIP]") && own < texts.lastIndex)
            assertEquals("$id: and after the user's line", "assistant", messages.getJSONObject(own).optString("role"))
        }
    }

    /** One window for every character, set by the user; a start after the end crosses midnight; the next look comes after it. */
    @Test fun theQuietWindowIsTheUsersAndCrossesMidnight() = runBlocking {
        val p = ProactivePolicy
        assertTrue(p.quietAt(23 * 60 + 30)); assertTrue(p.quietAt(7 * 60 + 59)); assertFalse(p.quietAt(8 * 60))
        // 22:30–07:15
        assertTrue(p.quietAt(22 * 60 + 30, 22 * 60 + 30, 7 * 60 + 15)); assertTrue(p.quietAt(7 * 60, 22 * 60 + 30, 7 * 60 + 15))
        assertFalse(p.quietAt(7 * 60 + 15, 22 * 60 + 30, 7 * 60 + 15)); assertFalse(p.quietAt(22 * 60 + 29, 22 * 60 + 30, 7 * 60 + 15))
        // 01:00–06:00 does not cross midnight; an empty window is never quiet.
        assertTrue(p.quietAt(3 * 60, 60, 360)); assertFalse(p.quietAt(23 * 60, 60, 360)); assertFalse(p.quietAt(3 * 60, 300, 300))
        val zone = java.util.TimeZone.getTimeZone("Europe/Kiev")
        fun at(day: Int, h: Int, m: Int) = java.util.Calendar.getInstance(zone).apply { clear(); set(2026, 9, day, h, m) }.timeInMillis
        assertEquals("before midnight → next morning", at(14, 7, 15), p.outsideQuiet(at(13, 23, 10), zone, 22 * 60 + 30, 7 * 60 + 15))
        assertEquals("after midnight → this morning", at(14, 7, 15), p.outsideQuiet(at(14, 2, 0), zone, 22 * 60 + 30, 7 * 60 + 15))
        assertEquals("outside → as it is", at(14, 12, 0), p.outsideQuiet(at(14, 12, 0), zone, 22 * 60 + 30, 7 * 60 + 15))
        ProactiveSettings.setQuietWindow(prefs, 22 * 60 + 30, 7 * 60 + 15)
        val saved = ProactiveSettings.of(prefs.values.first())
        assertEquals(22 * 60 + 30, saved.quietFrom); assertEquals(7 * 60 + 15, saved.quietTo)
        val pulse = ChatPulse(lastUserAt = 1, lastMessageAt = 1, unanswered = 0, sentToday = 0, lastConsideredAt = 0)
        assertEquals(ProactivePolicy.Verdict.QUIET_HOURS, p.verdict(pulse, "NORMAL", 100 * hour, 22, 0, localMinute = 22 * 60 + 45, quietFrom = saved.quietFrom, quietTo = saved.quietTo))
        assertEquals(ProactivePolicy.Verdict.CONSIDER, p.verdict(pulse, "NORMAL", 100 * hour, 22, 0, localMinute = 22 * 60 + 15, quietFrom = saved.quietFrom, quietTo = saved.quietTo))
    }

    /** «Дати шанс написати зараз» passes the silence and the nights, never the day's limits or two unanswered messages. */
    @Test fun theUsersNowIsAChanceNotAChain() = runBlocking {
        val conv = character("character2", awayHours = 30)
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Ти де?", created = noon - 2 * hour, meta = JSONObject().put(ProactiveMessenger.META, true).toString()))
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Мась?", created = noon - hour, meta = JSONObject().put(ProactiveMessenger.META, true).toString()))
        choose("character2")
        assertEquals(ProactiveMessenger.Outcome.NobodyDue, messenger.runOnce(noon, 3, force = true))
        assertTrue(chatRequests().isEmpty())
    }

    /** The planned look and the user's «now» at once: one look, one message at most. */
    @Test fun twoLooksAtOnceMakeOneMessage() = runBlocking {
        val character2 = character("character2", awayHours = 12)
        choose("character2")
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]").setHeadersDelay(400, java.util.concurrent.TimeUnit.MILLISECONDS)
            else MockResponse().setResponseCode(404)
        }
        val outcomes = kotlinx.coroutines.coroutineScope {
            listOf(async(kotlinx.coroutines.Dispatchers.IO) { messenger.runOnce(noon, 12) }, async(kotlinx.coroutines.Dispatchers.IO) { messenger.runOnce(noon, 12, force = true) }).map { it.await() }
        }
        assertEquals(outcomes.toString(), 1, outcomes.count { it is ProactiveMessenger.Outcome.Sent })
        assertEquals(outcomes.toString(), 1, outcomes.count { it == ProactiveMessenger.Outcome.Busy })
        assertEquals(1, chatRequests().size)
        assertEquals(3, dao.history(character2.id).size)
    }

    /** First turn-on: every box empty; «Вибрати всіх» and «Готово» return the choice. */
    @Test fun theCharacterMenuStartsEmptyAndSelectsAll() {
        val all = listOf(Character(id = "a", name = "Character 2"), Character(id = "b", name = "Character 1"))
        var done: Set<String>? = null
        compose.setContent { FlakTheme { dev.flak.ai.ui.settings.ProactiveCharacterPicker(all, emptySet(), onDone = { done = it }, dismiss = {}) } }
        compose.onNode(hasTestTag("proactive-character-a") and isToggleable()).assertIsOff()
        compose.onNodeWithTag("proactive-done").performClick()
        assertEquals(emptySet<String>(), done)
        compose.onNodeWithTag("proactive-select-all").performClick()
        compose.onNode(hasTestTag("proactive-character-b") and isToggleable()).assertIsOn()
        compose.onNodeWithTag("proactive-done").performClick()
        assertEquals(setOf("a", "b"), done)
    }
}
