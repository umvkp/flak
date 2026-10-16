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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The chat list's one position owner (ChatScrollController, rc.13), on a reverse LazyColumn wired the
 * way MessageList wires it. Positions, not presence: what is at the end, whether following, and that
 * a reading position is never stolen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatScrollControllerTest {
    @get:Rule val compose = createComposeRule()

    private var counter = 0
    private fun user() = ChatItem.User(Message(id = "u${counter++}", conversationId = "c", role = "user", text = "user ${counter}"))
    private fun assistant() = ChatItem.Assistant(Message(id = "a${counter++}", conversationId = "c", role = "assistant", text = "reply ${counter}"), emptyList(), true)

    private lateinit var scroll: ChatScrollController
    private lateinit var scope: kotlinx.coroutines.CoroutineScope
    private val items = mutableStateListOf<ChatItem>()
    private val grown = mutableStateMapOf<Any, androidx.compose.ui.unit.Dp>()
    private var hold = false

    private fun show(initial: Int = 30, follow: Boolean = true) {
        repeat(initial) { items += if (it % 2 == 0) user() else assistant() }
        compose.setContent {
            val list = rememberLazyListState()
            scope = rememberCoroutineScope()
            scroll = remember { ChatScrollController(list, follow, 150) }
            LaunchedEffect(scroll) { scroll.trackUser() }
            LaunchedEffect(scroll) { scroll.runGlides() }
            if (hold) LaunchedEffect(scroll) { scroll.holdWhileReading() }
            LaunchedEffect(scroll) { scroll.keepAnchor(animated = false) }
            scroll.onNewestComposed(items.lastOrNull())?.let { apply -> SideEffect(apply) }
            val reversed = items.asReversed()
            val space = with(androidx.compose.ui.platform.LocalDensity.current) { scroll.turnSpace.toDp() }
            LazyColumn(state = list, reverseLayout = true, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 40.dp, bottom = space),
                modifier = Modifier.fillMaxSize().testTag("list")) {
                items(reversed.toList(), key = { it.key }) { item ->
                    Box(Modifier.fillMaxWidth().height(grown[item.key] ?: if (item is ChatItem.User) 80.dp else 240.dp).testTag("row-" + item.key)) { Text(item.key.toString()) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun firstVisibleKey() = items.asReversed()[scroll.list.firstVisibleItemIndex].key

    private fun readOlder() {
        compose.onNodeWithTag("list").performTouchInput { swipeDown(startY = top + 100f, endY = bottom - 100f, durationMillis = 300) }
        compose.waitForIdle()
    }

    @Test fun aDragLeavesTheEndAndANewReplyNeverStealsTheReadingPosition() {
        show()
        assertTrue(scroll.follow && scroll.atEnd)
        readOlder()
        assertFalse("the user's drag turned following off", scroll.follow)
        assertTrue("the jump button shows once the user left the end", scroll.showJump)
        val reading = firstVisibleKey()
        items += assistant()
        compose.waitForIdle()
        assertEquals("a reply keeps the reading position", reading, firstVisibleKey())
        assertFalse(scroll.follow)
    }

    /** Reading the newest reply's beginning (it is partly in view, following off) while it grows by [by]: where item 1 goes. */
    private fun item1MoveWhileReading(by: androidx.compose.ui.unit.Dp): Float {
        show()
        val newest = items.last().key
        val previous = items[items.lastIndex - 1].key
        // A slow, short drag: the newest reply stays the first visible item, beyond the near-end slack.
        compose.onNodeWithTag("list").performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 200f, durationMillis = 1200) }
        compose.waitForIdle()
        assertFalse("the user's drag turned following off", scroll.follow)
        assertEquals("the newest reply is still partly in view", 0, scroll.list.firstVisibleItemIndex)
        assertTrue(scroll.list.firstVisibleItemScrollOffset > 150)
        val before = compose.onNodeWithTag("row-$previous").fetchSemanticsNode().boundsInRoot.top
        grown[newest] = 240.dp + by
        compose.waitForIdle()
        assertFalse("growth never turns following on", scroll.follow)
        return compose.onNodeWithTag("row-$previous").fetchSemanticsNode().boundsInRoot.top - before
    }

    /** Main chat (4.2.0-rc.12): the list is laid out bottom-up, so a growing reply pushed the text being read up. */
    @Test fun aGrowingReplyKeepsTheTextAboveInPlaceWhileTheUserReads() {
        hold = true
        val moved = item1MoveWhileReading(100.dp)
        assertEquals("the text above the growing reply stays where the user reads it", 0f, moved, 2f)
    }

    /** Control: without the hold the same growth moves the text being read by the reply's growth. */
    @Test fun withoutTheHoldTheGrowthPushesTheTextBeingRead() {
        hold = false
        val moved = item1MoveWhileReading(100.dp)
        assertTrue("moved $moved px", moved < -250f)
    }

    /** Following the end, a growing reply keeps its end in view (the hold only acts while the user reads above). */
    @Test fun followingTheEndAGrowingReplyStaysAtTheEnd() {
        hold = true
        show()
        grown[items.last().key] = 600.dp
        compose.waitForIdle()
        assertTrue(scroll.follow && scroll.atEnd)
    }

    @Test fun theUsersOwnMessageIsAtTheEndInTheFrameItAppears() {
        show()
        readOlder()
        compose.mainClock.autoAdvance = false
        val mine = user()
        items += mine
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        var seen = false
        repeat(6) { frame ->
            compose.mainClock.advanceTimeByFrame()
            val row = scroll.list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == mine.key }
            if (row != null) {
                seen = true
                // Composed in the insertion's own measure pass at the end, never first under the edge.
                assertEquals("frame $frame", 0, row.index)
                assertEquals("frame $frame", 0, scroll.list.firstVisibleItemIndex)
                assertEquals("frame $frame", 0, scroll.list.firstVisibleItemScrollOffset)
            }
        }
        assertTrue("the message was laid out", seen)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("the message is the turn's anchor", mine.key, scroll.anchor)
        assertFalse("the reply under it is not followed", scroll.follow)
    }

    private fun top(key: Any) = compose.onNodeWithTag("row-$key").fetchSemanticsNode().boundsInRoot.top
    private val listTop get() = compose.onNodeWithTag("list").fetchSemanticsNode().boundsInRoot.top

    /**
     * The user, 2026-10-16, after ChatGPT's chat (screen recording 06:12): the sent message goes to the top of the screen and
     * the reply is written under it while nothing on screen moves — short, then taller than the screen, then done. A drag ends it.
     */
    @Test fun theSentMessageStandsAtTheTopAndItsReplyIsWrittenUnderItWithoutFollowing() {
        show()
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        val mine = user()
        items += mine
        compose.waitForIdle()
        val wanted = listTop + 40 * density
        assertEquals("the message stands at the top", wanted, top(mine.key), 2f)
        val reply = assistant()
        grown[reply.key] = 60.dp
        items += reply
        compose.waitForIdle()
        assertEquals("a reply row under it moves nothing", wanted, top(mine.key), 2f)
        for (height in listOf(200, 500, 900, 1400, 2000)) {
            grown[reply.key] = height.dp
            compose.waitForIdle()
            assertEquals("the reply grew to ${height}dp under it and nothing moved", wanted, top(mine.key), 2f)
            assertFalse(scroll.follow)
        }
        assertTrue("the rest of the reply is below the screen, so the jump button shows", scroll.showJump)
        readOlder()
        assertNull("the user's drag ends the turn's anchor", scroll.anchor)
    }

    /** «До останнього» during an anchored turn goes to the reply's end and follows it. */
    @Test fun theJumpButtonEndsTheAnchorAndFollowsTheEnd() {
        show()
        val mine = user()
        items += mine
        val reply = assistant()
        grown[reply.key] = 2000.dp
        items += reply
        compose.waitForIdle()
        compose.runOnIdle { scope.launch { scroll.jumpToLatest() } }
        compose.waitForIdle()
        assertNull(scroll.anchor)
        assertTrue(scroll.follow && scroll.atEnd)
    }

    @Test fun aReplyRowUnderTheUsersMessageGlidesIntoViewWhileFollowing() {
        show()
        items += assistant()
        compose.waitForIdle()
        assertTrue("the new row is at the end", scroll.atEnd && scroll.list.firstVisibleItemIndex == 0)
        assertNull("the glide finished and cleared its target", scroll.glideTarget)
    }

    @Test fun aDragDuringAGlideClearsItsTarget() {
        show()
        compose.mainClock.autoAdvance = false
        items += assistant()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true
        readOlder()
        assertNull("no target left behind after an interrupted glide", scroll.glideTarget)
        assertFalse(scroll.follow)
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
        val saved = scroll.viewport(items.asReversed())
        assertFalse("a viewport away from the end is not following", saved.follow)
        compose.runOnIdle { scroll.list.requestScrollToItem(0, 0) }
        compose.waitForIdle()
        compose.runOnIdle { scope.launch { scroll.restore(saved, items.asReversed()) } }
        compose.waitForIdle()
        assertEquals(saved.itemKey, firstVisibleKey())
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
