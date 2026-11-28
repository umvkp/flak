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
import com.github.takahirom.roborazzi.captureRoboImage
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
        // The box is the item's marker, as ChatGPT draws a task; «•» and «☐» together were two markers (Pixel 10, 8.1.6).
        assertEquals("☑  готово\n☐  ні", proseAnnotated("- [x] готово\n- [ ] ні", styles).text)
        assertEquals("1.  ☐ крок", proseAnnotated("1. [ ] крок", styles).text)
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun tasksAndNestedQuotesAsDrawn() {
        val reply = dev.flak.ai.data.Message(id = "r", conversationId = "c", role = "assistant", status = "Completed", created = 1,
            text = "- [x] готово\n- [ ] ще ні\n\n> Цитата зовні\n>\n> > Цитата всередині, довша, щоб перенестися на другий рядок тексту\n> >\n> > і її другий абзац\n>\n> Знову зовні")
        compose.setContent {
            FlakTheme(mode = "Dark") {
                androidx.compose.material3.Surface {
                    CompositionLocalProvider(LocalComposeProse provides true) {
                        AssistantMessage(ChatItem.Assistant(reply, emptyList(), true), false, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        compose.onNodeWithText("готово", substring = true).assertExists()
        compose.onRoot().captureRoboImage("build/screens/prose_tasks_quotes.png")
    }

    /** A quote inside a quote has its own bar (Pixel 10, 8.1.6: the fixture's nested quote had one). */
    @Test fun aNestedQuoteKnowsHowDeepItIs() {
        val e = proseElements("> зовні\n>\n> > всередині\n>\n> знову зовні", styles)
        assertEquals(listOf("зовні" to 1, "всередині" to 2, "знову зовні" to 1), e.map { it.text.text to it.quote })
        assertEquals(0, proseElements("текст", styles).single().quote)
    }

    private fun urls(t: androidx.compose.ui.text.AnnotatedString) =
        t.getLinkAnnotations(0, t.length).map { t.text.substring(it.start, it.end) to (it.item as LinkAnnotation.Clickable).tag }

    /**
     * MD-09 (Pixel 10, 8.1.5, DeepSeek: «тут:\nhttps://uk.wikipedia.org/wiki/Головна_сторінка.», «www.google.com», an e-mail —
     * no link): the main chat draws its prose on Compose, and MD-06 made bare addresses links only on the Markwon view. The same
     * rule on both: web addresses and e-mail, the sentence's full stop outside, code and a Markdown link's own text untouched.
     */
    @Test fun aBareAddressIsALinkOnComposeToo() {
        // The Cyrillic address ends its paragraph, as DeepSeek wrote it: Robolectric's Linkify cuts it at «_» when a Cyrillic word
        // follows on the line; Pixel 10's (Android 17) takes it whole either way.
        val t = proseAnnotated("Головну сторінку знайдете тут:\nhttps://uk.wikipedia.org/wiki/Головна\\_сторінка.\n\nАбо www.google.com, пишіть на user@example.org!", styles)
        assertEquals(listOf("https://uk.wikipedia.org/wiki/Головна_сторінка" to "https://uk.wikipedia.org/wiki/Головна_сторінка",
            "www.google.com" to "http://www.google.com", "user@example.org" to "mailto:user@example.org"), urls(t))
        assertEquals("code stays code", emptyList<Any>(), urls(proseAnnotated("Код: `https://example.org` тут", styles)))
        assertEquals("a named link keeps its one destination", listOf("https://flak.dev" to "https://flak.dev"),
            urls(proseAnnotated("[https://flak.dev](https://flak.dev)", styles)))
    }

    /** MD-05 on Compose: the definition put ahead of the block that names it (MessageContent) draws nothing — no empty line above. */
    @Test fun aReferenceDefinitionDrawsNoEmptyLine() {
        val e = proseElements("[r]: https://spec.commonmark.org/ \"Довідник\"\n\n[Посилання через визначення][r]", styles)
        assertEquals(listOf("Посилання через визначення"), e.map { it.text.text })
    }

    /**
     * Emulator, the fixture on Compose (A13, A16): a code block indented by four spaces and an HTML block were empty lines — their
     * text is the node's literal, not its children. The code keeps its lines in a monospace face; raw HTML stays text, as on the
     * Markwon view; a comment is hidden.
     */
    @Test fun indentedCodeAndAnHtmlBlockKeepTheirText() {
        val code = proseElements("Перед:\n\n    line_one = \"Їжак\"\n    if line_one:\n        print(line_one)\n\nПісля.", styles)
        assertEquals(listOf("Перед:", "line_one = \"Їжак\"\nif line_one:\n    print(line_one)", "Після."), code.map { it.text.text })
        assertTrue(code[1].text.spanStyles.any { it.item.fontFamily == androidx.compose.ui.text.font.FontFamily.Monospace })
        val html = proseElements("<details>\n<summary>Приклад</summary>\n<p>Текст.</p>\n</details>\n\n<!-- коментар -->\n\nКінець.", styles)
        assertEquals(listOf("<details>\n<summary>Приклад</summary>\n<p>Текст.</p>\n</details>", "Кінець."), html.map { it.text.text })
    }

    /** MD-02 on Compose: «javascript:», «data:», «file:» stay their text; web, mail and FlaK's sources open. */
    @Test fun anUnsafeLinkIsTextOnCompose() {
        val t = proseAnnotated("[a](javascript:alert(1)) [b](file:///sdcard/x) [c](data:text/html,x) [d](https://ok.org) [e](mailto:a@b.org)", styles)
        assertEquals(listOf("d", "e"), urls(t).map { it.first })
    }

    /** MD-04 on Compose: «[^1]» and its note are text, never a link to «1». */
    @Test fun aFootnoteIsTextOnCompose() {
        val t = proseAnnotated("Твердження[^1].\n\n[^1]: Примітка.", styles)
        assertTrue(t.text, t.text.contains("[^1]") && t.text.contains("Примітка"))
        assertEquals(emptyList<Any>(), urls(t))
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
        compose.setContent { FlakTheme { ComposeProse(md, ProseKind.UNORDERED_LIST, {}) } }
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
        var userPill: androidx.compose.ui.text.TextStyle? = null
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(LocalReplyBubble provides false) {
                    page = ChatSurfaceTokens.proseStyle()
                    userPill = ChatSurfaceTokens.userBubbleStyle()
                }
                CompositionLocalProvider(LocalReplyBubble provides true) { bubble = ChatSurfaceTokens.proseStyle() }
            }
        }
        compose.waitForIdle()
        assertEquals(17f, page!!.fontSize.value, 0.01f)
        assertEquals(24f, page!!.lineHeight.value, 0.01f)
        assertEquals(16f, bubble!!.fontSize.value, 0.01f)
        assertEquals(22.5f, bubble!!.lineHeight.value, 0.01f)
        assertEquals(16f, userPill!!.fontSize.value, 0.01f)
        assertEquals(ChatSurfaceTokens.PAGE_LINE_RATIO, userPill!!.lineHeight.value / userPill!!.fontSize.value, 0.01f)
        assertEquals(androidx.compose.ui.text.style.LineHeightStyle.Trim.Both, userPill!!.lineHeightStyle?.trim)
        val t = proseAnnotated("**Практичний висновок**: звичайний текст.", styles)
        assertTrue(t.spanStyles.any { it.item.fontWeight == FontWeight.Bold && t.text.substring(it.start, it.end) == "Практичний висновок" })
        assertFalse(t.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold })
    }
}
