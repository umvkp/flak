package dev.flak.ai

import dev.flak.ai.domain.character.ProseReveal
import org.junit.Assert.*
import org.junit.Test

/**
 * LAT-01 (Character System audit, 2026-10-20): a character's reply shows whole sentences as they arrive, up to the first one
 * the step's end must still decide. Lines are the Character 1 chat's own and the planning lines FlaK's tests and backups know.
 */
class ProseRevealTest {
    private fun shown(text: String, from: Int = 0) = text.substring(0, ProseReveal.safeEnd(text, from))

    @Test fun wholeSentencesAndLinesShowAsTheyArrive() {
        assertEquals("Іди-іди, я вже чекаю 😌\n", shown("Іди-іди, я вже чекаю 😌\nА ти де"))
        assertEquals("Мм… 😌 Ну давай. ", shown("Мм… 😌 Ну давай. Зай, ти"))
        assertEquals("«Ну й іди.» ", shown("«Ну й іди.» Лягаю"))
        assertEquals("a sentence still being written waits", "", shown("Тут я, зай 😌 ти чого не спиш у таку пору"))
        assertEquals("a number is no sentence end", "", shown("Чекала 3.5 хв"))
        assertEquals("Добре. ", shown("Добре. Чекала 3.5 хв"))
    }

    @Test fun aClaimTheTruthCheckCouldCutWaitsWithEverythingAfterIt() {
        assertEquals("Добре. ", shown("Добре. Я надіслала тобі фото. Ти де? "))
        assertEquals("", shown("Я тобі скинула селфі 😘\nПодивись "))
        assertEquals("I sent", "", shown("I sent you the photo. Look. "))
        // Nothing past it shows in this step: the same sentence stays first in line.
        val text = "Добре. Я надіслала тобі фото. Ти де? Я чекаю. "
        val first = ProseReveal.safeEnd(text, 0)
        assertEquals(first, ProseReveal.safeEnd(text, first))
    }

    @Test fun planningAndProtocolLinesNeverShowEarly() {
        assertEquals("", shown("[The user asks for another photo. Let me call the image tool.]\nПривіт. "))
        assertEquals("", shown("The user wants a photo. Let me call generate_character_image. "))
        assertEquals("", shown("Okay, I'll call the tool now.\n"))
        assertEquals("", shown("Зараз викличу інструмент для фото. "))
        assertEquals("", shown("<internal_state>настрій: уважна</internal_state>\n\nПривіт. "))
        assertEquals("the safe line before a planning line shows, the planning line waits", "Хм… ", shown("Хм… Let me call the image tool. "))
    }

    @Test fun herOwnWordsAboutPhotosThatClaimNothingShow() {
        assertEquals("Хочеш фото? ", shown("Хочеш фото? Скажи "))
        assertEquals("Зараз зроблю, почекай 😌\n", shown("Зараз зроблю, почекай 😌\nАга"))
    }

    @Test fun nothingBeforeTheStartIsLookedAtAgain() {
        val text = "Добре. Ну й іди. "
        assertEquals(text.length, ProseReveal.safeEnd(text, "Добре. ".length))
        assertEquals("Добре. ".length, ProseReveal.safeEnd("Добре. ще", "Добре. ".length))
    }
}
