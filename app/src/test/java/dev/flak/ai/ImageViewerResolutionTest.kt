package dev.flak.ai

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AdsClick
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Dimension
import coil.size.Size
import dev.flak.ai.ui.images.ViewerAction
import dev.flak.ai.ui.images.ViewerBottomBar
import dev.flak.ai.ui.images.ViewerDecode
import dev.flak.ai.ui.images.ZoomableImage
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A generated photo opened full screen: the fitted view decodes for the screen, and zooming decodes
 * the original pixels. Before, zoom magnified the screen-sized decode (half of a 3072×4096 photo), so
 * a zoomed 4K photo looked softer than its file. No real decoding: an interceptor records sizes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class ImageViewerResolutionTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    /** What the viewer asked Coil for, before any decoding. */
    private class Recorder : Interceptor {
        val sizes = CopyOnWriteArrayList<Size>()
        val placeholders = CopyOnWriteArrayList<MemoryCache.Key?>()

        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            sizes += chain.size
            placeholders += chain.request.placeholderMemoryCacheKey
            return SuccessResult(ColorDrawable(Color.GRAY), chain.request, DataSource.DISK, memoryCacheKey = MemoryCache.Key("decode-${sizes.size}"))
        }
    }

    @Test fun detailOnlyChangesMidtoneBrightnessAndDoesNotBoostNoise() {
        val filter = dev.flak.ai.ui.images.ZoomDetail
        val gray = 0xff808080.toInt()
        assertEquals(gray, filter.adjust(gray, 510))
        assertEquals(gray, filter.adjust(gray, 0))
        assertEquals(0xff101010.toInt(), filter.adjust(0xff101010.toInt(), 10))
        assertEquals(0xff868686.toInt(), filter.adjust(gray, 440))
        assertEquals(0xff926242.toInt(), filter.adjust(0xff906040.toInt(), 400))
    }

    private val recorder = Recorder()

    @Before fun setUp() = Coil.setImageLoader(ImageLoader.Builder(app).components { add(recorder) }.build())

    @After fun tearDown() = Coil.reset()

    private fun photo() = File(app.filesDir, "media/viewer-4k.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(64)) }

    @Test
    fun fittedViewDecodesForTheScreenAndZoomDecodesTheOriginal() {
        compose.setContent { FlakTheme { ZoomableImage(photo(), "photo", Modifier.fillMaxSize().testTag("viewer")) } }
        compose.waitUntil(5_000) { recorder.sizes.isNotEmpty() }
        val fitted = recorder.sizes.first()
        val fittedWidth = (fitted.width as Dimension.Pixels).px
        assertTrue("the fitted view decodes for the screen, not the whole file: $fitted", fittedWidth in 1 until ViewerDecode.MAX_SIDE)

        compose.onNodeWithTag("viewer").performTouchInput { doubleClick() }
        compose.waitUntil(5_000) { recorder.sizes.size >= 2 }
        assertEquals("zoom decodes the original pixels", Size(ViewerDecode.MAX_SIDE, ViewerDecode.MAX_SIDE), recorder.sizes.last())
        assertEquals("the fitted copy stays on screen while the original decodes", MemoryCache.Key("decode-1"), recorder.placeholders.last())
    }

    @Test
    fun onlyZoomAsksForTheOriginal() {
        assertNull(ViewerDecode.size(zoomed = false))
        assertEquals(Size(4096, 4096), ViewerDecode.size(zoomed = true))
    }

    @Test
    fun viewerBottomBarIsCompactAndFitsChatActionsWithoutClipping() {
        compose.setContent {
            FlakTheme(mode = "Dark") {
                Box(Modifier.fillMaxSize().testTag("viewer-root")) {
                    ViewerBottomBar(prompt = null) {
                        ViewerAction(Icons.Outlined.Download, "Зберегти") {}
                        ViewerAction(Icons.Outlined.Share, "Поділитися") {}
                        ViewerAction(Icons.Outlined.AdsClick, "Змінювати це") {}
                    }
                }
            }
        }
        val rootBounds = compose.onNodeWithTag("viewer-root").fetchSemanticsNode().boundsInRoot
        val barBounds = compose.onNodeWithTag("viewer-bottom-bar").fetchSemanticsNode().boundsInRoot
        val barHeightDp = with(compose.density) { barBounds.height.toDp() }
        assertTrue("bottom dock height must stay compact (<= 56dp), was $barHeightDp", barHeightDp <= 56.dp)
        listOf("Зберегти", "Поділитися", "Змінювати це").forEach { label ->
            val bounds = compose.onNode(hasText(label), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("action «$label» clipped on left", bounds.left >= rootBounds.left)
            assertTrue("action «$label» clipped on right (right=${bounds.right}, rootRight=${rootBounds.right})", bounds.right <= rootBounds.right)
        }
    }
}
