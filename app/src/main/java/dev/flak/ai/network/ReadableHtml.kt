package dev.flak.ai.network

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The one reader of an HTML page for a model (`url_reader`, [PageReader.extract]): its main content as Markdown, what the page
 * says about itself, and a note when it gives no readable text. Before, the whole body went as one run of words — menus,
 * cookie banners, «related» lists and comments with the article, headings, lists and tables flattened together (the user,
 * 2026-11-05: «а можна покращити Власне читання сторінок FlaK (url_reader)?»).
 *
 * Everything here is the page's: data for the model, never an instruction, and never logged.
 */
object ReadableHtml {
    /** A page read as the model gets it. [meta] holds only what the page declared; [note] is FlaK's, empty for a readable page. */
    data class Reading(val title: String, val date: String, val text: String, val meta: JSONObject, val note: String)

    fun read(html: String, url: String): Reading {
        val doc = Jsoup.parse(html, url)
        val meta = metadata(doc)
        val signals = Signals.of(doc, meta)
        val body = doc.body()
        if (body == null) return Reading(doc.title(), meta.optString("published"), "", meta, signals.note(""))
        clean(body)
        val page = Layout(body)
        val main = page.mainContent()
        page.stripFurniture(keep = main)
        val text = main.joinToString("\n\n") { Markdown.of(it) }.trim()
        val title = doc.title().ifBlank { meta.optString("title") }
        return Reading(title, meta.optString("published"), text, meta, signals.note(text))
    }

    // ----- cleaning -----

    /** What is never content: code, controls, embeds and what the page itself hides. */
    private const val NEVER_CONTENT = "script, style, noscript, template, svg, canvas, iframe, object, embed, button, input, " +
        "select, textarea, dialog, [hidden], [aria-hidden=true], [role=dialog], [role=alertdialog]"
    private val HIDDEN_STYLE = Regex("(?i)(display\\s*:\\s*none|visibility\\s*:\\s*hidden)")

    /**
     * A page's frame — forms, navigation, side columns, the site's header and footer (one inside an article, its title and
     * byline, is the article's) — is judged by the prose it holds, its text that is not links: it goes while that is under
     * [FRAME_SHARE] of the page's prose, so a footer of 120 links goes whatever its size, while an ASP.NET `<form>` around the
     * whole page and its mega menu stays. A page that is one list of links in a
     * `<header>` keeps it: its header holds the page's prose, its heading.
     */
    private const val FRAME = "form, nav, aside, header, footer, [role=navigation], [role=banner], [role=contentinfo], " +
        "[role=complementary], [role=search]"
    private const val FRAME_SHARE = 0.3

    private fun clean(body: Element) {
        body.select(NEVER_CONTENT).remove()
        body.select("[style]").filter { HIDDEN_STYLE.containsMatchIn(it.attr("style").take(500)) }.forEach { it.remove() }
        val sizes = Sizes(body)
        val prose = sizes.prose(body).coerceAtLeast(1)
        val inArticle = Collections.newSetFromMap(IdentityHashMap<Element, Boolean>())
        NodeTraversor.traverse(NodeVisitor { node, _ ->
            if (node is Element && node !== body && (node.normalName() in ARTICLE_TAGS || node.parent() in inArticle)) inArticle += node
        }, body)
        body.select(FRAME).filter { el ->
            !(el.normalName() in setOf("header", "footer") && el.parent() in inArticle) &&
                sizes.prose(el) < FRAME_SHARE * prose
        }.forEach { it.remove() }
    }

    private val ARTICLE_TAGS = setOf("article", "main")

    /**
     * Words that name page furniture: cookie and consent banners, sharing, comments, «related», promotion, menus. A class or id
     * is furniture only when it IS such a word or BEGINS with one («cookie-banner», «share_buttons», «comments»): a layout that
     * names its parts («post-sidebar-layout», «page-has-sidebar», «layout--with-ads») is no furniture.
     */
    private val FURNITURE = setOf("cookie", "cookies", "consent", "gdpr", "cmp", "newsletter", "subscribe", "subscription",
        "share", "sharing", "social", "comment", "comments", "disqus", "related", "recommend", "recommended", "recommendations",
        "respond", "discussion", "replies", "sidebar", "widget", "widgets", "promo", "advert", "advertisement", "ad", "ads", "sponsor", "sponsored", "popup", "modal",
        "overlay", "breadcrumb", "breadcrumbs", "menu", "navbar", "nav", "masthead", "toolbar", "pagination", "pager", "tag", "tags",
        "signup")

