package dev.flak.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.ChatScrollController
import kotlinx.coroutines.launch
import org.junit.Assert.*
import androidx.compose.ui.draw.clipToBounds
import dev.flak.ai.ui.chat.bubbleGrowth
import androidx.compose.foundation.layout.padding
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The chat list's one position owner (ChatScrollController), on a top-down LazyColumn wired the way MessageList wires it
 * (rc.33). Positions, not presence: what is at the end, whether following, that a reading position is never stolen, and —
 * frame by frame — that what must stand still stands still in the very frame the reply grows (UI-15).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatScrollControllerTest {
    @get:Rule val compose = createComposeRule()

    private var counter = 0
    /** A message sent now; the history a chat opens with was written long ago ([old]). */
    private fun user(created: Long = System.currentTimeMillis()) = ChatItem.User(Message(id = "u${counter++}", conversationId = "c", role = "user", text = "user ${counter}", created = created))
    private val old = 1_000L
    private fun assistant() = ChatItem.Assistant(Message(id = "a${counter++}", conversationId = "c", role = "assistant", text = "reply ${counter}"), emptyList(), true)

    private lateinit var scroll: ChatScrollController
    private lateinit var scope: kotlinx.coroutines.CoroutineScope
    private val items = mutableStateListOf<ChatItem>()
    private val grown = mutableStateMapOf<Any, androidx.compose.ui.unit.Dp>()
    /** The replies still written, whose bubble opens to each new line (UI-52). */
    private val writing = androidx.compose.runtime.mutableStateListOf<Any>()
    /** The smooth keyboard's target height (px); null: the keyboard is not taken into the padding (the old path). */
    private var keyboardTarget by mutableStateOf<Int?>(null)
    /** What the keyboard's inset takes from under the list without the smooth keyboard (UI-51). */
    private var cut by mutableStateOf(0.dp)

    private fun show(initial: Int = 30, follow: Boolean = true, anchorTurns: Boolean = true, animated: Boolean = false, liftDp: Int = 0, readFromStart: (Any) -> Boolean = { true }, bubble: Boolean = false) {
        repeat(initial) { items += if (it % 2 == 0) user(old) else assistant() }
        compose.setContent {
            val list = remember { androidx.compose.foundation.lazy.LazyListState((items.size - 1).coerceAtLeast(0), if (items.isEmpty()) 0 else Int.MAX_VALUE / 4) }
            scope = rememberCoroutineScope()
            val lift = with(androidx.compose.ui.platform.LocalDensity.current) { liftDp.dp.roundToPx() }
            scroll = remember { ChatScrollController(list, follow, 150, anchorTurns = anchorTurns, topLiftPx = lift, readFromStart = readFromStart) }
            LaunchedEffect(scroll) { scroll.trackUser() }
            LaunchedEffect(scroll) { scroll.followEnd() }
            LaunchedEffect(scroll) { scroll.driveBubbles() }
            LaunchedEffect(scroll) { scroll.keepAnchor() }
            scroll.onNewestComposed(items)?.let { apply -> SideEffect(apply) }
            val space = with(androidx.compose.ui.platform.LocalDensity.current) { (scroll.spacePx() + (keyboardTarget?.let { scroll.keyboardPx(it) } ?: 0)).toDp() }
            androidx.compose.runtime.CompositionLocalProvider(dev.flak.ai.ui.chat.LocalBubbleMotion provides scroll.bubbles) {
            LazyColumn(state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 40.dp, bottom = 20.dp + space),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(0.dp, androidx.compose.ui.Alignment.Bottom),
                modifier = Modifier.fillMaxSize().padding(bottom = cut).then(scroll.keepsEndOnShrink).testTag("list")) {
                items(items.toList(), key = { it.key }) { item ->
                    val rowHeight = grown[item.key] ?: if (item is ChatItem.User) 80.dp else 240.dp
                    if (bubble && item !is ChatItem.User) Box(Modifier.fillMaxWidth().testTag("row-" + item.key)
                        .clipToBounds().bubbleGrowth(item.key in writing)) { Box(Modifier.fillMaxWidth().height(rowHeight)) { Text(item.key.toString()) } }
                    else Box(Modifier.fillMaxWidth().height(rowHeight).testTag("row-" + item.key)) { Text(item.key.toString()) }
                }
            }
            }
        }
        compose.waitForIdle()
    }

    private fun firstVisibleKey() = items[scroll.list.firstVisibleItemIndex].key
    private fun top(key: Any) = compose.onNodeWithTag("row-$key").fetchSemanticsNode().boundsInRoot.top
    private fun bottom(key: Any) = compose.onNodeWithTag("row-$key").fetchSemanticsNode().boundsInRoot.bottom
    private val listTop get() = compose.onNodeWithTag("list").fetchSemanticsNode().boundsInRoot.top
    private val listBottom get() = compose.onNodeWithTag("list").fetchSemanticsNode().boundsInRoot.bottom
    private val density get() = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density

    private fun readOlder() {
        compose.onNodeWithTag("list").performTouchInput { swipeDown(startY = top + 100f, endY = bottom - 100f, durationMillis = 300) }
        compose.waitForIdle()
    }

    /** Positions read straight from the last layout, frame by frame (no extra layout pass in between). */
    private fun laidOutTop(key: Any): Int? = scroll.list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset

    @Test fun aChatOpensAtItsEnd() {
        show()
        assertTrue(scroll.follow && scroll.atEnd)
        assertEquals("the newest item ends above the bottom padding", listBottom - 20 * density, bottom(items.last().key), 2f)
    }

    /**
     * Pixel 10 rc.34, main chat: its messages came a frame after its screen (the screen first had another chat's items), and
     * the reply was taken for a whole reply just arrived — the chat opened at the start of its last reply, following off.
     * A thread that is (re)loaded opens at its end.
     */
    @Test fun aChatWhoseMessagesArriveAfterItsScreenOpensAtItsEnd() {
        repeat(4) { items += if (it % 2 == 0) user(old) else assistant() }
        show(initial = 0)
        val other = assistant()
        grown[other.key] = 1500.dp
        compose.runOnIdle { items.clear(); items += ChatItem.User(Message(id = "q", conversationId = "c2", role = "user", text = "q", created = 1000)); items += other }
        compose.waitForIdle()
        assertTrue("opened at its end, following", scroll.follow && scroll.atEnd)
        assertEquals(listBottom - 20 * density, bottom(other.key), 2f)
    }

    @Test fun aDragLeavesTheEndAndANewReplyNeverStealsTheReadingPosition() {
        show()
        readOlder()
        assertFalse("the user's drag turned following off", scroll.follow)
        assertTrue("the jump button shows once the user left the end", scroll.showJump)
        val reading = firstVisibleKey()
        val at = top(reading)
        items += assistant()
        compose.waitForIdle()
        assertEquals("a reply keeps the reading position", reading, firstVisibleKey())
        assertEquals(at, top(reading), 1f)
        assertFalse(scroll.follow)
    }

    /**
     * Pixel 10 rc.32 («анімація пригає»): laid out bottom-up, a reply growing under the text being read pushed it up and a
     * correction brought it back a frame later. Top-down, the text above a growing reply stays put in every frame by itself.
     */
    @Test fun theTextAboveAGrowingReplyStaysInEveryFrameWhileTheUserReads() {
        show()
        val newest = items.last().key
        val previous = items[items.lastIndex - 1].key
        compose.onNodeWithTag("list").performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 200f, durationMillis = 1200) }
        compose.waitForIdle()
        assertFalse(scroll.follow)
        val before = laidOutTop(previous)!!
        compose.mainClock.autoAdvance = false
        for (h in 250..1200 step 10) {
            grown[newest] = h.dp
            compose.mainClock.advanceTimeByFrame()
            assertEquals("the text being read at ${h}dp", before, laidOutTop(previous))
        }
        compose.mainClock.autoAdvance = true
        assertFalse("growth never turns following on", scroll.follow)
    }

    /** Following the end, a growing reply keeps its end in view and never moves anything down. */
    @Test fun followingTheEndAGrowingReplyStaysAtTheEndAndOnlyMovesUp() {
        show()
        val newest = items.last().key
        compose.mainClock.autoAdvance = false
        var last = top(newest)
        for (h in 250..900 step 12) {
            grown[newest] = h.dp
            compose.mainClock.advanceTimeByFrame()
            val now = top(newest)
            assertTrue("the thread moved down at ${h}dp ($last → $now)", now <= last + 1f)
            last = now
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue(scroll.follow && scroll.atEnd)
    }

    /** A messenger chat: the user's message sent while reading above is at the end in the frame it appears. */
    /**
     * UI-40 (Pixel 10 8.1.9, Mark, the user's recording: «екран гортається з ривками»): following the end, every new line of a
     * streamed reply threw the thread up by its whole height in one frame. A reply that grows by a line at a time is followed over
     * several frames, never more than half a line in one, and the end is reached once it stops growing.
     */
    @Test fun followingTheEndANewLineIsEasedInNeverThrownInOneFrame() {
        show()
        val newest = items.last().key
        val line = 24
        compose.mainClock.autoAdvance = false
        var last = laidOutTop(newest)!!
        val moves = mutableListOf<Int>()
        for (lines in 1..8) {
            grown[newest] = (240 + lines * line).dp
            repeat(12) {
                compose.mainClock.advanceTimeByFrame()
                // The follower is a coroutine on the main looper: let what the frame posted run, as on the device.
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.waitForIdle()
                val now = laidOutTop(newest)!!
                moves += last - now
                last = now
            }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val half = line * density / 2
        assertTrue("the thread only moves up: $moves", moves.all { it >= 0 })
        assertTrue("never more than half a line (${half}px) in a frame: $moves", moves.all { it <= half })
        assertTrue("each line took several frames: $moves", moves.count { it > 0 } >= 8 * 3)
        assertTrue("the end is reached", scroll.follow && scroll.atEnd)
        assertEquals(listBottom - 20 * density, bottom(newest), 2f)
    }

    /**
     * UI-40 (Pixel 10 8.1.10, DeepSeek): a reply that comes faster than the follower was glided several lines at a time — the
     * reply grew by three or four lines during each 220 ms glide, so the next step was a glide again, and the thread pulsed
     * every 0.24 s. Followed at that speed, the list moves in every frame at a steady pace and stays near the end.
     */
    @Test fun aFastReplyIsFollowedAtASteadyPaceNotInGlides() {
        show()
        val newest = items.last().key
        val line = 24
        compose.mainClock.autoAdvance = false
        var last = laidOutTop(newest)!!
        val moves = mutableListOf<Int>()
        for (frame in 0 until 160) {
            // Four lines at once, then a line every three frames: more than a glide's step comes during each glide.
            if (frame % 3 == 0) grown[newest] = (240 + 4 * line + frame / 3 * line).dp
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val now = laidOutTop(newest)!!
            moves += last - now
            last = now
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val steady = moves.drop(60)
        assertTrue("the thread only moves up: $moves", moves.all { it >= 0 })
        assertTrue("it moves in every frame of the stream: $steady", steady.all { it > 0 })
        val mean = steady.average()
        assertTrue("no frame takes more than twice the steady pace (${mean}px): $steady", steady.all { it <= 2 * mean })
        assertTrue("the end is reached", scroll.follow && scroll.atEnd)
    }

    @Test fun aMessengerChatShowsTheUsersMessageAtTheEndInTheFrameItAppears() {
        show(anchorTurns = false)
        readOlder()
        compose.mainClock.autoAdvance = false
        val mine = user()
        items += mine
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        var seen = false
        repeat(6) { frame ->
            compose.mainClock.advanceTimeByFrame()
            if (laidOutTop(mine.key) != null) {
                seen = true
                assertEquals("frame $frame: at the end", listBottom - 20 * density, bottom(mine.key), 2f)
            }
        }
        assertTrue("the message was laid out", seen)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue(scroll.follow)
        assertNull(scroll.anchor)
    }

    /**
     * The user, 2026-10-16, after ChatGPT's chat (screen recording 06:12): the sent message goes to the top of the screen and
     * the reply is written under it while nothing on screen moves — short, then taller than the screen, then done — in every
     * frame, not only once it settles (UI-15). A drag ends it.
     */
    @Test fun theSentMessageStandsAtTheTopInEveryFrameWhileItsReplyIsWrittenUnderIt() {
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val wanted = listTop + 40 * density
        assertEquals("the message stands at the top", wanted, top(mine.key), 2f)
        val reply = assistant()
        grown[reply.key] = 40.dp
        items += reply
        compose.waitForIdle()
        assertEquals("a reply row under it moves nothing", wanted, top(mine.key), 2f)
        val at = laidOutTop(mine.key)
        compose.mainClock.autoAdvance = false
        for (height in 40..2000 step 15) {
            grown[reply.key] = height.dp
            compose.mainClock.advanceTimeByFrame()
            assertEquals("the reply grew to ${height}dp and the message moved", at, laidOutTop(mine.key))
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(wanted, top(mine.key), 2f)
        assertFalse(scroll.follow)
        assertEquals("the blank space is gone once the reply fills the screen", 0, scroll.turnSpace)
        assertTrue("the rest of the reply is below the screen, so the jump button shows", scroll.showJump)
        readOlder()
        assertNull("the user's drag ends the turn's anchor", scroll.anchor)
    }

    /**
     * Pixel 10 rc.35 (recording 06:44): the «Пише…» row came in the same frame as the sent message, so the newest item was the
     * reply, the sent message was never seen, and it stayed under the earlier reply. It is found among the items added.
     */
    @Test fun theSentMessageIsAnchoredWhenItsReplyRowComesInTheSameFrame() {
        show()
        val mine = user()
        val reply = assistant()
        grown[reply.key] = 60.dp
        items += mine
        items += reply
        compose.waitForIdle()
        assertEquals("the sent message is the anchor", mine.key, scroll.anchor)
        assertEquals("it stands at the top", listTop + 40 * density, top(mine.key), 2f)
    }

    /**
     * Pixel 10 rc.36 (recording 07:33): the sent message rose a quarter of the way and stopped. Its «Пише…» row was replaced by
     * the stored reply row (another key) while it rose: the thread read as reloaded, the same turn was started again, and its
     * scroll request cut the rise. The whole rise is made, frame after frame upward, to the top.
     */
    @Test fun theRiseIsNotCutWhenTheWaitingRowIsReplacedByTheStoredReply() {
        show(animated = true)
        val mine = user()
        val waiting = assistant()
        grown[waiting.key] = 60.dp
        items += mine
        items += waiting
        compose.mainClock.autoAdvance = false
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        val stored = ChatItem.Assistant(Message(id = "stored", conversationId = "c", role = "assistant", text = "", status = "Streaming"), emptyList(), true)
        grown[stored.key] = 60.dp
        items.removeAt(items.lastIndex)
        items += stored
        // Room's rows replace the shown ones: for a frame the waiting row is gone and the list holds another copy.
        repeat(40) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("the anchor", mine.key, scroll.anchor)
        assertEquals("it rose all the way to the top", listTop + 40 * density, top(mine.key), 2f)
    }

    /** The same in a messenger chat: the thread goes to its end and follows it. */
    @Test fun aMessengerChatFollowsWhenTheReplyRowComesWithTheSentMessage() {
        show(anchorTurns = false)
        readOlder()
        val mine = user()
        items += mine
        items += assistant()
        compose.waitForIdle()
        assertTrue(scroll.follow && scroll.atEnd)
    }

    /**
     * After ChatGPT (the user's recordings, 2026-10-17): the sent message is at the top in the very frame it is first laid out,
     * and never moves after — no travel up the screen (the rc.36 tween stopped a quarter of the way on Pixel 10).
     */
    @Test fun theSentMessageIsAtTheTopInTheFrameItFirstAppears() {
        show()
        compose.mainClock.autoAdvance = false
        val mine = user()
        items += mine
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        val tops = mutableListOf<Int?>()
        repeat(20) { frame ->
            compose.mainClock.advanceTimeByFrame()
            tops += laidOutTop(mine.key)
            if (frame == 6) { val r = assistant(); grown[r.key] = 900.dp; items += r; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        }
        compose.mainClock.autoAdvance = true
        val drawn = tops.filterNotNull()
        assertTrue("laid out: $tops", drawn.isNotEmpty())
        assertTrue("at the top in its first frame and every frame after: $tops", drawn.all { it == 0 })
        assertEquals(mine.key, scroll.anchor)
    }

    /**
     * Pixel 10 rc.38: put at the edge of the list's top padding, the message stood 118 dp under the top bar with the end of
     * the earlier reply showing above it. Lifted into the padding, it stands just under the bar, and stays there while a long
     * reply is written and after the space under it is gone.
     */
    @Test fun theSentMessageIsLiftedIntoTheTopPaddingJustUnderTheBar() {
        show(liftDp = 28)
        val mine = user()
        items += mine
        compose.waitForIdle()
        val wanted = listTop + 12 * density
        assertEquals("12 dp under the list's top", wanted, top(mine.key), 2f)
        val reply = assistant()
        grown[reply.key] = 60.dp
        items += reply
        compose.waitForIdle()
        for (h in listOf(300, 900, 1600, 2400)) {
            grown[reply.key] = h.dp
            compose.waitForIdle()
            assertEquals("still there at ${h}dp", wanted, top(mine.key), 2f)
        }
        assertEquals(0, scroll.turnSpace)
    }

    /** A short reply: the blank space under it stays exactly what keeps the message at the top. */
    @Test fun aShortReplyLeavesTheMessageAtTheTopAndNoJumpButton() {
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val reply = assistant()
        grown[reply.key] = 120.dp
        items += reply
        compose.waitForIdle()
        assertEquals(listTop + 40 * density, top(mine.key), 2f)
        assertFalse("nothing under the reply to jump to", scroll.showJump)
        assertTrue(scroll.turnSpace > 0)
    }

    /**
     * Pixel 10 rc.32, 03:23: a new chat gets its id with its first message and the screen a new controller. The newest item,
     * a user message of a moment ago, is a sent one: it stands at the top and the reply is written under it.
     */
    @Test fun aNewChatsFirstMessageIsAnchoredToo() {
        items += ChatItem.User(Message(id = "first", conversationId = "c", role = "user", text = "перше", created = System.currentTimeMillis()))
        show(initial = 0)
        assertEquals("the just-sent first message is the anchor", "first", scroll.anchor)
        assertFalse(scroll.follow)
        val reply = assistant()
        grown[reply.key] = 1500.dp
        items += reply
        compose.waitForIdle()
        assertEquals("it stands at the top while its reply grows", listTop + 40 * density, top("first"), 2f)
    }

    /**
     * Pixel 10 rc.32, Character 1 (03:32): in a character chat the anchored turn left the history above the screen and a blank page
     * under a one-line message. A character chat is a messenger: the sent message and its reply stay at the end, which follows.
     */
    @Test fun aCharacterChatFollowsTheEndInsteadOfAnchoringTheTurn() {
        items += ChatItem.User(Message(id = "fresh", conversationId = "c", role = "user", text = "привіт", created = System.currentTimeMillis()))
        show(initial = 0, anchorTurns = false)
        assertNull("a just-sent first message is not anchored", scroll.anchor)
        repeat(20) { items += if (it % 2 == 0) assistant() else user(old) }
        compose.waitForIdle()
        val mine = user()
        items += mine
        compose.waitForIdle()
        assertNull(scroll.anchor)
        assertEquals("no blank page under the message", 0, scroll.turnSpace)
        val reply = assistant()
        grown[reply.key] = 120.dp
        items += reply
        compose.waitForIdle()
        assertTrue("the reply is at the end and followed", scroll.follow && scroll.atEnd)
        // It streams line by line: followed to its end, never moving anything down.
        compose.mainClock.autoAdvance = false
        var last = top(reply.key)
        for (h in 120..1500 step 8) {
            grown[reply.key] = h.dp
            compose.mainClock.advanceTimeByFrame()
            val now = top(reply.key)
            assertTrue("moved down at ${h}dp", now <= last + 1f)
            last = now
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("the end of the reply is in view and followed", scroll.follow && scroll.atEnd)
        assertEquals(0, scroll.turnSpace)
    }

    /** A reply that arrives whole and taller than the screen (a held character reply) is shown from its beginning. */
    @Test fun aWholeReplyTallerThanTheScreenIsShownFromItsBeginning() {
        show(anchorTurns = false)
        val reply = assistant()
        grown[reply.key] = 1500.dp
        items += reply
        compose.waitForIdle()
        assertEquals("its beginning at the top", listTop + 40 * density, top(reply.key), 2f)
        assertFalse("the user reads it from there", scroll.follow)
        assertTrue(scroll.showJump)
    }

    /**
     * Pixel 10 rc.58 16:00 (Olena, keyboard open): a whole reply taller than the room stopped at the edge of the list's top
     * padding, far under the top bar, and half of it was under the composer. Its beginning stands just under the bar.
     */
    @Test fun aWholeReplyTallerThanTheRoomStartsJustUnderTheTopBar() {
        show(anchorTurns = false, liftDp = 30)
        keyboardTarget = 800
        compose.waitForIdle()
        val reply = assistant()
        grown[reply.key] = 1500.dp
        items += reply
        compose.waitForIdle()
        assertEquals("its beginning lifted into the top padding", listTop + 10 * density, top(reply.key), 2f)
        assertFalse(scroll.follow)
    }

    /**
     * A photo card taller than the room above the composer (the keyboard open) is followed to its end: its status
     * («Очікую відповідь генератора… · N с») is at its bottom. Pixel 10 rc.47, Character 1: stopped at its top, the status under the composer.
     */
    @Test fun aTallPhotoCardIsFollowedToItsEndWhereItsStatusIs() {
        val card = assistant()
        show(anchorTurns = false, readFromStart = { it != card.key })
        grown[card.key] = 1500.dp
        items += card
        compose.waitForIdle()
        assertEquals("its end above the bottom padding", listBottom - 20 * density, bottom(card.key), 2f)
        assertTrue("it keeps following", scroll.follow && scroll.atEnd)
        // A text reply after it is still read from its beginning.
        val reply = assistant()
        grown[reply.key] = 1500.dp
        items += reply
        compose.waitForIdle()
        assertEquals(listTop + 40 * density, top(reply.key), 2f)
        assertFalse(scroll.follow)
    }

    /**
     * UI-47 (the user's recording, Pixel 10 8.2.0, keyboard open): a photo card shorter than the screen came at once and was
     * eased like a streamed line — the thread was thrown up 204 px in its first frame. It glides in: a slow start, never a large
     * share of its height in one frame, only up, to its end.
     */
    @Test fun aPhotoCardThatComesAtOnceGlidesInNeverThrown() {
        val card = assistant()
        show(anchorTurns = false, readFromStart = { it != card.key })
        compose.mainClock.autoAdvance = false
        grown[card.key] = 380.dp
        items += card
        val moves = mutableListOf<Int>()
        var last: Int? = null
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val now = laidOutTop(card.key)
            if (now != null && last != null) moves += last!! - now
            last = now ?: last
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val total = moves.sum()
        val firstMoving = moves.first { it != 0 }
        assertTrue("the thread only moves up: $moves", moves.all { it >= 0 })
        assertTrue("it starts slowly: the first moving frame is at most 6% of $total px: $moves", firstMoving <= total * 0.06)
        assertTrue("no frame moves more than a fifth of it: $moves", moves.all { it <= total / 5 })
        assertEquals("its end above the bottom padding", listBottom - 20 * density, bottom(card.key), 2f)
        assertTrue("it keeps following", scroll.follow && scroll.atEnd)
    }

    /**
     * The smooth keyboard (after ChatGPT): the padding takes the keyboard's target once and, at the end, the same pass scrolls
     * by it — the end stands above the keyboard in the first frame, with no glide and no measure per frame of its motion.
     */
    @Test fun withTheSmoothKeyboardTheEndStaysAboveItInTheFirstFrame() {
        keyboardTarget = 0
        show(anchorTurns = false)
        val last = items.last().key
        assertEquals(listBottom - 20 * density, bottom(last), 2f)
        compose.mainClock.autoAdvance = false
        val endBefore = scroll.list.layoutInfo.let { it.viewportEndOffset - it.afterContentPadding }
        keyboardTarget = 800
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the padding took the keyboard", endBefore - 800, scroll.list.layoutInfo.let { it.viewportEndOffset - it.afterContentPadding })
        assertEquals("the end, above the keyboard at once", (scroll.list.layoutInfo.viewportEndOffset - scroll.list.layoutInfo.afterContentPadding).toFloat(),
            scroll.list.layoutInfo.visibleItemsInfo.last { it.key == last }.let { (it.offset + it.size).toFloat() }, 2f)
        assertTrue("drawn shifted while the keyboard moves follow=${scroll.follow} anchor=${scroll.anchor} inProgress=${scroll.list.isScrollInProgress}", scroll.keyboardRides)
        repeat(20) { compose.mainClock.advanceTimeByFrame() }
        assertTrue(scroll.follow && scroll.atEnd)
        compose.mainClock.autoAdvance = true
        keyboardTarget = 0
        compose.waitForIdle()
        assertEquals("closing, the end comes back down with it", listBottom - 20 * density, bottom(last), 2f)
        assertTrue(scroll.follow && scroll.atEnd)
    }

    /**
     * UI-52 (the user's recording of 8.2.1, Pixel 10, Character 1: «не подобається анімація поява тексту саме в персонажах в
     * бульбашці … вона дешева»): each new line dropped the bubble's edge a line under the composer in one frame and the list
     * eased the thread after it for 0.4 s, the newest words grey under the composer's fade. The bubble opens to each line and
     * the list follows its end exactly: in every frame the edge stands at the end, and it never moves by half a line in a frame.
     */
    @Test fun aCharactersBubbleOpensToEachLineWithItsEndAboveTheComposer() {
        show(anchorTurns = false, bubble = true)
        val newest = items.last().key
        writing += newest
        compose.waitForIdle()
        val line = 24
        compose.mainClock.autoAdvance = false
        fun end() = scroll.list.layoutInfo.let { it.viewportEndOffset - it.afterContentPadding }
        fun laid() = scroll.list.layoutInfo.visibleItemsInfo.first { it.key == newest }
        var height = laid().size
        val grew = mutableListOf<Int>()
        val behind = mutableListOf<Int>()
        for (lines in 1..6) {
            grown[newest] = (240 + lines * line).dp
            repeat(30) {
                compose.mainClock.advanceTimeByFrame()
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.waitForIdle()
                val now = laid()
                grew += now.size - height
                height = now.size
                behind += now.offset + now.size - end()
            }
        }
        val half = line * density / 2
        assertTrue("the bubble only grows: $grew", grew.all { it >= 0 })
        assertTrue("never half a line (${half}px) in a frame: $grew", grew.all { it < half })
        assertTrue("each line opened over several frames: $grew", grew.count { it > 0 } >= 6 * 4)
        // UI-58: the bubble and the list move in one frame, so its end stands still (8.2.6 let it go 18 px under, then 30 on the phone).
        assertTrue("its end stands at the end of the list in every frame: $behind", behind.all { it in -1..1 })
        assertEquals("the whole bubble", ((240 + 6 * line) * density).toInt().toFloat(), height.toFloat(), 2f)
        compose.mainClock.autoAdvance = true
        writing.clear()
        compose.waitForIdle()
        assertEquals(listBottom - 20 * density, bottom(newest), 2f)
        assertTrue(scroll.follow && scroll.atEnd)
    }

    /**
     * UI-53 (the user's recording of 8.2.2, Pixel 10, Character 1: «відправка першого мого повідомлення пригає»): what a frame of
     * following takes at once ([ChatScrollController]'s exactPx, a bubble's step) was taken from what was left of an eased step
     * too — the thread slowed to 2 px a frame and then took its last 16 px in one frame, at the end of every rise. UI-58 (the
     * user, 2026-11-01: «анімація має бути НЕ ДЬОРГАНОЮ а швидкою логічною і плавною»): a step also starts without a kick — the
     * exponential ease took a sixth of it in its first frame; the spring speeds up from rest and slows to its end.
     */
    @Test fun anEasedStepSlowsToItsEndNeverWithALastJump() {
        show(anchorTurns = false, bubble = true)
        val newest = items.last().key
        compose.mainClock.autoAdvance = false
        var last = laidOutTop(newest)!!
        val moves = mutableListOf<Int>()
        grown[newest] = 340.dp
        repeat(90) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val now = laidOutTop(newest)!!
            moves += last - now
            last = now
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val moving = moves.dropWhile { it == 0 }.dropLastWhile { it == 0 }
        assertTrue("it was eased over several frames: $moves", moving.size >= 6)
        val peak = moving.indexOf(moving.max())
        val rise = moving.take(peak + 1).zipWithNext().filter { (a, b) -> b < a - 1 }
        val fall = moving.drop(peak).zipWithNext().filter { (a, b) -> b > a + 1 }
        assertTrue("it speeds up and then slows down, once: $moving", rise.isEmpty() && fall.isEmpty())
        assertTrue("its first frame is no kick: $moving", moving.first() <= moving.max() / 2)
        assertTrue("the end is reached", scroll.follow && scroll.atEnd)
        assertEquals(listBottom - 20 * density, bottom(newest), 2f)
    }

    /** UI-52: once written, the bubble is its text's height at once — a settled reply never animates. */
    @Test fun aSettledBubbleTakesItsHeightAtOnce() {
        show(anchorTurns = false, bubble = true)
        val newest = items.last().key
        compose.mainClock.autoAdvance = false
        grown[newest] = 300.dp
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        val laid = scroll.list.layoutInfo.visibleItemsInfo.first { it.key == newest }
        assertEquals((300 * density).toInt().toFloat(), laid.size.toFloat(), 2f)
        compose.mainClock.autoAdvance = true
    }

    /** When a reply in a character chat pushes the pending row below the viewport (keyboard open / taller message), follow still glides/eases instead of snapping in 1 frame. */
    @Test fun aMessengerChatWithKeyboardOpenGlidesInANewTurnInsteadOfTeleporting() {
        cut = 320.dp
        show(anchorTurns = false, bubble = true)
        val anchorBefore = items.last().key
        val anchorStart = laidOutTop(anchorBefore)!!
        compose.mainClock.autoAdvance = false
        val mine = user()
        val reply = assistant()
        grown[mine.key] = 140.dp
        grown[reply.key] = 90.dp
        items += mine
        items += reply
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        val anchorTops = mutableListOf(anchorStart)
        repeat(45) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            laidOutTop(anchorBefore)?.let { anchorTops += it }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val steps = anchorTops.zipWithNext().map { (a, b) -> a - b }
        assertTrue("must not move down: $steps", steps.all { it >= -1 })
        assertTrue("must never teleport in one frame (>45dp = ${(45 * density).toInt()}px): $steps", steps.all { it <= (45 * density).toInt() })
        assertTrue("must reach the end", scroll.follow && scroll.atEnd)
    }

    /** Sending a second message while still easing to the end (`follow && !atEnd`) must keep easing smoothly instead of calling requestScrollToItem. */
    @Test fun aMessengerChatNeverTeleportsOnRepeatSendWhileFollowing() {
        show(anchorTurns = false, bubble = true)
        val anchorBefore = items.last().key
        compose.mainClock.autoAdvance = false
        val m1 = user()
        val r1 = assistant()
        grown[m1.key] = 70.dp
        grown[r1.key] = 70.dp
        items += m1
        items += r1
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        val anchorTops = mutableListOf<Int>()
        repeat(4) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            laidOutTop(anchorBefore)?.let { anchorTops += it }
        }
        val m2 = user()
        val r2 = assistant()
        grown[m2.key] = 70.dp
        grown[r2.key] = 70.dp
        items += m2
        items += r2
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        repeat(45) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            laidOutTop(anchorBefore)?.let { anchorTops += it }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val steps = anchorTops.zipWithNext().map { (a, b) -> a - b }
        assertTrue("must only move up: $steps", steps.all { it >= -1 })
        assertTrue("must never teleport on repeat send (>45dp = ${(45 * density).toInt()}px): $steps", steps.all { it <= (45 * density).toInt() })
        assertTrue("must stay following at the end", scroll.follow && scroll.atEnd)
    }

    /** A character bubble whose text finishes settling while its spring is still opening must finish opening smoothly instead of snapping in 1 frame. */
    @Test fun aCharacterBubbleFinishingWhileStillOpeningDoesNotSnapLastFrame() {
        show(anchorTurns = false, bubble = true)
        val newest = items.last().key
        writing += newest
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        grown[newest] = 340.dp
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
        writing.remove(newest)
        var last = scroll.list.layoutInfo.visibleItemsInfo.first { it.key == newest }.size
        val growths = mutableListOf<Int>()
        repeat(20) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val now = scroll.list.layoutInfo.visibleItemsInfo.first { it.key == newest }.size
            growths += now - last
            last = now
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals((340 * density).toInt().toFloat(), last.toFloat(), 2f)
        assertTrue("must finish opening smoothly without snapping (>18dp = ${(18 * density).toInt()}px): $growths", growths.all { it in 0..(18 * density).toInt() })
    }

    /** If a user bubble grows asynchronously (e.g. attached image ratio resolves) while a pending «Пише…» row sits under it, follow must not drop. */
    @Test fun aMessengerChatKeepsFollowingWhenUserMessageAboveReplyGrows() {
        show(anchorTurns = false, bubble = true)
        val mine = user()
        val waiting = assistant()
        grown[mine.key] = 60.dp
        grown[waiting.key] = 80.dp
        items += mine
        items += waiting
        compose.waitForIdle()
        assertTrue(scroll.follow && scroll.atEnd)
        grown[mine.key] = 220.dp
        compose.waitForIdle()
        assertTrue("must keep following when an earlier item grows", scroll.follow && scroll.atEnd)
        assertEquals(listBottom - 20 * density, bottom(waiting.key), 2f)
    }

    /**
     * UI-51 (the user's recording of 8.2.1, Pixel 10, Character 1: «дивись як негарно відскакує чат при відкритті клавіатури»): without
     * the smooth keyboard its inset shrinks the list from below frame by frame. The list kept its first item, so for five frames
     * the composer rose over the newest reply and the follower eased the thread after the keyboard for thirty more. At the end the
     * same pass now scrolls by what the list lost: in every frame of the keyboard's motion the end stands above the composer.
     */
    @Test fun withoutTheSmoothKeyboardTheEndRidesTheKeyboardInEveryFrame() {
        show(anchorTurns = false)
        val last = items.last().key
        compose.mainClock.autoAdvance = false
        fun end() = scroll.list.layoutInfo.let { it.viewportEndOffset - it.afterContentPadding }
        fun lastEnd() = scroll.list.layoutInfo.visibleItemsInfo.last { it.key == last }.let { it.offset + it.size }
        // Pixel 10's keyboard over its first frames (dp at 2.625 px a dp): fast, then slowing down.
        listOf(14, 35, 69, 104, 136, 160, 200, 240, 280, 300, 310, 316).forEachIndexed { frame, dp ->
            cut = dp.dp
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeByFrame()
            assertEquals("frame $frame (${dp} dp): the end above the composer", end().toFloat(), lastEnd().toFloat(), 2f)
        }
        repeat(30) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(end().toFloat(), lastEnd().toFloat(), 2f)
        assertTrue(scroll.follow && scroll.atEnd)
        compose.mainClock.autoAdvance = true
        cut = 0.dp
        compose.waitForIdle()
        assertEquals("closing, the end comes back down with it", listBottom - 20 * density, bottom(last), 2f)
        assertTrue(scroll.follow && scroll.atEnd)
    }

    /**
     * UI-56 (the user's screenshots of 8.2.5, Pixel 10, main chat: a photo being made, «відкриваю клавіатуру … фотогенерація ще
     * вище піднімається, і на екрані чорний проміжок»): a turn's blank space stays under the thread after its anchor ends. At the
     * end, the keyboard's inset scrolled the list by all it lost, into that blank space: the thread went up above the screen,
     * further with every opening. The keyboard moves the list only by what the thread's end would go under the composer by.
     */
    @Test fun theKeyboardNeverScrollsTheThreadIntoTheTurnsBlankSpace() {
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val reply = assistant()
        grown[reply.key] = 120.dp
        items += reply
        compose.waitForIdle()
        assertTrue(scroll.turnSpace > 0)
        compose.onNodeWithTag("list").performTouchInput { swipeUp(startY = bottom - 100f, endY = bottom - 160f, durationMillis = 300) }
        compose.waitForIdle()
        assertNull("the drag ended the anchor", scroll.anchor)
        assertTrue("at the thread's end: following", scroll.follow)
        repeat(3) { opening ->
            listOf(40, 120, 220, 316).forEach { cut = it.dp; compose.waitForIdle() }
            assertTrue("opening $opening: the reply's end is not above the screen (${bottom(reply.key)} vs top $listTop)", bottom(reply.key) > listTop + 40 * density)
            assertTrue("opening $opening: the reply's end is above the composer", bottom(reply.key) <= listBottom - 20 * density + 2)
            cut = 0.dp
            compose.waitForIdle()
        }
    }

    /**
     * UI-57 (the user's screenshots of 8.2.5, Pixel 10, main chat: a photo being made under the sent message, «коли я відкриваю,
     * закривається половина генерації»): the keyboard covering the end of an anchored turn lifts it by just that much in every
     * frame — never more, so nothing goes into the blank space under it — and closing it brings the message back to its line.
     */
    @Test fun theKeyboardNeverCoversTheEndOfAnAnchoredTurn() {
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val card = assistant()
        grown[card.key] = 520.dp
        items += card
        compose.waitForIdle()
        assertEquals(mine.key, scroll.anchor)
        val line = top(mine.key)
        listOf(40, 120, 220, 316).forEach {
            cut = it.dp
            compose.waitForIdle()
            assertTrue("cut $it: the card's end above the composer (${bottom(card.key)} vs ${listBottom - 20 * density})", bottom(card.key) <= listBottom - 20 * density + 2)
        }
        val lifted = line - top(mine.key)
        assertTrue("lifted by what the keyboard covered, no more: $lifted", lifted > 0 && bottom(card.key) >= listBottom - 20 * density - 2)
        assertEquals("the turn is still anchored", mine.key, scroll.anchor)
        listOf(220, 120, 40, 0).forEach { cut = it.dp; compose.waitForIdle() }
        assertEquals("closed: the message back on its line", line, top(mine.key), 2f)
    }

    /**
     * UI-57 with the smooth keyboard (ChatGPT's audit of 8.2.7: `keyboardPx` moved the list only with no anchored turn): the keyboard
     * takes the list's padding, never its height, so [ChatScrollController.keepsEndOnShrink] never saw it and a photo being made under
     * the sent message stayed under the keyboard. Lifted by what it would cover in the pass the padding changes, drawn shifted by
     * that much of the keyboard's remaining travel (the share), back on its line when the keyboard closes.
     */
    @Test fun withTheSmoothKeyboardTheKeyboardNeverCoversTheEndOfAnAnchoredTurn() {
        keyboardTarget = 0
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val card = assistant()
        grown[card.key] = 520.dp
        items += card
        compose.waitForIdle()
        assertEquals(mine.key, scroll.anchor)
        val line = top(mine.key)
        val endBefore = bottom(card.key)
        keyboardTarget = 800
        compose.waitForIdle()
        val end = listBottom - 20 * density - 800
        assertTrue("the card's end above the keyboard (${bottom(card.key)} vs $end)", bottom(card.key) <= end + 2)
        val lifted = line - top(mine.key)
        assertEquals("lifted by what the keyboard covered, no more", endBefore - end, lifted, 2f)
        assertEquals("drawn with that share of the keyboard's travel: no jump in its first frame", lifted / 800f, scroll.keyboardShare, 0.01f)
        assertEquals("the turn is still anchored", mine.key, scroll.anchor)
        keyboardTarget = 0
        compose.waitForIdle()
        assertEquals("closed: the message back on its line", line, top(mine.key), 2f)
    }

    /** UI-14 with the smooth keyboard: an anchored turn whose end stays in view never moves and is never drawn shifted. */
    @Test fun withTheSmoothKeyboardAShortAnchoredTurnStaysWhereItIs() {
        keyboardTarget = 0
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val reply = assistant()
        grown[reply.key] = 120.dp
        items += reply
        compose.waitForIdle()
        val line = top(mine.key)
        keyboardTarget = 800
        compose.waitForIdle()
        assertEquals(line, top(mine.key), 2f)
        assertEquals(0f, scroll.keyboardShare, 0f)
        keyboardTarget = 0
        compose.waitForIdle()
        assertEquals(line, top(mine.key), 2f)
    }

    /** UI-14: an anchored turn whose end the keyboard leaves in view never moves. */
    @Test fun theKeyboardLeavesAShortAnchoredTurnWhereItIs() {
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val reply = assistant()
        grown[reply.key] = 120.dp
        items += reply
        compose.waitForIdle()
        val line = top(mine.key)
        listOf(40, 120, 220, 316).forEach { cut = it.dp; compose.waitForIdle(); assertEquals("cut $it", line, top(mine.key), 2f) }
        cut = 0.dp
        compose.waitForIdle()
        assertEquals(line, top(mine.key), 2f)
    }

    /** UI-51 / UI-14: reading above, the keyboard's inset never moves what the user reads. */
    @Test fun withoutTheSmoothKeyboardAReadingPositionStays() {
        show(anchorTurns = false)
        readOlder()
        assertFalse(scroll.follow)
        val key = firstVisibleKey()
        val before = top(key)
        listOf(40, 120, 220, 316).forEach { cut = it.dp; compose.waitForIdle() }
        assertEquals("the line read stays where it is", before, top(key), 2f)
        assertFalse(scroll.follow)
    }

    /**
     * Pixel 10 rc.57 16:00 (Olena, smooth keyboard, keyboard open): a whole reply that fits the room above the keyboard came with
     * its end under the composer. In a messenger chat with the keyboard open a reply that fits is followed to its end.
     */
    @Test fun withTheSmoothKeyboardOpenAWholeReplyThatFitsEndsAboveTheComposer() {
        keyboardTarget = 0
        show(anchorTurns = false)
        keyboardTarget = 800
        compose.waitForIdle()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val reply = assistant()
        grown[reply.key] = 40.dp
        items += reply
        compose.waitForIdle()
        // The held reply comes whole and is revealed with its words fading in to about half of the room left above the keyboard.
        listOf(120, 200, 280, 330).forEach { grown[reply.key] = it.dp; compose.mainClock.advanceTimeBy(70); }
        compose.waitForIdle()
        val end = scroll.list.layoutInfo.let { it.viewportEndOffset - it.afterContentPadding }
        val replyEnd = scroll.list.layoutInfo.visibleItemsInfo.first { it.key == reply.key }.let { it.offset + it.size }
        assertEquals("its end above the composer and keyboard (follow=${scroll.follow})", end.toFloat(), replyEnd.toFloat(), 2f)
    }

    /** Reading above the end, the keyboard never moves the text being read (the top stays, as with the old path). */
    @Test fun withTheSmoothKeyboardAReadingPositionStays() {
        keyboardTarget = 0
        show(anchorTurns = false)
        readOlder()
        assertFalse(scroll.follow)
        val key = firstVisibleKey()
        val before = top(key)
        keyboardTarget = 800
        compose.waitForIdle()
        assertEquals(before, top(key), 2f)
        assertFalse(scroll.keyboardRides)
    }

    /** «До останнього» during an anchored turn goes to the reply's end and follows it. */
    @Test fun theJumpButtonEndsTheAnchorAndFollowsTheEnd() {
        show()
        val mine = user()
        items += mine
        compose.waitForIdle()
        val reply = assistant()
        grown[reply.key] = 2000.dp
        items += reply
        compose.waitForIdle()
        compose.runOnIdle { scope.launch { scroll.jumpToLatest() } }
        compose.waitForIdle()
        assertNull(scroll.anchor)
        assertTrue(scroll.follow && scroll.atEnd)
        grown[reply.key] = 2400.dp
        compose.waitForIdle()
        assertTrue("it keeps following", scroll.follow && scroll.atEnd)
    }

    @Test fun aReplyRowUnderTheUsersMessageGlidesIntoViewWhileFollowing() {
        show(anchorTurns = false)
        items += assistant()
        compose.waitForIdle()
        assertTrue("the new row is at the end", scroll.atEnd)
    }

    @Test fun aDragDuringAGlideStopsFollowing() {
        show(anchorTurns = false)
        compose.mainClock.autoAdvance = false
        items += assistant()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true
        readOlder()
        assertFalse(scroll.follow)
        val reading = firstVisibleKey()
        compose.waitForIdle()
        assertEquals("nothing carried on after the drag", reading, firstVisibleKey())
    }

    @Test fun jumpToLatestReturnsToTheEndAndFollows() {
        show()
        readOlder()
        compose.runOnIdle { scope.launch { scroll.jumpToLatest() } }
        compose.waitForIdle()
        assertTrue(scroll.follow && scroll.atEnd)
        assertFalse(scroll.showJump)
    }

    @Test fun aSavedViewportComesBackOnTheSameItem() {
        show()
        readOlder()
        val saved = scroll.viewport(items)
        assertFalse("a viewport away from the end is not following", saved.follow)
        val at = top(saved.itemKey!!)
        compose.runOnIdle { scroll.list.requestScrollToItem(items.lastIndex, Int.MAX_VALUE / 4) }
        compose.waitForIdle()
        compose.runOnIdle { scope.launch { scroll.restore(saved, items) } }
        compose.waitForIdle()
        assertEquals(saved.itemKey, firstVisibleKey())
        assertEquals(at, top(saved.itemKey!!), 2f)
    }

    @Test fun focusOnAnOlderItemShowsItWithoutFollowing() {
        show()
        val target = items[5]
        compose.runOnIdle { scroll.focus(5, items.lastIndex) }
        compose.waitForIdle()
        assertFalse(scroll.follow)
        compose.onNodeWithTag("row-" + target.key).assertIsDisplayed()
    }
}
