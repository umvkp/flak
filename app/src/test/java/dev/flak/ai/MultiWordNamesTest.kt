package dev.flak.ai

import dev.flak.ai.data.Character
import dev.flak.ai.domain.character.AdultWordsSection
import dev.flak.ai.domain.character.QualityChecker
import dev.flak.ai.domain.room.RoomTurns
import dev.flak.ai.domain.visual.MediaAuthorization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** BACKLOG «Known Limitations»: names of several words or with digits are read whole. */
@RunWith(RobolectricTestRunner::class)
class MultiWordNamesTest {
    private val one = Character(id = "c1", name = "Character 1")
    private val two = Character(id = "c2", name = "Character 2")
    private val anna = Character(id = "a", name = "Anna Smith")

    @Test fun aRoomTellsCharacterOneFromCharacterTwo() {
        val members = listOf(one, two, anna)
        assertEquals(listOf("c2"), RoomTurns.tagged("@Character 2 як ти?", members))
        assertEquals(listOf("c1"), RoomTurns.tagged("ну @Character 1, скажи", members))
        assertEquals("c2", RoomTurns.addressed("Character 2, ти де?", null, members))
        assertEquals(listOf("c1", "c2"), RoomTurns.named("Character 1 і Character 2, привіт", null, members))
        assertEquals("never its own speaker", listOf("c2"), RoomTurns.named("Character 1 і Character 2", "c1", members))
        assertEquals(listOf("a"), RoomTurns.tagged("@Anna Smith ти тут?", members))
    }

    @Test fun herWholeNameIsComparedForDrift() {
        assertFalse(QualityChecker.check(anna, "Привіт! My name is Anna Smith.", emptyList()).any { it.startsWith("name_drift") })
        assertFalse("her first name alone is hers", QualityChecker.check(anna, "My name is Anna, hi.", emptyList()).any { it.startsWith("name_drift") })
        assertTrue(QualityChecker.check(anna, "Hi. My name is Anna Jones.", emptyList()).any { it.startsWith("name_drift") })
        assertTrue(QualityChecker.check(two, "Мене звати Character 8.", emptyList()).any { it.startsWith("name_drift") })
        assertFalse(QualityChecker.check(two, "Мене звати Character 2.", emptyList()).any { it.startsWith("name_drift") })
    }

    @Test fun aListedNameOfSeveralWordsIsReached() {
        assertEquals(AdultWordsSection.Gender.FEMININE, AdultWordsSection.gender(Character(id = "x", name = "Character 3")))
    }

    @Test fun aNumberedPartOfHerNameIsAnAddress() {
        assertTrue(MediaAuthorization.isAddress("bot", "Bot 2"))
        assertTrue(MediaAuthorization.isAddress("2", "Bot 2"))
        assertFalse(MediaAuthorization.isAddress("3", "Bot 2"))
    }
}