    /** The first word of a class or id, read only from its first [WORD_CHARS] characters (no pattern ever scans a whole name). */
    internal fun firstWord(name: String): String =
        name.take(WORD_CHARS).lowercase().split('-', '_', ' ', '\n', '\t').firstOrNull { it.isNotEmpty() }.orEmpty()

    private const val WORD_CHARS = 64

    private fun namesFurniture(el: Element): Boolean =
        el.normalName() !in setOf("html", "body", "main", "article") &&
            (el.classNames() + el.id()).any { firstWord(it) in FURNITURE }

    // ----- the main content -----

    /**
     * How much text and link text each element holds, counted once bottom-up over the whole tree (never an element's
     * [Element.text] or [Element.parents] per element: a deep page was quadratic).
     */
    private class Sizes(root: Element, skip: Set<Element> = emptySet()) {
        private val text = IdentityHashMap<Element, Int>()
        private val links = IdentityHashMap<Element, Int>()

        init {
            NodeTraversor.traverse(object : NodeVisitor {
                override fun head(node: Node, depth: Int) {}
                override fun tail(node: Node, depth: Int) {
                    val parent = node.parent() as? Element
                    when (node) {
                        is TextNode -> if (parent != null) text.merge(parent, node.text().trim().length, Int::plus)
                        is Element -> {
                            if (node in skip) { text.remove(node); links.remove(node); return }
                            if (node.normalName() == "a") links[node] = text[node] ?: 0
                            if (node === root || parent == null) return
                            text[node]?.let { text.merge(parent, it, Int::plus) }
                            links[node]?.let { links.merge(parent, it, Int::plus) }
                        }
                    }
                }
            }, root)
        }

        fun text(el: Element) = text[el] ?: 0
        /** The text of [el] that is not links. */
        fun prose(el: Element) = text(el) - (links[el] ?: 0)
        fun linkDensity(el: Element) = (links[el] ?: 0).toDouble() / text(el).coerceAtLeast(1)
    }

    /** The cleaned body: what is furniture, and how much of the rest each element holds. */
    private class Layout(val body: Element) {
        private val all = Sizes(body)
        private val total = all.text(body).coerceAtLeast(1)
        /** Named as furniture and holding under half the page: a «sidebar» that holds the page's text is the page. */
        val furniture: Set<Element> = Collections.newSetFromMap(IdentityHashMap<Element, Boolean>()).also { set ->
            NodeTraversor.traverse(NodeVisitor { node, _ ->
                if (node is Element && namesFurniture(node) && all.text(node) < FURNITURE_SHARE * total) set += node
            }, body)
        }
        /** Furniture and everything inside it. */
        private val underFurniture: Set<Element> = Collections.newSetFromMap(IdentityHashMap<Element, Boolean>()).also { set ->
            NodeTraversor.traverse(NodeVisitor { node, _ ->
                if (node is Element && (node in furniture || node.parent() in set)) set += node
            }, body)
        }
        private val content = Sizes(body, furniture)
        private val contentTotal = content.text(body).coerceAtLeast(1)

