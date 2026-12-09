package dev.flak.ai

import dev.flak.ai.domain.character.StageDirections
import org.junit.Assert.assertEquals
import org.junit.Test

/** The user, 2026-12-03: no *actions* in asterisks in a character's messenger reply, only her spoken words. */
class StageDirectionsTest {
    @Test fun actionsInAsterisksGoAndSpokenWordsStay() {
        assertEquals("ну ти й нахаба)\nне відпускай", StageDirections.strip("*штовхає тебе в плече* ну ти й нахаба)\n*відсуваюсь* не відпускай"))
        assertEquals("так **дуже** хочу", StageDirections.strip("так **дуже** хочу"))
        assertEquals("2*3 = 6", StageDirections.strip("2*3 = 6"))
        assertEquals("привіт", StageDirections.strip("привіт"))
        // PSY-01 (audit 9.5.0): italics are a stress or a title, never an action to cut; a negation is never cut.
        assertEquals("Я не прийду сьогодні, зрозумів?", StageDirections.strip("Я *не* прийду сьогодні, зрозумів?"))
        assertEquals("Ти мій, ясно?", StageDirections.strip("Ти *мій*, ясно?"))
        assertEquals("дивилась Один вдома і ржала", StageDirections.strip("дивилась *Один вдома* і ржала"))
        assertEquals("I did not say that", StageDirections.strip("I did *not* say that"))
        assertEquals("Ти мій, ясно?", StageDirections.strip("*Ти мій*, ясно?"))
        assertEquals("Ну привіт", StageDirections.strip("*підходить ближче* Ну привіт"))
        assertEquals("б*я, це ж п*здець", StageDirections.strip("б*я, це ж п*здець"))
        assertEquals("Ти ж знаєш, що я не хочу\nТільки не заставляй", StageDirections.strip("(видихаючи, ще тремтячи) Ти ж знаєш, що я не хочу\n(обережно облизуючи) Тільки не заставляй"))
        assertEquals("Ти моя радість", StageDirections.strip("(притискаюсь до тебе) Ти моя радість"))
        assertEquals("(якщо чесно) мені подобається", StageDirections.strip("(якщо чесно) мені подобається"))
        assertEquals("(Чесно кажучи, я сумувала) але все ок", StageDirections.strip("(Чесно кажучи, я сумувала) але все ок"))
        assertEquals("(Nothing new) ok", StageDirections.strip("(Nothing new) ok"))
        assertEquals("(huge day) wow", StageDirections.strip("(huge day) wow"))
        assertEquals("okay", StageDirections.strip("(sighing softly) okay"))
        val codeWithParens = "fun foo(x: Int) {\n    bar(x)\n}"
        assertEquals(codeWithParens, StageDirections.strip(codeWithParens))
    }
}
