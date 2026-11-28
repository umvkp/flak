package dev.flak.ai.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import coil.compose.AsyncImage
import dev.flak.ai.R
import dev.flak.ai.domain.Citation

/**
 * UI-60 (the user's ChatGPT screenshots, 2026-11-02: «Дуже зручно для флак так само зробити»): a reply's sources stand in its text
 * as pills — the site's icon, its name and «+N» for the others of the same place — instead of underlined domains in parentheses
 * («([we.ua](…), [zebra.com](…))», as OpenRouter's web search asks models to cite) or bare «[1]» numbers. A tap opens those
 * sources. Only where a reply provides its sources ([LocalReplySources]); elsewhere (Deep Research) links stay links.
 */
internal class ReplySources(val citations: List<Citation>, val open: (List<Citation>) -> Unit)

internal val LocalReplySources = compositionLocalOf<ReplySources?> { null }

/** One pill: the sources one place of the text names, in their order. */
internal data class SourcePill(val citations: List<Citation>) {
    val label: String get() = citations.first().site.let { if (it.length > LABEL_CHARS) it.take(LABEL_CHARS - 1) + "…" else it } +
        (if (citations.size > 1) " +${citations.size - 1}" else "")
}

private const val LABEL_CHARS = 20

/** A link that cites a source: a web link whose text is a site's name, or FlaK's numbered «[n]» of the reply's sources. */
internal fun citedSource(destination: String, text: String, sources: List<Citation>): Citation? {
    if (destination.startsWith("flak-source:")) return destination.substringAfter(':').toIntOrNull()?.let { sources.getOrNull(it - 1) }
    if (!destination.startsWith("https://", ignoreCase = true) && !destination.startsWith("http://", ignoreCase = true)) return null
    val name = text.trim().removePrefix("www.")
    if (!Citation.HOST_NAME.matches(name)) return null
    return sources.firstOrNull { it.url == destination } ?: Citation(destination, title = name)
}

/** The pill's height and its text: the placeholder in the line is measured from them. */
private val PILL_HEIGHT = 22.dp
private val PILL_ICON = 14.dp
private val PILL_PAD = 8.dp
private val PILL_GAP = 4.dp
/** Air on each side of a pill, so it never touches the words beside it. */
private val PILL_MARGIN = 2.dp

@Composable
private fun pillTextStyle() = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 16.sp)

/** The inline content of an element's pills, keyed as [ProseElement.pills] are written into its text («pill:N»). */
@Composable
internal fun pillContent(pills: List<SourcePill>): Map<String, InlineTextContent> {
    if (pills.isEmpty()) return emptyMap()
    val sources = LocalReplySources.current
    val measurer = rememberTextMeasurer()
    val style = pillTextStyle()
    val density = LocalDensity.current
    return remember(pills, style, density, sources) {
        pills.mapIndexed { i, pill ->
            val textWidth = measurer.measure(pill.label, style, maxLines = 1).size.width
            val widthPx = with(density) { (PILL_PAD * 2 + PILL_ICON + PILL_GAP + PILL_MARGIN * 2).toPx() } + textWidth
            val placeholder = with(density) { Placeholder(widthPx.toSp(), (PILL_HEIGHT + 2.dp).toSp(), PlaceholderVerticalAlign.TextCenter) }
            "pill:$i" to InlineTextContent(placeholder) { SourcePillView(pill, onClick = { sources?.open?.invoke(pill.citations) }) }
        }.toMap()
    }
}

/**
 * One pill. In a sentence it is pressed where it is drawn: WCAG 2.2 SC 2.5.8 leaves a target inside a line of text its line's
 * size, and a taller one would part the lines. Elsewhere (a card) the caller makes the press target and passes no [onClick].
 */
@Composable
private fun SourcePillView(pill: SourcePill, onClick: (() -> Unit)?) {
    Box(Modifier.fillMaxSize().padding(horizontal = PILL_MARGIN), contentAlignment = Alignment.Center) {
        // The code block's surface: one tone above the page, below a reply bubble — a pill never melts into either.
        val look = Modifier.fillMaxWidth().height(PILL_HEIGHT).testTag("source-pill")
        val content: @Composable () -> Unit = {
            Row(Modifier.padding(horizontal = PILL_PAD), verticalAlignment = Alignment.CenterVertically) {
                SiteIcon(pill.citations.first().site, PILL_ICON, from = LocalReplySources.current?.citations.orEmpty())
                Spacer(Modifier.width(PILL_GAP))
                Text(pill.label, style = pillTextStyle(), maxLines = 1, softWrap = false)
            }
        }
        if (onClick != null) Surface(onClick = onClick, shape = CircleShape, color = ChatSurfaceTokens.codeSurface(),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant, modifier = look, content = content)
        else Surface(shape = CircleShape, color = ChatSurfaceTokens.codeSurface(),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant, modifier = look, content = content)
    }
}

