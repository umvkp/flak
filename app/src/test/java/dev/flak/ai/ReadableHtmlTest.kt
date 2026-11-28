package dev.flak.ai

import dev.flak.ai.network.PageReader
import dev.flak.ai.network.PageReader.Companion.browser
import dev.flak.ai.network.ReadableHtml
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

/**
 * FlaK's own page reader (`url_reader`) reads a page as reader mode does, in Markdown, with what the page declares about
 * itself and a note when it gives no text (the user, 2026-11-05: «а можна покращити Власне читання сторінок FlaK
 * (url_reader)?» → «так беремо»). Every page here is a synthetic fixture: no network.
 */
class ReadableHtmlTest {
    private fun read(html: String, url: String = "https://news.example.org/2026/11/story") = ReadableHtml.read(html, url)

    private val longParagraph = "The council voted on Tuesday to extend the night bus network to the river districts, after a year of " +
        "complaints from shift workers who had no way home after midnight."

    private val newsPage = """
        <html lang="uk"><head><title>Night buses — City News</title>
        <meta property="og:title" content="Night buses reach the river districts">
        <meta property="og:description" content="The council extends the network.">
        <meta property="og:site_name" content="City News">
        <link rel="canonical" href="/2026/11/story">
        <script type="application/ld+json">{"@context":"https://schema.org","@graph":[
          {"@type":"WebSite","name":"City News"},
          {"@type":"NewsArticle","headline":"Night buses reach the river districts","datePublished":"2026-11-04T08:00:00+02:00",
           "dateModified":"2026-11-04T10:30:00+02:00","author":[{"@type":"Person","name":"Iryna Koval"},{"@type":"Person","name":"Taras Bilyk"}],
           "publisher":{"@type":"Organization","name":"City News"}}]}</script>
        </head><body>
        <header class="site-header"><a href="/">City News</a> <a href="/sport">Sport</a> <a href="/weather">Weather</a></header>
        <nav><a href="/a">Politics</a><a href="/b">Business</a></nav>
        <div id="cookie-banner">We use cookies to improve your experience. Accept all cookies or manage your preferences here.</div>
        <main><article>
          <header><h1>Night buses reach the river districts</h1><p class="byline">By Iryna Koval</p></header>
          <p>$longParagraph</p>
          <h2>What changes</h2>
          <ul><li>Three new routes from <b>1 December</b></li><li>Buses every 30 minutes
            <ul><li>until 4:00 on weekdays</li></ul></li></ul>
          <ol start="3"><li>Third step</li><li>Fourth step</li></ol>
          <table><tr><th>Route</th><th>First bus</th></tr><tr><td>N1 | river</td><td>00:15</td></tr><tr><td>N2</td><td>00:40</td></tr></table>
          <blockquote><p>We finally have a way home.</p></blockquote>
          <pre><code class="language-kotlin">val x = 1
        println(x)</code></pre>
          <p>Read the <a href="/docs/decision.pdf">council decision</a>, not <a href="javascript:alert(1)">this</a>; see <code>N1</code>.</p>
          <div class="share-buttons">Share on Facebook Share on X</div>
          <section id="comments"><h3>Comments</h3><p>First comment that has nothing to do with the article but is long enough to count as text.</p></section>
        </article>
        <aside class="sidebar"><h3>Most read</h3><p>Another story entirely that should never reach the model when it reads this page.</p></aside>
        <div class="related-stories"><a href="/x">Related: the tram strike that also has a long title here</a></div>
        </main>
        <footer>© City News · Privacy · Terms</footer>
        <form><input name="q"><button>Search</button></form>
        <div style="display:none">hidden tracking text</div>
        </body></html>
    """.trimIndent()

    @Test fun theArticleIsKeptAndThePageFurnitureDropped() {
        val text = read(newsPage).text
        assertTrue(text, text.contains("The council voted on Tuesday"))
        assertTrue(text, text.contains("We finally have a way home."))
        for (furniture in listOf("Sport", "Politics", "We use cookies", "Share on Facebook", "First comment", "Most read",
                "Another story", "tram strike", "© City News", "Search", "hidden tracking"))
            assertFalse("«$furniture» is page furniture: $text", text.contains(furniture))
    }

