package dev.flak.ai

import android.media.MediaMetadataRetriever
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.GeneratedVideo
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/** The video card: controls that hide, a Download that never hides, ±10 s, menu, full screen on the same player. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class GeneratedVideoUiTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun show(name: String, durationMs: Int = 30_000): File {
        val file = File(app.filesDir, "media/$name.mp4").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(2048) { it.toByte() }) }
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath), ShadowMediaPlayer.MediaInfo(durationMs, 0))
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) { GeneratedVideo("video/mp4|${file.absolutePath}") } } }
        return file
    }

    private fun idle(ms: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    private fun startPlaying() {
        compose.onNodeWithTag("video-play").performClick()
        idle()
        compose.onNodeWithTag("video-play").assertContentDescriptionEquals(app.getString(R.string.video_pause))
    }

    @Test
    fun controlsHideWhilePlayingButDownloadStays() {
        show("ui1")
        compose.onNodeWithTag("video-download").assertIsDisplayed()
        compose.onNodeWithTag("video-controls").assertExists()
        startPlaying()
        compose.mainClock.advanceTimeBy(3_500)
        compose.waitForIdle()
        compose.onAllNodesWithTag("video-controls").assertCountEquals(0)
        compose.onNodeWithTag("video-download").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("video-surface").performClick()
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("video-controls").assertExists()
    }

    @Test
    fun doubleTapOnTheRightSkipsTenSeconds() {
        show("ui2")
        startPlaying()
        compose.onNodeWithTag("video-surface").performTouchInput { doubleClick(centerRight - androidx.compose.ui.geometry.Offset(20f, 0f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("video-skip").assertTextEquals(app.getString(R.string.video_skip_forward))
        compose.onNodeWithTag("video-time").assertTextContains("0:10 / 0:30", substring = true)
    }

    @Test
    fun theMenuHasShareDownloadReplayAndSpeed() {
        show("ui3")
        startPlaying()
        compose.onNodeWithTag("video-menu").performClick()
        listOf("video-menu-share", "video-menu-download", "video-menu-replay", "video-menu-speed", "video-menu-loop")
            .forEach { compose.onNodeWithTag(it).assertExists() }
        compose.onNodeWithTag("video-menu-speed").performClick()
        compose.onNodeWithTag("video-speed-1.5×").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1.5×").assertExists()
    }

    /** UI-31 (the user, 2026-10-24: «виконай всі задачі»): the video's menu has FlaK's compact rows, every action kept. */
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aCompactMenuKeepsEveryVideoAction() {
        show("ui3c")
        startPlaying()
        compose.onNodeWithTag("video-menu").performClick()
        val density = app.resources.displayMetrics.density
        for (tag in listOf("video-menu-share", "video-menu-download", "video-menu-replay", "video-menu-speed", "video-menu-loop")) {
            val height = compose.onNodeWithTag(tag).fetchSemanticsNode().size.height / density
            assertEquals("$tag: FlaK's compact row, not Material's 48 dp", 34f, height, 1f)
        }
    }

    @Test
    fun fullScreenUsesTheSamePlayerAndKeepsThePosition() {
        show("ui4")
        startPlaying()
        compose.onNodeWithTag("video-surface").performTouchInput { doubleClick(centerRight - androidx.compose.ui.geometry.Offset(20f, 0f)) }
        idle(0)
        compose.onNodeWithTag("video-fullscreen-toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("video-fullscreen").assertExists()
        compose.onAllNodesWithTag("video-download").assertCountEquals(2)
        compose.onNode(hasTestTag("video-time") and hasAnyAncestor(hasTestTag("video-fullscreen"))).assertTextContains("0:10", substring = true)
        compose.onNode(hasTestTag("video-play") and hasAnyAncestor(hasTestTag("video-fullscreen"))).assertContentDescriptionEquals(app.getString(R.string.video_pause))
        compose.onNode(hasTestTag("video-fullscreen-toggle") and hasAnyAncestor(hasTestTag("video-fullscreen"))).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("video-fullscreen").assertCountEquals(0)
        compose.onNodeWithTag("video-play").assertContentDescriptionEquals(app.getString(R.string.video_pause))
    }

    @Test
    fun downloadSavesTheOriginalOnce() {
        val file = show("ui5")
        val resolver = shadowOf(app.contentResolver)
        compose.onNodeWithTag("video-download").performClick()
        compose.waitUntil(5_000) { resolver.updateStatements.isNotEmpty() && dev.flak.ai.ui.components.MediaSaver.progress.isEmpty() }
        compose.waitForIdle()
        val saved = resolver.updateStatements.single().uri
        assertTrue(saved.toString().startsWith(MediaStore.Video.Media.EXTERNAL_CONTENT_URI.toString()))
        assertArrayEquals("the original file, byte for byte", file.readBytes(), app.contentResolver.openInputStream(saved)!!.use { it.readBytes() })
        assertEquals(1, resolver.insertStatements.size)
        compose.onNodeWithTag("video-download").assertIsEnabled()
    }

    /** UI-46: a portrait clip that comes into view again has its own height from its first frame, never 16:9 first. */
    @Test
    fun aCardShownAgainHasTheClipsHeightFromItsFirstFrame() {
        val file = File(app.filesDir, "media/ui6.mp4").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(2048) { it.toByte() }) }
        val source = DataSource.toDataSource(file.absolutePath)
        ShadowMediaPlayer.addMediaInfo(source, ShadowMediaPlayer.MediaInfo(8_000, 0))
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, "720")
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, "1280")
        var shown by mutableStateOf(true)
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) { if (shown) GeneratedVideo("video/mp4|${file.absolutePath}") } } }
        // The first time the file is read: the card ends at the clip's own height (its 440 dp cap, a 9:16 clip).
        compose.waitUntil(5_000) { compose.onNodeWithTag("video-surface").fetchSemanticsNode().size.height > compose.onNodeWithTag("video-surface").fetchSemanticsNode().size.width }
        val portrait = compose.onNodeWithTag("video-surface").fetchSemanticsNode().size
        shown = false
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        shown = true
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        var frames = 0
        while (compose.onAllNodesWithTag("video-surface").fetchSemanticsNodes().isEmpty() && frames++ < 10) compose.mainClock.advanceTimeByFrame()
        assertEquals("its first frame back is the clip's height", portrait, compose.onNodeWithTag("video-surface").fetchSemanticsNode().size)
    }

    @Test
    fun aMissingFileSaysTheVideoIsUnavailable() {
        compose.setContent { FlakTheme { GeneratedVideo("video/mp4|/missing/none.mp4") } }
        compose.onNodeWithTag("video-unavailable").assertExists()
        compose.onAllNodesWithTag("video-play").assertCountEquals(0)
    }
}
