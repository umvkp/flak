package dev.flak.ai

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import dev.flak.ai.ui.chat.FADE_CHARS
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
        // The run's first frame starts its clock.
        assertEquals(0f, alphaAt(fade.apply(first, white, 1_016), 0)!!, 0.01f)
        val half = alphaAt(fade.apply(first, white, 1_016 + WORD_FADE_MS / 2), 0)!!
        assertTrue("half way it is mostly in: $half", half in 0.6f..0.99f)
        val done = fade.apply(first, white, 1_016 + WORD_FADE_MS)
        assertTrue("faded in, the text is plain again", done.spanStyles.isEmpty())
        assertFalse(fade.fading)
    }

    @Test fun eachPortionFadesOnItsOwnClockSoTheFrontIsAGradient() {
        val fade = WordFade(seen = 0)
        val text = AnnotatedString("один два три")
        fade.observe(5, live = true, now = 1_000)
        fade.apply(text, white, 1_016)
        fade.observe(9, live = true, now = 1_120)
        fade.observe(text.length, live = true, now = 1_240)
        val shown = fade.apply(text, white, 1_240)
        val a = alphaAt(shown, 0)!!; val b = alphaAt(shown, 6)!!; val c = alphaAt(shown, 10)!!
        assertTrue("older words are further in: $a > $b > $c", a > b && b > c)
    }

    /**
     * UI-22 (Pixel 10 rc.12, 09:09): a character's sentences come a second apart (LAT-01). The portion after a finished run
     * starts a new run — a new frame loop ([WordFade.runs]) — and fades in from its first frame; the clock that stood still since
     * the last run never makes it «old» at once. Before, it stayed transparent for good, or popped in whole.
     */
    @Test fun aPortionAfterTheLastFadeEndedStartsANewRunAndFadesIn() {
        val fade = WordFade(seen = 0)
        val text = AnnotatedString("Та нормальний, чесно. Прокинулась не в гуморі")
        fade.observe(22, live = true, now = 1_000)
        assertEquals(1, fade.runs)
        fade.apply(text, white, 1_016)
        assertTrue(fade.apply(text, white, 1_400).spanStyles.isEmpty())
        assertFalse("the first run is over", fade.fading)
        // A second later the next sentence comes; the clock still stands at the last run's final frame.
        fade.observe(text.length, live = true, now = 1_400)
        assertEquals("a new run, so a new frame loop", 2, fade.runs)
        assertEquals(0f, alphaAt(fade.apply(text, white, 1_400), 30)!!, 0.01f)
        assertEquals("it starts with the run's first frame, not at once", 0f, alphaAt(fade.apply(text, white, 2_400), 30)!!, 0.01f)
        assertTrue(alphaAt(fade.apply(text, white, 2_400 + WORD_FADE_MS / 2), 30)!! in 0.6f..0.99f)
        assertTrue("and ends opaque", fade.apply(text, white, 2_400 + WORD_FADE_MS).spanStyles.isEmpty())
        assertEquals("the first sentence is never faded again", null, alphaAt(fade.apply(text, white, 2_400), 0))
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

    /**
     * UI-25 (the user, 2026-10-21: «коли швидко зявляється текст таке враження наче миготить»): a word is opaque once
     * [FADE_CHARS] characters are shown after it, however young it is, so a fast reply's soft front is a few words, not lines.
     */
    @Test fun aWordIsOpaqueOnceAFewWordsAreShownAfterIt() {
        val fade = WordFade(seen = 0)
        val text = AnnotatedString("Перше слово і далі ще багато інших слів поспіль")
        fade.observe(6, live = true, now = 1_000)
        fade.apply(text.subSequence(0, 6), white, 1_016)
        fade.observe(6 + FADE_CHARS / 2, live = true, now = 1_032)
        val half = alphaAt(fade.apply(text.subSequence(0, 6 + FADE_CHARS / 2), white, 1_032), 0)!!
        assertTrue("half a front after it, the word is at least half in: $half", half >= 0.5f)
        fade.observe(6 + FADE_CHARS, live = true, now = 1_048)
        val shown = fade.apply(text.subSequence(0, 6 + FADE_CHARS), white, 1_048)
        assertEquals("a front's length after it, 32 ms old, it is opaque", null, alphaAt(shown, 0))
        assertTrue("the newest word still fades in", alphaAt(shown, 6 + FADE_CHARS - 1)!! < 0.1f)
    }

    @Test fun aTextCutBackForAFrameNeverMakesAWordFainter() {
        val fade = WordFade(seen = 0)
        val text = AnnotatedString("Перше слово, а потім ще кілька")
        fade.observe(6, live = true, now = 1_000)
        fade.apply(text.subSequence(0, 6), white, 1_016)
        fade.observe(18, live = true, now = 1_032)
        val before = alphaAt(fade.apply(text.subSequence(0, 18), white, 1_032), 0)!!
        fade.observe(12, live = true, now = 1_048)
        val after = alphaAt(fade.apply(text.subSequence(0, 12), white, 1_048), 0) ?: 1f
        assertTrue("$before → $after", after >= before)
    }

    @Test fun aSlowReplyStillFadesOverItsTime() {
        val fade = WordFade(seen = 0)
        val text = AnnotatedString("Повільно")
        fade.observe(text.length, live = true, now = 1_000)
        fade.apply(text, white, 1_016)
        val early = alphaAt(fade.apply(text, white, 1_016 + WORD_FADE_MS / 4), 0)!!
        assertTrue("with nothing after it, a quarter of the time in it is not opaque: $early", early < 0.7f)
        assertTrue(fade.apply(text, white, 1_016 + WORD_FADE_MS).spanStyles.isEmpty())
    }

    /**
     * UI-39 (emulator, the formatting fixture streamed on Compose: the reply never went idle): the shown text was cut back past
     * every fading portion (a pending line held back again), the portions went, and «fading» stayed on — its frame loop ran at
     * the display's rate for as long as the chat was open. No portion left is no fade.
     */
    @Test fun aTextCutBackPastEveryFadingPortionEndsTheFade() {
        val fade = WordFade(seen = 4)
        fade.observe(10, live = true, now = 1_000)
        assertTrue(fade.fading)
        fade.observe(4, live = true, now = 1_016)
        fade.apply(AnnotatedString("один"), white, 1_016)
        assertFalse("nothing fades, the frame loop stops", fade.fading)
    }
}
