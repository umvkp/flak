package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The reply's prose on Compose (ExperimentalFeature.COMPOSE_TEXT, after ChatGPT): what Markdown means is drawn, never its raw
 * syntax, and a streamed block shows its newest words in the frame they are revealed (the TextView path waited for a background
 * parse, main chat audit 2026-10-18).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class ComposeProseTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val styles = ProseStyles(Color.Blue, Color.LightGray, Color.Gray)

    @Test fun markdownBecomesStyledTextWithoutItsSyntax() {
        val t = proseAnnotated("Це **жирний**, *курсив*, `код`, ~~закреслене~~ і [посилання](https://example.com).", styles)
        assertEquals("Це жирний, курсив,  код , закреслене і посилання.", t.text)
        assertTrue(t.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold && t.text.substring(it.start, it.end) == "жирний" })
        assertTrue(t.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })
        assertEquals(1, t.getLinkAnnotations(0, t.length).size)
    }

    @Test fun listsKeepTheirMarkersAndItemsTheirLines() {
        val t = proseAnnotated("- перший\n- другий\n\n1. раз\n2. два", styles)
        assertEquals("•  перший\n•  другий\n1.  раз\n2.  два", t.text)
    }

    @Test fun aHeadingIsLargerAndATaskIsItsBox() {
        val h = proseAnnotated("## Підсумок", styles)
        assertEquals("Підсумок", h.text)
        assertTrue(h.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold })
        assertEquals("•  ☑ готово\n•  ☐ ні", proseAnnotated("- [x] готово\n- [ ] ні", styles).text)
    }

    @Test fun aSourceIsATapThatOpensIt() {
        var opened = -1
        val t = proseAnnotated("Див. [1](flak-source:0).", styles, onCitation = { opened = it })
        val link = t.getLinkAnnotations(0, t.length).single().item as LinkAnnotation.Clickable
        link.linkInteractionListener!!.onClick(link)
        assertEquals(0, opened)
    }

    @Test fun latexKeepsTheView() {
        assertFalse(drawsWithCompose("Формула \$\$E=mc^2\$\$"))
        assertTrue(drawsWithCompose("Звичайний текст за \$5"))
    }

    @Test fun aStreamedBlockShowsItsNewWordsInTheFrameTheyArrive() {
        var text by mutableStateOf("Перше")
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalSmoothStreaming provides true, LocalComposeProse provides true) {
                    SmoothMarkdown(text, GenerationState.Completed, emptyList(), {}, "reply")
                }
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(30) { compose.mainClock.advanceTimeByFrame() }
        var height = 0f
        val words = "друге третє четверте п'яте шосте сьоме восьме дев'яте десяте".split(' ')
        for (w in words) {
            text = "$text $w"
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            repeat(40) { compose.mainClock.advanceTimeByFrame() }
            compose.onNodeWithTag("compose-prose").assertTextContains(w, substring = true)
            val h = compose.onNodeWithTag("compose-prose").fetchSemanticsNode().size.height.toFloat()
            assertTrue("the height never drops ($height → $h)", h >= height)
            height = h
        }
    }
}
