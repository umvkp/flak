package dev.flak.ai

import dev.flak.ai.domain.character.isExplicitImageRequestText
import org.junit.Assert.*
import org.junit.Test

class CharacterImagePromptInputTest {
    @Test fun discussionAboutAnExistingPhotoIsNotAProviderSceneInstruction() {
        assertFalse(isExplicitImageRequestText("Давай розберемося з фото"))
        assertFalse(isExplicitImageRequestText("Чому минуле фото вийшло не таким?", edit = true))
        assertTrue(isExplicitImageRequestText("Зроби фото на вулиці"))
        assertTrue(isExplicitImageRequestText("Зміни фон на цьому фото", edit = true))
    }
}