    @Test fun thePageKeepsItsStructureAsMarkdown() {
        val text = read(newsPage).text
        assertTrue(text, text.startsWith("# Night buses reach the river districts"))
        assertTrue(text, text.contains("\n\n## What changes\n\n"))
        assertTrue(text, text.contains("- Three new routes from **1 December**\n- Buses every 30 minutes\n  - until 4:00 on weekdays"))
        assertTrue(text, text.contains("3. Third step\n4. Fourth step"))
        assertTrue(text, text.contains("| Route | First bus |\n| --- | --- |\n| N1 \\| river | 00:15 |\n| N2 | 00:40 |"))
        assertTrue(text, text.contains("> We finally have a way home."))
        assertTrue(text, text.contains("```kotlin\nval x = 1\nprintln(x)\n```"))
        assertTrue(text, text.contains("Read the [council decision](https://news.example.org/docs/decision.pdf), not this; see `N1`."))
        assertFalse("never a javascript: address", text.contains("javascript:"))
        assertFalse("paragraphs are apart, never three newlines", text.contains("\n\n\n"))
    }

    @Test fun whatThePageDeclaresAboutItselfIsItsMeta() {
        val page = read(newsPage)
        val meta = page.meta
        assertEquals("Night buses reach the river districts", meta.getString("title"))
        assertEquals("Iryna Koval, Taras Bilyk", meta.getString("author"))
        assertEquals("2026-11-04T08:00:00+02:00", meta.getString("published"))
        assertEquals("2026-11-04T10:30:00+02:00", meta.getString("modified"))
        assertEquals("City News", meta.getString("publisher"))
        assertEquals("The council extends the network.", meta.getString("description"))
        assertEquals("City News", meta.getString("site"))
        assertEquals("https://news.example.org/2026/11/story", meta.getString("canonical"))
        assertEquals("uk", meta.getString("lang"))
        assertEquals("the page's date is its publication", "2026-11-04T08:00:00+02:00", page.date)
        assertEquals("Night buses — City News", page.title)
        assertEquals("a readable page has no note", "", page.note)
    }

    @Test fun aProductAndARecipeGiveTheirFacts() {
        val product = read("""<html><head><script type="application/ld+json">[{"@type":"Product","name":"Robot vacuum R7","brand":{"@type":"Brand","name":"Clean"},
            "sku":"R7-2026","offers":{"@type":"Offer","price":"299.00","priceCurrency":"EUR","availability":"https://schema.org/InStock"},
            "aggregateRating":{"ratingValue":"4.6","reviewCount":"812"}}]</script></head><body><main><h1>Robot vacuum R7</h1><p>$longParagraph</p><p>$longParagraph</p></main></body></html>""").meta
            .getJSONObject("product")
        assertEquals("Robot vacuum R7", product.getString("name"))
        assertEquals("Clean", product.getString("brand"))
        assertEquals("299.00", product.getString("price"))
        assertEquals("EUR", product.getString("currency"))
        assertEquals("InStock", product.getString("availability"))
        assertEquals("4.6", product.getString("rating"))
        assertEquals("812", product.getString("reviews"))

        val recipe = read("""<html><head><script type="application/ld+json">{"@type":["Recipe"],"name":"Borscht","totalTime":"PT2H","recipeYield":["6"],
            "recipeIngredient":["2 beets","1 cabbage"],"recipeInstructions":[{"@type":"HowToStep","text":"Boil the broth."},
            {"@type":"HowToSection","itemListElement":[{"@type":"HowToStep","text":"Add the beets."}]}]}</script></head><body><p>x</p></body></html>""").meta
            .getJSONObject("recipe")
        assertEquals("Borscht", recipe.getString("name"))
        assertEquals("PT2H", recipe.getString("total_time"))
        assertEquals("6", recipe.getString("yield"))
        assertEquals(listOf("2 beets", "1 cabbage"), (0 until 2).map { recipe.getJSONArray("ingredients").getString(it) })
        assertEquals(listOf("Boil the broth.", "Add the beets."), (0 until 2).map { recipe.getJSONArray("steps").getString(it) })
    }

