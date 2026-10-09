package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatSpeech
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.ui.chat.VoicePickerContent
import dev.flak.ai.ui.theme.FlakTheme
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FlaK 3.0, decision for direction 1: «Аудіо» chooses a provider speech model and voice per chat. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ChatSpeechTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var speech: ChatSpeech
    private lateinit var provider: ProviderEntity

    @Before fun setup() {
        hilt.inject()
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            dao.saveModels(listOf(ModelEntity(providerId = provider.id, id = "example/tts", name = "Example TTS",
                raw = """{"id":"example/tts","name":"Example TTS","architecture":{"input_modalities":["text"],"output_modalities":["speech"]},"supported_voices":["alloy",{"id":"nova","label":"Nova"}]}""")))
        }
    }

    @Test fun theChatsSpeechModelAndVoiceAreResolvedAndAGoneVoiceIsNeverSwapped() = runBlocking {
        val (entry, voices) = speech.candidates.first().single { it.first.entity.id == "example/tts" }
        assertEquals("example/tts", entry.entity.id)
        assertEquals(listOf("alloy", "nova"), voices.map { it.id })

        assertNull("no model: system voice", speech.choice(ChatConfig()))
        val chosen = speech.choice(ChatConfig(speechModel = entry.ref, speechVoice = "nova"))!!
        assertEquals("nova", chosen.voice.id)
        // A voice that is gone is reported, never replaced by the model's first voice (the
        // «DE DE Klaus» swap): no Choice, and resolve says which voice is unavailable.
        assertNull(speech.choice(ChatConfig(speechModel = entry.ref, speechVoice = "gone")))
        assertEquals(ChatSpeech.Resolved.Unavailable("Example TTS", "gone"), speech.resolve(ChatConfig(speechModel = entry.ref, speechVoice = "gone")))
        assertNull("a removed model is not spoken with", speech.choice(ChatConfig(speechModel = "${provider.id}|removed/tts")))
        assertTrue(speech.resolve(ChatConfig(speechModel = "${provider.id}|removed/tts")) is ChatSpeech.Resolved.Unavailable)
    }

    /** One source per chat: without its own «Аудіо», a character chat speaks with the profile voice. */
    @Test fun aCharacterChatWithoutItsOwnVoiceUsesTheProfileVoiceAndItsOwnChoiceWins() = runBlocking {
        val ref = speech.candidates.first().single { it.first.entity.id == "example/tts" }.first.ref
        val profile = org.json.JSONObject().put("providerId", provider.id).put("modelId", "example/tts").put("voice", "nova").toString()
        val fromProfile = speech.resolve(ChatConfig(), profile) as ChatSpeech.Resolved.Ready
        assertEquals("nova", fromProfile.choice.voice.id)
        assertTrue(fromProfile.fromCharacter)
        val own = speech.resolve(ChatConfig(speechModel = ref, speechVoice = "alloy"), profile) as ChatSpeech.Resolved.Ready
        assertEquals("the chat's own choice wins", "alloy", own.choice.voice.id)
        assertFalse(own.fromCharacter)
        val stale = org.json.JSONObject(profile).put("voice", "removed").toString()
        assertTrue("a profile voice that is gone is not swapped either", speech.resolve(ChatConfig(), stale) is ChatSpeech.Resolved.Unavailable)
        assertEquals(ChatSpeech.Resolved.System, speech.resolve(ChatConfig(), null))
    }

    @Test fun theChoiceIsKeptInTheChatConfig() {
        val config = ChatConfig(speechModel = "p|example/tts", speechVoice = "nova")
        assertEquals(config, ChatConfig.parse(config.toJson()))
        assertEquals(ChatConfig(), ChatConfig.parse(ChatConfig().toJson()))
    }

    @Test fun thePickerOffersTheSystemVoiceAndEveryPublishedVoice() {
        val candidates = runBlocking { speech.candidates.first() }.filter { it.first.entity.id == "example/tts" }
        var picked: Pair<String?, String?>? = null
        compose.setContent { FlakTheme { VoicePickerContent("Аудіо", null, null, candidates, noneRow = "Системний голос" to "", onPick = { e, v -> picked = e?.ref to v?.id }, dismiss = {}) } }
        compose.onNodeWithTag("speech-system").assertIsSelected()
        compose.onNodeWithTag("voice-provider-${candidates.single().first.entity.providerId}").performClick()
        compose.onNodeWithTag("voice-all-example/tts-nova").performClick()
        assertEquals(candidates.single().first.ref to "nova", picked)
    }

    /**
     * Two levels: the providers that offer voices (voices and models counted), then only the chosen
     * provider's voices — search within it, language categories, one section per speech model,
     * a sample button per voice, back to the providers. Voices of providers never mix; only the
     * exact saved voice is marked (never the first one in its place); «Нещодавні» on the first level.
     */
    @Test fun theVoiceListOpensAProviderThenItsVoicesSearchesAndGoesBack() {
        runBlocking {
            dao.save(ProviderEntity(id = "second", name = "Second Provider", baseUrl = "https://second.example/v1"))
            dao.saveModels(listOf(
                ModelEntity(providerId = "second", id = "voice/multi", name = "Multi Voice",
                    raw = """{"id":"voice/multi","name":"Multi Voice","architecture":{"input_modalities":["text"],"output_modalities":["speech"]},"supported_voices":["de-DE-Klaus","uk-UA-Polina",{"id":"warm","label":"Warm","language":"en-GB"}]}"""),
                ModelEntity(providerId = "second", id = "voice/lite", name = "Lite Voice",
                    raw = """{"id":"voice/lite","name":"Lite Voice","architecture":{"input_modalities":["text"],"output_modalities":["speech"]},"supported_voices":["uk-UA-Ostap"]}"""),
            ))
        }
        val candidates = runBlocking { speech.candidates.first() }
        val multi = candidates.single { it.first.entity.id == "voice/multi" }.first
        val first = candidates.single { it.first.entity.id == "example/tts" }.first
        var previewed: String? = null
        var picked: String? = null
        compose.setContent { FlakTheme { VoicePickerContent("Голос персонажа", multi.ref, "uk-UA-Polina", candidates,
            recent = listOf(multi.ref + "|warm"), onPreview = { e, v -> previewed = e.entity.id + "|" + v.id }, onPick = { _, v -> picked = v?.id }, dismiss = {}) } }
        // Level 1: providers, no voices of any provider mixed in; recent voices on top.
        compose.onNodeWithTag("voice-provider-second").assertIsSelected()
        compose.onNodeWithTag("voice-provider-${first.entity.providerId}").assertIsNotSelected()
        compose.onNodeWithTag("voice-recent-voice/multi-warm").assertExists()
        compose.onAllNodesWithTag("voice-all-voice/multi-de-DE-Klaus").assertCountEquals(0)
        compose.onAllNodesWithText("4 voices", substring = true).fetchSemanticsNodes().isNotEmpty().let { assertTrue(it) }
        // Level 2: only this provider's voices, one section per model.
        compose.onNodeWithTag("voice-provider-second").performClick()
        compose.onNodeWithTag("voice-provider-title").assert(hasText("Second Provider"))
        compose.onAllNodesWithTag("voice-all-example/tts-nova").assertCountEquals(0)
        compose.onNodeWithTag("voice-list").performScrollToNode(hasTestTag("voice-all-voice/lite-uk-UA-Ostap"))
        compose.onNodeWithTag("voice-list").performScrollToNode(hasTestTag("voice-all-voice/multi-uk-UA-Polina"))
        compose.onNodeWithTag("voice-all-voice/multi-uk-UA-Polina").assertIsSelected()
        compose.onNodeWithTag("voice-all-voice/multi-de-DE-Klaus").assertIsNotSelected()
        // Categories by language.
        compose.onNodeWithTag("voice-language-de").performClick()
        compose.onNodeWithTag("voice-all-voice/multi-de-DE-Klaus").assertExists()
        compose.onAllNodesWithTag("voice-all-voice/multi-uk-UA-Polina").assertCountEquals(0)
        compose.onNodeWithTag("voice-language-all").performClick()
        // Search within the provider.
        compose.onNodeWithTag("voice-search").performTextInput("Klaus")
        compose.onAllNodesWithTag("voice-all-voice/multi-uk-UA-Polina").assertCountEquals(0)
        compose.onNodeWithTag("voice-preview-voice/multi-de-DE-Klaus").performClick()
        assertEquals("voice/multi|de-DE-Klaus", previewed)
        compose.onNodeWithTag("voice-search").performTextClearance()
        compose.onNodeWithTag("voice-search").performTextInput("nova")
        compose.onNodeWithTag("voice-nothing").assertExists()
        // Back to the providers.
        compose.onNodeWithTag("voice-back").performClick()
        compose.onNodeWithTag("voice-providers").assertExists()
        compose.onNodeWithTag("voice-provider-second").performClick()
        compose.onNodeWithTag("voice-list").performScrollToNode(hasTestTag("voice-all-voice/multi-de-DE-Klaus"))
        compose.onNodeWithTag("voice-all-voice/multi-de-DE-Klaus").performClick()
        assertEquals("de-DE-Klaus", picked)
    }

    @Test fun aVoiceKnowsItsLanguage() {
        assertEquals("de-DE", dev.flak.ai.domain.character.VoiceOption.languageOf("de-DE-Klaus"))
        assertEquals("uk-UA", dev.flak.ai.domain.character.VoiceOption.languageOf("uk_UA_polina"))
        assertEquals("en-GB", dev.flak.ai.domain.character.VoiceOption.languageOf("warm", "en_GB"))
        assertEquals("", dev.flak.ai.domain.character.VoiceOption.languageOf("alloy"))
    }

    /** «Прослухати» makes one speech request with the exact voice id and a short sample in the app's language. */
    @Test fun aSampleIsOneRequestWithTheExactVoice() = runBlocking {
        dev.flak.ai.testing.TestServer.reset()
        dev.flak.ai.testing.TestServer.handler = { r ->
            if (r.path!!.endsWith("/audio/speech")) okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(byteArrayOf(0xff.toByte(), 0xfb.toByte()) + ByteArray(2048)))
            else okhttp3.mockwebserver.MockResponse().setResponseCode(404)
        }
        val (entry, voices) = speech.candidates.first().single { it.first.entity.id == "example/tts" }
        // The JVM cannot decode the mock MP3 (no duration), so playback fails; the request is what matters here.
        speech.preview.toggle(entry, voices.single { it.id == "nova" })
        val sent = dev.flak.ai.testing.TestServer.requests.filter { it.path!!.endsWith("/audio/speech") }
        assertEquals(1, sent.size)
        val body = org.json.JSONObject(sent.single().body.readUtf8())
        assertEquals("nova", body.getString("voice"))
        assertEquals("example/tts", body.getString("model"))
        assertTrue(body.getString("input").isNotBlank())
        assertNull("nothing left playing after a failure", speech.preview.state.value)
    }
}
