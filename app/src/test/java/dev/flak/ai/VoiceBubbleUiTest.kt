package dev.flak.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.Message
import dev.flak.ai.domain.voice.VoiceFormat
import dev.flak.ai.domain.voice.VoiceRecording
import dev.flak.ai.ui.chat.UserBubble
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * VOICE-02 (the user, 2026-10-24, Pixel 10, 8.0.8: «візуал повідомлення жахливий», «зроби як в телеграм чи вотсап»). The user's
 * voice message drew its player outside the bubble, on the chat's background, in the default black text colour: only the round
 * button was seen, the bars and the time were not, and its words were a second bubble below. It is one bubble now, as in Telegram
 * and WhatsApp: the button, the bars and the time in the bubble's own colours, its words as recognised under them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "uk-w411dp-h923dp-night")
class VoiceBubbleUiTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun voiceMessage(words: String): Message {
        val pcm = File(app.cacheDir, "v.pcm").apply { writeBytes(ByteArray(VoiceFormat.BYTES_PER_SECOND * 3) { i -> ((i % 64) - 32).toByte() }) }
        val wav = File(app.filesDir, "media/voice-test.wav")
        VoiceFormat.writeWav(pcm, wav)
        return Message(conversationId = "c", role = "user", text = words, audio = VoiceRecording(wav, pcm, 3_000).audioJson())
    }

    @Test fun aVoiceMessageIsOneBubbleWithItsPlayerAndItsWords() {
        val message = voiceMessage("О зараз перевіряю голосове повідомлення")
        compose.setContent {
            FlakTheme {
                Box(Modifier.width(411.dp).background(MaterialTheme.colorScheme.background).padding(16.dp)) {
                    UserBubble(message, {}, {}, {}, {})
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voice-time", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val bubble = compose.onNodeWithTag("user-bubble")
        // The player and the words are inside the one bubble — none of them outside it.
        compose.onNode(hasTestTag("user-voice") and hasAnyAncestor(hasTestTag("user-bubble")), useUnmergedTree = true).assertExists()
        compose.onNode(hasTestTag("voice-play") and hasAnyAncestor(hasTestTag("user-bubble")), useUnmergedTree = true).assertExists()
        compose.onNode(hasTestTag("voice-waveform") and hasAnyAncestor(hasTestTag("user-bubble")), useUnmergedTree = true).assertExists()
        compose.onNode(hasTestTag("voice-time") and hasAnyAncestor(hasTestTag("user-bubble")), useUnmergedTree = true).assertTextEquals("0:03")
        compose.onNode(hasTestTag("user-voice-text") and hasAnyAncestor(hasTestTag("user-bubble")), useUnmergedTree = true).assertTextEquals("О зараз перевіряю голосове повідомлення")
        compose.onAllNodesWithTag("user-bubble").assertCountEquals(1)
        // Its own message: no card menu (the bubble's long press has the message's menu) and no speed until it plays.
        compose.onAllNodesWithTag("voice-menu", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag("voice-speed", useUnmergedTree = true).assertCountEquals(0)
        val width = bubble.fetchSemanticsNode().size.width / app.resources.displayMetrics.density
        assertTrue("a voice bubble's width, not a button's: $width dp", width >= 240f)
        // The bars are the recording's own loudness, read from its WAV with no codec.
        val bars = dev.flak.ai.ui.chat.VoiceWaveform.pcmWav(File(app.filesDir, "media/voice-test.wav").path)
        assertTrue("bars from the WAV itself", bars != null && bars.size == dev.flak.ai.ui.chat.VoiceWaveform.BARS)
        compose.onRoot().captureRoboImage("build/screens/voice_bubble.png")
    }
}
