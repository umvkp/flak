package dev.flak.ai.ui.chat

import android.os.SystemClock
import android.text.Spannable
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.widget.TextView

/**
 * Letters that appear as a streamed reply grows fade in, one after another, like ChatGPT's (the user, 2026-10-15: «щоб
 * текст відповіді зявлявся як наче літери виникають … як в чат гпт»).
 *
 * Only the drawing changes: every new letter gets a span that scales its colour's alpha by the time since it appeared
 * ([FADE_MS], each letter [STEP_MS] after the one before, at most [MAX_STAGGER_MS] behind its chunk). Nothing is laid out
 * again; while letters are fading the view is only redrawn on the next frames. A parse gives the view a new text, so the
 * letters still fading are kept by place and put on the new text again when its beginning is the same.
 */
internal object LetterFade {
    const val FADE_MS = 220L
    const val STEP_MS = 9L
    const val MAX_STAGGER_MS = 140L

    /** Whether animations are on (the system's animator scale); with them off every letter is shown at once. */
    @Volatile var enabled: () -> Boolean = { android.animation.ValueAnimator.areAnimatorsEnabled() }
    /** The clock, replaceable in tests. */
    @Volatile var now: () -> Long = { SystemClock.uptimeMillis() }

    /** One letter's fade: it is drawn at full colour [FADE_MS] after [start]. */
    class Span(val start: Long) : CharacterStyle(), UpdateAppearance {
        override fun updateDrawState(paint: TextPaint) {
            val progress = ((now() - start).toFloat() / FADE_MS).coerceIn(0f, 1f)
            if (progress < 1f) paint.alpha = (paint.alpha * progress).toInt()
        }
    }

    /** What a view remembers between texts: the text it showed and when each of its last letters appeared. */
    private class State(var text: String = "", val starts: MutableMap<Int, Long> = HashMap())

    /**
     * After the view got [view]'s new text: letters past the previous text's end start fading now; letters still fading
     * from before are kept where the new text begins the same way. [growing] is false for a text that never streamed
     * (history, a finished reply opened later): it is shown whole.
     */
    fun apply(view: TextView, growing: Boolean) {
        val text = view.text as? Spannable ?: return
        val state = (view.getTag(dev.flak.ai.R.id.markdown_letter_fade) as? State) ?: State().also { view.setTag(dev.flak.ai.R.id.markdown_letter_fade, it) }
        val current = text.toString()
        val time = now()
        if (!growing || !enabled()) { state.text = current; state.starts.clear(); return }
        val common = commonPrefix(state.text, current)
        // Letters that changed (a closing marker turned into formatting, a pending line rewritten) are not new: they stay as
        // drawn; only what lies past the previous text's end appears.
        state.starts.keys.retainAll { it < common && time - (state.starts[it] ?: 0L) < FADE_MS }
        var index = 0
        for (at in state.text.length.coerceAtMost(current.length).coerceAtLeast(common) until current.length) {
            if (!current[at].isWhitespace()) state.starts[at] = time + (index * STEP_MS).coerceAtMost(MAX_STAGGER_MS)
            index++
        }
        state.text = current
        if (state.starts.isEmpty()) return
        state.starts.forEach { (at, start) -> if (at < text.length) text.setSpan(Span(start), at, at + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE) }
        animate(view)
    }

    /** Redraws [view] on every frame while any of its letters is still fading; no layout. */
    private fun animate(view: TextView) {
        // A block scrolled off while its letters faded kept the frame it was last drawn with: its display list held the
        // half-faded letters, and back on screen nothing redrew it (Pixel 10 rc.22 21:52, «Швидка шпа… по палі… дл»). The
        // fade is a function of time, so a block drawn again after it came back is whole.
        if (view.getTag(dev.flak.ai.R.id.markdown_letter_fade_attach) == null) {
            val redraw = object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: android.view.View) { v.invalidate() }
                override fun onViewDetachedFromWindow(v: android.view.View) = Unit
            }
            view.addOnAttachStateChangeListener(redraw)
            view.setTag(dev.flak.ai.R.id.markdown_letter_fade_attach, redraw)
        }
        if (view.getTag(dev.flak.ai.R.id.markdown_letter_fade_running) == true) return
        view.setTag(dev.flak.ai.R.id.markdown_letter_fade_running, true)
        val tick = object : Runnable {
            override fun run() {
                val state = view.getTag(dev.flak.ai.R.id.markdown_letter_fade) as? State
                val time = now()
                val fading = state?.starts?.values?.any { time - it < FADE_MS } == true
                view.invalidate()
                if (fading && view.isAttachedToWindow) view.postOnAnimation(this)
                else {
                    view.setTag(dev.flak.ai.R.id.markdown_letter_fade_running, false)
                    state?.starts?.clear()
                }
            }
        }
        view.postOnAnimation(tick)
    }

    private fun commonPrefix(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }
}