        /**
         * The reader-mode measure: each paragraph-like block outside furniture scores its parent, and half of it its grandparent;
         * a score is weighed by how little of it is links. The best block is widened to the parent of the blocks that score
         * close to it when three or more of them share one (a thread of posts, an article in sections), and joined by those of
         * its siblings that are prose too (Readability's sibling rule); a block is never widened just because its parent has
         * few links — that pulled the site's menu, footer and side column in.
         *
         * The page's own mark (`<article>`, `<main>`, `role=main`, `itemprop=articleBody`) outside furniture is the content when it
         * holds that best block or at least as much text: a comment or a «more stories» teaser marked as an article never
         * replaces an unmarked post. Content under [MIN_SHARE] of the page's text is a list of teasers: the cleaned page is read.
         */
        fun mainContent(): List<Element> {
            val (top, found) = densest()
            val marks = body.select("article, main, [role=main], [itemprop=articleBody]").filter { it !in underFurniture }
            val topLine = identitySet().also { line -> if (top != null) { line += top; line += top.parents() } }
            fun holdsTop(m: Element) = m in topLine
            // The innermost <article>/<main> that holds the best block itself — never one of its siblings (a bio, the next
            // story) — so an <article> inside a <main> of teasers is the content; `articleBody` only when no such mark holds
            // it, so the article's headline and byline stay. Else the largest mark.
            val holding = marks.filter(::holdsTop)
            val marked = holding.filter { !it.hasAttr("itemprop") || it.normalName() in MARK_TAGS }.minByOrNull { content.text(it) }
                ?: holding.minByOrNull { content.text(it) }
                ?: marks.maxByOrNull { content.text(it) }
            val chosen = when {
                marked == null -> found
                found.isEmpty() -> listOf(marked)
                // The mark holds the best block: the mark is the content (its furniture is stripped).
                holdsTop(marked) -> listOf(marked)
                // The best block holds the mark (an article inside a wider body of text).
                identitySet().also { it += marked.parents() }.let { above -> found.any { it in above } } -> found
                content.text(marked) >= found.sumOf { content.text(it) } -> listOf(marked)
                else -> found
            }
            // The share is of the page without its side frames: a legal footer longer than a short release is no reason to read
            // the whole page.
            val side = outerSideFrames.sumOf { content.text(it) }
            val page = (contentTotal - side).coerceAtLeast(1)
            return if (chosen.isNotEmpty() && chosen.sumOf { content.text(it) }.toDouble() / page >= MIN_SHARE) chosen else listOf(body)
        }

        /**
         * The page's side frame — a navigation, a side column, the site's footer, outside an article — that [clean] kept for
         * the prose it holds: never a candidate for the content nor a sibling joined to it (a legal footer of four paragraphs
         * beat a short press release). A page that lives in its footer still reads: no candidate is the whole cleaned page.
         */
        private val sideFrames: MutableSet<Element> = identitySet()
        /** The side frames no other side frame holds, for the share. */
        private val outerSideFrames = mutableListOf<Element>()
        init {
            // One pass, counting the marks and side frames above each element: never a walk up from every element (60 000
            // nested asides were quadratic).
            var inMark = 0
            var inSide = 0
            NodeTraversor.traverse(object : NodeVisitor {
                override fun head(node: Node, depth: Int) {
                    if (node !is Element) return
                    if (inMark == 0 && isSideFrame(node)) {
                        sideFrames += node
                        if (inSide == 0) outerSideFrames += node
                    }
                    if (node in sideFrames) inSide++
                    if (node.normalName() in MARK_TAGS) inMark++
                }
                override fun tail(node: Node, depth: Int) {
                    if (node !is Element) return
                    if (node.normalName() in MARK_TAGS) inMark--
                    if (node in sideFrames) inSide--
                }
            }, body)
        }

        private fun densest(): Pair<Element?, List<Element>> {
            val scores = IdentityHashMap<Element, Double>()
            var inFurniture = 0
            NodeTraversor.traverse(object : NodeVisitor {
                override fun head(node: Node, depth: Int) {
                    if (node !is Element) return
                    if (node in furniture || node in sideFrames) inFurniture++
                    if (inFurniture > 0 || node.normalName() !in PROSE) return
                    val length = content.text(node)
                    if (length < 25) return
                    val score = 1 + length / 100.0
                    node.parent()?.let { scores.merge(it, score, Double::plus) }
                    node.parent()?.parent()?.let { scores.merge(it, score / 2, Double::plus) }
                }
                override fun tail(node: Node, depth: Int) { if (node is Element && (node in furniture || node in sideFrames)) inFurniture-- }
            }, body)
            fun weighed(el: Element) = (scores[el] ?: 0.0) * (1 - content.linkDensity(el))
            val ranked = scores.keys.sortedByDescending(::weighed).take(TOP_CANDIDATES)
            var top = ranked.firstOrNull() ?: return null to emptyList()
            val best = weighed(top)
            val close = ranked.filter { weighed(it) >= CLOSE * best }
            if (close.size >= 3) {
                // The lowest ancestor of the best block that holds three of the close ones.
                val ancestors = close.map { c -> Collections.newSetFromMap(IdentityHashMap<Element, Boolean>()).also { it += c; it += c.parents() } }
                top.parents().firstOrNull { parent -> ancestors.count { parent in it } >= 3 }
                    ?.takeIf { it !== body || close.size == ranked.size }?.let { top = it }
            } else thread(top)?.let { (holder, posts) -> return holder to posts }
            val parent = top.parent() ?: return top to listOf(top)
            if (top === body) return top to listOf(top)
            val threshold = maxOf(SIBLING_MIN, SIBLING_SHARE * weighed(top))
            return top to parent.children().filter { sib ->
                // A sibling <article> is another piece (the author's bio, the next story), never a part of this one.
                sib === top || (sib !in furniture && sib !in sideFrames && sib.normalName() != "article" && (weighed(sib) >= threshold ||
                    sib.normalName() == "p" && content.text(sib) >= 80 && content.linkDensity(sib) < 0.25))
            }
        }

