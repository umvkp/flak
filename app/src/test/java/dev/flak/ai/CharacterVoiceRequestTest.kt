package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.CharacterVoiceTurn
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A finished Character reply becomes a voice message (one speech request, an audio card) only when
 * the user asked for one — in any language. Pixel 10, 3.0.0-rc.1: «Send me a voice message…» got
 * a text reply and no voice card, because only Ukrainian phrasings counted as a request.
 * The speech endpoint is a mock: no paid generation.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterVoiceRequestTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var voice: CharacterVoiceTurn
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var engine: dev.flak.ai.domain.ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var character: Character

    @Before fun setUp() = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.endsWith("/audio/speech") -> MockResponse().setHeader("Content-Type", "audio/mpeg")
                    .setBody(okio.Buffer().write(byteArrayOf(0xff.toByte(), 0xfb.toByte()) + ByteArray(2048)))
                body.contains("CHARACTER_TURN_DECISION") -> MockResponse().setBody(Fixtures.json("choices" to JSONArray().put(Fixtures.json("message" to Fixtures.json("role" to "assistant", "content" to Fixtures.characterDecision(body).toString())))).toString())
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Тримай."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        provider = Fixtures.seedProvider(dao, prefs)
        val speech = JSONObject().put("id", "vendor/tts").put("name", "TTS")
            .put("architecture", JSONObject().put("output_modalities", JSONArray().put("speech")))
            .put("supported_voices", JSONArray().put("Kore"))
        dao.saveModels(listOf(ModelEntity(provider.id, "vendor/tts", "TTS", speech.toString())))
        // Voice set up and «Голосові для цього персонажа» on, but neither the global switch nor autonomous voice:
        // a direct request is enough. With her own switch off nothing is spoken (VOICE-03, below).
        character = Character(id = "voice-c", name = "AuditTest30", voiceEnabled = true, autonomousVoice = false,
            voiceConfig = JSONObject().put("providerId", provider.id).put("modelId", "vendor/tts").put("voice", "Kore").toString())
    }

    @After fun tearDown() = TestServer.reset()

    private suspend fun turn(userText: String): Message {
        val c = Conversation(type = ConversationType.CHARACTER.name, ownerId = character.id).also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = userText).also { dao.save(it) }
        val answer = Message(conversationId = c.id, role = "assistant", text = "Some days the quiet says more than any recording could.")
        val parent = GenerationJob(conversationId = c.id, messageId = answer.id, requestMessageId = user.id, kind = GenerationJob.KIND_CHAT)
        jobs.save(parent)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        return voice.render(character, user, answer, parent.id, provider, model)
    }

    private fun speechRequests() = TestServer.requests.count { it.path?.endsWith("/audio/speech") == true }

    /** The voice job is what the chat shows as «Створюю голосове…» and then the voice card
     * (VoiceMessageTest). The mock's bytes are not playable on the JVM, so the job ends FAILED here;
     * what this test pins is the decision: one speech request, with the character's voice. */
    /** PSY-13 (audit 9.5.0): the asked-for voice message failed — the text stays and says so, and the next turn is told. */
    @Test fun aFailedVoiceMessageIsMarkedOnTheReply() = runBlocking {
        val before = TestServer.handler
        TestServer.handler = { r -> if (r.path!!.endsWith("/audio/speech")) MockResponse().setResponseCode(429).setBody("{\"error\":{\"message\":\"rate limited\"}}") else before(r) }
        val reply = turn("Запиши мені голосове")
        assertEquals("Some days the quiet says more than any recording could.", reply.text)
        assertTrue(reply.meta, JSONObject(reply.meta).optBoolean(dev.flak.ai.domain.character.VOICE_FAILURE))
    }

    @Test fun anEnglishRussianOrMixedRequestStartsTheVoiceMessage() = runBlocking {
        for ((i, text) in listOf("Send me a voice message with one short sentence.", "Скинь мне голосовое", "Send мені голосове").withIndex()) {
            val reply = turn(text)
            assertEquals("«$text» starts one voice message", 1, jobs.voiceJobs(reply.conversationId).first().count { it.messageId == reply.id })
            assertEquals("one speech request per asked turn", i + 1, speechRequests())
            val sent = JSONObject(TestServer.requests.last { it.path!!.endsWith("/audio/speech") }.body.readUtf8())
            assertEquals("Kore", sent.getString("voice"))
            assertEquals(reply.text, sent.getString("input"))
        }
    }

    /** VOICE-03 (the user, 2026-10-31: «відео для персонажа вимкнено а з аудіо такого не пише» → «Так, як у відео»). */
    @Test fun herVoiceSwitchOffSpeaksNothingEvenWhenAskedAndTellsTheModelNoVoice() = runBlocking {
        character = character.copy(voiceEnabled = false)
        val reply = turn("Скинь мені голосове")
        assertTrue(jobs.voiceJobs(reply.conversationId).first().isEmpty())
        assertEquals(0, speechRequests())
        assertFalse(voice.canSpeak(character))
        assertFalse(voice.deliversRequestedVoice(character, "Скинь мені голосове"))
    }

    @Test fun aMentionOrARefusalOfVoiceNeverStartsAPaidSpeechRequest() = runBlocking {
        for (text in listOf("I listened to your voice message", "Не надсилай голосове", "your voice is lovely", "Привіт")) {
            val reply = turn(text)
            assertTrue("«$text» stays text", jobs.voiceJobs(reply.conversationId).first().isEmpty())
        }
        assertEquals(0, speechRequests())
    }

    /** The text model learns that its reply will be spoken; otherwise it said «I can't send voice messages» and FlaK spoke that. */
    @Test fun theTextModelIsToldItsReplyIsSpokenOnlyWhenTheUserAskedForVoice() = runBlocking {
        characters.save(character)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        fun lastChat() = TestServer.requests.last { it.path!!.endsWith("/chat/completions") && !it.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION") }.body.clone().readUtf8()
        for ((text, spoken) in listOf("Send me a voice message with one short sentence." to true, "Привіт, як ти?" to false)) {
            val c = Conversation.character(character).also { dao.save(it) }
            dao.save(Message(conversationId = c.id, role = "user", text = text))
            kotlinx.coroutines.withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, dev.flak.ai.domain.ChatSettings())!!.join() }
            assertEquals(text, spoken, lastChat().contains("delivered to the user as a voice message"))
            // A character with a working voice always knows it has one (Character 2 said she had none).
            assertTrue(text, lastChat().contains("You have a voice in this chat") || spoken)
        }
        // Without a working voice nothing is claimed.
        characters.save(character.copy(voiceConfig = ""))
        val c = Conversation.character(character).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Привіт"))
        kotlinx.coroutines.withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, dev.flak.ai.domain.ChatSettings())!!.join() }
        assertFalse(lastChat().contains("You have a voice"))
    }

    /**
     * Cost: the autonomous voice decision asked the model to repeat the whole reply as "spoken" and
     * dropped the voice when one character differed, paying for the reply twice in output tokens.
     * Only the choice comes back now; the finalized reply is what is spoken. The speech endpoint is a mock.
     */
    @Test fun theAutonomousVoiceDecisionReturnsOnlyTheChoiceAndSpeaksTheReplyAsWritten() = runBlocking {
        val base = TestServer.handler
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (body.contains("should be a voice message")) TestServer.sse(Fixtures.chunk("{\"modality\":\"VOICE\"}"), Fixtures.finish(), "[DONE]")
            else base(r)
        }
        character = character.copy(autonomousVoice = true, voiceEnabled = true)
        prefs.set("characterVoiceEnabled", "true")
        val reply = try { turn("Привіт") } finally { prefs.set("characterVoiceEnabled", "") }
        val decision = TestServer.requests.map { it.body.clone().readUtf8() }.single { it.contains("should be a voice message") }
        assertFalse("the reply is not asked back", decision.contains("spoken"))
        assertEquals("one speech request", 1, speechRequests())
        assertEquals("the finalized reply, as written", reply.text,
            JSONObject(TestServer.requests.last { it.path!!.endsWith("/audio/speech") }.body.readUtf8()).getString("input"))
    }
}
