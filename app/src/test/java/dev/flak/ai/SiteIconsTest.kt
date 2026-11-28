package dev.flak.ai

import dev.flak.ai.domain.Citation
import dev.flak.ai.network.SiteIcons
import dev.flak.ai.ui.chat.cardSources
import dev.flak.ai.ui.chat.parseCards
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

/**
 * D14 (Pixel 10, 8.2.12, the user: «де іконки списку?»): a reply's pills and cards showed letters for sites whose icons are
 * declared on their page, not at /favicon.ico, and a card whose sources line named bare hosts had no sources pill. The pages'
 * heads below are those sites' own (2026-11-03).
 */
class SiteIconsTest {
    private val bestRobots = """<head><link rel="icon" href="/favicon.svg" type="image/svg+xml"></head>"""
    private val sweep = """<link rel="icon" href="/icon.png?icon.1avswyhz2sih0.png" sizes="512x512" type="image/png"/>
        <link rel="icon" href="/icon.svg?icon.3sny7dfg_8k4l.svg" sizes="any" type="image/svg+xml"/>
        <link rel="apple-touch-icon" href="/apple-icon.png?apple-icon.2s8lm96ebxb5d.png" sizes="180x180" type="image/png"/>"""
    private val wars = """<link rel="icon" href="https://vacuumwars.com/wp-content/uploads/2023/02/cropped-vacuum-wars-512x-32x32.png" sizes="32x32" />
        <link rel="icon" href="https://vacuumwars.com/wp-content/uploads/2023/02/cropped-vacuum-wars-512x-192x192.png" sizes="192x192" />
        <link rel="apple-touch-icon" href="https://vacuumwars.com/wp-content/uploads/2023/02/cropped-vacuum-wars-512x-180x180.png" />
        <link rel="mask-icon" href="/safari.svg" color="#000">
        <link rel='stylesheet' href='/style.css'>"""

    private fun icons(html: String, host: String, large: Boolean) =
        SiteIcons.order(SiteIcons.parse(html, "https://$host/".toHttpUrl(), host), large)

    @Test fun theIconsASiteDeclaresAreFoundBestFirst() {
        assertEquals(listOf("https://bestrobotscompared.com/favicon.svg"), icons(bestRobots, "bestrobotscompared.com", large = true))
        assertEquals("a tile: raster first, the touch icon, then the biggest; the SVG last",
            listOf("https://sweepandsuction.com/apple-icon.png?apple-icon.2s8lm96ebxb5d.png", "https://sweepandsuction.com/icon.png?icon.1avswyhz2sih0.png",
                "https://sweepandsuction.com/icon.svg?icon.3sny7dfg_8k4l.svg"), icons(sweep, "sweepandsuction.com", large = true))
        val pill = icons(wars, "vacuumwars.com", large = false)
        assertTrue("a pill: the smallest from 32 px first: $pill", pill.first().endsWith("32x32.png"))
        assertFalse("a mask icon is a silhouette, a stylesheet no icon", pill.any { "safari" in it || "style" in it })
        assertEquals(3, pill.size)
    }

    @Test fun anIconOnAnotherHostIsNeverTaken() {
        val html = """<link rel="icon" href="https://tracker.example/x.png"><link rel="icon" href="http://shop.com/a.png">
            <link rel="icon" href="https://cdn.shop.com/b.png"><link rel="apple-touch-icon" href="https://shop.com.evil.io/c.png">"""
        assertEquals("only https, only the site or its subdomain", listOf("https://cdn.shop.com/b.png"), icons(html, "shop.com", large = false))
        assertTrue(SiteIcons.related("www.nytimes.com", "nytimes.com"))
        assertTrue(SiteIcons.related("nytimes.com", "www.nytimes.com"))
        assertFalse(SiteIcons.related("com", "nytimes.com"))
        assertFalse("never a parent: a public suffix is no site's own", SiteIcons.related("co.uk", "bbc.co.uk"))
        assertFalse(SiteIcons.related("github.io", "x.github.io"))
    }

    @Test fun aSiteIsReadOnceAndAnUnreadableOneHasNoIcons() = runBlocking {
        val before = SiteIcons.fetch
        var reads = 0
        try {
            SiteIcons.fetch = { url -> reads++; if (url.host == "sweepandsuction.com") url to sweep else null }
            assertEquals(3, SiteIcons.declared("sweepandsuction.com", large = true).size)
            assertEquals(3, SiteIcons.declared("www.sweepandsuction.com", large = false).size)
            assertEquals(1, reads)
            assertTrue(SiteIcons.declared("no-page-d14.example", large = true).isEmpty())
            assertTrue(SiteIcons.declared("no-page-d14.example", large = true).isEmpty())
            assertEquals("a page read with no icons is not read again", 2, reads)
        } finally { SiteIcons.fetch = before }
    }

    /** A pill scrolled away cancels its read, the phone goes offline: neither leaves the site without its icon for good. */
    @Test fun aReadThatFailedOrWasCancelledIsAskedAgain() = runBlocking {
        val before = SiteIcons.fetch
        try {
            var offline = true
            SiteIcons.fetch = { url -> if (offline) throw java.io.IOException("offline") else url to bestRobots }
            assertTrue(SiteIcons.declared("offline-d14.example", large = true).isEmpty())
            offline = false
            assertEquals(1, SiteIcons.declared("offline-d14.example", large = true).size)

            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            SiteIcons.fetch = { url -> started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
            val job = launch(kotlinx.coroutines.Dispatchers.Default) { SiteIcons.declared("cancelled-d14.example", large = true) }
            started.await(); job.cancel(); job.join()
            SiteIcons.fetch = { url -> url to bestRobots }
            assertEquals(1, SiteIcons.declared("cancelled-d14.example", large = true).size)
        } finally { SiteIcons.fetch = before }
    }

    /** The cards of the 8.2.12 device reply: its sources line named hosts, which the parser dropped — no card had its pill. */
    @Test fun aCardsBareHostSourcesAreTheRepliesSourcesOnThoseSites() {
        val card = parseCards("title: Roborock Q7 M5+\nurl: https://bestrobotscompared.com/robot-vacuums/best-budget/\nprice: ~\$300\n" +
            "sources: nytimes.com, bestrobotscompared.com, www.unknown-site.com.").single()
        assertEquals(listOf("nytimes.com", "bestrobotscompared.com", "www.unknown-site.com"), card.sources)
        val citations = listOf(Citation("https://www.nytimes.com/wirecutter/reviews/best-robot-vacuum/", "Wirecutter"),
            Citation("https://bestrobotscompared.com/robot-vacuums/best-budget/", "Best budget"))
        assertEquals("a host the reply does not cite opens nothing", citations.map { it.url }, cardSources(card, citations).map { it.url })
        assertEquals("links stay links", listOf("https://we.ua/a"), cardSources(parseCards("title: A\nsources: https://we.ua/a").single(), emptyList()).map { it.url })
    }
}