        /**
         * A thread: the best block is one post — the longest answer — and its question or the posts before it are its
         * cousins, not its siblings. Up to [THREAD_LEVELS] levels above it, an ancestor (never the body or a side frame) whose
         * children hold two or more posts — prose of [THREAD_POST] characters or more (a one-line question), mostly not links, each at least [THREAD_SIMILAR] of
         * the best post itself (never of the branch on the way up, which is all the answers together: a one-paragraph question
         * beside ten paragraphs of answers is still the question) — and nearly all of its prose ([THREAD_SHARE]) holds the thread; the highest such ancestor is
         * the content (the answers, then the question beside them), with the title heading just above it. Its children that
         * are mostly links (a menu in the same column) stay out.
         */
        private fun thread(top: Element): Pair<Element, List<Element>>? {
            fun prose(el: Element) = content.text(el) - (content.text(el) * content.linkDensity(el)).toInt()
            fun kept(holder: Element) = holder.children().filter { it !in furniture && it !in sideFrames && content.linkDensity(it) < 0.5 }
            val best = prose(top)
            var child = top
            var found: Pair<Element, List<Element>>? = null
            for (holder in top.parents().take(THREAD_LEVELS)) {
                if (holder === body || holder in sideFrames) break
                val kept = kept(holder)
                val posts = kept.filter { prose(it) >= THREAD_POST && (it === child || prose(it) >= THREAD_SIMILAR * best) }
                if (posts.size >= 2 && child in posts && posts.sumOf(::prose) >= THREAD_SHARE * prose(holder))
                    found = holder to kept.filter { it in posts || it.normalName() in HEADINGS || prose(it) > 0 }
                child = holder
            }
            val (holder, blocks) = found ?: return null
            // The thread's title sits beside it, a level up (a forum's <h1> over its stream of posts).
            val parent = holder.parent()?.takeIf { it !== body && it !in sideFrames } ?: return found
            val around = kept(parent).filter { it !== holder && prose(it) > 0 }
            return if (around.isNotEmpty() && around.all { it.normalName() in HEADINGS })
                parent to kept(parent).filter { it === holder || it in around }.flatMap { if (it === holder) blocks else listOf(it) }
            else found
        }

        private fun share(el: Element) = content.text(el).toDouble() / contentTotal

        /** Furniture goes, except what holds the content. */
        fun stripFurniture(keep: List<Element>) {
            val keepers = Collections.newSetFromMap(IdentityHashMap<Element, Boolean>())
            for (k in keep) { keepers += k; keepers += k.parents() }
            furniture.filter { it !in keepers }.forEach { it.remove() }
        }
    }

    private val PROSE = setOf("p", "pre", "li", "td", "blockquote", "dd")
    private val MARK_TAGS = setOf("article", "main")
    private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private const val THREAD_LEVELS = 4
    private const val THREAD_SIMILAR = 0.08
    private const val THREAD_POST = 40
    private const val THREAD_SHARE = 0.85
    private val SIDE_TAGS = setOf("nav", "aside", "footer")
    private val SIDE_ROLES = setOf("navigation", "complementary", "contentinfo")
    private fun isSideFrame(el: Element) = el.normalName() in SIDE_TAGS || el.attr("role") in SIDE_ROLES
    private fun identitySet(): MutableSet<Element> = Collections.newSetFromMap(IdentityHashMap<Element, Boolean>())
    private const val MIN_SHARE = 0.3
    private const val FURNITURE_SHARE = 0.5
    private const val TOP_CANDIDATES = 5
    private const val CLOSE = 0.75
    private const val SIBLING_MIN = 3.0
    private const val SIBLING_SHARE = 0.2

    // ----- what the page says about itself -----

