package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.data.MediaModule
import dev.flak.ai.data.Preferences
import dev.flak.ai.domain.character.CharacterVoiceMedia
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpeechTransportTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val provider by lazy { ProviderEntity(id = "speech", name = "OpenRouter",
        baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)) }
    private val client by lazy { ProviderClient(FakeCredentials(context), TestServer.client()) }

    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test fun oneSpeechRequestPreservesExactModelVoiceAndText() = runBlocking {
        TestServer.handler = { MockResponse().setHeader("Content-Type", "audio/mpeg")
            .setBody(okio.Buffer().write(byteArrayOf(0xff.toByte(), 0xfb.toByte()) + ByteArray(256))) }
        val bytes = client.synthesizeSpeech(provider, "provider/tts", "voice-1", "Привіт")
        assertTrue(bytes.isNotEmpty())
        val requests = TestServer.requests.filter { it.path?.endsWith("/audio/speech") == true }
        assertEquals(1, requests.size)
        val json = JSONObject(requests.single().body.readUtf8())
        assertEquals("provider/tts", json.getString("model"))
        assertEquals("voice-1", json.getString("voice"))
        assertEquals("Привіт", json.getString("input"))
        assertEquals("mp3", json.getString("response_format"))
    }

    /**
     * A pooled connection that dropped after the body was sent is reported, never re-POSTed on a
     * fresh one (OkHttp's default retryOnConnectionFailure): each speech request may bill.
     */
    @Test fun aConnectionDroppedAfterTheRequestIsNeverSilentlyResent() = runBlocking {
        var calls = 0
        fun audio() = MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(okio.Buffer().write(byteArrayOf(0xff.toByte(), 0xfb.toByte()) + ByteArray(256)))
        TestServer.handler = {
            calls++
            if (calls == 2) MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) else audio()
        }
        client.synthesizeSpeech(provider, "provider/tts", "voice-1", "Перше") // leaves a pooled connection
        val second = runCatching { client.synthesizeSpeech(provider, "provider/tts", "voice-1", "Друге") }
        assertTrue("the failure reaches the caller", second.isFailure)
        assertEquals(2, TestServer.requests.count { it.path?.endsWith("/audio/speech") == true })
    }

    @Test fun openAiInstructionsUseDocumentedProviderOptionsOnly() = runBlocking {
        TestServer.handler = { MockResponse().setHeader("Content-Type", "audio/mpeg")
            .setBody(okio.Buffer().write(byteArrayOf(0xff.toByte(), 0xfb.toByte()) + ByteArray(256))) }
        client.synthesizeSpeech(provider, "openai/gpt-4o-mini-tts", "nova", "Привіт", "Теплий тон")
        val json = JSONObject(TestServer.requests.single { it.path?.endsWith("/audio/speech") == true }.body.readUtf8())
        assertFalse(json.has("instructions"))
        assertEquals("Теплий тон", json.getJSONObject("provider").getJSONObject("options")
            .getJSONObject("openai").getString("instructions"))
    }

    @Test fun compatibleProviderUsesOwnSpeechEndpointAndSupportedControls() = runBlocking {
        TestServer.handler = { MockResponse().setHeader("Content-Type", "audio/mpeg")
            .setBody(okio.Buffer().write(byteArrayOf(0xff.toByte(), 0xfb.toByte()) + ByteArray(256))) }
        val compatible = provider.copy(baseUrl = TestServer.namedBaseUrl())
        client.synthesizeSpeech(compatible, "vendor/voice", "stable-voice", "Привіт", "Природно", 1.1)
        val json = JSONObject(TestServer.requests.single().body.readUtf8())
        assertEquals("Природно", json.getString("instructions"))
        assertEquals(1.1, json.getDouble("speed"), 0.001)
        assertFalse(json.has("provider"))
    }

    @Test fun http200HtmlIsNotCommittedAsVoiceOrRetried() = runBlocking {
        TestServer.handler = { MockResponse().setHeader("Content-Type", "text/html")
            .setBody("<html>provider error</html>") }
        val media = CharacterVoiceMedia(context, client, dev.flak.ai.data.Preferences(context))
        assertTrue(runCatching { media.synthesize(provider, "provider/tts", "voice-1", "Привіт") }.isFailure)
        assertEquals(1, TestServer.requests.count { it.path?.endsWith("/audio/speech") == true })
    }

    @Test fun cancellationStopsSpeechCallWithoutSecondRequest() = runBlocking {
        TestServer.handler = { MockResponse().setHeader("Content-Type", "audio/mpeg")
            .setBodyDelay(5, TimeUnit.SECONDS).setBody("slow speech") }
        val job = launch { client.synthesizeSpeech(provider, "provider/tts", "voice-1", "Привіт") }
        repeat(100) {
            if (TestServer.requests.any { it.path?.endsWith("/audio/speech") == true }) return@repeat
            delay(10)
        }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(1, TestServer.requests.count { it.path?.endsWith("/audio/speech") == true })
    }

    @Test fun audioModuleOffPreventsPaidSpeechRequest() = runBlocking {
        val prefs = Preferences(context)
        prefs.set(MediaModule.AUDIO.key, "false")
        try {
            val media = CharacterVoiceMedia(context, client, prefs)
            assertTrue(runCatching { media.synthesize(provider, "provider/tts", "voice-1", "Привіт") }.isFailure)
            assertTrue(TestServer.requests.none { it.path?.endsWith("/audio/speech") == true })
        } finally {
            prefs.set(MediaModule.AUDIO.key, "true")
        }
    }
}
