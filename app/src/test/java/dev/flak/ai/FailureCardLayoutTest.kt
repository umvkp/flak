package dev.flak.ai

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.FailureView
import dev.flak.ai.ui.chat.FailureCard
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The refusal card's actions sat in one horizontally scrolling row: on a phone the last ones ran
 * past the card's edge and were cut off. Every action must stay whole, inside the card, without
 * overlapping another, at a narrow width and at a large font, with a 48dp touch target.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h923dp")
class FailureCardLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val refused = FailureView(FailureCategory.CONTENT_BLOCKED, "Провайдер відхилив запит", "Seedream 5.0 Flash не прийняв цей запит за своєю політикою вмісту.",
        FailureOperation.IMAGE, "OpenRouter", "openrouter.ai", "Content policy", "", 400, "", gateway = "OpenRouter", downstream = "ByteDance", source = FailureSource.PROVIDER)

    private val actions = listOf("use-suggested-model", "suggest-alternative", "failure-retry", "failure-change-model", "failure-details")

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun checkAt(widthDp: Int, fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FlakTheme {
                    androidx.compose.foundation.layout.Box(Modifier.width(widthDp.dp)) {
                        FailureCard(refused, onRetry = {}, onChangeModel = {}, suggested = "Seedream 4.5" to {}, onAlternative = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        val card = bounds("failure-card")
        val minTouch = with(Density(compose.onRoot().fetchSemanticsNode().layoutInfo.density.density)) { 48.dp.toPx() } - 0.5f
        val placed = actions.map { tag ->
            compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists()
            tag to bounds(tag)
        }
        placed.forEach { (tag, r) ->
            assertTrue("$tag inside the card at ${widthDp}dp ×$fontScale: $r vs $card", r.left >= card.left - 0.5f && r.right <= card.right + 0.5f && r.top >= card.top - 0.5f && r.bottom <= card.bottom + 0.5f)
            assertTrue("$tag has a 48dp touch target", r.height >= minTouch)
        }
        placed.forEachIndexed { i, (a, ra) ->
            placed.drop(i + 1).forEach { (b, rb) ->
                val overlap = ra.intersect(rb)
                assertTrue("$a overlaps $b at ${widthDp}dp ×$fontScale", overlap.width <= 0.5f || overlap.height <= 0.5f)
            }
        }
        compose.onNodeWithText("Альтернатива").assertExists()
    }

    @Test fun phoneWidthNormalFont() = checkAt(360, 1f)
    @Test fun narrowWidthLargeFont() = checkAt(280, 1.6f)
    @Test fun phoneWidthDoubleFont() = checkAt(360, 2f)
    @Test fun wideWidth() = checkAt(600, 1f)
}
