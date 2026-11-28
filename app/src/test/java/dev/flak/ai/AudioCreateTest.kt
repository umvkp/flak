package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.context.AUDIO_CLIP_NOTE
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * «Створити аудіо» (Tools → «Аудіо», radio): the user's text becomes a clip in the chat's voice.
 * One speech request and no language model; the clip is a saved audio card; later turns see it as
 * FlaK's runtime fact, not as the model's line. Distinct from «Озвучити» and from a character's
 * voice message. The speech endpoint answers raw PCM, as Gemini TTS does (mock, no paid call).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class AudioCreateTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var prefs: Preferences

    @After fun tearDown() = TestServer.reset()

    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

    @Test fun theTextBecomesAnAudioClipInTheChatsVoiceWithoutTheLanguageModel() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        TestServer.reset()
        val pcm = ByteArray(48_000) { (it % 64).toByte() } // one second at 24 kHz mono, 16-bit
        TestServer.handler = { r ->
            when {
                r.path!!.endsWith("/audio/speech") -> MockResponse().setHeader("Content-Type", "audio/pcm").setBody(okio.Buffer().write(pcm))
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Текст моделі"), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            prefs.set("theme", "Light")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            val provider = Fixtures.seedProvider(dao, prefs)
            val speech = JSONObject().put("id", "vendor/tts").put("name", "Speech TTS")
                .put("architecture", JSONObject().put("output_modalities", JSONArray().put("speech")))
                .put("supported_voices", JSONArray().put("Kore"))
            dao.saveModels(listOf(ModelEntity(provider.id, "vendor/tts", "Speech TTS", speech.toString())))
        }
        ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) {
            idle()
            compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodes(isRoot()).fetchSemanticsNodes().any { it.children.isNotEmpty() && it.size.height > 0 }
        }
        // Choose the voice in «Аудіо».
        compose.onNodeWithContentDescription("Інструменти і режими").performClick()
        compose.onNodeWithText("Аудіо").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voice-provider-or").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("voice-provider-or").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voice-all-vendor/tts-Kore").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("voice-all-vendor/tts-Kore").performClick()
        compose.waitForIdle()
        // «Створити аудіо»: the radio of the «Аудіо» card.
        compose.onNodeWithContentDescription("Інструменти і режими").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("tool-radio-audio").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool-radio-audio").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("Добрий вечір, це перевірка")
        compose.onNodeWithContentDescription("Створити аудіо").performClick()
        compose.waitUntil(10_000) {
            idle()
            runBlocking { dao.conversations().first().firstOrNull()?.let { c -> jobs.voiceJobs(c.id).first().any { JobState.of(it.state).terminal } } == true }
        }
        val chat = runBlocking { dao.conversations().first().single() }
        val history = runBlocking { dao.history(chat.id) }
        val clip = history.single { it.role == "assistant" }
        val audio = JSONObject(clip.audio)
        assertEquals("ready", audio.getString("status"))
        assertEquals("audio/wav", audio.getString("mime"))
        assertEquals(1000L, audio.getLong("durationMs"))
        assertEquals("Добрий вечір, це перевірка", clip.text)
        assertEquals("audio", JSONObject(history.single { it.role == "user" }.meta).getString("mode"))
        // One speech request with the chosen voice; the language model was never asked.
        val speechRequests = TestServer.requests.filter { it.path!!.endsWith("/audio/speech") }
        assertEquals(1, speechRequests.size)
        val body = JSONObject(speechRequests.single().body.readUtf8())
        assertEquals("Kore", body.getString("voice"))
        assertEquals("Добрий вечір, це перевірка", body.getString("input"))
        assertEquals(0, TestServer.requests.count { it.path!!.endsWith("/chat/completions") })
        assertEquals(JobState.COMPLETED.name, runBlocking { jobs.voiceJobs(chat.id).first() }.single().state)
        // The audio card is shown.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voice-menu").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(AUDIO_CLIP_NOTE.contains("not your reply"))
    }
}
