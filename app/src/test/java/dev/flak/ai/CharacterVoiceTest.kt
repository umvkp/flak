package dev.flak.ai

import dev.flak.ai.data.Character
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.CharacterVoicePolicy
import dev.flak.ai.domain.character.CharacterVoiceSupport
import dev.flak.ai.domain.character.VoiceIntent
import dev.flak.ai.domain.character.VoicePayload
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CharacterVoiceTest {
    private val provider = ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1")
    private val speech = ModelInfo.parse("""{"id":"example/tts","architecture":{"input_modalities":["text"],"output_modalities":["speech"]},"supported_voices":["Zephyr",{"id":"Puck","label":"Puck voice"}]}""")

    @Test fun supportedVoicesComeOnlyFromPublishedSpeechMetadata() {
        assertEquals(listOf("Zephyr", "Puck"), CharacterVoiceSupport.voices(provider, speech).map { it.id })
        assertEquals("Puck voice", CharacterVoiceSupport.voices(provider, speech)[1].label)
        assertEquals("Flux Alexis EN", CharacterVoiceSupport.label("flux-alexis-en"))
        assertTrue(CharacterVoiceSupport.voices(provider.copy(baseUrl = "https://example.org/v1"), speech).isEmpty())
        assertTrue(CharacterVoiceSupport.voices(provider, ModelInfo.parse("""{"id":"example/stt","architecture":{"input_modalities":["audio"],"output_modalities":["text"]},"supported_voices":["A"]}""")).isEmpty())
        assertTrue(CharacterVoiceSupport.voices(provider, ModelInfo.parse("""{"id":"example/unknown","architecture":{"output_modalities":["speech"]}}""")).isEmpty())
    }

    @Test fun unavailableSavedVoiceIsNeverSilentlySubstituted() {
        val configured = Character(name = "Юля", voiceConfig = JSONObject().put("providerId", "or")
            .put("modelId", "example/tts").put("voice", "RemovedVoice").toString(), voiceEnabled = true)
        assertNull(CharacterVoiceSupport.configured(configured, provider, speech))
        assertEquals("Puck", CharacterVoiceSupport.configured(configured.copy(voiceConfig =
            JSONObject(configured.voiceConfig).put("voice", "Puck").toString()), provider, speech)?.id)
    }

    @Test fun manualAndAutonomousVoiceAreSeparatelyGated() {
        val c = Character(name = "Юля", voiceEnabled = true)
        assertFalse(CharacterVoicePolicy.mayRender(false, c, "Відповідь", false))
        assertFalse(CharacterVoicePolicy.mayRender(true, c, "", false))
        assertFalse(CharacterVoicePolicy.mayRender(true, c, "Відповідь", true))
        assertEquals(VoiceIntent.NONE, CharacterVoicePolicy.intent(c, "Привіт"))
        assertEquals(VoiceIntent.EXPLICIT, CharacterVoicePolicy.intent(c, "Надішли мені голосове"))
        assertEquals(VoiceIntent.AUTONOMOUS, CharacterVoicePolicy.intent(c.copy(autonomousVoice = true), "Привіт"))
    }

    @Test fun htmlJsonAndTinyHttp200BodiesAreNotAudio() {
        assertFalse(VoicePayload.mp3("<html>error</html>".toByteArray().copyOf(256)))
        assertFalse(VoicePayload.mp3("{\"error\":\"blocked\"}".toByteArray().copyOf(256)))
        assertFalse(VoicePayload.mp3(byteArrayOf(0xff.toByte(), 0xfb.toByte())))
    }
}
