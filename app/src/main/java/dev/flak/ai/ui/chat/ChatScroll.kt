package dev.flak.ai.ui.chat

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
 * The one owner of the chat list's position (docs/CHAT_UI_STABILIZATION.md §3).
 *
 * Before rc.13 seven pieces of code moved the same [LazyListState] from two composables, sharing the
 * follow flag as a passed-around MutableState: viewport restore, the pin on Send in composition, the
 * glide to a new reply row, the notification focus, the repin after the composer resized, the jump
 * button and the user's drag. Every one of them now goes through this class, with the behaviour each
 * had (the reasons are kept beside each method).
 *
 * The list is laid out bottom-up (reverseLayout): the newest item is index 0 and "the end" is the
 * fixed point (0, 0). [follow] keeps the thread's end in view while it is on. Only the user's own drag
 * switches it off, and the settled position after that drag decides it again; programmatic scrolls never
 * change it.
 *
 * The user's own new message is the turn's [anchor] (the user, 2026-10-16, after ChatGPT's chat): it goes to
 * the top of the screen and the reply is written under it while the screen stays still. [turnSpace] is the
 * blank space under the newest item that lets the message stand at the top; it shrinks by what the reply
 * grows, and once it is gone the list is held so the message stays where it is. The user's drag, the jump
 * button and a notification focus end the anchor.
 */
@Stable
class ChatScrollController(val list: LazyListState, initialFollow: Boolean, private val nearEndPx: Int, private val glideStepPx: Int = nearEndPx) {
    var follow by mutableStateOf(initialFollow)
        private set

    /** The key of a reply row being scrolled into view smoothly; null when none. */
    internal var glideTarget by mutableStateOf<Any?>(null)
        private set

    /** The user's message kept at the top while its reply is written under it; null when none. */
    var anchor by mutableStateOf<Any?>(null)
        private set

    /** Blank space under the newest item (px), so the [anchor] can stand at the top of the screen. */
    var turnSpace by mutableIntStateOf(0)
        private set

    /** The anchor whose rise to the top has finished: later changes of the window are made up at once. */
    private var risen: Any? = null

    private var observedNewest: Any? = NOT_OBSERVED

    /** «До останнього» shows only once the user has left the end; while following it would only flicker. */
    val showJump by derivedStateOf { list.layoutInfo.totalItemsCount > 0 && list.canScrollBackward && !follow }

    val atEnd get() = isNearEnd(list, nearEndPx)

    /**
     * Called during composition with the newest item. The user's own new message, sent while the thread is
     * at its end, glides up from under the composer like a reply row: pinned in this measure pass it lifted
     * the whole thread by its height in one frame («коли я пишу моє повідомлення дьоргане», Pixel 10,
     * 4.2.0-rc.16). Sent while reading above, it is pinned at once (requestScrollToItem is meant for
     * composition; a pin from an effect landed a frame late and the thread jumped up — Pixel 10,
     * 2026-10-09 19:34). A reply row that appears under it while following is glided into view too (rc.6
     * recording). Returns the state change to apply after composition.
     */
    fun onNewestComposed(newest: ChatItem?): (() -> Unit)? {
        val key = newest?.key
        if (observedNewest === NOT_OBSERVED) { observedNewest = key; return null }
        if (key == observedNewest) return null
        val inserted = observedNewest != null && newest != null
        observedNewest = key
        if (!inserted) return null
        if (shouldForceFollow(newest)) {
            // The user's own message starts a turn: at the end in this measure pass (it never appears under the end),
            // then raised to the top by [keepAnchor], with its reply written under it and no following.
            list.requestScrollToItem(0, 0)
            return { follow = false; glideTarget = null; anchor = key }
        }
        return if (follow) ({ glideTarget = key }) else null
    }

    /** The user's drag: off at once, decided again on the settled layout (after the fling's last frame). */
    suspend fun trackUser() = coroutineScope {
        var dragged = false
        launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) { dragged = true; follow = false; anchor = null } } }
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && dragged) {
                withFrameNanos { }
                follow = isNearEnd(list, nearEndPx)
                dragged = false
            }
        }
    }

    /**
     * Moves the thread up to a glided row over an even tween, then again while its height changed meanwhile (at
     * most four times). The distance is the row's own place under the end: estimated (a quarter of the screen when
     * the row was not laid out yet) a tall message stopped 320 px under the composer, and the list's own
     * animateScrollToItem moved a short one 120 px in three frames (SendScrollUiTest, 4.2.0-rc.17). A drag cancels
     * the scroll; the target is cleared either way (it used to stay set after a cancelled glide).
     */
    suspend fun runGlides() {
        snapshotFlow { glideTarget }.collectLatest { key ->
            if (key == null) return@collectLatest
            try {
                repeat(4) {
                    withFrameNanos { }
                    if (!follow || isNearEnd(list, 0)) return@repeat
                    // Laid out in the bottom padding, the newest row's offset is how far it is under the end.
                    val newest = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }
                    if (newest != null && newest.offset < 0) list.animateScrollBy(newest.offset.toFloat(), androidx.compose.animation.core.tween(GLIDE_MS))
                    else list.animateScrollToItem(0, 0)
                }
            } catch (e: CancellationException) {
                // A drag or the jump button took the list over: this glide is done. A cancelled
                // coroutine (the screen left, or a newer target) still ends here.
                if (!currentCoroutineContext().isActive) throw e
            } finally {
                if (glideTarget == key) glideTarget = null
            }
        }
    }

    /**
     * A change of the newest row's height. While the user reads above the end (following off) and the row is
     * partly in view, everything above it stays where it was: the list is laid out bottom-up, so each line the
     * reply grew pushed the text being read up by that line. While following, a step taller than [glideStepPx] in
     * one frame — the «Пише…» bubble with its label and reserved actions after an empty «preparing» row, a photo
     * card, an error card, a caption — is held under the end and glided up like a new row: at once it lifted the
     * whole thread by its height in one frame (302 px, SendScrollUiTest, 4.2.0-rc.17). Smaller steps (the text
     * growing line by line) follow as they are. dispatchRawDelta works under the user's drag or fling and is no
     * drag of the user's, so following stays as the user left it.
     */
    suspend fun holdWhileReading() {
        var key: Any? = null
        var size = -1
        snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }?.let { it.key to it.size } }
            .collect { newest ->
                val (newKey, newSize) = newest ?: (null to -1)
                if (newKey != null && newKey == key && size >= 0 && newSize != size) {
                    // Following, the row grows as it is (4.2.0-rc.19): the hold-and-glide of rc.17 fed a height that changed
                    // every frame on Pixel 10 back into the list, and the reply jumped without end.
                    // While a turn is anchored, keepAnchor holds the thread (both would move it twice).
                    if (anchor == null && !follow && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset > 0) list.dispatchRawDelta((newSize - size).toFloat())
                }
                key = newKey
                size = newSize
            }
    }

    /**
     * Keeps the [anchor] at the top of the screen (under the list's top padding) while its reply is written under it.
     * Too low (just sent, at the end): [turnSpace] grows under the thread over a short tween. Too high (the reply grew):
     * the space shrinks by as much, and once it is gone the list is scrolled back by the rest, so nothing on screen moves.
     * An anchor out of view or no anchor: nothing is done.
     */
    suspend fun keepAnchor(animated: Boolean = true) = coroutineScope {
        snapshotFlow {
            val key = anchor ?: return@snapshotFlow null
            val info = list.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return@snapshotFlow null
            // In the bottom-up list an item's offset counts from the content's bottom edge.
            val top = -info.viewportStartOffset + item.offset + item.size
            val wanted = info.viewportEndOffset - info.viewportStartOffset - info.afterContentPadding
            wanted - top
        }.collect { diff ->
            if (diff == null) return@collect
            if (diff == 0) { risen = anchor; return@collect }
            if (diff > 0) {
                if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) {
                    // The layout takes the new place at once — one owner of turnSpace, no tween fighting the reply's growth (rc.32:
                    // a padding tween and the hold both wrote it, the message overshot and fell back). Only the sent message's own
                    // rise is seen as motion: the list is drawn where it was and slides up (transform only).
                    turnSpace += diff
                    if (animated && risen != anchor) launch {
                        // The new padding is laid out in the next frame; the offset starts in that same frame (withFrameNanos runs
                        // before its measure), so the message is never drawn below its place for a frame.
                        withFrameNanos { }
                        rise.snapTo(rise.value + diff)
                        rise.animateTo(0f, androidx.compose.animation.core.tween(ANCHOR_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                    }
                } else list.dispatchRawDelta(-diff.toFloat())
            } else {
                val fromSpace = minOf(turnSpace, -diff)
                if (fromSpace > 0) turnSpace -= fromSpace
                val rest = -diff - fromSpace
                if (rest > 0) list.dispatchRawDelta(rest.toFloat())
            }
        }
    }

    /** How far below its laid-out place the list is drawn while the sent message rises (px, decays to 0); a transform only. */
    val riseOffset: Float get() = rise.value
    private val rise = androidx.compose.animation.core.Animatable(0f)

    /** «До останнього»: back to the end and following again. */
    suspend fun jumpToLatest() {
        anchor = null
        follow = true
        list.scrollToItem(0, 0)
    }

    /** Opened from a notification: show that item (its end, when it is the newest). [index] is in chat order. */
    fun focus(index: Int, lastIndex: Int) {
        anchor = null
        follow = index == lastIndex
        if (follow) list.requestScrollToItem(0, 0) else list.requestScrollToItem(lastIndex - index)
    }

    /**
     * After the composer changed size: repair a displaced end while following. Only then — scrolling
     * to item 0 on every IME frame made the list jump behind modal sheets that take focus.
     */
    fun repinIfFollowing() {
        // Never during a glide: the composer shrinks right after a multi-line message is sent, and the pin put that
        // message in place in one frame (893 px, SendScrollUiTest, 4.2.0-rc.17); the glide ends at the end itself.
        if (glideTarget != null) return
        if (follow && (list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset != 0)) list.requestScrollToItem(0, 0)
    }

    /**
     * Back from the media viewer (the screen was disposed): the saved item at its saved place.
     * requestScrollToItem is applied by the next measure; scrollToItem forced a remeasure on the spot
     * and crashed when the effect resumed mid-layout (Pixel 10, rc.1).
     */
    suspend fun restore(viewport: ChatViewport, reversedItems: List<ChatItem>) {
        val keyIndex = viewport.itemKey?.let { key -> reversedItems.indexOfFirst { it.key == key } } ?: -1
        val index = if (keyIndex >= 0) keyIndex else viewport.index
        list.requestScrollToItem(index.coerceIn(0, reversedItems.lastIndex.coerceAtLeast(0)), viewport.offset)
        withFrameNanos { }
        val actual = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == viewport.itemKey }?.offset
        if (actual != null && viewport.anchorPosition != null) list.scrollBy((viewport.anchorPosition - actual).toFloat())
    }

    /** What is saved when the screen goes (viewer, chat switch): the first visible item and the follow choice. */
    fun viewport(reversedItems: List<ChatItem>): ChatViewport {
        val index = list.firstVisibleItemIndex
        // Accessibility/programmatic scrolling emits no drag: the measured position is authoritative.
        val anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        return ChatViewport(reversedItems.getOrNull(index)?.key, index, list.firstVisibleItemScrollOffset, follow && atEnd, anchor?.offset)
    }

    private companion object {
        val NOT_OBSERVED = Any()
        const val GLIDE_MS = 220
        /** How long the user's message takes to rise to the top of the screen. */
        const val ANCHOR_MS = 260
    }
}