    @Test fun aBrokenJsonLdIsSkippedNeverAFailure() {
        val page = read("""<html><head><title>T</title><script type="application/ld+json">{"@type":"NewsArticle", "headline": </script>
            <meta property="og:description" content="D"></head><body><article><p>$longParagraph</p></article></body></html>""")
        assertEquals("D", page.meta.getString("description"))
        assertFalse(page.meta.has("title"))
        assertTrue(page.text.contains("The council voted"))
    }

    @Test fun withoutAMarkTheDensestBlockIsTheContent() {
        val text = read("""<html><body>
            <div class="top"><a href="/1">Home</a> <a href="/2">News</a> <a href="/3">Video</a> <a href="/4">Podcasts</a></div>
            <div class="left-col"><a href="/5">A link list item with a long title one</a><br><a href="/6">A link list item with a long title two</a></div>
            <div class="post-body has-sidebar"><p>$longParagraph</p><p>$longParagraph Again.</p><p>A third paragraph that is long enough to be counted as prose.</p></div>
            </body></html>""").text
        assertTrue(text, text.startsWith("The council voted"))
        assertFalse(text, text.contains("Podcasts"))
        assertFalse(text, text.contains("link list item"))
    }

    @Test fun aListOfTeasersIsReadWhole() {
        val teasers = (1..8).joinToString("") { "<article><h2>Story $it</h2><p>Teaser $it of a story that is long enough to be prose here.</p></article>" }
        val text = read("<html><body><main>$teasers</main></body></html>").text
        assertTrue(text, (1..8).all { text.contains("## Story $it") })
        val loose = read("<html><body>$teasers</body></html>").text
        assertTrue("a teaser alone is no article: $loose", (1..8).all { loose.contains("## Story $it") })
    }

    @Test fun aPageWithoutTextSaysWhy() {
        val consent = read("""<html><body><div class="cookie-consent-wall">This site uses cookies. To continue you need to accept all cookies and tracking by our partners.</div><p>Hi</p></body></html>""")
        assertTrue(consent.note, consent.note.contains("cookie consent"))
        val paywall = read("""<html><head><script type="application/ld+json">{"@type":"NewsArticle","headline":"H","isAccessibleForFree":false}</script></head>
            <body><article><p>The first lines of the story, as many as the site shows to everyone.</p><div class="paywall">Subscribe to read</div></article></body></html>""")
        assertTrue(paywall.note, paywall.note.contains("paywall"))
        val app = read("""<html><head><script id="__NEXT_DATA__" type="application/json">{"props":{}}</script></head><body><div id="__next"></div><noscript>You need to enable JavaScript to run this app.</noscript></body></html>""")
        assertTrue(app.note, app.note.contains("JavaScript"))
        assertEquals("FlaK writes nothing in the page's place", "", app.text)
        val empty = read("<html><body></body></html>")
        assertEquals("The page has no readable text.", empty.note)
        val little = read("<html><body><p>Just a line.</p></body></html>")
        assertEquals("The page has little readable text.", little.note)
        // A long free article with a paywall class elsewhere still says it may be partly closed; a plain long page says nothing.
        assertEquals("", read("<html><body><article><p>$longParagraph</p><p>$longParagraph</p><p>$longParagraph</p></article></body></html>").note)
    }

    @Test fun theModelGetsMetaAndNoteWithTheFirstPartOnly() {
        val page = PageReader.extract(newsPage.toByteArray(), "text/html; charset=utf-8".toMediaType(), "story", "https://news.example.org/2026/11/story", null)
        val first = page.slice(0)
        assertEquals("uk", first.getJSONObject("meta").getString("lang"))
        assertFalse(first.has("note"))
        assertFalse("the next part carries the text only", page.slice(10).has("meta"))
        val bare = PageReader.extract("<html><body></body></html>".toByteArray(), "text/html".toMediaType(), "x", "https://x.org/", null).slice(0)
        assertEquals("The page has no readable text.", bare.getString("note"))
        assertFalse("no empty meta", bare.has("meta"))
    }

