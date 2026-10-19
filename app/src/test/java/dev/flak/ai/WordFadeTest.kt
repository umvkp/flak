package dev.flak.ai

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import dev.flak.ai.ui.chat.WORD_FADE_MS
import dev.flak.ai.ui.chat.WordFade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The main chat's words flow in (the user, 2026-10-19: «плавна поява тексту як у Claude, Grok чи Gemini»; FlaK's recording 04:47
 * showed whole words popping in). A new portion starts transparent and is opaque after [WORD_FADE_MS]; nothing outlives its
 * fade — LetterFade (rc.13–rc.30) left letters faded after the reply ended (UI-08).
 */
class WordFadeTest {
    private val white = Color.White

    private fun alphaAt(text: AnnotatedString, index: Int): Float? =
        text.spanStyles.lastOrNull { index >= it.start && index < it.end }?.item?.color?.alpha

    @Test fun aNewWordStartsTransparentAndBecomesOpaque() {
        val fade = WordFade(seen = 0)
        val first = AnnotatedString("Привіт ")
        fade.observe(first.length, live = true, now = 1_000)
        assertEquals(0f, alphaAt(fade.apply(first, white, 1_000), 0)!!, 0.01f)
        val half = alphaAt(fade.apply(first, white, 1_000 + WORD_FADE_MS / 2), 0)!!
        assertTrue("half way it is mostly in: $half", half in 0.6f..0.99f)
        val done = fade.apply(first, white, 1_000 + WORD_FADE_MS)
        assertTrue("faded in, the text is plain again", done.spanStyles.isEmpty())
        assertFalse(fade.fading)
    }

    @Test fun eachPortionFadesOnItsOwnClockSoTheFrontIsAGradient() {
        val fade = WordFade(seen = 0)
        val text = AnnotatedString("один два три")
        fade.observe(5, live = true, now = 1_000)
        fade.observe(9, live = true, now = 1_120)
        fade.observe(text.length, live = true, now = 1_240)
        val shown = fade.apply(text, white, 1_240)
        val a = alphaAt(shown, 0)!!; val b = alphaAt(shown, 6)!!; val c = alphaAt(shown, 10)!!
        assertTrue("older words are further in: $a > $b > $c", a > b && b > c)
    }

    @Test fun aReplyOpenedLaterIsNotFaded() {
        val fade = WordFade(seen = 20)
        val text = AnnotatedString("Вже готова відповідь.")
        fade.observe(text.length, live = false, now = 1_000)
        assertTrue(fade.apply(text, white, 1_000).spanStyles.isEmpty())
        assertFalse(fade.fading)
    }

    @Test fun aPortionShownBeforeTheFirstFrameStartsWithIt() {
        val fade = WordFade(seen = 0)
        val text = AnnotatedString("Перше")
        fade.observe(text.length, live = true, now = 0)
        assertEquals(0f, alphaAt(fade.apply(text, white, 0), 0)!!, 0.01f)
        assertEquals("the first frame starts its clock", 0f, alphaAt(fade.apply(text, white, 5_000), 0)!!, 0.01f)
        assertTrue(fade.apply(text, white, 5_000 + WORD_FADE_MS).spanStyles.isEmpty())
    }

    @Test fun textThatShrinksKeepsItsFadesInsideIt() {
        val fade = WordFade(seen = 0)
        fade.observe(12, live = true, now = 1_000)
        fade.observe(6, live = true, now = 1_050)
        val shown = fade.apply(AnnotatedString("abcdef"), white, 1_050)
        assertTrue(shown.spanStyles.all { it.end <= 6 })
    }
}
