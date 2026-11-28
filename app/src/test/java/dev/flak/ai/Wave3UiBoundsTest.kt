package dev.flak.ai

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import dev.flak.ai.ui.chat.GeneratedGrid
import dev.flak.ai.ui.chat.ImageBounds
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI bounds test for PHOTO-P2-1: GeneratedGrid must not invoke synchronous ImageBounds.ratio
 * during main-thread composition and must asynchronously settle to the image's aspect ratio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class Wave3UiBoundsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun generatedGridResolvesUncachedAspectRatioOffMainThreadWithoutSynchronousDecode() {
        val tempFile = File.createTempFile("wave3_grid_landscape_", ".png").apply { deleteOnExit() }
        val bmp = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        FileOutputStream(tempFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        val path = tempFile.absolutePath
        assertNull("Fresh temp path must start uncached", ImageBounds.cachedRatio(path))

        // Contract guard: GeneratedGrid must NOT synchronously call ImageBounds.ratio(path) inside remember on UI thread
        val messagesFile = listOf(
            File("app/src/main/java/dev/flak/ai/ui/chat/Messages.kt"),
            File("src/main/java/dev/flak/ai/ui/chat/Messages.kt"),
        ).firstOrNull { it.exists() } ?: error("Messages.kt not found from ${System.getProperty("user.dir")}")
        val generatedGridSrc = messagesFile.readText().substringAfter("fun GeneratedGrid(").substringBefore("\n@Composable")
        assertFalse(
            "GeneratedGrid must not perform synchronous ?: ImageBounds.ratio(path) inside remember on main thread",
            generatedGridSrc.contains("?: ImageBounds.ratio(path)"),
        )
        assertTrue(
            "GeneratedGrid should resolve uncached bounds off the main thread with produceState + Dispatchers.IO",
            generatedGridSrc.contains("produceState") && generatedGridSrc.contains("Dispatchers.IO"),
        )

        compose.setContent {
            FlakTheme {
                GeneratedGrid(images = listOf("image/png|$path"), onOpen = {})
            }
        }
        compose.onNodeWithTag("generated-image-0").assertIsDisplayed()
        compose.waitUntil(timeoutMillis = 5_000L) {
            val bounds = compose.onNodeWithTag("generated-image-0").fetchSemanticsNode().boundsInRoot
            bounds.height > 0f && bounds.width / bounds.height > 1.8f
        }
    }
}
