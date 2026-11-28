package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.domain.Citation
import dev.flak.ai.ui.chat.*
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.unit.dp

/**
 * UI-60/UI-61 (the user's ChatGPT screenshots, 2026-11-02: «Дуже зручно для флак так само зробити»): a reply's sources are pills in
 * its text, and products set side by side are cards with the site's logo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class SourcePillsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val styles = ProseStyles(Color.Blue, Color.LightGray, Color.Gray)
    private val sources = listOf(
        Citation("https://we.ua/ru/php", "РНР випустила екстрені виправлення"),
        Citation("https://zebra.com/ru/tech/php", "Уязвимость РНР2Шелл"),
        Citation("https://habr.com/ru/articles/1", "PHP2Shell"),
    )

    /** How a model cites through OpenRouter's web search (backup 2026-11-01, DeepSeek): domains in parentheses. */
    private val cited = "Усе, що нижче, — переказ публікацій ([we.ua](https://we.ua/ru/php), [zebra.com](https://zebra.com/ru/tech/php)). Далі текст."

    @Test fun domainsInParenthesesAreOnePillAndTheParenthesesGo() {
        val e = proseElements(cited, styles, sources = sources).single()
        assertEquals("one pill for the place", 1, e.pills.size)
        assertEquals(listOf("https://we.ua/ru/php", "https://zebra.com/ru/tech/php"), e.pills.single().citations.map { it.url })
        assertEquals("we.ua +1", e.pills.single().label)
        assertEquals("Усе, що нижче, — переказ публікацій we.ua +1. Далі текст.", e.text.text)
        assertTrue("no link is left underlined", e.text.getLinkAnnotations(0, e.text.length).isEmpty())
    }

    @Test fun withoutTheReplysSourcesEveryLinkStaysALink() {
        val e = proseElements(cited, styles).single()
        assertTrue(e.pills.isEmpty())
        assertEquals(2, e.text.getLinkAnnotations(0, e.text.length).size)
    }

    @Test fun aLinkWhoseTextIsNoSiteNameStaysALink() {
        val e = proseElements("Див. [Android 17 Release Notes](https://source.android.com/17) і [тут](https://we.ua/ru/php).", styles, sources = sources).single()
        assertTrue(e.pills.isEmpty())
        assertEquals(2, e.text.getLinkAnnotations(0, e.text.length).size)
    }

    @Test fun numberedSourcesSideBySideAreOnePill() {
        val e = proseElements("Факт [[1]](flak-source:1)[[3]](flak-source:3).", styles, sources = sources).single()
        assertEquals(listOf("we.ua", "habr.com"), e.pills.single().citations.map { it.site })
        assertEquals("Факт we.ua +1.", e.text.text)
    }

    @Test fun aSingleSourceKeepsTheTextAroundIt() {
        val e = proseElements("Одне джерело [habr.com](https://habr.com/ru/articles/1) і далі.", styles, sources = sources).single()
        assertEquals("Одне джерело habr.com і далі.", e.text.text)
        assertEquals("PHP2Shell", e.pills.single().citations.single().title)
    }

    @Test fun aGroundingRedirectIsNamedByTheSiteItLeadsTo() {
        assertEquals("wikipedia.org", Citation("https://vertexaisearch.cloud.google.com/grounding-api-redirect/AUZ", "wikipedia.org").site)
        assertEquals("vertexaisearch.cloud.google.com", Citation("https://vertexaisearch.cloud.google.com/x", "Some page").site)
        assertEquals("microsoft.github.io", Citation("https://www.microsoft.github.io/a?b").site)
        assertEquals(listOf("https://we.ua/favicon.ico"), siteIconUrls("we.ua", large = false))
        assertTrue("no request for what is no host", siteIconUrls("Some page", large = true).isEmpty())
    }

    @Test fun cardsAreReadFromTheirLines() {
        val cards = parseCards("""
            title: Google AI Pro
            url: https://one.google.com/about/ai-premium
            price: ${'$'}19.99/міс.
            text: Підвищені ліміти Gemini CLI,
            Code Assist і Jules.
            sources: https://we.ua/ru/php, https://habr.com/ru/articles/1

            title: Kimi Code — K3.1 Pro
            url: https://kimi.com/code
            text: Plus дає K3.1 Pro з контекстом 256K.
            title: Claude Pro
        """.trimIndent())
        assertEquals(listOf("Google AI Pro", "Kimi Code — K3.1 Pro", "Claude Pro"), cards.map { it.title })
        assertEquals("Підвищені ліміти Gemini CLI, Code Assist і Jules.", cards[0].text)
        assertEquals("\$19.99/міс.", cards[0].price)
        assertEquals(2, cards[0].sources.size)
        assertEquals("", cards[1].price)
    }

    private fun reply(text: String) = dev.flak.ai.data.Message(id = "r", conversationId = "c", role = "assistant", status = "Completed", created = 1, text = text,
        meta = JSONObject().put("citations", JSONArray(sources.map { it.toJson() })).toString())

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aPillInTheReplyOpensItsSources() {
        compose.setContent {
            FlakTheme(mode = "Dark") { androidx.compose.material3.Surface { CompositionLocalProvider(LocalComposeProse provides true) {
                AssistantMessage(ChatItem.Assistant(reply("## Безпека\n\n$cited\n\n```cards\ntitle: Google AI Pro\nurl: https://one.google.com\nprice: \$19.99/міс.\ntext: Підвищені ліміти.\nsources: https://habr.com/ru/articles/1\n\ntitle: Claude Pro\nurl: https://claude.ai\nprice: Близько \$20/міс.\ntext: Claude Code входить у підписку.\n```"), emptyList(), true), false, {}, {}, {}, {}, {})
            } } }
        }
        compose.waitForIdle()
        assertEquals("one pill in the text, one in the first card", 2, compose.onAllNodesWithTag("source-pill", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(2, compose.onAllNodesWithTag("info-card").fetchSemanticsNodes().size)
        compose.onNodeWithText("Google AI Pro").assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/screens/source_pills_cards.png")
        compose.onAllNodesWithTag("source-pill", useUnmergedTree = true)[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("РНР випустила екстрені виправлення").assertExists()
        compose.onNodeWithText("Уязвимость РНР2Шелл").assertExists()
    }

    /**
     * A reply that cites no sources (no web search) draws no pills: a model's own «[habr.com](…)» stays a link, and nothing
     * is fetched from the sites it names (UI-60: without the reply's sources every link stays a link). A card's sources line
     * has nothing to open there either, so it draws no pill that does nothing.
     */
    @Test fun aReplyWithoutSourcesKeepsItsLinksAndDrawsNoPill() {
        val bare = dev.flak.ai.data.Message(id = "r", conversationId = "c", role = "assistant", status = "Completed", created = 1,
            text = "Див. ([habr.com](https://habr.com/ru/articles/1)).\n\n```cards\ntitle: Claude Pro\nurl: https://claude.ai\nsources: https://habr.com/ru/articles/1\n```")
        compose.setContent {
            FlakTheme(mode = "Dark") { androidx.compose.material3.Surface { CompositionLocalProvider(LocalComposeProse provides true) {
                AssistantMessage(ChatItem.Assistant(bare, emptyList(), true), false, {}, {}, {}, {}, {})
            } } }
        }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag("info-card").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("source-pill", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /**
     * A site's icon is asked only of the reply's real sources when the host comes from the model's text: a link or a card the
     * model wrote with another host (a page could have told it to put chat words into one) or a local name shows its letter.
     */
    @Test fun anIconIsAskedOnlyOfTheReplysSources() {
        assertEquals(listOf("https://habr.com/favicon.ico"), siteIconUrls("habr.com", large = false, sources = sources))
        assertEquals(emptyList<String>(), siteIconUrls("secret-words.attacker.example", large = false, sources = sources))
        assertEquals(emptyList<String>(), siteIconUrls("nas.lan", large = true, sources = sources))
        assertEquals("a card with no sources asks nothing", emptyList<String>(), siteIconUrls("claude.ai", large = true, sources = emptyList()))
        assertEquals("the reply's own sources list keeps its icons", listOf("https://we.ua/favicon.ico"), siteIconUrls("we.ua", large = false))
    }

    /**
     * F2 (the audit of 2026-11-02): a pill reads its site once (the letter tile is decoration), a card's name that opens the site is a
     * button that says so, and a card's sources pill — not inside a sentence — is a 48 dp target.
     */
    @Test fun pillsAndCardsReadOnceAndAreTargetsToPress() {
        compose.setContent {
            FlakTheme(mode = "Dark") { androidx.compose.material3.Surface { CompositionLocalProvider(LocalComposeProse provides true) {
                AssistantMessage(ChatItem.Assistant(reply("$cited\n\n```cards\ntitle: Google AI Pro\nurl: https://one.google.com\nsources: https://habr.com/ru/articles/1\n```"), emptyList(), true), false, {}, {}, {}, {}, {})
            } } }
        }
        compose.waitForIdle()
        // The letter tile says nothing of its own: what TalkBack reads (the merged tree) has no «W» or «H» beside the site's name.
        assertEquals(0, compose.onAllNodesWithText("W").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("H").fetchSemanticsNodes().size)
        val title = compose.onNodeWithTag("info-card-title").fetchSemanticsNode()
        assertEquals(androidx.compose.ui.semantics.Role.Button, title.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Role) { null })
        assertEquals("Відкрити", title.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label)
        val cardPill = compose.onNodeWithTag("info-card-sources", useUnmergedTree = true).fetchSemanticsNode()
        val minPx = with(compose.density) { 48.dp.toPx() }
        assertTrue("a card's sources pill is pressed over 48 dp (${cardPill.size})", cardPill.size.height >= minPx - 0.5f)
        // Pressed anywhere in its 48 dp, it opens the card's sources.
        compose.onNodeWithTag("info-card-sources", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("PHP2Shell").assertExists()
    }
}
