package dev.flak.ai.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The one owner of the chat list's position (docs/CHAT_UI_STABILIZATION.md §3, docs/BEHAVIOR_CONTRACTS.md UI-15).
 *
 * The list is laid out top-down, in chat order (rc.33, the user: «підійди системно»). A list keeps the first visible item
 * where it is, so everything that must stand still while the newest reply grows under it stands still by itself, in the
 * same layout pass: the text the user is reading above the end, and the user's sent message at the top of the screen while
 * its reply is written under it. Laid out bottom-up (rc.13–rc.32) the list kept its end still instead, and both of those
 * were corrected after each frame by moving the list back the way the reply had pushed it — on Pixel 10 everything above
 * the reply shook by every new line («анімація пригає», rc.32).
 *
 * What still moves the list after a layout is following the end ([follow]), and it always moves the same way the reply
 * grows: the newest lines appear a frame later, nothing on screen ever comes back. Only the user's drag turns following
 * off; the settled position after the drag decides it again.
 *
 * In the main, project and agent chats ([anchorTurns]) the user's sent message is the turn's [anchor], after ChatGPT: it
 * rises to the top of the screen and its reply is written under it with nothing following. [turnSpace] is the blank space
 * under the thread that lets it stand there; it shrinks as the reply fills the screen. A character chat is a messenger and
 * keeps its end in view (Pixel 10 rc.32, Ksyusha: an anchored turn left a blank page under every line).
 */
