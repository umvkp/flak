package dev.flak.ai

import android.media.MediaPlayer
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.MediaFocus
import dev.flak.ai.ui.chat.VideoController
import dev.flak.ai.ui.chat.VideoController.State
import dev.flak.ai.ui.chat.VideoResume
import dev.flak.ai.ui.chat.VideoResumeStore
import java.io.File
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/**
 * The chat's video player: one MediaPlayer per card that the full-screen view shares; replay and
 * loop seek the local file (no second player, nothing generated or downloaded again); ±10 s,
 * speed, hold-for-2×, sound, errors with a retry, and the state carried across rotation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoControllerTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun video(name: String, durationMs: Int = 30_000): Pair<String, ShadowMediaPlayer.MediaInfo> {
        val file = File(context.filesDir, "media/$name.mp4").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(64)) }
        val info = ShadowMediaPlayer.MediaInfo(durationMs, 0)
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath), info)
        return file.absolutePath to info
    }

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun playing(name: String, durationMs: Int = 30_000): VideoController {
        val c = VideoController(video(name, durationMs).first)
        c.play()
        assertEquals(State.PREPARING, c.state)
        idle()
        assertEquals(State.PLAYING, c.state)
        return c
    }

    @Test
    fun preparesOnPlayAndKnowsTheDuration() {
        val c = playing("v1")
        assertEquals(30_000, c.durationMs)
        c.pause()
        assertEquals(State.PAUSED, c.state)
        c.toggle()
        assertEquals(State.PLAYING, c.state)
        c.release()
        assertEquals(State.IDLE, c.state)
    }

    @Test
    fun doubleTapSkipsTenSecondsInsideTheClip() {
        val c = playing("v2", 25_000)
        c.pause()
        c.seekBy(-VideoController.SKIP_MS)
        idle(0)
        assertEquals("not before the start", 0, c.positionMs())
        c.seekBy(VideoController.SKIP_MS); idle(0)
        assertEquals(10_000, c.positionMs())
        c.seekBy(VideoController.SKIP_MS); c.seekBy(VideoController.SKIP_MS); idle(0)
        assertEquals("not past the end", 25_000, c.positionMs())
        c.release()
    }

    @Test
    fun replayAfterTheEndUsesTheSamePlayer() {
        val c = playing("v3", 1_000)
        idle(2_000)
        assertEquals(State.ENDED, c.state)
        assertEquals(1_000, c.positionMs())
        c.play()
        assertEquals(State.PLAYING, c.state)
        assertEquals("no second player: nothing is loaded again", 1, c.created)
        idle(0)
        assertTrue(c.positionMs() < 500)
        c.release()
    }

    @Test
    fun loopStartsAgainWithoutStopping() {
        val c = playing("v4", 1_000)
        c.changeLoop(true)
        val seeks = c.seeks
        idle(1_500)
        assertEquals(State.PLAYING, c.state)
        assertTrue(c.seeks > seeks)
        assertEquals(1, c.created)
        c.release()
    }

    @Test
    fun aPlaybackErrorOffersARetryFromWhereItStopped() {
        val (path, info) = video("v5", 30_000)
        info.scheduleErrorAtOffset(2_000, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        val c = VideoController(path)
        c.play(); idle()
        idle(1_500)
        c.positionMs() // the card reads the position while it plays
        idle(1_500)
        assertEquals(State.ERROR, c.state)
        c.retry()
        idle()
        assertEquals(State.PLAYING, c.state)
        assertEquals(2, c.created)
        assertTrue("continues near 1.5 s: ${c.positionMs()}", c.positionMs() in 1_400..2_100)
        c.release()
    }

    @Test
    fun aPlayerThatCannotBeMadeIsAnErrorNotACrash() {
        val c = VideoController(video("v6").first) { throw IllegalStateException("no codec") }
        c.play()
        assertEquals(State.ERROR, c.state)
    }

    @Test
    fun speedSoundAndHoldForDoubleSpeed() {
        val c = playing("v7")
        c.changeSpeed(0.5f)
        assertEquals(0.5f, c.speed)
        c.holdFast(true)
        assertEquals(VideoController.FAST, c.speed)
        assertTrue(c.holdingFast)
        c.holdFast(false)
        assertEquals("the chosen speed returns on release", 0.5f, c.speed)
        assertFalse(c.holdingFast)
        c.changeMuted(true)
        assertTrue(c.muted)
        assertEquals(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f), VideoController.SPEEDS)
        c.release()
    }

    @Test
    fun theStateCarriesOverToTheNextCardOfTheSameFile() {
        val (path, _) = video("v8")
        val first = VideoController(path)
        first.play(); idle()
        first.changeSpeed(1.5f); first.changeMuted(true); first.changeLoop(true)
        first.seekTo(12_000); idle(0)
        VideoResumeStore.put(path, first.snapshot(playing = true))
        first.release()

        val second = VideoController(path)
        second.restore(VideoResumeStore.take(path)!!)
        idle()
        assertEquals(State.PLAYING, second.state)
        assertEquals(1.5f, second.speed)
        assertTrue(second.muted)
        assertTrue(second.loop)
        assertTrue("continues near 12 s: ${second.positionMs()}", second.positionMs() in 12_000..12_300)
        assertFalse("a later card does not start by itself again", VideoResumeStore.take(path)!!.playing)
        second.release()
        assertEquals(VideoResume(0, 1f, false, false, false), VideoResume(0, 1f, false, false, false))
    }

    @Test
    fun anotherVideoOrAVoicePausesThePlayingOne() {
        val a = playing("v9a")
        val b = playing("v9b")
        assertEquals(State.PAUSED, a.state)
        assertEquals(State.PLAYING, b.state)
        val voice = Any()
        MediaFocus.claim(voice) {}
        assertEquals(State.PAUSED, b.state)
        MediaFocus.release(voice)
        a.release(); b.release()
    }
}
