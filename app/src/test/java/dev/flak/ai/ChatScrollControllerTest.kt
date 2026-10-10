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

    private fun show(initial: Int = 30, follow: Boolean = true) {
        repeat(initial) { items += if (it % 2 == 0) user() else assistant() }
        compose.setContent {
            val list = rememberLazyListState()
            scope = rememberCoroutineScope()
            scroll = remember { ChatScrollController(list, follow, 150) }
            LaunchedEffect(scroll) { scroll.trackUser() }
            LaunchedEffect(scroll) { scroll.runGlides() }
            scroll.onNewestComposed(items.lastOrNull())?.let { apply -> SideEffect(apply) }
            val reversed = items.asReversed()
            LazyColumn(state = list, reverseLayout = true, modifier = Modifier.fillMaxSize().testTag("list")) {
                items(reversed.toList(), key = { it.key }) { item ->
                    Box(Modifier.fillMaxWidth().height(if (item is ChatItem.User) 80.dp else 240.dp).testTag("row-" + item.key)) { Text(item.key.toString()) }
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
        assertTrue("following again", scroll.follow)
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
