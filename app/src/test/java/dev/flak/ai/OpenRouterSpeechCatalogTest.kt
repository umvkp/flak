package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.CharacterVoiceSupport
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenRouterSpeechCatalogTest {
    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test fun separateSpeechCatalogKeepsPublishedVoicesAndExcludesAudioOnlyFromChat() = runBlocking {
        TestServer.handler = { request ->
            val body = when {
                request.path?.endsWith("/key") == true -> "{}"
                request.path?.contains("output_modalities=speech") == true ->
                    """{"data":[{"id":"example/tts","name":"Example TTS","architecture":{"input_modalities":["text"],"output_modalities":["speech"]},"supported_voices":[{"id":"voice-1","label":"Natural voice"}]}]}"""
                else -> """{"data":[]}"""
            }
            MockResponse().setBody(body)
        }
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val provider = ProviderEntity(id = "p", name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        val catalog = ProviderClient(FakeCredentials(context), TestServer.client()).models(provider)
        val speech = catalog.single { it.id == "example/tts" }
        val info = ModelInfo.parse(speech.raw)
        assertEquals(ModelApi.SPEECH, info.api)
        assertFalse(info.capabilities.text)
        assertEquals(listOf("voice-1"), CharacterVoiceSupport.voices(provider, info).map { it.id })
        assertTrue(TestServer.requests.any { it.path?.contains("output_modalities=speech") == true })
    }
}
