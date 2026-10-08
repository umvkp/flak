package dev.flak.ai

import android.media.MediaPlayer
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.ClipPlayer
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
 * «Озвучити» plays a cache file made for one playback. Stopping it (Stop, another message, the chat
 * closing) used to keep the file: every interrupted reading left an MP3 in the cache.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipPlayerTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun clip(name: String, durationMs: Int = 1_000): File =
        File(context.cacheDir, "media/$name.mp3").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(absolutePath), ShadowMediaPlayer.MediaInfo(durationMs, 0))
        }

    @Test
    fun stoppingRemovesTheClip() {
        val file = clip("stopped")
        val player = ClipPlayer()
        assertTrue(player.play(file.absolutePath) {})
        assertTrue("the clip is kept while it plays", file.exists())
        player.stop()
        assertFalse("a stopped reading leaves no file", file.exists())
        assertFalse(player.playing)
    }

    @Test
    fun aNewClipReplacesAndRemovesThePreviousOne() {
        val first = clip("first")
        val second = clip("second")
        val player = ClipPlayer()
        player.play(first.absolutePath) {}
        player.play(second.absolutePath) {}
        assertFalse(first.exists())
        assertTrue(second.exists())
        player.stop()
    }

    @Test
    fun theEndOfPlaybackRemovesTheClipAndIsReported() {
        val file = clip("ended", durationMs = 500)
        val media = MediaPlayer()
        var done = 0
        val player = ClipPlayer { media }
        assertTrue(player.play(file.absolutePath) { done++ })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(1, done)
        assertFalse(file.exists())
        assertFalse(player.playing)
    }

    @Test
    fun aClipThatCannotStartIsRemoved() {
        val file = clip("broken")
        val player = ClipPlayer { throw java.io.IOException("no decoder") }
        assertFalse(player.play(file.absolutePath) {})
        assertFalse(file.exists())
    }
}
