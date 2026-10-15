package dev.flak.ai

import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.ChatTextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-11. Pixel 10 rc.22 21:52: a drag that began on a reply's text did not scroll the chat, and holding it turned into a
 * selection. A selectable TextView reported every move as handled, and a move a Compose list sees as consumed is no scroll.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatTextViewTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private fun view() = ChatTextView(context).apply { setTextIsSelectable(true); setText("Швидка шпаргалка по палітрі для розробки", android.widget.TextView.BufferType.SPANNABLE); layout(0, 0, 1000, 400) }
    private fun event(action: Int, x: Float, y: Float, t: Long) = MotionEvent.obtain(0, t, action, x, y, 0)

    @Test fun aVerticalDragOverTheTextIsTheLists() {
        val v = view()
        v.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        assertFalse("a move before the drag is decided is not reported as the text's", v.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 100f, 102f, 10)))
        assertFalse("the drag is the list's", v.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 100f, 100f + slop * 3, 30)))
        assertFalse("and stays the list's", v.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 100f, 100f + slop * 8, 60)))
        assertFalse("its end is no tap on the text", v.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 100f, 100f + slop * 8, 80)))
        assertFalse("no selection started", v.hasSelection())
    }

    @Test fun aTapIsStillTheTexts() {
        val v = view()
        assertTrue(v.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 100f, 100f, 0)))
        assertTrue(v.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 100f, 100f, 40)))
    }
}
