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
    }
}
