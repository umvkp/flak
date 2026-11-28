package dev.flak.ai

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import dev.flak.ai.ui.chat.fadedIn
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-22 (Pixel 10 rc.12, 2026-10-20 09:09, Character 1): the second sentence of each paragraph stayed transparent for good — its
 * place laid out, its letters never drawn, «занадто великі відступи». A character's reply now arrives sentence by sentence
 * (LAT-01), a second or more apart; the frame loop of the fade ended with the first sentence and was never started again for
 * the next one. Every portion becomes opaque, whatever the pause before it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WordFadeAfterPauseUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aPortionThatComesAfterTheLastFadeEndedStillBecomesOpaque() {
        val text = mutableStateOf(AnnotatedString("Та нормальний, чесно. "))
        var shown = AnnotatedString("")
        compose.mainClock.autoAdvance = false
        compose.setContent { shown = fadedIn(text.value, live = true, color = Color.White) }
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("the first sentence is in: ${shown.spanStyles}", shown.spanStyles.isEmpty())
        text.value = AnnotatedString("Та нормальний, чесно. Прокинулась не в гуморі, сама ж знаєш через що, але зараз ніби відпустило")
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("the sentence a second later is opaque too: ${shown.spanStyles}", shown.spanStyles.isEmpty())
        text.value = AnnotatedString(text.value.text + "\nПрибираю потроху")
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("and the one after it: ${shown.spanStyles}", shown.spanStyles.isEmpty())
    }
}
