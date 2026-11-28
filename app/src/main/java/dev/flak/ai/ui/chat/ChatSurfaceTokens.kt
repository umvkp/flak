package dev.flak.ai.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.LocalReferenceChatPalette
import dev.flak.ai.ui.theme.LocalThemeLayout

/**
 * Shared geometry for the chat's message document, floating controls and composer.
 *
 * Values are measured from the reference mobile screenshots at a 411dp-wide viewport
 * (status bar excluded): content margin 16dp, 44dp controls flush with that margin, user bubble
 * at ~78% of the content width with 16/12dp padding, composer with 16dp side margins and a
 * 32dp send/stop disc. Keep every chat-surface magic number here, not in the composables.
 */
internal object ChatSurfaceTokens {
    val compactSideInset = 16.dp
    val regularSideInset = 16.dp
    /** Compact gap between consecutive messages — tight enough that the chat reads as one thread, not a stack of cards. */
    val messageGap = 12.dp
    /**
     * Gap above the composer at the list's end, on top of the composer's 12dp fade. 20dp left an empty band between the last
     * message and the composer (the user's recording, Pixel 10 rc.22 21:52; Kimi's thread ends right above its composer).
     */
    val listEndGap = 8.dp
    /** «До останнього» button: its gap above the composer, inside the composer's opaque backdrop. */
    val jumpButtonGap = 12.dp
    /** «До останнього»: a disc with only the arrow, larger than a small FAB's 40 dp. */
    val jumpButtonSize = 52.dp
    val jumpArrowSize = 32.dp
    /** The composer backdrop's top clearance: a transparent-to-opaque fade; everything below is opaque. */
    val composerFade = 12.dp
    /** The list's top edge under the top bar: opaque-to-transparent, as the composer's fade at its bottom (UI-29). */
    val topFade = 20.dp
    /**
     * Between paragraphs, and before a heading, a code block or a table (the user, 2026-10-30, of a long reply beside ChatGPT's:
     * «навалено все в кучу»). ChatGPT on the same Pixel 10: ~26 dp between paragraphs, ~22 dp before a heading. FlaK's paragraph
     * gap stays smaller than ChatGPT's (the user, 2026-10-25: «в чат гпт їх забагато»).
     */
    val documentBlockGap = 12.dp
    val documentSectionGap = 24.dp
    /** Above and below a horizontal rule: it parts two sections. */
    val ruleGap = 12.dp
    /** Gap between a bubble and its compact actions/model row directly underneath. */
    val bubbleActionGap = 4.dp
    // Applied after the actual safeDrawing top inset; the controls stay below the status bar
    // without pinning them to one phone's status-bar height.
    val topControlOffset = 12.dp
    val topControlSize = 44.dp
    /** Floating top controls align with the document margin, not with a separate toolbar inset. */
    val topControlSideInset = 16.dp
    val topScrollClearance = 118.dp
    /** The sent message's distance under the top bar while its reply is written (ChatGPT's; ChatScrollController.topLiftPx). */
    val anchorTopGap = 12.dp
    /** Side margin of the floating composer surface. */
    val composerSideInset = 16.dp
    val composerRadius = 24.dp
    /** Visual size of the send/stop disc; the touch target stays at the platform minimum. */
    val composerSendSize = 32.dp
    val composerActionRowHeight = 44.dp
    /** User bubble: compact, right-aligned, content-sized up to ~78% of the chat column. */
    val userBubbleMaxWidthFraction = 0.78f
    val userBubbleHorizontalPadding = 16.dp
    val userBubbleVerticalPadding = 10.dp
    /**
     * Assistant bubble: left-aligned, content-sized up to the whole chat column, so a long reply has
     * the same side inset on the right as on the left (an 88% cap left extra space on the right).
     */
    val assistantBubbleMaxWidthFraction = 1f
    val assistantBubbleHorizontalPadding = 14.dp
    val assistantBubbleVerticalPadding = 10.dp
    val darkBackground = Color.Black
    val darkControl = Color(0xFF303030)
    val darkControlInk = Color(0xFFF7F7F7)
    val darkAssistantBubble = Color(0xFF1B2120)
    val codeRadius = 22.dp
    val codeHeaderHeight = 42.dp
    val codeBodyHorizontalPadding = 16.dp
    val codeBodyVerticalPadding = 14.dp

    /**
     * A surface nested inside a message bubble (a fenced code block). It sits one step below the
     * bubble, on the page tone, so it reads as one container in every theme. It used to share
     * surfaceContainerHigh with the bubble and disappeared into it.
     */
    @Composable
    fun nestedSurface(): Color = MaterialTheme.colorScheme.surfaceContainerLowest

    /** The chat's page: black in FlaK's reference palettes (dark Default, Mint, the accent themes), the theme's surface otherwise. */
    @Composable
    fun page(): Color = if (LocalReferenceChatPalette.current) darkBackground else MaterialTheme.colorScheme.surface

    /**
     * A fenced code block's surface. Inside a reply bubble it sits below the bubble ([nestedSurface]); on the page (main, project
     * and agent chats, or a theme that writes replies on the page) it is one tone above the page, as ChatGPT's. On the page the
     * lowest tone was the page's own (MD-12, the user, 2026-10-27, of Mark's prompt: «погане візуальне розділення» —
     * #070707 on black, white on #F7FBF9): the block had no edge.
     */
    @Composable
    fun codeSurface(): Color =
        if (LocalThemeLayout.current.assistantBubble && LocalReplyBubble.current) nestedSurface() else MaterialTheme.colorScheme.surfaceContainerHigh

    /**
     * The words of a chat written on the page (main, project and agent chats: the reply and the user's bubble) are 17/24 sp on the
     * default theme, ChatGPT's size and line on the same Pixel 10 (measured from the user's screenshots, 63 px a line at 420 dpi;
     * the user, 2026-10-25: «головний чат замалий шрифт», then of 8.0.16's 18/29: «розмір шрифту … менший ніж той шо ти зараз
     * зробив»). The gaps between paragraphs stay FlaK's, smaller than ChatGPT's («в чат гпт їх забагато»). A chat whose reply is
     * a bubble (character, room) keeps the body size. Scaled from the theme's body, so a theme's own font keeps its proportions.
     */
    const val PAGE_TEXT_SCALE = 17f / 16f
    /** The page's line height to its font size (24 sp to 17 sp). */
    const val PAGE_LINE_RATIO = 24f / 17f

    @Composable
    fun proseStyle(): TextStyle {
        val body = MaterialTheme.typography.bodyLarge
        return if (LocalReplyBubble.current) body
        else (body.fontSize * PAGE_TEXT_SCALE).let { size -> body.copy(fontSize = size, lineHeight = size * PAGE_LINE_RATIO) }
    }

    /**
     * User bubble typography: matches [PAGE_LINE_RATIO] (24/17 ≈ 1.412x) of the model's prose at a
     * balanced compact pill size (16 sp) and trims leading/trailing half-leading inside the pill.
     */
    @Composable
    fun userBubbleStyle(): TextStyle {
        val body = MaterialTheme.typography.bodyLarge
        val size = body.fontSize
        return body.copy(
            fontSize = size,
            lineHeight = size * PAGE_LINE_RATIO,
            lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
            ),
        )
    }
}
