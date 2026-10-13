package dev.flak.ai.ui.chat

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
 * fixed point (0, 0). [follow] is the only flag: the thread keeps its end in view while it is on.
 * Only the user's own drag switches it off, and the settled position after that drag decides it again;
 * programmatic scrolls never change it.
 */
@Stable
class ChatScrollController(val list: LazyListState, initialFollow: Boolean, private val nearEndPx: Int) {
    var follow by mutableStateOf(initialFollow)
        private set

    /** The key of a reply row being scrolled into view smoothly; null when none. */
    internal var glideTarget by mutableStateOf<Any?>(null)
        private set

    private var observedNewest: Any? = NOT_OBSERVED

    /** «До останнього» shows only once the user has left the end; while following it would only flicker. */
    val showJump by derivedStateOf { list.layoutInfo.totalItemsCount > 0 && list.canScrollBackward && !follow }

    val atEnd get() = isNearEnd(list, nearEndPx)

    /**
     * Called during composition with the newest item. The user's own new message is pinned in this
     * very measure pass (requestScrollToItem is meant for composition; a pin from an effect landed a
     * frame late and the thread jumped up — Pixel 10, 2026-10-09 19:34). A reply row that appears under
     * it while following is glided into view instead: pinned at once it lifted the whole thread by its
     * height in one frame (rc.6 recording). Returns the state change to apply after composition.
     */
    fun onNewestComposed(newest: ChatItem?): (() -> Unit)? {
        val key = newest?.key
        if (observedNewest === NOT_OBSERVED) { observedNewest = key; return null }
        if (key == observedNewest) return null
        val inserted = observedNewest != null && newest != null
        observedNewest = key
        if (!inserted) return null
        if (shouldForceFollow(newest)) {
            list.requestScrollToItem(0, 0)
            return { follow = true }
        }
        return if (follow) ({ glideTarget = key }) else null
    }

    /** The user's drag: off at once, decided again on the settled layout (after the fling's last frame). */
    suspend fun trackUser() = coroutineScope {
        var dragged = false
        launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) { dragged = true; follow = false } } }
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && dragged) {
                withFrameNanos { }
                follow = isNearEnd(list, nearEndPx)
                dragged = false
            }
        }
    }

    /**
     * Moves the thread up to a glided row over a short tween, up to three frames of measuring. A drag
     * cancels the scroll; the target is cleared either way (it used to stay set after a cancelled glide).
     */
    suspend fun runGlides() {
        snapshotFlow { glideTarget }.collectLatest { key ->
            if (key == null) return@collectLatest
            try {
                repeat(3) {
                    withFrameNanos { }
                    if (!follow || isNearEnd(list, 0)) return@repeat
                    val distance = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset
                        else list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }?.size?.plus(list.layoutInfo.mainAxisItemSpacing)
                            ?: (list.layoutInfo.viewportSize.height / 4)
                    list.animateScrollBy(-distance.toFloat(), androidx.compose.animation.core.tween(220))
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
     * Main chat: while the user reads above the end (following off) and the newest reply is partly in view, a
     * change of its height keeps everything above it where it was. The list is laid out bottom-up, so each line
     * the reply grew pushed the text being read up by that line. dispatchRawDelta works under the user's drag
     * or fling and is no drag of the user's, so following stays as the user left it.
     */
    suspend fun holdWhileReading() {
        var key: Any? = null
        var size = -1
        snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }?.let { it.key to it.size } }
            .collect { newest ->
                val (newKey, newSize) = newest ?: (null to -1)
                if (newKey != null && newKey == key && size >= 0 && newSize != size && !follow &&
                    list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset > 0
                ) list.dispatchRawDelta((newSize - size).toFloat())
                key = newKey
                size = newSize
            }
    }

    /** «До останнього»: back to the end and following again. */
    suspend fun jumpToLatest() {
        follow = true
        list.scrollToItem(0, 0)
    }

    /** Opened from a notification: show that item (its end, when it is the newest). [index] is in chat order. */
    fun focus(index: Int, lastIndex: Int) {
        follow = index == lastIndex
        if (follow) list.requestScrollToItem(0, 0) else list.requestScrollToItem(lastIndex - index)
    }

    /**
     * After the composer changed size: repair a displaced end while following. Only then — scrolling
     * to item 0 on every IME frame made the list jump behind modal sheets that take focus.
     */
    fun repinIfFollowing() {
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

    private companion object { val NOT_OBSERVED = Any() }
}