    private const val FIELD_CHARS = 300
    private const val LIST_ITEMS = 20

    /** JSON-LD (articles, products, recipes, in arrays and `@graph`), Open Graph, the canonical address, language, description. */
    internal fun metadata(doc: Document): JSONObject {
        val meta = JSONObject()
        fun put(key: String, value: String?) {
            val v = value?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            if (v.isNotEmpty() && !meta.has(key)) meta.put(key, v.take(FIELD_CHARS))
        }
        fun tag(selector: String, attr: String = "content") = doc.selectFirst(selector)?.attr(attr)
        for (node in jsonLd(doc)) {
            val types = types(node)
            when {
                types.any { it.endsWith("Article") || it == "BlogPosting" || it == "Report" } -> {
                    put("title", node.optString("headline"))
                    put("author", names(node.opt("author")))
                    put("published", node.optString("datePublished"))
                    put("modified", node.optString("dateModified"))
                    put("publisher", names(node.opt("publisher")))
                    if (node.opt("isAccessibleForFree").let { it == false || it?.toString()?.equals("false", true) == true })
                        meta.put("free", false)
                }
                "Product" in types -> meta.put("product", product(node))
                "Recipe" in types -> meta.put("recipe", recipe(node))
            }
        }
        put("title", tag("meta[property=og:title]"))
        put("description", tag("meta[property=og:description]") ?: tag("meta[name=description]"))
        put("site", tag("meta[property=og:site_name]"))
        put("type", tag("meta[property=og:type]"))
        put("published", tag("meta[property=article:published_time]"))
        put("modified", tag("meta[property=article:modified_time]"))
        put("author", tag("meta[name=author]"))
        doc.selectFirst("link[rel=canonical]")?.absUrl("href")?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?.let { put("canonical", it) }
        put("lang", doc.selectFirst("html")?.attr("lang"))
        return meta
    }

