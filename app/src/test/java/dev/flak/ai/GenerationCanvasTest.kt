package dev.flak.ai

import dev.flak.ai.ui.chat.fitBox
import org.junit.Assert.*
import org.junit.Test

/**
 * Regression coverage for the generating-canvas -> real-image transition. The canvas is a square of
 * side `side`; the result box must keep that same width for any realistic image aspect ratio, or the
 * AnimatedContent crossfade visibly jumps sideways (the reported "canvas resize" device fail).
 */
class GenerationCanvasTest {
    private val side = 300f
    // The exact call-site formula (Messages.kt GeneratedGrid): generous enough that ordinary ratios
    // never shrink width, but still bounded for pathological ones.
    private fun maxHeightFor(side: Float, screenHeightCap: Float = 900f) = maxOf(screenHeightCap * 0.55f, side / 0.42f)

    @Test
    fun ordinaryPortraitAndLandscapeRatiosKeepTheSameWidthAsTheGeneratingCanvas() {
        // 9:19.5 (tall phone photo) through 16:9 (wide) - the realistic band of generated images.
        listOf(9f / 19.5f, 9f / 16f, 3f / 4f, 1f, 4f / 3f, 16f / 9f).forEach { ratio ->
            val (w, _) = fitBox(ratio, side.dpUnit(), maxHeightFor(side).dpUnit())
            assertEquals("ratio=$ratio must not shrink width below the generating canvas's own side", side, w.value, 0.5f)
        }
    }

    @Test
    fun onlyExtremeOutlierRatiosStillFallBackToAHeightCapAndShrinkWidth() {
        val (w, h) = fitBox(0.25f, side.dpUnit(), maxHeightFor(side).dpUnit())
        assertTrue("an extreme 1:4 ratio is still bounded in height", h.value <= maxHeightFor(side) + 0.5f)
        assertTrue("...and only then does width shrink below side", w.value < side)
    }

    @Test
    fun squareResultNeverShrinksRegardlessOfScreenHeight() {
        listOf(500f, 700f, 900f, 1200f).forEach { screenH ->
            val (w, h) = fitBox(1f, side.dpUnit(), maxHeightFor(side, screenH).dpUnit())
            assertEquals(side, w.value, 0.5f)
            assertEquals(side, h.value, 0.5f)
        }
    }

    private fun Float.dpUnit() = androidx.compose.ui.unit.Dp(this)
}