    @Test fun pagesAndFilesAreAskedForAsABrowserDoes() {
        val request = Request.Builder().url("https://example.org/").browser().build()
        assertEquals(PageReader.BROWSER_AGENT, request.header("User-Agent"))
        assertTrue(request.header("User-Agent")!!.contains("Mobile Safari"))
        assertFalse("never FlaK's own name", request.header("User-Agent")!!.contains("FlaK"))
        assertTrue(request.header("Accept")!!.startsWith("text/html"))
        assertNull("no cookie of any kind", request.header("Cookie"))
        assertEquals("uk-UA,uk;q=0.9,en;q=0.8", PageReader.acceptLanguage(Locale.forLanguageTag("uk-UA")))
        assertEquals("ru,en;q=0.8", PageReader.acceptLanguage(Locale.forLanguageTag("ru")))
        assertEquals("en-GB,en;q=0.9", PageReader.acceptLanguage(Locale.forLanguageTag("en-GB")))
        assertEquals("en", PageReader.acceptLanguage(Locale.forLanguageTag("en")))
    }

    @Test fun aLargePageIsReadQuickly() {
        val body = (1..10000).joinToString("") { "<div class=\"row-$it\"><p>$longParagraph <a href=\"/l$it\">link $it</a></p><span class=\"tag\">t$it</span></div>" }
        val html = "<html><body><main>$body</main></body></html>"
        assertTrue(html.length > 2_000_000)
        read(html)
        val started = System.nanoTime()
        val text = read(html).text
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("read in ${ms} ms", ms < 1500)
        assertTrue(text.contains("[link 10000](https://news.example.org/l10000)"))
    }

    // ----- iteration 1 (the independent review of 8.3.2) -----

    private val prose = (1..5).joinToString("") { "<p>$longParagraph Paragraph $it.</p>" }

    @Test fun aFurnitureWordInsideALayoutClassNeverDropsTheArticle() {
        for (wrapper in listOf("post-sidebar-layout", "page-has-sidebar", "layout--with-ads", "tags-and-content", "content_share_wrap"))
            assertTrue("class «$wrapper»", read("<html><body><div class=\"$wrapper\">$prose</div></body></html>").text.contains("Paragraph 5."))
        assertTrue(read("<html><body><div id=\"main-menu-wrapper\">$prose</div></body></html>").text.contains("Paragraph 5."))
        // A block named as furniture that holds most of the page is the page, not furniture.
        assertTrue(read("<html><body><div class=\"sidebar\">$prose</div><div class=\"menu\"><a href=\"/\">Home</a></div></body></html>").text.contains("Paragraph 5."))
        // A BEM body block inside a marked article stays.
        assertTrue(read("<html><body><article><h1>T</h1><div class=\"article__body article--has-share\">$prose</div></article></body></html>").text.contains("Paragraph 5."))
        assertEquals("", read("<html><body><div class=\"post-sidebar-layout\">$prose</div></body></html>").note)
    }

    @Test fun aPageInsideAFormOrAHeaderIsStillRead() {
        val aspNet = read("<html><body><form id=\"aspnetForm\" method=\"post\"><input type=\"hidden\" name=\"__VIEWSTATE\"><div class=\"page\">$prose</div><input type=\"submit\" value=\"Go\"></form></body></html>")
        assertTrue(aspNet.text, aspNet.text.contains("Paragraph 5."))
        assertTrue(read("<html><body><header><div>$prose</div></header></body></html>").text.contains("Paragraph 5."))
        assertFalse("a small search form is still no content", read("<html><body>$prose<form><label>Search the site for anything</label><input></form></body></html>").text.contains("Search the site"))
    }

    @Test fun aThreadOfPostsIsReadWholeNotItsLongestPost() {
        val posts = (1..3).joinToString("") { "<div class=\"post\"><div class=\"author\">user$it</div><div class=\"message\"><p>Post $it: $longParagraph</p><p>More from post $it, long enough to be prose in a forum.</p></div></div>" }
        val page = read("<html><body><div class=\"nav-links\"><a href=\"/f\">Forum</a></div><div class=\"thread\">$posts</div></body></html>")
        assertTrue(page.text, (1..3).all { page.text.contains("Post $it:") })
        assertEquals("", page.note)
    }