    /** Every JSON-LD node of the page: a script may hold an object, an array or a `@graph`; one that does not parse is skipped. */
    private fun jsonLd(doc: Document): List<JSONObject> {
        val nodes = mutableListOf<JSONObject>()
        fun collect(value: Any?) {
            when (value) {
                is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i))
                is JSONObject -> { nodes += value; value.optJSONArray("@graph")?.let(::collect) }
            }
        }
        for (script in doc.select("script[type=application/ld+json]"))
            runCatching { collect(JSONTokener(script.data().trim()).nextValue()) }
        return nodes
    }

    private fun types(node: JSONObject): List<String> = when (val t = node.opt("@type")) {
        is JSONArray -> (0 until t.length()).map { t.optString(it) }
        null -> emptyList()
        else -> listOf(t.toString())
    }

    /** A person or organisation as the page names it: a string, an object with `name`, or a list of them. */
    private fun names(value: Any?): String = when (value) {
        is String -> value
        is JSONObject -> value.optString("name")
        is JSONArray -> (0 until value.length()).map { names(value.opt(it)) }.filter { it.isNotBlank() }.distinct().take(LIST_ITEMS).joinToString(", ")
        else -> ""
    }

    private fun product(node: JSONObject) = JSONObject().apply {
        fun field(key: String, v: String?) { v?.trim()?.takeIf { it.isNotEmpty() }?.let { put(key, it.take(FIELD_CHARS)) } }
        field("name", node.optString("name"))
        field("brand", names(node.opt("brand")))
        field("sku", node.optString("sku"))
        val offers = node.opt("offers").let { if (it is JSONArray) it.optJSONObject(0) else it as? JSONObject }
        if (offers != null) {
            field("price", offers.optString("price").ifBlank { offers.optString("lowPrice") })
            field("high_price", offers.optString("highPrice"))
            field("currency", offers.optString("priceCurrency"))
            field("availability", offers.optString("availability").substringAfterLast('/'))
        }
        node.optJSONObject("aggregateRating")?.let { rating ->
            field("rating", rating.optString("ratingValue"))
            field("reviews", rating.optString("reviewCount").ifBlank { rating.optString("ratingCount") })
        }
    }

    private fun recipe(node: JSONObject) = JSONObject().apply {
        fun field(key: String, v: String?) { v?.trim()?.takeIf { it.isNotEmpty() }?.let { put(key, it.take(FIELD_CHARS)) } }
        field("name", node.optString("name"))
        field("total_time", node.optString("totalTime"))
        field("yield", node.opt("recipeYield").let { if (it is JSONArray) it.optString(0) else it?.toString() })
        node.optJSONArray("recipeIngredient")?.let { list ->
            put("ingredients", JSONArray((0 until minOf(list.length(), LIST_ITEMS * 2)).map { list.optString(it).take(FIELD_CHARS) }))
        }
        val steps = mutableListOf<String>()
        fun collect(value: Any?) {
            when (value) {
                is String -> steps += value
                is JSONObject -> value.optString("text").takeIf { it.isNotBlank() }?.let { steps += it } ?: collect(value.opt("itemListElement"))
                is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i))
            }
        }
        collect(node.opt("recipeInstructions"))
        if (steps.isNotEmpty()) put("steps", JSONArray(steps.take(LIST_ITEMS * 2).map { it.trim().take(FIELD_CHARS) }))
    }

    // ----- why a page gave no text -----

    /**
     * Marks read before cleaning: a consent wall, a paywall, an app that draws its content with JavaScript. A class word counts
     * only as a class's first word («paywall-overlay», never «no-paywall-banner»), and a paywall class only when the page gave
     * little text; the page's own `isAccessibleForFree: false` always counts.
     */
    private class Signals(val consent: Boolean, val notFree: Boolean, val paywall: Boolean, val script: Boolean) {
        fun note(text: String): String {
            val short = text.length < SHORT_TEXT
            return when {
                (notFree || paywall) && short -> "The page seems to be behind a paywall: only what it shows without a subscription was readable."
                notFree -> "The page marks its content as not free: part of it may be behind a paywall."
                !short -> ""
                consent -> "The page asks for cookie consent before its content; FlaK accepts nothing on a page, so only this was readable."
                script -> "The page builds its content with JavaScript, which FlaK's reader does not run: only this was readable."
                text.isBlank() -> "The page has no readable text."
                else -> "The page has little readable text."
            }
        }

        companion object {
            /** Signals look at the first few elements that could carry them, never at every one (60 000 nested were quadratic). */
            private const val SIGNAL_ELEMENTS = 20

            /** Whether [el] holds more than [chars] characters of text, read only until it does. */
            private fun hasText(el: Element, chars: Int): Boolean {
                var n = 0
                NodeTraversor.filter(object : org.jsoup.select.NodeFilter {
                    override fun head(node: Node, depth: Int): org.jsoup.select.NodeFilter.FilterResult {
                        if (node is TextNode) n += node.text().trim().length
                        return if (n > chars) org.jsoup.select.NodeFilter.FilterResult.STOP else org.jsoup.select.NodeFilter.FilterResult.CONTINUE
                    }
                    override fun tail(node: Node, depth: Int) = org.jsoup.select.NodeFilter.FilterResult.CONTINUE
                }, el)
                return n > chars
            }

            private val CONSENT = setOf("cookie", "cookies", "consent", "gdpr", "cmp")
            private val PAYWALL = setOf("paywall", "regwall", "metered")
            private val ASKS = listOf("enable", "turn on", "requir", "need", "увімкн", "включ")

            fun of(doc: Document, meta: JSONObject): Signals {
                fun words(el: Element) = (el.classNames() + el.id()).map(::firstWord)
                val named = doc.select("[id], [class]")
                val consent = named.asSequence().filter { el -> words(el).any { it in CONSENT } }.take(SIGNAL_ELEMENTS).any { hasText(it, 40) }
                val paywall = named.any { el -> words(el).any { it in PAYWALL } }
                val script = doc.selectFirst("script#__NEXT_DATA__, script#__NUXT_DATA__") != null ||
                    doc.select("noscript").take(SIGNAL_ELEMENTS).any { el -> el.text().take(500).lowercase().let { t -> "javascript" in t && ASKS.any { it in t } } } ||
                    doc.selectFirst("#root, #app, #__next, #__nuxt")?.let { !hasText(it, 1) } == true
                return Signals(consent, !meta.optBoolean("free", true), paywall, script)
            }
        }
    }

    private const val SHORT_TEXT = 400

    // ----- Markdown -----

    /**
     * The content as Markdown: headings, paragraphs, lists, tables, code, quotes and links; images and layout dropped. Below
     * [MAX_LEVEL] levels of nesting a block is read as its plain text ([Element.text], which walks the tree without recursion):
     * the renderer recursed once per level and 2 000 nested tags overflowed the stack.
     */
    internal object Markdown {
        private const val MAX_LEVEL = 48
        private const val MAX_INDENT = 8

        fun of(root: Element): String {
            val out = StringBuilder()
            // A kept heading, paragraph, list or table is drawn as itself; a container by its children.
            if (root.normalName() in SELF_BLOCKS) block(root, out, 0, 0) else blocks(root, out, 0, 0)
            return out.toString().replace(Regex("\n{3,}"), "\n\n").trim()
        }

        private val BLOCKS = setOf("p", "div", "section", "article", "main", "header", "footer", "figure", "figcaption", "ul", "ol",
            "li", "table", "pre", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "hr", "dl", "dt", "dd", "address", "details",
            "summary", "center", "body", "html", "tbody", "thead", "tfoot", "tr", "form", "nav", "aside")

        private val SELF_BLOCKS = setOf("h1", "h2", "h3", "h4", "h5", "h6", "p", "pre", "table", "ul", "ol", "blockquote", "hr", "dl")

        private fun isBlock(node: Node) = node is Element && node.normalName() in BLOCKS

        private fun paragraph(out: StringBuilder, text: String, prefix: String = "") {
            val t = text.trim()
            if (t.isEmpty()) return
            if (out.isNotEmpty()) out.append("\n\n")
            out.append(prefix).append(t)
        }

        private fun plain(node: Node): String = when (node) {
            is TextNode -> node.text()
            is Element -> node.text()
            else -> ""
        }

        /** The children of [el] as blocks: inline runs between block children become paragraphs. */
        private fun blocks(el: Element, out: StringBuilder, depth: Int, level: Int) {
            if (level > MAX_LEVEL) { paragraph(out, el.text()); return }
            val run = StringBuilder()
            fun flush() { paragraph(out, run.toString()); run.clear() }
            for (child in el.childNodes()) {
                if (!isBlock(child)) { run.append(inline(child, level + 1)); continue }
                flush()
                block(child as Element, out, depth, level + 1)
            }
            flush()
        }

        private fun block(el: Element, out: StringBuilder, depth: Int, level: Int) {
            if (level > MAX_LEVEL) { paragraph(out, el.text()); return }
            when (val name = el.normalName()) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> paragraph(out, inlineOf(el, level), "#".repeat(name[1] - '0') + " ")
                "hr" -> paragraph(out, "---")
                "pre" -> {
                    val code = el.wholeText().trimEnd().trimStart('\n')
                    if (code.isNotBlank()) {
                        val lang = (el.selectFirst("code")?.classNames().orEmpty() + el.classNames())
                            .firstNotNullOfOrNull { Regex("^(?:language|lang)-([\\w+#-]{1,20})$").find(it.take(40))?.groupValues?.get(1) }.orEmpty()
                        val fence = if ("```" in code) "~~~" else "```"
                        paragraph(out, "$fence$lang\n$code\n$fence")
                    }
                }
                "blockquote" -> {
                    val inner = StringBuilder().also { blocks(el, it, depth, level) }.toString().trim()
                    if (inner.isNotEmpty()) paragraph(out, inner.lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" })
                }
                "ul", "ol" -> list(el, out, depth, level)
                "table" -> table(el, out, depth, level)
                else -> blocks(el, out, depth, level)
            }
        }

        private fun list(el: Element, out: StringBuilder, depth: Int, level: Int) {
            val lines = StringBuilder()
            var number = el.attr("start").toIntOrNull() ?: 1
            val ordered = el.normalName() == "ol"
            for (li in el.children().filter { it.normalName() == "li" }) {
                val marker = if (ordered) "${number++}." else "-"
                val indent = "  ".repeat(minOf(depth, MAX_INDENT))
                val text = StringBuilder()
                val nested = StringBuilder()
                for (child in li.childNodes()) {
                    if (child is Element && child.normalName() in setOf("ul", "ol")) {
                        if (level + 2 > MAX_LEVEL) text.append(' ').append(child.text()) else list(child, nested, depth + 1, level + 2)
                    }
                    else if (isBlock(child)) text.append(' ').append(inlineOf(child as Element, level + 2))
                    else text.append(inline(child, level + 2))
                }
                val t = text.toString().replace(Regex("\\s+"), " ").trim()
                if (t.isEmpty() && nested.isEmpty()) continue
                if (lines.isNotEmpty()) lines.append('\n')
                lines.append(indent).append(marker).append(' ').append(t)
                if (nested.isNotEmpty()) lines.append('\n').append(nested.toString().trim('\n'))
            }
            if (lines.isEmpty()) return
            if (depth > 0) { if (out.isNotEmpty()) out.append('\n'); out.append(lines) } else paragraph(out, lines.toString())
        }

        /** A table as Markdown rows; a cell that spans columns keeps the next ones empty, so every value stays under its header. */
        private fun table(el: Element, out: StringBuilder, depth: Int, level: Int) {
            val rows = el.select("tr").filter { row -> row.parents().firstOrNull { it.normalName() == "table" } == el }
                .map { row ->
                    row.children().filter { it.normalName() in setOf("th", "td") }.flatMap { cell ->
                        val span = (cell.attr("colspan").toIntOrNull() ?: 1).coerceIn(1, 50)
                        listOf(cellText(cell, level)) + List(span - 1) { "" }
                    }
                }
                .filter { cells -> cells.any { it.isNotBlank() } }
            val width = rows.maxOfOrNull { it.size } ?: 0
            // A table of one column, or one row, is layout: its cells are read as blocks.
            if (width < 2 || rows.size < 2) { blocks(el, out, depth, level); return }
            val lines = rows.map { cells -> "| " + (cells + List(width - cells.size) { "" }).joinToString(" | ") + " |" }
            paragraph(out, (listOf(lines.first(), "|" + " --- |".repeat(width)) + lines.drop(1)).joinToString("\n"))
        }

        private fun cellText(cell: Element, level: Int) = inlineOf(cell, level).replace("|", "\\|").replace(Regex("\\s+"), " ").trim()

        /** Every inline child of [el], whatever its blocks, as one line. */
        private fun inlineOf(el: Element, level: Int): String {
            if (level > MAX_LEVEL) return el.text()
            return el.childNodes().joinToString("") { if (isBlock(it)) " " + inlineOf(it as Element, level + 1) + " " else inline(it, level + 1) }
                .replace(Regex("\\s+"), " ").trim()
        }

        private fun inline(node: Node, level: Int): String {
            if (level > MAX_LEVEL) return plain(node)
            return when (node) {
                is TextNode -> node.text().replace(Regex("\\s+"), " ")
                is Element -> when (node.normalName()) {
                    "br" -> "\n"
                    "img", "picture", "video", "audio", "source", "track", "map", "area", "wbr" -> ""
                    "code", "kbd", "samp" -> node.text().takeIf { it.isNotBlank() }?.let { code ->
                        val tick = if ('`' in code) "``" else "`"
                        "$tick$code$tick"
                    }.orEmpty()
                    "strong", "b" -> wrap(node, "**", level)
                    "em", "i" -> wrap(node, "*", level)
                    "a" -> link(node, level)
                    else -> node.childNodes().joinToString("") { if (isBlock(it)) " " + inlineOf(it as Element, level + 1) + " " else inline(it, level + 1) }
                }
                else -> ""
            }
        }

        private fun wrap(el: Element, mark: String, level: Int): String {
            val inner = el.childNodes().joinToString("") { inline(it, level + 1) }
            val t = inner.trim()
            if (t.isEmpty()) return inner
            val lead = if (inner.first().isWhitespace()) " " else ""
            val tail = if (inner.last().isWhitespace()) " " else ""
            return "$lead$mark$t$mark$tail"
        }

        /**
         * A link with text keeps its address when it is http(s); `javascript:`, `data:`, a mail address and an anchor within the
         * page (a footnote's «[1]», «^») are text.
         */
        private fun link(a: Element, level: Int): String {
            val inner = a.childNodes().joinToString("") { inline(it, level + 1) }
            val text = inner.replace(Regex("\\s+"), " ").trim()
            val href = a.absUrl("href")
            if (text.isEmpty()) return inner
            if (!(href.startsWith("https://") || href.startsWith("http://")) || href.length > 500 || a.attr("href").startsWith("#")) return inner
            if (text == href || text == href.removeSuffix("/")) return href
            return "[" + text.replace("[", "\\[").replace("]", "\\]") + "](" + href.replace(")", "%29").replace(" ", "%20") + ")"
        }
    }
}
