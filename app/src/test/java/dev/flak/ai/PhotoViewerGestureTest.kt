package dev.flak.ai

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.SuccessResult
import dev.flak.ai.ui.images.ViewerTransform
import dev.flak.ai.ui.images.ViewerTransformState
import dev.flak.ai.ui.images.ZoomableImage
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhotoViewerGestureTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var files: List<File>

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        files = listOf(
            File(ctx.cacheDir, "viewer-test-1.png").apply { writeBytes(byteArrayOf(1, 2, 3)) },
            File(ctx.cacheDir, "viewer-test-2.png").apply { writeBytes(byteArrayOf(4, 5, 6)) },
        )
        Coil.setImageLoader(
            ImageLoader.Builder(ctx)
                .components {
                    add(Interceptor { chain ->
                        SuccessResult(
                            drawable = ColorDrawable(Color.DKGRAY),
                            request = chain.request,
                            dataSource = DataSource.MEMORY,
                        )
                    })
                }.build()
        )
    }

    @After
    fun tearDown() {
        Coil.reset()
        files.forEach { it.delete() }
    }

    @Test
    fun pinchZoomClampsScaleAndPanWithinFittedContentBounds() {
        // Vertical 1000x2000 image in a 1080x2400 viewport fits as 1080x2160.
        val zoomed = ViewerTransform.applyGesture(
            current = ViewerTransformState(),
            zoomChange = 2.0f,
            pan = Offset(5000f, -5000f),
            containerW = 1080f,
            containerH = 2400f,
            intrinsicW = 1000f,
            intrinsicH = 2000f,
        )
        assertEquals(2.0f, zoomed.scale, 0.001f)
        // maxX = (1080*2 - 1080)/2 = 540, maxY = (2160*2 - 2400)/2 = 960
        assertEquals(540f, zoomed.offsetX, 0.5f)
        assertEquals(-960f, zoomed.offsetY, 0.5f)

        // Zooming back to 1f resets offsets cleanly to zero.
        val reset = ViewerTransform.applyGesture(
            current = zoomed,
            zoomChange = 0.4f,
            pan = Offset(20f, 30f),
            containerW = 1080f,
            containerH = 2400f,
            intrinsicW = 1000f,
            intrinsicH = 2000f,
        )
        assertEquals(ViewerTransformState(1f, 0f, 0f), reset)
    }

    @Test
    fun narrowImageAtModerateZoomDoesNotDriftHorizontallyWhilePanningVertically() {
        // 500x2000 image in 1080x2000 viewport fits as 500x2000; at 1.5x, fitted width is 750 < 1080 -> maxX = 0.
        val next = ViewerTransform.applyGesture(
            current = ViewerTransformState(scale = 1.5f),
            zoomChange = 1f,
            pan = Offset(300f, 200f),
            containerW = 1080f,
            containerH = 2000f,
            intrinsicW = 500f,
            intrinsicH = 2000f,
        )
        assertEquals(0f, next.offsetX, 0.001f)
        assertEquals(200f, next.offsetY, 0.001f)
    }

    @Test
    fun doubleTapStopsAtNativeDetailForPortraitAndLandscape() {
        fun scale(w: Float, h: Float) = ViewerTransform.applyDoubleTap(
            ViewerTransformState(), Offset(540f, 1200f), 1080f, 2400f, w, h).scale
        assertEquals(1776f / 1080f, scale(1776f, 2368f), 0.001f)
        assertEquals(2368f / 1080f, scale(2368f, 1776f), 0.001f)
        assertEquals(3000f / 2400f, scale(900f, 3000f), 0.001f)
        assertEquals(ViewerTransform.MAX_SCALE, scale(9000f, 6000f), 0.001f)
    }

    @Test
    fun doubleTapZoomsTowardTapPointAndResetsOnSecondDoubleTap() {
        val first = ViewerTransform.applyDoubleTap(
            current = ViewerTransformState(),
            tap = Offset(800f, 300f),
            containerW = 1000f,
            containerH = 1000f,
            intrinsicW = 1000f,
            intrinsicH = 1000f,
        )
        assertEquals(ViewerTransform.DOUBLE_TAP_SCALE, first.scale, 0.001f)
        // Tapping right/top of center shifts image left/down (negative X, positive Y), clamped inside bounds.
        assertTrue(first.offsetX < 0f)
        assertTrue(first.offsetY > 0f)

        val second = ViewerTransform.applyDoubleTap(
            current = first,
            tap = Offset(500f, 500f),
            containerW = 1000f,
            containerH = 1000f,
            intrinsicW = 1000f,
            intrinsicH = 1000f,
        )
        assertEquals(ViewerTransformState(1f, 0f, 0f), second)
    }

    @Test
    fun doubleTapTogglesZoomCallbackAndChangingFileResetsZoomState() {
        var currentFile by mutableStateOf(files[0])
        var isZoomed = false
        rule.setContent {
            FlakTheme {
                ZoomableImage(
                    file = currentFile,
                    description = "test",
                    modifier = Modifier.size(300.dp),
                    onZoomChanged = { isZoomed = it },
                )
            }
        }
        rule.waitForIdle()
        assertFalse(isZoomed)

        // First double-tap zooms in and notifies pager lock.
        rule.onNodeWithTag("zoomable-image").performTouchInput { doubleClick() }
        rule.waitForIdle()
        assertTrue(isZoomed)

        // Second double-tap zooms back out.
        rule.onNodeWithTag("zoomable-image").performTouchInput { doubleClick() }
        rule.waitForIdle()
        assertFalse(isZoomed)

        // Zoom in again, then switch to a new file -> zoom must reset automatically.
        rule.onNodeWithTag("zoomable-image").performTouchInput { doubleClick() }
        rule.waitForIdle()
        assertTrue(isZoomed)

        rule.runOnIdle { currentFile = files[1] }
        rule.waitForIdle()
        assertFalse("Switching file must reset zoom state", isZoomed)
    }
}
