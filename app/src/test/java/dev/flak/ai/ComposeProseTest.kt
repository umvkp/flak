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
        assertEquals("Це жирний, курсив, ${CODE_PAD}код${CODE_PAD}, закреслене і посилання.", t.text)
        assertTrue(t.spanStyles.any { it.item.fontWeight == FontWeight.Bold && t.text.substring(it.start, it.end) == "жирний" })
        assertTrue(t.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })
        assertEquals(1, t.getLinkAnnotations(0, t.length).size)
    }

    /** UI-24 (Pixel 10 rc.20): an inline code span that begins a line keeps its padding there, inside its background. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun inlineCodeKeepsItsPaddingAtTheStartOfALine() {
        val t = proseAnnotated("Тут дають паралелізм, `withTimeoutOrNull` — захист від зависання.", styles)
        val style = androidx.compose.ui.text.TextStyle(fontSize = androidx.compose.ui.unit.TextUnit(18f, androidx.compose.ui.unit.TextUnitType.Sp))
        var layout: androidx.compose.ui.text.TextLayoutResult? = null
        compose.setContent {
            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
            // Just wide enough for the words before the code: the code goes to the next line.
            val prefix = measurer.measure(androidx.compose.ui.text.AnnotatedString("Тут дають паралелізм, "), style).size.width
            layout = measurer.measure(t, style, constraints = androidx.compose.ui.unit.Constraints(maxWidth = prefix + 8))
        }
        compose.waitForIdle()
        val l = layout!!
        val code = t.text.indexOf("withTimeoutOrNull")
        val line = l.getLineForOffset(code)
        assertTrue("the code wrapped: ${(0 until l.lineCount).map { t.text.substring(l.getLineStart(it), l.getLineEnd(it)) }}", line > 0)
        assertEquals("its line starts with its padding, not its first letter", CODE_PAD, t.text[l.getLineStart(line)])
    }

    @Test fun listsKeepTheirMarkersAndItemsTheirLines() {
        val t = proseAnnotated("- перший\n- другий\n\n1. раз\n2. два", styles)
        assertEquals("•  перший\n•  другий\n1.  раз\n2.  два", t.text)
    }

    @Test fun aHeadingIsLargerAndATaskIsItsBox() {
        val h = proseElements("## Підсумок", styles).single()
        assertEquals("Підсумок", h.text.text)
        assertEquals(2, h.heading)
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
            compose.onNodeWithText(w, substring = true).assertExists()
            val h = compose.onNodeWithTag("compose-prose").fetchSemanticsNode().size.height.toFloat()
            assertTrue("the height never drops ($height → $h)", h >= height)
            height = h
        }
    }

    /** Pixel 10 rc.53 13:28: a loose list («- a\n\n- b») showed an empty line or two between its items, its lines out of line. */
    @Test fun aLooseListHasNoEmptyLinesAndItsLinesHangUnderTheText() {
        val md = "- **Софійський собор** зберігає найбільший у світі ансамбль мозаїк і фресок XI століття, і цей рядок довгий.\n\n- **Хрещатик** завширшки близько 75 м."
        compose.setContent { FlakTheme { ComposeProse(md, ProseKind.UNORDERED_LIST, {}, wasLive = false) } }
        val texts = compose.onAllNodes(hasText("Софійський", substring = true) or hasText("Хрещатик", substring = true)).fetchSemanticsNodes()
        assertEquals(2, texts.size)
        val (first, second) = texts.sortedBy { it.boundsInRoot.top }
        val gap = second.boundsInRoot.top - first.boundsInRoot.bottom
        assertTrue("items are next to each other (gap $gap px)", gap < 20f)
        assertEquals("both items' text starts at one line", first.boundsInRoot.left, second.boundsInRoot.left, 0.5f)
    }

    /**
     * The user, 2026-10-25 (Pixel 10, main chat): «замалий шрифт та виділення ключових пунктів майже не видно». A chat written on the
     * page draws its words a size above the body, 17/24 sp on the default theme as ChatGPT on the same phone (8.0.16's 18/29 was
     * larger than it: «розмір шрифту … менший ніж той шо ти зараз зробив»), and bold is Bold; a reply in a bubble keeps the body.
     */
    @Test fun aChatOnThePageWritesLargerTextAndBoldThatStandsOut() {
        var page: androidx.compose.ui.text.TextStyle? = null
        var bubble: androidx.compose.ui.text.TextStyle? = null
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalReplyBubble provides false) { page = ChatSurfaceTokens.proseStyle() }
                CompositionLocalProvider(LocalReplyBubble provides true) { bubble = ChatSurfaceTokens.proseStyle() }
            }
        }
        compose.waitForIdle()
        assertEquals(17f, page!!.fontSize.value, 0.01f)
        assertEquals(24f, page!!.lineHeight.value, 0.01f)
        assertEquals(16f, bubble!!.fontSize.value, 0.01f)
        assertEquals(26f, bubble!!.lineHeight.value, 0.01f)
        val t = proseAnnotated("**Практичний висновок**: звичайний текст.", styles)
        assertTrue(t.spanStyles.any { it.item.fontWeight == FontWeight.Bold && t.text.substring(it.start, it.end) == "Практичний висновок" })
        assertFalse(t.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold })
    }
}
