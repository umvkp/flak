package dev.flak.ai

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsSelected
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatSpeech
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.ui.chat.SpeechPickerContent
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

    @Test fun theChatsSpeechModelAndVoiceAreResolvedAndAGoneModelFallsBackToTheSystemVoice() = runBlocking {
        val (entry, voices) = speech.candidates.first().single { it.first.entity.id == "example/tts" }
        assertEquals("example/tts", entry.entity.id)
        assertEquals(listOf("alloy", "nova"), voices.map { it.id })

        assertNull("no model: system voice", speech.choice(ChatConfig()))
        val chosen = speech.choice(ChatConfig(speechModel = entry.ref, speechVoice = "nova"))!!
        assertEquals("nova", chosen.voice.id)
        assertEquals("alloy", speech.choice(ChatConfig(speechModel = entry.ref, speechVoice = "gone"))!!.voice.id)
        assertNull("a removed model is the system voice", speech.choice(ChatConfig(speechModel = "${provider.id}|removed/tts")))
    }

    @Test fun theChoiceIsKeptInTheChatConfig() {
        val config = ChatConfig(speechModel = "p|example/tts", speechVoice = "nova")
        assertEquals(config, ChatConfig.parse(config.toJson()))
        assertEquals(ChatConfig(), ChatConfig.parse(ChatConfig().toJson()))
    }

    @Test fun thePickerOffersTheSystemVoiceAndEveryPublishedVoice() {
        val candidates = runBlocking { speech.candidates.first() }.filter { it.first.entity.id == "example/tts" }
        var picked: Pair<String?, String?>? = null
        compose.setContent { FlakTheme { SpeechPickerContent(null, null, candidates, onPick = { e, v -> picked = e?.ref to v }, dismiss = {}) } }
        compose.onNodeWithTag("speech-system").assertIsSelected()
        compose.onNodeWithTag("speech-example/tts-nova").performClick()
        assertEquals(candidates.single().first.ref to "nova", picked)
    }
}