@Stable
class ChatScrollController(
    val list: LazyListState,
    initialFollow: Boolean,
    private val nearEndPx: Int,
    private val glideStepPx: Int = nearEndPx,
    private val anchorTurns: Boolean = true,
    /** The screen's height (px): the most the list can be once the keyboard closes, known before the list is first laid out. */
    screenPx: Int = 0,
) {
    var follow by mutableStateOf(initialFollow)
        private set

    /** The user's message kept at the top while its reply is written under it; null when none. */
    var anchor by mutableStateOf<Any?>(null)
        private set

    /** Blank space under the thread (px), so the [anchor] can stand at the top of the screen. */
    var turnSpace by mutableIntStateOf(0)
        private set

    /** The [turnSpace] the list was last composed with: what its latest layout holds (read with that layout, never ahead of it). */
    private var laidSpace = 0

    /** The blank space for the list's bottom padding; called while composing the list. */
    fun spacePx(): Int { laidSpace = turnSpace; return laidSpace }

    private var observedNewest: Any? = NOT_OBSERVED
    private var lastIndex = -1
    private var anchorIndex = -1
    /** The tallest the list has been (px): the keyboard closing gives it back, and the turn's space is sized for it. */
    private var tallest = screenPx

    /** How far the thread's end is under the visible end, without [turnSpace] (px; 0 at or above it). */
    private fun below(): Int {
        val info = list.layoutInfo
        tallest = maxOf(tallest, info.viewportSize.height)
        if (info.totalItemsCount == 0) return 0
        val last = info.visibleItemsInfo.lastOrNull() ?: return 0
        if (last.index != info.totalItemsCount - 1) return Int.MAX_VALUE
        // Offsets count from the content's start; the visible end is the viewport's minus the padding under the thread.
        val visibleEnd = info.viewportEndOffset - (info.afterContentPadding - laidSpace)
        return (last.offset + last.size - visibleEnd).coerceAtLeast(0)
    }

    /** «До останнього» shows once the user has left the end and there is more under it. */
    val showJump by derivedStateOf { list.layoutInfo.totalItemsCount > 0 && !follow && below() > nearEndPx }

    val atEnd get() = below() <= nearEndPx

    /**
     * Called during composition with the thread. The user's own message just sent starts a turn: anchored, or, in a messenger
     * chat, followed to the end — pinned at once when the user was reading above (an effect landed a frame late and the thread
     * jumped, Pixel 10 2026-10-09 19:34). It is looked for among everything added since the newest item seen, never only as
     * the newest: on the phone the «Пише…» row came in the same frame, and the sent message was never seen (Pixel 10 rc.35:
     * it stayed under the earlier reply). Any other new item never steals a reading position: following carries it into
     * view. Returns the state change to apply after composition.
     */
    fun onNewestComposed(items: List<ChatItem>): (() -> Unit)? {
        val newest = items.lastOrNull()
        val key = newest?.key
        lastIndex = items.size - 1
        if (key == observedNewest) return null
        // The thread itself was (re)loaded — the first items, another chat's items replaced by this one's, a reply taken away
        // by Regenerate — rather than items added under the newest one seen. Treated as an addition, a chat whose messages
        // came a frame after its screen opened at the start of its last reply, with following off (Pixel 10 rc.34, main chat).
        val seen = if (observedNewest === NOT_OBSERVED || observedNewest == null) -1 else items.indexOfLast { it.key == observedNewest }
        val loaded = seen < 0
        observedNewest = key
        if (newest == null) return null
        // A new chat gets its id with its first message, and the screen its controller with it: the user's message of a moment
        // ago is a sent one (Pixel 10 rc.32, 03:23), not one that was already there. Regenerate removes the reply under an older
        // one: that is no new turn (RegenerateUiTest).
        // Loaded, only a message at the end with no finished reply under it (at most its waiting row) is a send; a chat reopened
        // right after its answer came is no new turn.
        val sentAt = if (loaded) (items.lastIndex downTo maxOf(0, items.size - 2)).firstOrNull { i ->
            justSent(items[i]) && items.drop(i + 1).none { (it as? ChatItem.Assistant)?.message?.status == "Completed" }
        } else (items.lastIndex downTo seen + 1).firstOrNull { justSent(items[it]) }
        if (sentAt != null) {
            if (anchorTurns) {
                // The only message of a new chat stands at the top in its first layout (nothing above it to rise past; drawn at
                // the bottom first, it jumped up by the screen a frame later): its space is there from the start.
                if (loaded && sentAt == 0 && tallest > 0) turnSpace = tallest
                return startTurn(items[sentAt].key, sentAt)
            }
            if (follow && atEnd) return null
            list.requestScrollToItem(lastIndex, END)
            return { follow = true }
        }
        // Opened (or loaded) while following: at the end in the first layout, not a frame later. A restored reading position
        // is left where it is (ChatScreen restores it).
        if (loaded && follow) list.requestScrollToItem(lastIndex, END)
        return null
    }

    /** Whether [items] are the thread this controller has been showing (a new chat's first message getting its chat id). */
    fun shows(items: List<ChatItem>): Boolean = observedNewest !== NOT_OBSERVED && observedNewest != null && items.any { it.key == observedNewest }

    private fun justSent(item: ChatItem) = item is ChatItem.User && System.currentTimeMillis() - item.message.created in 0..FRESH_SEND_MS

    private fun startTurn(key: Any?, index: Int): () -> Unit {
        // Where the message is first laid out, in its own layout pass: at the end above the composer (under it, it was seen
        // there for a frame, SendScrollUiTest); in the blank space the earlier turn left, where it already is (pinned to the
        // end of that space it went above the top while the keyboard was open); at the top at once when the user was reading
        // far above. Then a screen of blank space under it, so the list can carry it to the top ([keepAnchor] rises it there).
        val info = list.layoutInfo
        val previous = info.visibleItemsInfo.firstOrNull { it.index == index - 1 }
        when {
            turnSpace == 0 -> list.requestScrollToItem(lastIndex, END)
            previous == null -> list.requestScrollToItem(index, 0)
            else -> {
                // Its beginning a line above the visible end (the keyboard covers the earlier turn's blank space).
                val visibleEnd = info.viewportEndOffset - (info.afterContentPadding - laidSpace)
                val under = previous.offset + previous.size - (visibleEnd - nearEndPx)
                if (under > 0) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + under)
            }
        }
        tallest = maxOf(tallest, list.layoutInfo.viewportSize.height)
        val window = tallest
        anchorIndex = index
        return { follow = false; anchor = key; turnSpace = maxOf(turnSpace, window) }
    }

    /** The user's drag: off at once, decided again on the settled layout (after the fling's last frame). */
    suspend fun trackUser() = coroutineScope {
        var dragged = false
        launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) { dragged = true; follow = false; anchor = null } } }
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && dragged) {
                withFrameNanos { }
                follow = atEnd
                dragged = false
            }
        }
    }

    /**
     * The one writer that follows the end. A line or two is taken at once; a taller step — the «Пише…» row, a photo card,
     * an error card, the user's sent message in a messenger chat — glides up over an even tween (at once it threw the whole
     * thread by its height in one frame, SendScrollUiTest 4.2.0-rc.17). A drag cancels it.
     */
    suspend fun followEnd() {
        var before: EndState? = null
        snapshotFlow {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }
            EndState(if (follow && anchor == null && !list.isScrollInProgress) below() else 0, info.totalItemsCount, last?.size ?: -1,
                info.viewportSize.height, info.afterContentPadding)
        }.collect { now ->
            val was = before
            before = now
            val gap = now.gap
            if (gap <= 0) return@collect
            // The end went down with nothing under it changed — no new item, the newest the same height, the same viewport:
            // the list was scrolled by something other than a drag (accessibility, a test, a restored position). The reader
            // is elsewhere now; following them back was a fight (AppUiTest: the older history never loaded).
            if (was != null && was.gap < gap && now.count == was.count && now.viewport == was.viewport &&
                now.padding == was.padding && (now.lastSize == was.lastSize || now.lastSize < 0)) { follow = false; return@collect }
            try {
                when {
                    // Never scrollToItem from here: it measures on the spot, and mid-layout the lazy list reused a node twice
                    // («node attached multiple times», RegenerateUiTest). A request is applied by the next measure.
                    gap == Int.MAX_VALUE -> list.requestScrollToItem(lastIndex.coerceAtLeast(0), END)
                    gap > glideStepPx -> {
                        // A step taller than the screen at once — a reply held until it was whole, a long card — is shown from its
                        // beginning: followed to its end, the list threw the thread by a screen and more in a few frames and the
                        // user started reading from the end (ChatMotionAuditUiTest, rc.33). Its beginning stops at the top.
                        val newest = list.layoutInfo.visibleItemsInfo.lastOrNull()?.takeIf { it.index == list.layoutInfo.totalItemsCount - 1 }
                        val room = newest?.offset?.takeIf { it >= 0 } ?: Int.MAX_VALUE
                        list.animateScrollBy(minOf(gap, room).toFloat(), tween(GLIDE_MS, easing = FastOutSlowInEasing))
                        if (room < gap) follow = false
                    }
                    else -> list.scrollBy(gap.toFloat())
                }
            } catch (e: CancellationException) {
                // The user's drag took the list over; a cancelled screen still ends here.
                if (!currentCoroutineContext().isActive) throw e
            }
        }
    }

    /**
     * Carries a new [anchor] to the top of the screen over a short tween, once the blank space under it is laid out, then
     * keeps that space no larger than the screen still needs under the reply: the list holds the message itself, so the
     * space only shrinks as the reply fills the screen (a space larger than needed shows nothing; a smaller one would let
     * the list fall back). The user's drag, the jump button and a notification focus end the anchor.
     */
    suspend fun keepAnchor(animated: Boolean = true) = coroutineScope {
        // The list's full height is seen from the first layout on: a chat opened and the keyboard raised before any send saw
        // only the short one, sized the space for it, and the list fell back by the rest when the keyboard closed (AppUiTest).
        launch { snapshotFlow { list.layoutInfo.viewportSize.height }.collect { tallest = maxOf(tallest, it) } }
        snapshotFlow { anchor }.collectLatest { key ->
            if (key == null) return@collectLatest
            // The space is laid out a frame after the message; the message is measured in it. A new chat's first message is
            // seen before the list's first layout (no height yet to size the space by): it is sized here.
            withFrameNanos { }
            tallest = maxOf(tallest, list.layoutInfo.viewportSize.height)
            if (turnSpace < tallest) turnSpace = tallest
            var item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
            var frames = 0
            while ((item == null || list.layoutInfo.afterContentPadding < turnSpace) && frames++ < 8) {
                withFrameNanos { }
                item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
            }
            // Sent far below the visible part (a fast send after a long jump): it is shown at the top at once.
            if (item == null) {
                if (anchorIndex >= 0) list.requestScrollToItem(anchorIndex)
                withFrameNanos { }
                item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return@collectLatest
            }
            // Only up: a message the earlier turn's blank space already shows at the top (a quick send) stays where it is
            // rather than being nudged down to the exact line; one whose beginning is off the top is shown from it.
            try {
                if (item.offset < -nearEndPx) list.scrollBy(item.offset.toFloat())
                else if (item.offset > 0) {
                    if (animated) list.animateScrollBy(item.offset.toFloat(), tween(ANCHOR_MS, easing = FastOutSlowInEasing))
                    else list.scrollBy(item.offset.toFloat())
                }
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                return@collectLatest
            }
            // From here the list holds the message by itself. Two things are left: the space shrinks as the reply fills the
            // screen — sized for the tallest the list has been, so the keyboard closing never leaves the thread short and the
            // list falls back (900 px, AppUiTest) — and a change of an item above it (the earlier reply losing its actions row
            // when this one arrives) is made up, since the list keeps the first visible item, which may be that one.
            var place: Int? = null
            snapshotFlow {
                val info = list.layoutInfo
                tallest = maxOf(tallest, info.viewportSize.height)
                val at = info.visibleItemsInfo.firstOrNull { it.key == key }?.offset
                val last = info.visibleItemsInfo.lastOrNull()
                val needed = when {
                    at == null -> -1
                    last == null || last.index != info.totalItemsCount - 1 -> 0
                    else -> (tallest - info.beforeContentPadding - (last.offset + last.size - at)).coerceAtLeast(0)
                }
                at to needed
            }.collect { (at, needed) ->
                // A newer turn already started (its message is laid out under this one): this one no longer holds the list.
                if (anchor != key || at == null) return@collect
                if (place == null) place = at
                val drift = at - (place ?: at)
                if (drift != 0 && !list.isScrollInProgress) try { list.scrollBy(drift.toFloat()) } catch (e: CancellationException) { if (!currentCoroutineContext().isActive) throw e }
                // Either way: a reply that got shorter (its paced text settling, a card replaced) needs the space back, and
                // the drift above then brings the message back to its line.
                if (needed >= 0 && needed != turnSpace) turnSpace = needed
            }
        }
    }

    /** «До останнього»: back to the end and following again. */
    suspend fun jumpToLatest() {
        anchor = null
        follow = true
        val gap = below()
        if (gap == Int.MAX_VALUE) list.scrollToItem(lastIndex.coerceAtLeast(0), END) else if (gap > 0) list.scrollBy(gap.toFloat())
    }

    /** Opened from a notification: show that item (its end, when it is the newest). [index] is in chat order. */
    fun focus(index: Int, lastIndex: Int) {
        anchor = null
        follow = index == lastIndex
        if (follow) list.requestScrollToItem(lastIndex, END) else list.requestScrollToItem(index)
    }

    /**
     * Back from the media viewer (the screen was disposed): the saved item at its saved place.
     * requestScrollToItem is applied by the next measure; scrollToItem forced a remeasure on the spot
     * and crashed when the effect resumed mid-layout (Pixel 10, rc.1).
     */
    suspend fun restore(viewport: ChatViewport, items: List<ChatItem>) {
        val keyIndex = viewport.itemKey?.let { key -> items.indexOfFirst { it.key == key } } ?: -1
        val index = if (keyIndex >= 0) keyIndex else viewport.index
        list.requestScrollToItem(index.coerceIn(0, items.lastIndex.coerceAtLeast(0)), viewport.offset)
        withFrameNanos { }
        val actual = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == viewport.itemKey }?.offset
        if (actual != null && viewport.anchorPosition != null) list.scrollBy((actual - viewport.anchorPosition).toFloat())
    }

    /** What is saved when the screen goes (viewer, chat switch): the first visible item and the follow choice. */
    fun viewport(items: List<ChatItem>): ChatViewport {
        val index = list.firstVisibleItemIndex
        // Accessibility/programmatic scrolling emits no drag: the measured position is authoritative.
        val first = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        return ChatViewport(items.getOrNull(index)?.key, index, list.firstVisibleItemScrollOffset, follow && atEnd, first?.offset)
    }

    /** What the end of the list looked like in one layout: how far under the visible end it was and what made it so. */
    private data class EndState(val gap: Int, val count: Int, val lastSize: Int, val viewport: Int, val padding: Int)

    private companion object {
        val NOT_OBSERVED = Any()
        /** Past any item's height: the list stops at its end. */
        const val END = Int.MAX_VALUE / 4
        const val GLIDE_MS = 220
        /** How long the user's message takes to rise to the top of the screen. */
        const val ANCHOR_MS = 260
        /** A user message this recent, the newest when the screen first sees it, is one just sent (a new chat's first message). */
        const val FRESH_SEND_MS = 10_000L
    }
}

/** Which thread the chat screen's list belongs to: a chat's id, except that a new chat keeps its list when it gets one. */
internal class ChatThreadKey {
    var scroll: ChatScrollController? = null
    private var id: String? = null
    private var key: Any? = null
    private var started = false

    fun keyFor(newId: String?, items: List<ChatItem>): Any? {
        if (!started) { started = true; id = newId; key = newId; return key }
        if (newId != id) {
            if (!(id == null && newId != null && scroll?.shows(items) == true)) key = newId
            id = newId
        }
        return key
    }
}
