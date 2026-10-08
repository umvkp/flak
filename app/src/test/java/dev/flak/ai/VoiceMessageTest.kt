package dev.flak.ai

import android.media.MediaPlayer
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import java.time.Duration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/**
 * Voice replies: one Telegram-style card (round Play/Pause, waveform with progress and seeking,
 * time, 1×/1.5×/2×, a compact menu), the transcript only on request, and honest states.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class VoiceMessageTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @After fun tearDown() = stopVoicePlayback()

    private fun clip(name: String, durationMs: Int = 10_000, mp3: Boolean = true): File =
        File(app.filesDir, "media/$name.mp3").apply {
            parentFile!!.mkdirs()
            // ID3 header + padding: what VoicePayload accepts as MP3.
            writeBytes(if (mp3) "ID3".toByteArray() + ByteArray(200) else ByteArray(200) { 'x'.code.toByte() })
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(absolutePath), ShadowMediaPlayer.MediaInfo(durationMs, 0))
        }

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    // ---- player ----

    @Test
    fun playPauseResumeAndTheEndReturnsToTheStart() {
        val file = clip("p1", 1_000)
        val player = VoicePlayer()
        player.toggle("a", file.absolutePath)
        assertEquals(VoicePlayer.State.LOADING, player.state)
        idle()
        assertEquals(VoicePlayer.State.PLAYING, player.state)
        player.toggle("a", file.absolutePath)
        assertEquals(VoicePlayer.State.PAUSED, player.state)
        player.toggle("a", file.absolutePath)
        assertEquals(VoicePlayer.State.PLAYING, player.state)
        idle(2_000)
        assertEquals("the end returns the card to its start", VoicePlayer.State.IDLE, player.state)
        assertNull(player.owner)
        assertEquals(0, player.positionMs("a"))
    }

    @Test
    fun anotherMessageReplacesThePlayingOne() {
        val first = clip("p2a")
        val second = clip("p2b")
        val player = VoicePlayer()
        player.play("a", first.absolutePath); idle()
        player.play("b", second.absolutePath); idle()
        assertEquals("b", player.owner)
        assertEquals(0, player.positionMs("a"))
        assertEquals(VoicePlayer.State.PLAYING, player.state)
        player.stop()
    }

    @Test
    fun seekingStartsANotPlayingMessageThereAndMovesAPausedOne() {
        val file = clip("p3", 10_000)
        val player = VoicePlayer()
        player.seek("a", file.absolutePath, 0.5f, 10_000)
        idle()
        assertEquals(VoicePlayer.State.PLAYING, player.state)
        assertTrue("starts near the middle: ${player.positionMs("a")}", player.positionMs("a") in 5_000..5_200)
        player.pause()
        val seeks = player.seeks
        player.seek("a", file.absolutePath, 0.2f, 10_000)
        idle(0)
        assertEquals(VoicePlayer.State.PAUSED, player.state)
        assertTrue(player.seeks > seeks)
        assertEquals(2_000, player.positionMs("a"))
        player.stop()
    }

    @Test
    fun speedCyclesAndIsKeptForTheNextMessage() {
        val player = VoicePlayer()
        assertEquals(1f, player.speed)
        player.cycleSpeed(); assertEquals(1.5f, player.speed)
        player.cycleSpeed(); assertEquals(2f, player.speed)
        val file = clip("p4")
        player.play("a", file.absolutePath); idle()
        assertEquals(2f, player.speed)
        player.cycleSpeed(); assertEquals(1f, player.speed)
        assertEquals(listOf("1×", "1.5×", "2×"), VoicePlayer.SPEEDS.map(::speedLabel))
        player.stop()
    }

    @Test
    fun aFailureStaysOnTheCardAndPlayTriesAgain() {
        val file = clip("p5")
        val player = VoicePlayer { throw java.io.IOException("no decoder") }
        player.toggle("a", file.absolutePath)
        assertEquals(VoicePlayer.State.ERROR, player.state)
        assertEquals("a", player.owner)
        val retry = VoicePlayer()
        retry.toggle("a", file.absolutePath); idle()
        assertEquals(VoicePlayer.State.PLAYING, retry.state)
        retry.stop()
    }

    @Test
    fun anotherMediumTakingFocusPausesTheVoice() {
        val file = clip("p6")
        val player = VoicePlayer()
        player.play("a", file.absolutePath); idle()
        val video = Any()
        MediaFocus.claim(video) {}
        assertEquals(VoicePlayer.State.PAUSED, player.state)
        MediaFocus.release(video)
        player.stop()
    }

    // ---- waveform ----

    @Test
    fun theWaveformFollowsTheRealLoudness() {
        val buckets = WaveformBuckets(4, 4_000_000)
        // 0–1 s silence, 1–2 s quiet, 2–3 s loud, 3–4 s no samples at all.
        for (i in 0 until 1000) buckets.add(i * 1_000L, 0f)
        for (i in 0 until 1000) buckets.add(1_000_000L + i * 1_000L, if (i % 2 == 0) 0.1f else -0.1f)
        for (i in 0 until 1000) buckets.add(2_000_000L + i * 1_000L, if (i % 2 == 0) 0.8f else -0.8f)
        val bars = buckets.bars()!!
        assertEquals(WaveformBuckets.MIN_BAR, bars[0], 0f)
        assertEquals(0.125f, bars[1], 0.001f)
        assertEquals(1f, bars[2], 0f)
        assertEquals("a slice without samples takes its neighbour's", bars[2], bars[3], 0f)
        assertNull("nothing decoded: no fake waveform", WaveformBuckets(4, 1_000).bars())
    }

    @Test
    fun aClipIsReadOnlyWhenReadyWithAPathAndADuration() {
        assertEquals(VoiceClip("/x.mp3", 1200), VoiceClip.of("""{"status":"ready","path":"/x.mp3","durationMs":1200}"""))
        assertNull(VoiceClip.of("{}"))
        assertNull(VoiceClip.of("""{"status":"ready","path":"/x.mp3","durationMs":0}"""))
        assertNull(VoiceClip.of("""{"status":"pending","path":"/x.mp3","durationMs":10}"""))
    }

    // ---- card ----

    private fun reply(audio: String, text: String = "Привіт, це голосове.") =
        Message(conversationId = "c", role = "assistant", text = text, audio = audio, status = "Completed")

    private fun show(message: Message, jobs: Map<String, String> = emptyMap()) {
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalVoiceJobs provides jobs) {
                    Box(Modifier.width(411.dp)) {
                        AssistantMessage(ChatItem.Assistant(message, emptyList(), true), false, {}, {}, {}, {}, {})
                    }
                }
            }
        }
    }

    /** The file check runs off the main thread; Play is enabled once it passed. */
    private fun ready() = compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("voice-play").assertIsEnabled() }.isSuccess }

    private fun audio(file: File, durationMs: Long = 12_000) =
        JSONObject().put("status", "ready").put("path", file.absolutePath).put("durationMs", durationMs).put("mime", "audio/mpeg").toString()

    @Test
    fun theCardShowsThePlayerAndTheTranscriptOnlyOnRequest() {
        val file = clip("c1", 12_000)
        show(reply(audio(file)))
        ready()
        compose.onNodeWithTag("voice-play").assertContentDescriptionEquals(app.getString(R.string.chat_play_voice))
        compose.onNodeWithTag("voice-waveform").assertExists()
        compose.onNodeWithTag("voice-time").assertTextEquals("0:12")
        compose.onNodeWithTag("voice-speed").assertContentDescriptionContains("1×", substring = true)
        // The reply text (rendered by a TextView, not a Compose Text) is only inside the collapsed transcript.
        compose.onAllNodesWithTag("voice-transcript").assertCountEquals(0)

        compose.onNodeWithTag("voice-transcript-toggle").performClick()
        compose.onNodeWithTag("voice-transcript").assertExists()
        compose.onNodeWithText(app.getString(R.string.chat_voice_transcript_hide)).assertExists()

        compose.onNodeWithTag("voice-speed").performClick()
        compose.onNodeWithTag("voice-speed").assertContentDescriptionContains("1.5×", substring = true)
        VoicePlayback.cycleSpeed(); VoicePlayback.cycleSpeed()
    }

    @Test
    fun playingShowsPauseAndTheElapsedTime() {
        val file = clip("c2", 12_000)
        val message = reply(audio(file))
        show(message)
        ready()
        compose.onNodeWithTag("voice-play").performClick()
        idle(); compose.waitForIdle()
        compose.onNodeWithTag("voice-play").assertContentDescriptionEquals(app.getString(R.string.chat_pause))
        compose.onNodeWithTag("voice-time").assertTextContains("/ 0:12", substring = true)
        assertEquals(message.id, VoicePlayback.owner)
        compose.onNodeWithTag("voice-play").performClick()
        compose.waitForIdle()
        assertEquals(VoicePlayer.State.PAUSED, VoicePlayback.state)
        compose.onNodeWithTag("voice-play").assertContentDescriptionEquals(app.getString(R.string.chat_play_voice))
    }

    @Test
    fun aMissingFileShowsTheTextAndSaysTheVoiceIsUnavailable() {
        val file = clip("c3", mp3 = false)
        show(reply(audio(file)))
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voice-unavailable").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("voice-card").assertCountEquals(0)
        compose.onNodeWithTag("voice-transcript").assertExists()
        compose.onAllNodesWithTag("voice-transcript-toggle").assertCountEquals(0)
    }

    @Test
    fun aVoiceBeingMadeAndAFailedOneAreShownUnderTheText() {
        val making = reply("{}")
        show(making, mapOf(making.id to "GENERATING"))
        compose.onNodeWithTag("voice-generating").assertExists()
        // The text stays as an ordinary reply: no transcript toggle, no collapsed transcript.
        compose.onNodeWithTag("assistant-bubble").assertExists()
        compose.onAllNodesWithTag("voice-transcript-toggle").assertCountEquals(0)
        compose.onAllNodesWithTag("voice-card").assertCountEquals(0)
    }

    @Test
    fun aFailedVoiceSaysSo() {
        val failed = reply("{}")
        show(failed, mapOf(failed.id to "FAILED"))
        compose.onNodeWithTag("voice-failed").assertExists()
        compose.onNodeWithTag("assistant-bubble").assertExists()
        compose.onAllNodesWithTag("voice-transcript-toggle").assertCountEquals(0)
        compose.onAllNodesWithTag("voice-card").assertCountEquals(0)
    }
}
