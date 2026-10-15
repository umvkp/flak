package dev.flak.ai

import android.text.Spannable
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.LetterFade
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Letters of a streamed reply fade in (UI-08); only the drawing changes, the text and its layout never do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LetterFadeTest {
    private var time = 1_000L
    private lateinit var view: TextView

    @Before fun setUp() {
        LetterFade.now = { time }
        LetterFade.enabled = { true }
        view = TextView(ApplicationProvider.getApplicationContext()).apply { setTextIsSelectable(true) }
    }

    @After fun tearDown() {
        LetterFade.now = { android.os.SystemClock.uptimeMillis() }
        LetterFade.enabled = { android.animation.ValueAnimator.areAnimatorsEnabled() }
    }

    private fun show(text: String, growing: Boolean = true) { view.setText(text, TextView.BufferType.SPANNABLE); LetterFade.apply(view, growing) }
    private fun fading(): List<Pair<Int, Long>> = (view.text as Spannable).let { t -> t.getSpans(0, t.length, LetterFade.Span::class.java).map { t.getSpanStart(it) to it.start } }

    @Test fun newLettersFadeInOneAfterAnother() {
        show("Привіт")
        val first = fading().sortedBy { it.first }
        assertEquals((0 until 6).toList(), first.map { it.first })
        assertTrue("each letter starts a little after the one before", first.zipWithNext().all { (a, b) -> b.second > a.second })
        assertTrue("never far behind its chunk", first.last().second - time <= LetterFade.MAX_STAGGER_MS)
        time += 60
        show("Привіт, світе")
        val spans = fading().toMap()
        assertEquals("the letters still fading keep their start", first.toMap()[0], spans[0])
        assertTrue("the new letters start now", spans.getValue(8) >= time)
        assertTrue("a space is never a fading letter", 7 !in spans.keys)
    }

    /** Frame by frame through a whole streamed reply: no letter ever gets fainter (no blink), and every letter ends whole. */
    @Test fun noLetterEverBlinksAndEveryLetterEndsWhole() {
        val reply = "Ось три поради. Лягайте в один і той самий час щодня — навіть у вихідні. За годину до сну без екранів; " +
            "спальня прохолодна, темна й тиха. Каву відкладіть на першу половину дня."
        fun alphas(): IntArray {
            val text = view.text as Spannable
            return IntArray(text.length) { i ->
                val paint = android.text.TextPaint().apply { color = android.graphics.Color.WHITE; alpha = 255 }
                text.getSpans(i, i + 1, LetterFade.Span::class.java).forEach { it.updateDrawState(paint) }
                paint.alpha
            }
        }
        val random = java.util.Random(7)
        var shown = 0
        var before = IntArray(0)
        var partial = 0
        while (shown < reply.length || time < 10_000) {
            if (shown < reply.length && random.nextInt(3) == 0) {
                shown = (shown + 1 + random.nextInt(12)).coerceAtMost(reply.length)
                show(reply.substring(0, shown))
            }
            val now = alphas()
            partial += now.count { it in 1..254 }
            for (i in before.indices) if (i < now.size && !reply[i].isWhitespace())
                assertTrue("letter $i got fainter at $time ms: ${before[i]} → ${now[i]}", now[i] >= before[i])
            before = now
            time += 16
            if (shown == reply.length && time > 10_000) break
        }
        assertTrue("letters were seen half-drawn while fading ($partial)", partial > 100)
        val last = alphas(); assertTrue("every letter ends whole: " + last.withIndex().filter { it.value != 255 }.take(5) + " at " + time, last.all { it == 255 })
    }

    /** Markwon's colour spans (inline code, links) are drawn first; the fade is applied after them, so they fade too. */
    @Test fun codeAndLinksFadeLikeTheRest() {
        val text = android.text.SpannableString("див. kotlin тут")
        text.setSpan(android.text.style.ForegroundColorSpan(android.graphics.Color.RED), 5, 11, 0)
        text.setSpan(android.text.style.URLSpan("https://kotlinlang.org"), 12, 15, 0)
        view.setText(text, TextView.BufferType.SPANNABLE)
        LetterFade.apply(view, growing = true)
        val shown = view.text as Spannable
        listOf(6, 13).forEach { i ->
            val paint = android.text.TextPaint().apply { color = android.graphics.Color.WHITE; alpha = 255; linkColor = android.graphics.Color.BLUE }
            // The order TextLine draws them in: the order getSpans returns.
            shown.getSpans(i, i + 1, android.text.style.CharacterStyle::class.java).forEach { it.updateDrawState(paint) }
            assertTrue("letter $i is still fading after its colour span (alpha ${paint.alpha})", paint.alpha < 255)
        }
    }

    @Test fun aFinishedFadeLeavesTheTextAsItIs() {
        show("Привіт")
        time += LetterFade.FADE_MS + LetterFade.MAX_STAGGER_MS + 1
        show("Привіт!")
        assertEquals("only the new letter fades", listOf(6), fading().map { it.first })
    }

    @Test fun aTextThatNeverStreamedIsShownWhole() {
        show("Готова відповідь з історії", growing = false)
        assertTrue(fading().isEmpty())
        LetterFade.enabled = { false }
        show("Без анімацій системи")
        assertTrue("animations off: everything at once", fading().isEmpty())
    }

    @Test fun aRewrittenEndIsNotNewLetters() {
        show("Текст **жирн")
        time += 10
        show("Текст жирний")
        // The common beginning «Текст » stays as drawn; only what lies past the previous end is new.
        val starts = fading().map { it.first }.toSet()
        assertTrue(starts.none { it < 6 && it !in setOf(0, 1, 2, 3, 4) })
    }

    /**
     * Pixel 10 rc.22 21:52: a reply scrolled off while its letters faded came back with them half drawn («Швидка шпа… по
     * палі… дл»). Back on screen the block is drawn again, so the time-based fade shows it whole.
     */
    @Test fun aBlockScrolledOffWhileFadingIsDrawnWholeWhenItComesBack() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val parent = android.widget.FrameLayout(activity)
        activity.setContentView(parent)
        parent.addView(view)
        show("Швидка шпаргалка")
        time += 60
        parent.removeView(view)
        time += 1_000
        var redrawn = false
        view.viewTreeObserver.addOnDrawListener { redrawn = true }
        parent.addView(view)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("a block back on screen is drawn again", redrawn || org.robolectric.Shadows.shadowOf(view).wasInvalidated())
    }
}