/**
 * A site's icon, asked of the site itself (its own favicon, and for a large tile first its touch icon), never of a third party
 * that would learn which sites the reply cites; its first letter until it comes, and when it has none.
 */
@Composable
internal fun SiteIcon(host: String, size: Dp, modifier: Modifier = Modifier, large: Boolean = false,
    /** What the tile says until the icon comes: the site's first letter, or the card's name's. */
    letter: String = host.firstOrNull()?.uppercase() ?: "•",
    /** The reply's sources, when [host] comes from the model's own text: the icon is asked only of a host among them; null — [host] is a source. */
    from: List<Citation>? = null) {
    val guessed = remember(host, large, from) { siteIconUrls(host, large, from) }
    // What the site declares on its page, asked only once the guessed places gave nothing, and only of a host they allow (D14).
    var declared by remember(host, large) { mutableStateOf<List<String>?>(null) }
    val urls = guessed + declared.orEmpty()
    var at by remember(host, large) { mutableIntStateOf(0) }
    var shown by remember(host, large) { mutableStateOf(false) }
    if (guessed.isNotEmpty() && at >= guessed.size && declared == null) LaunchedEffect(host, large) {
        declared = dev.flak.ai.network.SiteIcons.declared(host, large).filterNot { it in guessed }
    }
    val loader = siteIconLoader(LocalContext.current)
    val shape = if (large) RoundedCornerShape(size * 0.24f) else CircleShape
    // Decoration: the name beside it says the site; its letter is never read as a word of its own.
    Box(modifier.size(size).clip(shape).clearAndSetSemantics {}.background(if (large) ChatSurfaceTokens.codeSurface() else MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center) {
        if (!shown) Text(letter, style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
            color = MaterialTheme.colorScheme.onPrimaryContainer)
        urls.getOrNull(at)?.let { url ->
            AsyncImage(url, null, loader, Modifier.fillMaxSize().then(if (large) Modifier.padding(size * 0.14f) else Modifier), contentScale = ContentScale.Fit,
                onSuccess = { shown = true }, onError = { shown = false; at++ })
        }
    }
}

/**
 * Coil with an SVG decoder (a site's declared icon is often an SVG: bestrobotscompared.com has no other) and the guarded DNS,
 * so no icon address, guessed or declared, reaches the local network or falls back to http.
 */
private var iconLoader: coil.ImageLoader? = null

private fun siteIconLoader(context: android.content.Context): coil.ImageLoader =
    iconLoader ?: coil.ImageLoader.Builder(context.applicationContext).okHttpClient { dev.flak.ai.network.SiteIcons.guarded() }
        .components { add(coil.decode.SvgDecoder.Factory()) }.build().also { iconLoader = it }

/**
 * Where a site's icon is asked. A host the model wrote itself (a link's or a card's, [sources] given) is asked only when it is one
 * of the reply's sources: the search gave those, while a host in the model's text could carry what a page told it to send out
 * («<chat words>.attacker.example») or name the local network (the audit of 2026-11-02). Any other host shows its letter.
 */
internal fun siteIconUrls(host: String, large: Boolean, sources: List<Citation>? = null): List<String> {
    if (!Citation.HOST_NAME.matches(host)) return emptyList()
    if (sources != null && sources.none { it.site.equals(host, ignoreCase = true) || it.domain.equals(host, ignoreCase = true) }) return emptyList()
    return listOfNotNull("https://$host/apple-touch-icon.png".takeIf { large }, "https://$host/favicon.ico")
}

/**
 * UI-61: a ```cards block — products, services, apps or places side by side (ChatGPT's «Ліміти та вартість»): each card is a paragraph of
 * «title:», «url:», «price:», «text:» and «sources:» lines. Drawn as the site's logo, its name as a link, the price, the text and
 * its sources as one pill. A block still streaming shows the cards it has.
 */
internal data class InfoCard(val title: String, val url: String, val price: String, val text: String, val sources: List<String>)

private val CARD_FIELD = Regex("""^\s*[-*]?\s*(title|name|url|link|price|subtitle|text|description|sources?)\s*:\s*(.*)$""", RegexOption.IGNORE_CASE)
private val CARD_SOURCES_SPLIT = Regex("[,;\\s]+")

internal fun parseCards(raw: String): List<InfoCard> {
    val cards = mutableListOf<InfoCard>()
    var fields = linkedMapOf<String, String>()
    var lastKey: String? = null
    fun close() {
        val title = fields["title"].orEmpty().trim()
        if (title.isNotEmpty()) cards += InfoCard(title, fields["url"].orEmpty().trim(), fields["price"].orEmpty().trim(), fields["text"].orEmpty().trim(),
            fields["sources"].orEmpty().split(CARD_SOURCES_SPLIT).map { it.trim().trimEnd('.') }.filter { it.startsWith("http://") || it.startsWith("https://") || Citation.HOST_NAME.matches(it.removePrefix("www.")) })
        fields = linkedMapOf(); lastKey = null
    }
    for (line in raw.lines()) {
        if (line.isBlank()) { close(); continue }
        val m = CARD_FIELD.find(line)
        if (m != null) {
            val key = when (m.groupValues[1].lowercase()) { "name" -> "title"; "link" -> "url"; "subtitle" -> "price"; "description" -> "text"; "source" -> "sources"; else -> m.groupValues[1].lowercase() }
            if (key == "title" && fields.containsKey("title")) close()
            fields[key] = m.groupValues[2]; lastKey = key
        } else lastKey?.let { fields[it] = fields[it] + " " + line.trim() }
    }
    close()
    return cards
}

/**
 * A card's sources as the reply's citations. A link is its citation (or itself); a bare host («nytimes.com», as models write
 * the line — D14) is the reply's first source on that site, and none when the reply cites nothing there: a pill opens only
 * what the search gave.
 */
internal fun cardSources(card: InfoCard, citations: List<Citation>): List<Citation> = card.sources.mapNotNull { s ->
    if (s.startsWith("http://") || s.startsWith("https://")) citations.firstOrNull { it.url == s } ?: Citation(s)
    else s.removePrefix("www.").let { host -> citations.firstOrNull { it.site.equals(host, ignoreCase = true) || it.domain.equals(host, ignoreCase = true) } }
}.distinctBy { it.url }

@Composable
internal fun InfoCards(raw: String) {
    val cards = remember(raw) { parseCards(raw) }
    if (cards.isEmpty()) { CodeBlock("cards", raw); return }
    val uri = LocalUriHandler.current
    val sources = LocalReplySources.current
    Column(Modifier.fillMaxWidth().testTag("info-cards")) {
        cards.forEachIndexed { i, card ->
            if (i > 0) HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            val host = remember(card.url) { Citation(card.url).domain }
            Row(Modifier.fillMaxWidth().testTag("info-card")) {
                SiteIcon(host, 64.dp, large = true, letter = card.title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "•",
                    from = sources?.citations.orEmpty())
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val ink = MaterialTheme.colorScheme.onSurface
                    val open = card.url.takeIf { MarkdownRenderer.opensSafely(it) && it.startsWith("http") }
                    val openLabel = stringResource(R.string.chat_open)
                    Text(card.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.then(if (open != null) Modifier.clickable(onClickLabel = openLabel, role = Role.Button) { runCatching { uri.openUri(open) } }.drawBehind {
                            // A dotted line under the name, as ChatGPT marks a card's link.
                            drawLine(ink.copy(alpha = 0.6f), Offset(0f, size.height - 1.dp.toPx()), Offset(size.width, size.height - 1.dp.toPx()), 1.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx())))
                        } else Modifier).testTag("info-card-title"))
                    if (card.price.isNotBlank()) Text(card.price, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                    if (card.text.isNotBlank()) Text(card.text, style = ChatSurfaceTokens.proseStyle().copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                    // Without the reply's sources a pill would open nothing: none is drawn.
                    val cited = remember(sources, card) { if (sources == null) emptyList() else cardSources(card, sources.citations) }
                    if (cited.isNotEmpty()) {
                        val pill = remember(cited) { SourcePill(cited) }
                        val measurer = rememberTextMeasurer()
                        val style = pillTextStyle()
                        val density = LocalDensity.current
                        val width = remember(pill, style, density) {
                            with(density) { measurer.measure(pill.label, style, maxLines = 1).size.width.toDp() } +
                                PILL_PAD * 2 + PILL_ICON + PILL_GAP + PILL_MARGIN * 2
                        }
                        // Not in a sentence: pressed over 48 dp (Android's touch target), the pill drawn in its middle.
                        Box(Modifier.width(width).heightIn(min = 48.dp).clickable(onClickLabel = openLabel, role = Role.Button) { sources?.open?.invoke(cited) }
                            .testTag("info-card-sources"), contentAlignment = Alignment.CenterStart) {
                            Box(Modifier.height(PILL_HEIGHT + 2.dp)) { SourcePillView(pill, onClick = null) }
                        }
                    }
                }
            }
        }
    }
}
