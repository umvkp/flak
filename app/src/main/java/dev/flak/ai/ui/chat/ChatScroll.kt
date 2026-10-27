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
import kotlin.math.exp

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
    /**
     * How far into the list's top padding the sent message is lifted (px), so it stands just under the top bar like
     * ChatGPT's (Pixel 10 rc.38: put at the padding's edge, 118 dp under the bar, the end of the earlier reply showed above it).
     */
    private val topLiftPx: Int = 0,
    /**
     * Whether the item with this key is read from its beginning when it comes taller than the screen: a reply's text is.
     * A photo or video card is not: its live part — «Очікую відповідь генератора… · N с», then the picture's end — is at its
     * bottom (Pixel 10 rc.47, Ksyusha, keyboard open: the 1 203 px card over 937 px of room stopped at its top and the status
     * stayed under the composer).
     */
    private val readFromStart: (Any) -> Boolean = { true },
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

    /** The keyboard height (px) the list's bottom padding was last composed with; -1 before the first. */
    private var laidKeyboard = -1

    /**
     * Whether the list followed the keyboard's last move with its end: it is drawn shifted by what the keyboard has still to
     * travel (`target - current`), so the end rides the keyboard without the list being measured in each frame.
     */
    var keyboardRides by mutableStateOf(false)
        private set

    /**
     * The smooth keyboard (ExperimentalFeature.SMOOTH_KEYBOARD, after ChatGPT): the list's bottom padding takes the keyboard's
     * target height once, when its motion starts, never frame by frame. Called while composing the list with that height. At the
     * end, following it and with no anchored turn, the same pass scrolls by the change, so the end stays where it is and the
     * drawn shift carries it with the keyboard; otherwise the top stays (UI-14: the keyboard never moves the anchored message).
     */
    fun keyboardPx(target: Int): Int {
        if (laidKeyboard < 0 || target == laidKeyboard) { laidKeyboard = target; return target }
        val delta = target - laidKeyboard
        laidKeyboard = target
        keyboardRides = follow && anchor == null && !list.isScrollInProgress
        if (keyboardRides) {
            diag("keyboard ${if (delta > 0) "up" else "down"} delta=$delta: the end rides it")
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + delta)
        } else diag("keyboard delta=$delta: the top stays (follow=$follow anchor=$anchor)")
        return target
    }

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
        val sentAt0 = if (loaded) (items.lastIndex downTo maxOf(0, items.size - 2)).firstOrNull { i ->
            justSent(items[i]) && items.drop(i + 1).none { (it as? ChatItem.Assistant)?.message?.status == "Completed" }
        } else (items.lastIndex downTo seen + 1).firstOrNull { justSent(items[it]) }
        val sentAt = sentAt0
        if (sentAt != null || loaded) diag("newest n=${items.size} seen=$seen loaded=$loaded sentAt=$sentAt anchor=$anchor follow=$follow space=$turnSpace")
        if (sentAt != null) {
            if (anchorTurns) {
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
        // After ChatGPT (the user's recordings of 2026-10-16 and 2026-10-17): the sent message is not carried up the screen —
        // it is at the top in the very layout it first appears in, with a screen of blank space under it for its reply, and
        // fades in there (Messages.kt, entrance). Both are set here, in composition, before the list reads its padding, so
        // the list lays the message out at the top once and never moves it. The rise of rc.32–rc.36 (a tween over the list
        // after the space was laid out) stopped a quarter of the way on Pixel 10 (rc.36, 07:33): one frame-timed step too many.
        tallest = maxOf(tallest, list.layoutInfo.viewportSize.height)
        turnSpace = maxOf(turnSpace, tallest)
        list.requestScrollToItem(index, topLiftPx)
        anchorIndex = index
        diag("startTurn key=$key index=$index last=$lastIndex space=$turnSpace tallest=$tallest")
        return { follow = false; anchor = key }
    }

    /** The user's drag: off at once, decided again on the settled layout (after the fling's last frame). */
    suspend fun trackUser() = coroutineScope {
        var dragged = false
        launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) { diag("drag"); dragged = true; follow = false; anchor = null } } }
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && dragged) {
                withFrameNanos { }
                follow = atEnd
                diag("drag settled follow=$follow")
                dragged = false
            }
        }
    }

    /**
     * The one writer that follows the end. A line or two is eased in over the next frames ([easeToEnd]); a taller step — the «Пише…» row, a photo card,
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
                now.padding == was.padding && (now.lastSize == was.lastSize || now.lastSize < 0)) { diag("follow off: moved by another scroll was=$was now=$now"); follow = false; return@collect }
            try {
                when {
                    // Never scrollToItem from here: it measures on the spot, and mid-layout the lazy list reused a node twice
                    // («node attached multiple times», RegenerateUiTest). A request is applied by the next measure.
                    gap == Int.MAX_VALUE -> { diag("follow: end not in view, to the last item now=$now"); list.requestScrollToItem(lastIndex.coerceAtLeast(0), END) }
                    gap > glideStepPx && wantsGlide(gap) -> {
                        // A step taller than the screen at once — a reply held until it was whole, a long card — is shown from its
                        // beginning: followed to its end, the list threw the thread by a screen and more in a few frames and the
                        // user started reading from the end (ChatMotionAuditUiTest, rc.33). Its beginning stops at the top.
                        val room = room()
                        diag("follow: glide gap=$gap room=$room now=$now")
                        list.animateScrollBy(minOf(gap, room).toFloat(), tween(GLIDE_MS, easing = FastOutSlowInEasing))
                        if (room < gap) { diag("follow off: shown from its beginning gap=$gap room=$room"); follow = false }
                    }
                    else -> { diag("follow: ease gap=$gap now=$now"); easeToEnd() }
                }
            } catch (e: CancellationException) {
                // The user's drag took the list over; a cancelled screen still ends here.
                if (!currentCoroutineContext().isActive) throw e
            }
        }
    }

    /**
     * Carries the list to a growing end over the next frames, each frame a part of what is left ([FOLLOW_TAU_S]), for as long as
     * the end keeps growing. Taken at once, every new line of a streamed reply threw the thread up by its height in one frame,
     * every 0.15–0.25 s, while the words above it faded in smoothly (UI-40, Pixel 10 8.1.9, Kirk: «екран гортається з
     * ривками»; 51 of 70 moves in the user's recording were one whole line in one frame). Several lines at once are eased too:
     * glided, they kept the follower busy for 220 ms while the reply grew by three or four lines more, so the next step was a
     * glide again and the thread pulsed every 0.24 s (Pixel 10 8.1.10, DeepSeek: gaps of 378–504 px, one glide after another).
     * Only a step [wantsGlide] — taller than the room or the screen, a card, a whole reply — is left to [followEnd]'s glide.
     * The user's drag cancels it.
     */
    /**
     * Where the newest item's beginning would pass the top: its offset plus [topLiftPx] when it is read from its beginning and
     * its top is in view, else no limit. Its beginning stops just under the top bar, as an anchored message does: at the edge
     * of the list's top padding it stood 118 dp lower, and with the keyboard open half of a reply that would have fit was under
     * the composer (Pixel 10 rc.58, 16:00, Alina).
     */
    private fun room(): Int {
        val info = list.layoutInfo
        val newest = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }
        return newest?.takeIf { readFromStart(it.key) }?.offset?.takeIf { it >= 0 }?.plus(topLiftPx) ?: Int.MAX_VALUE
    }

    /** A step that comes at once is glided only when it must stop at its beginning or is taller than the screen. */
    private fun wantsGlide(gap: Int): Boolean = gap > room() || gap > list.layoutInfo.viewportSize.height

    private suspend fun easeToEnd() {
        list.scroll {
            var last = withFrameNanos { it }
            var left = 0f
            while (true) {
                val gap = if (follow && anchor == null) below() else 0
                if (gap <= 0 || gap == Int.MAX_VALUE || gap - left > glideStepPx && wantsGlide(gap)) break
                val now = withFrameNanos { it }
                val seconds = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.1f)
                last = now
                val step = maxOf(gap * (1f - exp(-seconds / FOLLOW_TAU_S)), minOf(gap.toFloat(), MIN_EASE_PX))
                left = gap - scrollBy(step)
            }
        }
    }

    /**
     * Holds the turn while its reply is written under the [anchor] (put at the top by [onNewestComposed]): the list holds the
     * message itself, so the blank space under the thread only shrinks as the reply fills the screen (a space larger than
     * needed shows nothing; a smaller one would let the list fall back), and a change of an item above it is made up. The
     * user's drag, the jump button and a notification focus end the anchor.
     */
    suspend fun keepAnchor() = coroutineScope {
        // The list's full height is seen from the first layout on: a chat opened and the keyboard raised before any send saw
        // only the short one, sized the space for it, and the list fell back by the rest when the keyboard closed (AppUiTest).
        launch { snapshotFlow { list.layoutInfo.viewportSize.height }.collect { tallest = maxOf(tallest, it) } }
        snapshotFlow { anchor }.collectLatest { key ->
            if (key == null) return@collectLatest
            // The message and its space were laid out in the frame it appeared: wait for that layout.
            withFrameNanos { }
            diag("anchored key=$key at=${list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset} space=$turnSpace laid=$laidSpace vp=${list.layoutInfo.viewportSize.height}")
            // Two things are left: the space shrinks as the reply fills the
            // screen — sized for the tallest the list has been, so the keyboard closing never leaves the thread short and the
            // list falls back (900 px, AppUiTest) — and a change of an item above it (the earlier reply losing its actions row
            // when this one arrives) is made up, since the list keeps the first visible item, which may be that one.
            // Its line is just under the top bar (lifted into the list's top padding): anything that moved it is made up.
            val place = -topLiftPx
            snapshotFlow {
                val info = list.layoutInfo
                tallest = maxOf(tallest, info.viewportSize.height)
                val at = info.visibleItemsInfo.firstOrNull { it.key == key }?.offset
                val last = info.visibleItemsInfo.lastOrNull()
                val needed = when {
                    at == null -> -1
                    last == null || last.index != info.totalItemsCount - 1 -> 0
                    // Enough under the thread for the tallest screen to end below its last item; where the message stands
                    // does not enter it (lifted, it stands above the content's start).
                    else -> (tallest - info.beforeContentPadding - (last.offset + last.size)).coerceAtLeast(0)
                }
                at to needed
            }.collect { (at, needed) ->
                // A newer turn already started (its message is laid out under this one): this one no longer holds the list.
                if (anchor != key || at == null) return@collect
                val drift = at - place
                if (drift != 0) diag("drift $drift at=$at place=$place scrolling=${list.isScrollInProgress}")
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

    /** One line per decision in logcat (tag FlakScroll): what the device did, for a recording that shows a defect. */
    private fun diag(line: String) { android.util.Log.d("FlakScroll", line) }

    private companion object {
        val NOT_OBSERVED = Any()
        /** Past any item's height: the list stops at its end. */
        const val END = Int.MAX_VALUE / 4
        const val GLIDE_MS = 220
        /** How fast the list catches up with a growing end: about two thirds of what is left in this time (s). */
        const val FOLLOW_TAU_S = 0.09f
        /** The least a frame of following moves (px), so the end is reached rather than approached forever. */
        const val MIN_EASE_PX = 2f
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
