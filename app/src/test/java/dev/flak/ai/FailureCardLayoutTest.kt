package dev.flak.ai

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
 * The refusal card's actions are one row (the user, 2026-10-16: wrapped onto two rows the generator's card did not fit). The
 * row is the card's own horizontal viewport: it never runs past the card's edge (the cut-off buttons of an older scrolling
 * row), and every action, scrolled into view, is whole inside the card, on one line, without overlapping another, with a
 * 48dp touch target — at a narrow width and at a large font.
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
        val row = bounds("failure-actions")
        assertTrue("the actions' viewport is inside the card at ${widthDp}dp ×$fontScale: $row vs $card",
            row.left >= card.left - 0.5f && row.right <= card.right + 0.5f && row.top >= card.top - 0.5f && row.bottom <= card.bottom + 0.5f)
        actions.forEach { tag ->
            compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists().performScrollTo()
            compose.waitForIdle()
            val r = bounds(tag)
            assertTrue("$tag, scrolled to, is whole inside the card at ${widthDp}dp ×$fontScale: $r vs $card",
                r.left >= card.left - 0.5f && r.right <= card.right + 0.5f && r.top >= card.top - 0.5f && r.bottom <= card.bottom + 0.5f)
            assertTrue("$tag has a 48dp touch target", r.height >= minTouch)
        }
        // One scroll position: where every action is laid out in the row (unclipped), side by side on one line.
        compose.onNodeWithTag(actions.first(), useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val placed = actions.map { tag ->
            val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            tag to Rect(node.positionInRoot, androidx.compose.ui.geometry.Size(node.size.width.toFloat(), node.size.height.toFloat()))
        }
        val tops = placed.map { it.second.top }
        assertTrue("one row of actions at ${widthDp}dp ×$fontScale: $tops", tops.max() - tops.min() < 1f)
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

    /**
     * IMG-67 (the user, 2026-10-24: «Таймаут фото генерації. Не генерує», 12:04 and 12:27): her scene was not described in time on
     * the chat's model, before any generator. The card offers the photo-description model; any other failure does not.
     */
    @Test fun aSceneNotDescribedInTimeOffersThePhotoDescriptionModel() {
        val timeout = FailureView(FailureCategory.TIMEOUT, "OpenRouter не відповідає", "Час очікування вичерпано.", FailureOperation.IMAGE,
            "OpenRouter", "openrouter.ai", "Timeout", "", null, "", gateway = "OpenRouter", source = FailureSource.TRANSPORT)
        var picked = 0
        var outcome by androidx.compose.runtime.mutableStateOf("SCENE_NOT_PREPARED")
        compose.setContent {
            FlakTheme {
                FailureCard(timeout, onRetry = {}, onChangeModel = {}, onBriefModel = { picked++ },
                    imageDetails = org.json.JSONObject().put("imageResponseOutcome", outcome).put("remoteRequestState", "NOT_SENT"))
            }
        }
        compose.onNodeWithTag("failure-brief-model", useUnmergedTree = true).assertExists().performScrollTo().performClick()
        assertEquals(1, picked)
        outcome = "TRANSPORT_ERROR"
        compose.waitForIdle()
        compose.onAllNodesWithTag("failure-brief-model", useUnmergedTree = true).assertCountEquals(0)
    }
}
