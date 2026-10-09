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
        val bytes = client.synthesizeSpeech(provider, "provider/tts", "voice-1", "Привіт").bytes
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
     * Pixel 10: Gemini TTS through OpenRouter answered with raw PCM and FlaK, accepting only MP3,
     * showed «Не вдалося створити голосове». PCM becomes a playable WAV; the request and the
     * returned type are in the Network Inspector; anything that is not audio is still refused.
     */
    @Test fun rawPcmSpeechBecomesAPlayableWavAndTheRequestIsInspected() = runBlocking {
        val pcm = ByteArray(4800) { (it % 50).toByte() }
        TestServer.handler = { MockResponse().setHeader("Content-Type", "audio/pcm").setBody(okio.Buffer().write(pcm)) }
        val speech = client.synthesizeSpeech(provider, "google/gemini-3.8-flash-lite-tts", "Kore", "Привіт")
        assertEquals("audio/pcm", speech.contentType)
        val wav = dev.flak.ai.domain.character.VoicePayload.normalize(speech.bytes, speech.contentType)!!
        assertTrue(dev.flak.ai.domain.character.VoicePayload.wav(wav))
        assertEquals("audio/wav", dev.flak.ai.domain.character.VoicePayload.mime(wav))
        val header = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, header.getShort(22).toInt())        // mono
        assertEquals(24_000, header.getInt(24))             // Gemini rate
        assertEquals(pcm.size, header.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
        val rate = dev.flak.ai.domain.character.VoicePayload.wavFromPcm(pcm, "audio/L16; rate=16000; channels=2")
        assertEquals(16_000, java.nio.ByteBuffer.wrap(rate).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24))
        // MP3 passes through; JSON or HTML with a 200 is never audio.
        val mp3 = byteArrayOf(0xff.toByte(), 0xfb.toByte()) + ByteArray(256)
        assertSame(mp3, dev.flak.ai.domain.character.VoicePayload.normalize(mp3, "audio/mpeg"))
        assertNull(dev.flak.ai.domain.character.VoicePayload.normalize(("{\"error\":\"x\"}" + " ".repeat(200)).toByteArray(), "application/json"))
        val seen = client.inspections.value.first()
        assertTrue(seen.endpoint.endsWith("/audio/speech"))
        assertTrue(seen.response, seen.response.contains("audio/pcm"))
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
