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
        assertEquals(2, CharacterVoiceSupport.voices(provider.copy(baseUrl = "https://example.org/v1"), speech).size)
        assertTrue(CharacterVoiceSupport.voices(provider.copy(protocol = "ANTHROPIC"), speech).isEmpty())
        assertTrue(CharacterVoiceSupport.voices(provider, ModelInfo.parse("""{"id":"example/stt","architecture":{"input_modalities":["audio"],"output_modalities":["text"]},"supported_voices":["A"]}""")).isEmpty())
        assertTrue(CharacterVoiceSupport.voices(provider, ModelInfo.parse("""{"id":"example/unknown","architecture":{"output_modalities":["speech"]}}""")).isEmpty())
    }

    @Test fun profileAndControlsAreSentOnlyWhenModelPublishesSupport() {
        val config = JSONObject().put("instructions", "Чітко вимовляй імена")
            .put("profile", "Тепла, природна подача").put("speed", "1.25")
        assertNull(CharacterVoiceSupport.instructions(config, speech))
        assertNull(CharacterVoiceSupport.speed(config, speech))
        val supported = ModelInfo.parse("""{"id":"example/tts","architecture":{"output_modalities":["speech"]},"supported_parameters":["instructions","speed"]}""")
        assertEquals("Чітко вимовляй імена\nТепла, природна подача", CharacterVoiceSupport.instructions(config, supported))
        assertEquals(1.25, CharacterVoiceSupport.speed(config, supported)!!, 0.001)
        config.put("speed", "5.0")
        assertNull(CharacterVoiceSupport.speed(config, supported))
    }

    @Test fun unavailableSavedVoiceIsNeverSilentlySubstituted() {
        val configured = Character(name = "Character 2", voiceConfig = JSONObject().put("providerId", "or")
            .put("modelId", "example/tts").put("voice", "RemovedVoice").toString(), voiceEnabled = true)
        assertNull(CharacterVoiceSupport.configured(configured, provider, speech))
        assertEquals("Puck", CharacterVoiceSupport.configured(configured.copy(voiceConfig =
            JSONObject(configured.voiceConfig).put("voice", "Puck").toString()), provider, speech)?.id)
    }

    @Test fun manualAndAutonomousVoiceAreSeparatelyGated() {
        val c = Character(name = "Character 2", voiceEnabled = true)
        assertFalse(CharacterVoicePolicy.mayRender(false, c, "Відповідь", false))
        // A request in words passes the global switch while her own is on…
        assertTrue(CharacterVoicePolicy.mayRender(false, c, "Відповідь", false, explicit = true))
        // …and never her own (VOICE-03, the user 2026-10-31: «Так, як у відео»; before, a request passed it too).
        assertFalse(CharacterVoicePolicy.mayRender(true, c.copy(voiceEnabled = false), "Відповідь", false, explicit = true))
        assertFalse(CharacterVoicePolicy.mayRender(true, c, "", false))
        assertFalse(CharacterVoicePolicy.mayRender(true, c, "Відповідь", true))
        assertEquals(VoiceIntent.NONE, CharacterVoicePolicy.intent(c, "Привіт"))
        assertEquals(VoiceIntent.EXPLICIT, CharacterVoicePolicy.intent(c, "Надішли мені голосове"))
        assertEquals(VoiceIntent.AUTONOMOUS, CharacterVoicePolicy.intent(c.copy(autonomousVoice = true), "Привіт"))
    }

    /**
     * «Пряме прохання про голосове» by intent in every interface language (Pixel 10, 3.0.0-rc.1:
     * «Send me a voice message…» was answered «I can't send voice messages» with no voice card).
     */
    @Test fun aRequestForAVoiceMessageIsRecognisedByIntentInUkrainianRussianEnglishAndMixed() {
        val c = Character(name = "Character 2")
        listOf(
            // uk
            "Надішли мені голосове", "скинь голосове повідомлення", "Скажи це голосом", "Запиши мені аудіо", "Можеш відповісти голосовим?",
            "Голосове?", "Голосовим, будь ласка", "Хочу почути твій голос", "Скинеш голосове?", "прочитай вголос",
            // PSY-12 (audit 9.5.0): the polite «могла б» with an infinitive
            "Чи могла б ти записати мені голосове?", "Ты могла бы записать мне голосовое?",
            // ru
            "Скинь мне голосовое", "отправь голосовое сообщение", "Пришли голосовуху", "ответь голосом", "Можешь записать голосовое?",
            "Хочу услышать твой голос", "прочитай вслух, пожалуйста",
            // en
            "Send me a voice message with one short sentence.", "record a voice note for me", "send a voice memo", "Say it in your voice",
            "reply with a voice message", "Read this out loud", "Can you send a voice note?", "voice message pls", "I want to hear your voice",
            "Could you answer as a voice message?",
            // mixed and in a longer turn
            "Send мені голосове", "скинь voice message", "Привіт! Як ти? Надішли голосове, сумую.",
            "хочу тебе почути", "Хочу твій голос почути", "озвуч це", "Озвуч, будь ласка", "хочу тебя услышать",
            "I listened to your voice message yesterday, send me another one",
        ).forEach { assertEquals(it, VoiceIntent.EXPLICIT, CharacterVoicePolicy.intent(c, it)) }
        listOf(
            "Привіт", "у тебе гарний голос", "your voice is lovely", "голосовое было вчера", "I listened to your voice message",
            "a voice in my head", "Не надсилай голосове", "не треба голосових, просто текстом", "Don't send me a voice message",
            "no voice messages please", "Ти отримала моє голосове?", "Did you get my voice note?", "What did you say in the voice message?",
            "Я слухав твоє голосове вчора", "Ты получила моё голосовое?", "Напиши текстом", "voice", "Розкажи про свій голос",
        ).forEach { assertEquals(it, VoiceIntent.NONE, CharacterVoicePolicy.intent(c, it)) }
        // Autonomous voice is unchanged: a plain turn is AUTONOMOUS only when the character may decide itself.
        assertEquals(VoiceIntent.AUTONOMOUS, CharacterVoicePolicy.intent(c.copy(autonomousVoice = true), "Привіт"))
        assertEquals(VoiceIntent.NONE, CharacterVoicePolicy.intent(c, "Привіт"))
    }

    @Test fun htmlJsonAndTinyHttp200BodiesAreNotAudio() {
        assertFalse(VoicePayload.mp3("<html>error</html>".toByteArray().copyOf(256)))
        assertFalse(VoicePayload.mp3("{\"error\":\"blocked\"}".toByteArray().copyOf(256)))
        assertFalse(VoicePayload.mp3(byteArrayOf(0xff.toByte(), 0xfb.toByte())))
    }
}