    @Test fun hostileTextNeverStallsTheReader() {
        val started = System.nanoTime()
        read("<html><body><noscript>" + "enable ".repeat(50_000) + "</noscript><p>x</p></body></html>")
        read("<html><body><div id=\"" + "a-".repeat(48_000) + "\n\">x</div><div class=\"" + "x_".repeat(48_000) + "\">y</div></body></html>")
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("hostile classes and noscript read in $ms ms", ms < 1500)
    }

    @Test fun deepNestingIsReadWithoutOverflowOrQuadraticTime() {
        val started = System.nanoTime()
        for ((open, close) in listOf("<span>" to "</span>", "<b>" to "</b>", "<ul><li>" to "</li></ul>", "<blockquote>" to "</blockquote>", "<div><p>x</p>" to "</div>")) {
            val html = "<html><body><article>" + open.repeat(5000) + "deep text here" + close.repeat(5000) + "</article></body></html>"
            val text = read(html).text
            assertTrue("$open: ${text.takeLast(80)}", text.contains("deep text here"))
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("5000 levels read in $ms ms", ms < 3000)
    }

    @Test fun aFootnoteAnchorIsText() {
        val text = read("<html><body><article><p>London has 2,952,301 people<sup><a href=\"#cite_note-1\">[1]</a></sup>.</p>$prose</article></body></html>").text
        assertTrue(text, text.contains("2,952,301 people[1]."))
    }

    @Test fun aSpannedCellKeepsTheColumnsInPlace() {
        val text = read("<html><body><table><tr><th>Name</th><th>Q1</th><th>Q2</th></tr><tr><td>Total</td><td colspan=\"2\">12</td></tr><tr><td>A</td><td>5</td><td>7</td></tr></table>$prose</body></html>").text
        assertTrue(text, text.contains("| Name | Q1 | Q2 |\n| --- | --- | --- |\n| Total | 12 |  |\n| A | 5 | 7 |"))
    }

    @Test fun aWordPaywallInAFreePagesClassIsNoPaywall() {
        assertEquals("", read("<html><body><div class=\"no-paywall-banner\"></div><article>$prose</article></body></html>").note)
        assertTrue(read("<html><body><article><p>Only the first lines here.</p><div class=\"paywall-overlay\">Subscribe</div></article></body></html>").note.contains("paywall"))
    }

    // ----- iteration 2 -----

    private val chromeLinks = (1..12).joinToString(" ") { "<a href=\"/s$it\">Section $it</a>" }

    @Test fun unnamedPageChromeNeverJoinsTheArticle() {
        val page = read("""<html><body><div class="wrap">
            <div class="site-top"><a href="/">Logo</a> $chromeLinks</div>
            <div class="content-area"><div class="entry">$prose</div></div>
            <div class="col-right"><h3>About the author</h3><p>Ira writes about cities.</p><ul><li><a href="/p1">Popular one</a></li><li><a href="/p2">Popular two</a></li></ul></div>
            <div id="respond"><h3>Leave a reply</h3><p>Your email address will not be published. Required fields are marked.</p></div>
            <div class="site-bottom">© 2026 City News. All rights reserved. $chromeLinks</div>
            </div></body></html>""")
        assertTrue(page.text, page.text.contains("Paragraph 5."))
        for (chrome in listOf("Section 1", "About the author", "Popular one", "Leave a reply", "All rights reserved"))
            assertFalse("«$chrome»: ${page.text}", page.text.contains(chrome))
    }

    @Test fun aBigFooterOrNavOfLinksIsNoContent() {
        val links = (1..120).joinToString(" ") { "<a href=\"/f$it\">Footer link number $it</a>" }
        val page = read("<html><body><nav>$links</nav><article><p>$longParagraph</p><p>$longParagraph Second.</p></article><footer>$links</footer></body></html>")
        assertTrue(page.text, page.text.contains("Second."))
        assertFalse(page.text, page.text.contains("Footer link number"))
    }

    @Test fun aCommentOrATeaserMarkedAsArticleNeverReplacesThePost() {
        val wordpress = read("""<html><body><div class="post-body">$prose</div>
            <ol class="comment-list"><li><article class="comment-body"><p>${"A long comment by a reader that says a lot of things. ".repeat(12)}</p></article></li></ol></body></html>""")
        assertTrue(wordpress.text, wordpress.text.contains("Paragraph 5."))
        assertFalse(wordpress.text, wordpress.text.contains("A long comment"))
        val teaser = read("""<html><body><div class="story">$prose</div><div class="more"><article><h3>Another story</h3><p>${"Teaser of another story with a long line of text. ".repeat(10)}</p></article></div></body></html>""")
        assertTrue(teaser.text, teaser.text.contains("Paragraph 5."))
    }

    @Test fun aHeadlineInABannerOfTheArticleStays() {
        val text = read("<html><body><article><div class=\"banner\"><h1>The headline</h1></div>$prose</article></body></html>").text
        assertTrue(text, text.startsWith("# The headline"))
    }

    @Test fun deeplyNestedSignalsAreReadOnce() {
        val started = System.nanoTime()
        read("<html><body>" + "<div id=\"root\">".repeat(20_000) + "x" + "</div>".repeat(20_000) + "</body></html>")
        read("<html><body>" + "<i class=\"cookie\">".repeat(20_000) + "x" + "</i>".repeat(20_000) + "</body></html>")
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("read in $ms ms", ms < 2000)
    }

    // ----- iteration 3 -----

    @Test fun aFormAroundTheWholePageIsKeptWhateverItsMenu() {
        val menu = (1..100).joinToString(" ") { "<a href=\"/m$it\">Menu entry number $it</a>" }
        val page = read("<html><body><form id=\"aspnetForm\"><div class=\"top-links\">$menu</div><div class=\"body-text\">$prose</div></form></body></html>")
        assertTrue(page.text, page.text.contains("Paragraph 5."))
        assertEquals("", page.note)
        val index = (1..60).joinToString("") { "<li><a href=\"/d$it\">Document $it of the registry</a></li>" }
        val registry = read("<html><body><header><h1>Registry</h1><ul>$index</ul></header></body></html>")
        assertTrue("a page that is a link index is read: ${registry.text}", registry.text.contains("Document 60 of the registry"))
    }

    @Test fun theInnermostMarkHoldingTheArticleIsTheContent() {
        val teasers = (1..6).joinToString("") { "<p><a href=\"/t$it\">Teaser link number $it with a title</a></p>" }
        val text = read("<html><body><main><article>$prose</article><section class=\"more-from\">$teasers</section></main></body></html>").text
        assertTrue(text, text.contains("Paragraph 5."))
        assertFalse(text, text.contains("Teaser link"))
    }

    @Test fun anUnnamedDiscussionUnderThePostIsNoPartOfIt() {
        val replies = (1..8).joinToString("") { "<div class=\"reply\"><p>Reply $it: ${"I think so too, and here is why at some length. ".repeat(2)}</p></div>" }
        val text = read("<html><body><div class=\"post\">$prose</div><div id=\"discussion\">$replies</div></body></html>").text
        assertTrue(text, text.contains("Paragraph 5."))
        assertFalse(text, text.contains("Reply 1:"))
    }

    // ----- iteration 4 -----

    private fun paragraphs(tag: String, n: Int) =
        (1..n).joinToString("") { "<p>$tag paragraph $it with real words that a reader wants to read and keep in the text.</p>" }

    @Test fun aSmallerMarkBesideTheStoryNeverReplacesIt() {
        val two = read("<html><body><article>${paragraphs("MAIN", 12)}</article><article>${paragraphs("NEXT", 6)}</article></body></html>").text
        assertTrue(two, two.contains("MAIN paragraph 12"))
        val bio = read("<html><body><div class=\"post\">${paragraphs("MAIN", 8)}</div><article class=\"author-bio\">${paragraphs("BIO", 4)}</article></body></html>").text
        assertTrue(bio, bio.contains("MAIN paragraph 8"))
        assertFalse(bio, bio.contains("BIO"))
    }

    @Test fun aFooterOfLegalProseNeverBeatsAShortArticle() {
        val marked = read("<html><body><article><h1>Press release</h1>${paragraphs("NEWS", 4)}</article><footer>${paragraphs("LEGAL", 4)}</footer></body></html>").text
        assertTrue(marked, marked.contains("NEWS paragraph 4"))
        assertFalse(marked, marked.contains("LEGAL"))
        val unmarked = read("<html><body><div class=\"story\">${paragraphs("NEWS", 5)}</div><footer>${paragraphs("LEGAL", 3)}</footer></body></html>").text
        assertTrue(unmarked, unmarked.contains("NEWS paragraph 5"))
        assertFalse(unmarked, unmarked.contains("LEGAL"))
        val long = read("<html><body><article><h1>Results</h1>${paragraphs("NEWS", 3)}</article><footer><div class=\"legal\">${paragraphs("LEGAL", 8)}</div></footer></body></html>").text
        assertTrue(long, long.contains("NEWS paragraph 3"))
        assertFalse(long, long.contains("LEGAL"))
    }

    @Test fun theArticleBodyKeepsItsHeadline() {
        val text = read("<html><body><article><header><h1>The headline</h1><p class=\"byline\">By Ira</p></header><div itemprop=\"articleBody\">${paragraphs("BODY", 6)}</div></article></body></html>").text
        assertTrue(text, text.startsWith("# The headline"))
        assertTrue(text, text.contains("BODY paragraph 6"))
    }

    // ----- iteration 5 -----

    @Test fun aQuestionAndItsLongerAnswerAreReadTogether() {
        val exchange = read("""<html><body><div class="top-bar"><a href="/">Home</a> $chromeLinks</div>
            <div id="content"><div id="mainbar"><h1>How do I fix my bike?</h1>
            <div class="question"><div class="post-text">${paragraphs("Q", 3)}</div></div>
            <div id="answers"><div class="answer"><div class="post-text">${paragraphs("A", 8)}</div></div></div>
            </div></div></body></html>""").text
        assertTrue(exchange, exchange.contains("# How do I fix my bike?"))
        assertTrue(exchange, exchange.contains("Q paragraph 1"))
        assertTrue(exchange, exchange.contains("A paragraph 8"))
        assertFalse(exchange, exchange.contains("Section 1"))
        val posts = read("<html><body><main><h1>Thread</h1><article>${paragraphs("FIRST", 2)}</article><article>${paragraphs("REPLY", 7)}</article></main></body></html>").text
        assertTrue(posts, posts.contains("FIRST paragraph 1") && posts.contains("REPLY paragraph 7"))
    }

    @Test fun deeplyNestedFramesAndMarksAreReadInLinearTime() {
        val started = System.nanoTime()
        for (tag in listOf("aside", "footer", "nav", "article"))
            read("<html><body>" + "<$tag>".repeat(20_000) + "x" + "</$tag>".repeat(20_000) + "</body></html>")
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("read in $ms ms", ms < 3000)
    }

    // ----- iteration 6 (the user's «1») -----

    @Test fun aShortQuestionBesideLongAnswersStays() {
        for ((q, answers) in listOf(1 to listOf(6, 2), 1 to listOf(10, 4), 2 to listOf(10), 1 to listOf(3, 3))) {
            val html = "<html><body><div id=\"mainbar\"><h1>The question title</h1><div class=\"question\"><div class=\"post-text\">${paragraphs("Q", q)}</div></div>" +
                "<div id=\"answers\"><h2>Answers</h2>" + answers.mapIndexed { i, n -> "<div class=\"answer\"><div class=\"post-text\">${paragraphs("A$i", n)}</div></div>" }.joinToString("") +
                "</div></div></body></html>"
            val text = read(html).text
            assertTrue("$q/$answers: $text", text.contains("# The question title"))
            assertTrue("$q/$answers: $text", text.contains("Q paragraph $q"))
            assertTrue("$q/$answers: $text", text.contains("A0 paragraph ${answers[0]}"))
        }
    }
}
