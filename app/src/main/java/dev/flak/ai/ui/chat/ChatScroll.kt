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
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlin.math.exp
import kotlin.math.roundToInt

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
 * keeps its end in view (Pixel 10 rc.32, Character 1: an anchored turn left a blank page under every line).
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
     * bottom (Pixel 10 rc.47, Character 1, keyboard open: the 1 203 px card over 937 px of room stopped at its top and the status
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

    /**
     * The live bubbles of a character chat (UI-52), opened to their lines by [driveBubbles] in the same frame callback that
     * scrolls the list by what they grew: one motion, never a bubble and a list chasing each other.
     */
    val bubbles = BubbleMotion()

    /**
     * How far the keyboard lifted the [anchor] above its line (px): only what it would have covered of the turn's end (UI-57).
     * The keyboard closing gives it back in the same pass, and [keepAnchor] holds the message there meanwhile.
     */
    private var lifted = 0

    /** The [turnSpace] the list was last composed with: what its latest layout holds (read with that layout, never ahead of it). */
    private var laidSpace = 0

    /** The blank space for the list's bottom padding; called while composing the list. */
    fun spacePx(): Int { laidSpace = turnSpace; return laidSpace }

    /** The keyboard height (px) the list's bottom padding was last composed with; -1 before the first. */
    private var laidKeyboard = -1

    /**
     * How much of the keyboard's last move the list took with it (0 to 1): it is drawn shifted by that share of what the keyboard
     * has still to travel (`(target - current) × share`), so what moved rides the keyboard without the list being measured in each
     * frame. 1 when the end followed it whole; the lift's share of it for an anchored turn (UI-57); 0 when nothing moved.
     */
    var keyboardShare by androidx.compose.runtime.mutableFloatStateOf(0f)
        private set

    /** Whether the list rides the keyboard's motion at all. */
    val keyboardRides: Boolean get() = keyboardShare > 0f

    /**
     * The smooth keyboard (ExperimentalFeature.SMOOTH_KEYBOARD, after ChatGPT): the list's bottom padding takes the keyboard's
     * target height once, when its motion starts, never frame by frame. Called while composing the list with that height. At the
     * end, following it and with no anchored turn, the same pass scrolls by what the keyboard would cover of the end, so the end
     * stays above it and the drawn shift carries it with the keyboard. An anchored turn is lifted by what the keyboard would cover of
     * its end and comes back when it closes, as [keepsEndOnShrink] does without the smooth keyboard (UI-57); otherwise the top stays
     * (UI-14).
     */
    fun keyboardPx(target: Int): Int {
        if (laidKeyboard < 0 || target == laidKeyboard) { laidKeyboard = target; return target }
        val delta = target - laidKeyboard
        laidKeyboard = target
        var moved = 0
        if (list.isScrollInProgress) Unit
        else if (follow && anchor == null) {
            moved = if (delta > 0) endRides(delta) else delta
            if (moved != 0) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + moved)
        } else if (anchor != null && anchorIndex >= 0) {
            val was = lifted
            if (delta > 0) lifted += endRides(delta) else lifted -= minOf(lifted, -delta)
            moved = lifted - was
            if (moved != 0) list.requestScrollToItem(anchorIndex, topLiftPx + lifted)
        }
        keyboardShare = (moved.toFloat() / delta).coerceIn(0f, 1f)
        diag("keyboard ${if (delta > 0) "up" else "down"} delta=$delta moved=$moved (follow=$follow anchor=$anchor lifted=$lifted)")
        return target
    }

    /** The list's height (px) when it was last measured; -1 before the first. */
    private var laidViewport = -1

    /**
     * Keeps the end where it stands when the list gets shorter (UI-51, the user's recording of 8.2.1 on Pixel 10, Character 1:
     * «дивись як негарно відскакує чат при відкритті клавіатури»). Without the smooth keyboard the keyboard's inset shrinks the
     * list from below frame by frame; a list keeps its first item, so the composer rose over the newest reply for five frames and
     * [followEnd] then eased the thread after it for thirty more (a lag of 0.3 s behind the keyboard). Measured with each
     * height, before the list itself: at the end, following and with no anchored turn, the same pass scrolls by what the list
     * lost, so the end rides the keyboard frame by frame; reading above the top stays (UI-14). An anchored message stays unless
     * the keyboard would cover its turn's end — a photo being made under it: then it rises by that much and no more (UI-57).
     * A taller list needs nothing at the end, where it shows more above; a lifted message comes back down.
     */
    val keepsEndOnShrink: Modifier = Modifier.layout { measurable, constraints ->
        if (constraints.hasBoundedHeight) {
            val height = constraints.maxHeight
            val lost = if (laidViewport < 0) 0 else laidViewport - height
            laidViewport = height
            if (anchor == null) {
                val by = if (lost > 0 && follow) endRides(lost) else 0
                if (by > 0) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + by)
            } else if (anchorIndex >= 0 && !list.isScrollInProgress) {
                // An anchored turn: the keyboard covering the end of its reply or its photo lifts it by just that much, and the
                // keyboard closing brings it back to its line (UI-57). Its place is said from the message itself: counted from the
                // first visible item, a lift past the message's own height was lost when the keyboard closed.
                val was = lifted
                if (lost > 0) lifted += endRides(lost) else if (lost < 0) lifted -= minOf(lifted, -lost)
                if (lifted != was) list.requestScrollToItem(anchorIndex, topLiftPx + lifted)
            }
        }
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    private var observedNewest: Any? = NOT_OBSERVED
    private var observedNewestMedia = false
    /** When the user last dragged the list (wall clock, ms): a card of a turn begun before it does not take the list back. */
    private var lastDragAt = 0L
    private var lastIndex = -1
    private var anchorIndex = -1
    /** The tallest the list has been (px): the keyboard closing gives it back, and the turn's space is sized for it. */
    private var tallest = screenPx

    /** How far the thread's end is under the visible end, without [turnSpace] (px; 0 at or above it). */
    private fun below(): Int = endOffset().let { if (it == Int.MAX_VALUE) it else it.coerceAtLeast(0) }

    /** The thread's end against the visible end, without [turnSpace] (px): under it > 0, above it < 0 (blank space shown under the thread). */
    private fun endOffset(): Int {
        val info = list.layoutInfo
        tallest = maxOf(tallest, info.viewportSize.height)
        if (info.totalItemsCount == 0) return 0
        val last = info.visibleItemsInfo.lastOrNull() ?: return 0
        if (last.index != info.totalItemsCount - 1) return Int.MAX_VALUE
        // Offsets count from the content's start; the visible end is the viewport's minus the padding under the thread.
        val visibleEnd = info.viewportEndOffset - (info.afterContentPadding - laidSpace)
        return last.offset + last.size - visibleEnd
    }

    /**
     * Distance to follow the end (px): exact [below] once the newest item is in view, and when 1–3 newly appended items (e.g. a
     * multi-line user turn + «Пише…» with the keyboard open) pushed the last item just past [viewportEndOffset], a smooth
     * lower-bound estimate so [followEnd] eases toward it until it enters [visibleItemsInfo] instead of teleporting in 1 frame.
     */
    private fun followGap(): Int {
        val info = list.layoutInfo
        tallest = maxOf(tallest, info.viewportSize.height)
        if (info.totalItemsCount == 0) return 0
        val last = info.visibleItemsInfo.lastOrNull() ?: return 0
        val visibleEnd = info.viewportEndOffset - (info.afterContentPadding - laidSpace)
        val missing = info.totalItemsCount - 1 - last.index
        if (missing == 0) return (last.offset + last.size - visibleEnd).coerceAtLeast(0)
        if (missing > 3) return Int.MAX_VALUE
        val pastEnd = (last.offset + last.size - visibleEnd).coerceAtLeast(0)
        return if (pastEnd > 0) pastEnd + missing * nearEndPx else Int.MAX_VALUE
    }

    /**
     * How far the list scrolls when it loses [lost] px under the thread's end (the keyboard opening): only what the thread's end
     * would go under the composer by, never into the blank space under it. A turn's [turnSpace] stays after the turn: scrolled by
     * all it lost, the list took the thread above the screen and showed a black page, more with every keyboard opening (the
     * user's screenshots of 8.2.5, Pixel 10, main chat, a photo being made: UI-56).
     */
    private fun endRides(lost: Int): Int {
        val at = endOffset()
        return when {
            at == Int.MAX_VALUE -> lost
            at >= 0 -> lost
            else -> (lost + at).coerceAtLeast(0)
        }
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
        val isMedia = newest != null && !readFromStart(newest.key) && newestActiveMedia(newest)
        val mediaEmerged = isMedia && (key != observedNewest || !observedNewestMedia)
        observedNewestMedia = isMedia
        lastIndex = items.size - 1
        if (key == observedNewest) {
            if (mediaEmerged && newest != null && followsEmergingCard(items, newest)) {
                diag("media card emerged in-place for recent turn: re-enabling follow key=$key")
                return { follow = true }
            }
            return null
        }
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
            if (follow) return null
            list.requestScrollToItem(lastIndex, END)
            return { follow = true }
        }
        // Opened (or loaded) while following: at the end in the first layout, not a frame later. A restored reading position
        // is left where it is (ChatScreen restores it).
        if (loaded && follow) list.requestScrollToItem(lastIndex, END)
        // A photo or video card emerging under the user's turn (e.g. a pending «Пише…» row turning into GenerationCanvas
        // with the same message ID, or a new media row) must always scroll its live status at the bottom into view,
        // even if a subtle touch or layout jitter while the keyboard was open dropped follow during the transition.
        if (!readFromStart(newest.key) && newestActiveMedia(newest) && followsEmergingCard(items, newest)) {
            diag("media card emerged for recent turn: re-enabling follow key=$key")
            return { follow = true }
        }
        return null
    }

    /**
     * A photo or video card coming in a turn the user sent in the last [FRESH_SEND_MS] is followed into view (9.3.8, the
     * card under the keyboard) — unless the user dragged the list since that turn began: following stops when the user
     * scrolls up and only the user brings it back (AGENTS «Core principles»). 9.3.8 turned it on whatever the user did.
     */
    private fun followsEmergingCard(items: List<ChatItem>, newest: ChatItem): Boolean {
        if (anchorTurns || follow || list.isScrollInProgress) return false
        val now = System.currentTimeMillis()
        val turnAt = (items.getOrNull(items.lastIndex - 1) as? ChatItem.User)?.message?.created?.takeIf { now - it in 0..FRESH_SEND_MS }
            ?: (newest as? ChatItem.Assistant)?.message?.created?.takeIf { now - it in 0..FRESH_SEND_MS }
            ?: return false
        return lastDragAt < turnAt
    }

    private fun newestActiveMedia(item: ChatItem): Boolean =
        item is ChatItem.Assistant && item.message.status in setOf("Connecting", "Preparing", "Thinking", "Streaming", "ToolCall") &&
            item.message.images == "[]"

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
        lifted = 0
        list.requestScrollToItem(index, topLiftPx)
        anchorIndex = index
        diag("startTurn key=$key index=$index last=$lastIndex space=$turnSpace tallest=$tallest")
        return { follow = false; anchor = key }
    }

    /** The user's drag: off at once, decided again on the settled layout (after the fling's last frame). */
    suspend fun trackUser() = coroutineScope {
        var dragged = false
        launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) { diag("drag"); dragged = true; lastDragAt = System.currentTimeMillis(); follow = false; anchor = null; lifted = 0 } } }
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
            if (list.isScrollInProgress) null
            else {
                val info = list.layoutInfo
                val last = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }
                EndState(if (follow && anchor == null) followGap() else 0, info.totalItemsCount, last?.size ?: -1,
                    info.viewportSize.height, info.afterContentPadding, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
            }
        }.collect { now ->
            if (now == null) return@collect
            val was = before
            before = now
            val gap = now.gap
            if (gap <= 0) return@collect
            // The end went down because another scroll moved the viewport up (accessibility, a test, a restored position), with
            // no new item, the newest the same height, the same viewport and padding. Ignoring downward brings-into-view and
            // earlier-item height loads (e.g. an attached image resolving its aspect ratio) avoids dropping follow mid-send.
            val movedUp = was != null && (now.firstIndex < was.firstIndex || (now.firstIndex == was.firstIndex && now.firstOffset < was.firstOffset))
            if (movedUp && was.gap < gap && now.count == was.count && now.viewport == was.viewport &&
                now.padding == was.padding && (now.lastSize == was.lastSize || now.lastSize < 0)) { diag("follow off: moved by another scroll was=$was now=$now"); follow = false; return@collect }
            try {
                when {
                    // Never scrollToItem from here: it measures on the spot, and mid-layout the lazy list reused a node twice
                    // («node attached multiple times», RegenerateUiTest). A request is applied by the next measure.
                    gap == Int.MAX_VALUE -> { diag("follow: end not in view, to the last item now=$now"); list.requestScrollToItem(lastIndex.coerceAtLeast(0), END) }
                    shouldGlide(gap) -> {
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
     * Carries the list to a growing end over the next frames on a critically damped spring ([closes], [FOLLOW_OMEGA]), for as
     * long as the end keeps growing: it starts slowly, keeps its speed when a new line comes and slows to the end. Taken at
     * once, every new line of a streamed reply threw the thread up by its height in one frame, every 0.15–0.25 s, while the words above it faded in smoothly (UI-40, Pixel 10 8.1.9, Mark: «екран гортається з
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
     * the composer (Pixel 10 rc.58, 16:00, Olena).
     */
    private fun room(): Int {
        val info = list.layoutInfo
        val newest = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }
        return newest?.takeIf { readFromStart(it.key) }?.offset?.takeIf { it >= 0 }?.plus(topLiftPx) ?: Int.MAX_VALUE
    }

    /**
     * A step that comes at once is glided when it must stop at its beginning, is taller than the screen, or is a photo or video
     * card's ([readFromStart] false: its canvas, picture or failure card comes whole, never line by line). UI-47 (the user's
     * recording, Pixel 10 8.2.0, Character 1, keyboard open: «анімація трохи зіпсувалася … раніше було більш стабільно»): since
     * 8.1.11 a card shorter than the screen was eased like a streamed line — a part of its whole 1 000–1 250 px gap in each
     * frame — and the thread was thrown up 204 px in the frame the canvas came (its first frame is a long one), where a glide
     * starts slowly. Lines of text are still eased (UI-40).
     */
    private fun wantsGlide(gap: Int): Boolean {
        val info = list.layoutInfo
        if (info.visibleItemsInfo.lastOrNull()?.index != info.totalItemsCount - 1) return false
        return gap > room() || gap > info.viewportSize.height || newestIsCard()
    }

    /**
     * When the newest item is a photo/video card (`readFromStart == false`), its live status is at the bottom of the card:
     * it wants to glide to its bottom even when [gap] is smaller than [glideStepPx] (e.g. a shorter card or tall viewport).
     */
    private fun shouldGlide(gap: Int): Boolean =
        wantsGlide(gap) && (gap > glideStepPx || newestIsCard())

    private fun newestIsCard(): Boolean {
        val info = list.layoutInfo
        val newest = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 } ?: return false
        return !readFromStart(newest.key)
    }

    private suspend fun easeToEnd() {
        list.scroll {
            var last = 0L
            var left = 0f
            var speed = 0f
            while (true) {
                // The first frame moves: waiting a frame before it left the end two frames behind a new line.
                val now = withFrameNanos { it }
                val gap = if (follow && anchor == null) followGap() else 0
                if (gap <= 0 || gap == Int.MAX_VALUE || gap - left > glideStepPx && wantsGlide(gap) || newestIsCard()) break
                val seconds = if (last == 0L) FRAME_S else ((now - last) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_S)
                last = now
                val (rest, closing) = closes(gap.toFloat(), speed, seconds, FOLLOW_OMEGA)
                val settled = rest < SETTLE_PX
                speed = if (settled) 0f else closing
                left = gap - scrollBy(if (settled) gap.toFloat() else gap - rest)
            }
        }
    }

    /**
     * Opens the live [bubbles] to their lines (UI-52) and, in the same frame, scrolls the list by what they grew while it follows
     * its end (only by what would go under the composer, [endRides]). Both are written before the frame's layout, so the bubble's
     * end stands where it was while it grows: followed after the layout, by [followEnd], the end went 30 px under the composer
     * and came back with every line (8.2.6, ChatMotionAuditUiTest: the list moved 0, 0, 3, 17, 14… px as the bubble grew 7, 12,
     * 14, 12… px — two frames late and then catching up; the user: «скачки в персонажах збереглися»).
     */
    suspend fun driveBubbles() {
        for (wake in bubbles.wake) {
            var last = 0L
            while (bubbles.live.any { it.opening }) {
                val now = withFrameNanos { it }
                val seconds = if (last == 0L) FRAME_S else ((now - last) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_S)
                last = now
                var grew = 0
                for (bubble in bubbles.live) if (bubble.opening) grew += bubble.step(seconds)
                // The bubbles are laid out again with their new height in this frame's layout, and the list with this scroll.
                bubbles.frame++
                if (grew > 0 && follow && anchor == null) {
                    val by = endRides(grew)
                    // A request is applied by this frame's measure, against the bubble's new height; a delta is consumed at once,
                    // against the old one, and at the end it was nothing (the list cannot scroll past an end not yet grown).
                    // While following eases a gap the end is under the screen, so a delta is taken, and the ease is not cancelled.
                    if (by > 0) {
                        if (list.isScrollInProgress) list.dispatchRawDelta(by.toFloat())
                        else list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + by)
                    }
                }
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
                val drift = at - (-topLiftPx - lifted)
                if (drift != 0) diag("drift $drift at=$at lifted=$lifted scrolling=${list.isScrollInProgress}")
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
    private data class EndState(val gap: Int, val count: Int, val lastSize: Int, val viewport: Int, val padding: Int, val firstIndex: Int, val firstOffset: Int)

    /** One line per decision in logcat (tag FlakScroll): what the device did, for a recording that shows a defect. */
    private fun diag(line: String) { if (dev.flak.ai.domain.diagnosticsAllowed) android.util.Log.d("FlakScroll", line) }

    private companion object {
        val NOT_OBSERVED = Any()
        /** Past any item's height: the list stops at its end. */
        const val END = Int.MAX_VALUE / 4
        const val GLIDE_MS = 220
        /** A frame at 60 Hz (s): the first frame of a motion, which has no frame before it to measure from. */
        const val FRAME_S = 1f / 60f
        /** The longest frame a motion steps over (s): a frame dropped never throws it forward. */
        const val MAX_FRAME_S = 0.05f
        /** What is left of a motion when it is taken whole (px): under a pixel, never a visible jump. */
        const val SETTLE_PX = 1f
        /** How fast following closes a gap (rad/s): critically damped, a line in about 0.25 s, its first frame a small part. */
        const val FOLLOW_OMEGA = 20f
        /** A user message this recent, the newest when the screen first sees it, is one just sent (a new chat's first message). */
        const val FRESH_SEND_MS = 10_000L
    }
}

/**
 * A gap closed by a critically damped spring over [seconds], from the [speed] (px/s) it was closing at: what is left of it and
 * the new speed. It starts from the speed it had — a new line taken while the list moves never stops or kicks it — and slows
 * to its end with no last jump. The exponential ease of 8.1.10–8.2.6 started each step at its fastest, a sixth of the gap in
 * the first frame (87 px for the sent message and her «Пише…» row), and every line started again from that kick.
 */
internal fun closes(gap: Float, speed: Float, seconds: Float, omega: Float): Pair<Float, Float> {
    val decay = exp(-omega * seconds)
    // The gap's rate of change is -speed; c is the spring's constant of motion for a critically damped system.
    val c = -speed + omega * gap
    val rest = (gap + c * seconds) * decay
    val closing = (speed + omega * c * seconds) * decay
    return rest to closing
}

/** One bubble opening to its content's height (UI-52): laid out at [shown], stepped toward [target] by a spring. */
internal class BubbleGrowth {
    /** The content's height in its latest measure (px); -1 before the first. */
    var target = -1f
    /** The height laid out (px); -1 before the first measure. */
    var shown = -1f
    private var speed = 0f
    val opening get() = shown >= 0f && shown < target

    /** Takes the content's height at once: the first measure, a shorter one, a bubble no longer written. */
    fun snap(height: Float) { target = height; shown = height; speed = 0f }

    /** One frame of opening; returns how many pixels its laid-out height grew. */
    fun step(seconds: Float): Int {
        val was = shown.roundToInt()
        val (rest, closing) = closes(target - shown, speed, seconds, BUBBLE_OMEGA)
        if (rest < 0.5f) { shown = target; speed = 0f } else { shown = target - rest; speed = closing }
        return shown.roundToInt() - was
    }

    private companion object {
        /** A critically damped spring of stiffness 900, as the bubble's growth was (about 0.15 s to a line). */
        const val BUBBLE_OMEGA = 30f
    }
}

/** A chat list's live bubbles and the frame they were last stepped in: [ChatScrollController.bubbles]. */
class BubbleMotion internal constructor() {
    internal val live = mutableListOf<BubbleGrowth>()
    /** Read by a live bubble's measure, so each step lays it out again in the frame it was made. */
    internal var frame by mutableIntStateOf(0)
    internal val wake = Channel<Unit>(Channel.CONFLATED)
}

/** The bubbles of the chat list a message is drawn in; null outside one (its bubble then takes its height at once). */
internal val LocalBubbleMotion = androidx.compose.runtime.staticCompositionLocalOf<BubbleMotion?> { null }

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
