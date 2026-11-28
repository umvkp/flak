package dev.flak.ai

import dev.flak.ai.domain.visual.ImageReferentResolver
import dev.flak.ai.domain.visual.VisualCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which older photo a turn names (IMG-97, ROUTE-30): routing, kept when the photo pipeline of 8.3.3 was restored (8.5.8, the user,
 * 2026-11-11). Moved here from PhotoMirrorDressTest, whose mirror and dress tests went with the pipeline they held.
 */
class PhotoReferentTest {
    /**
     * IMG-97 (backup 2026-11-09 17:53–17:59, 8.4.6): «Скинь фото в цьому платті» and «Селфі в дзеркалі в повний зріст», new frames by the
     * route, shared words with an older photo's tags and became edits of it («Image 1 is the primary edit base»): 17:53 put her back
     * in that photo's place, 17:57 drew her at home in another dress.
     */
    @Test
    fun aNewFrameIsNoEditOfAnOlderPhotoItsWordsResemble() {
        val history = listOf(
            VisualCandidate("bed", "s1", "{}", "Скинь фото як ти лежиш на ліжку в платті"),
            VisualCandidate("mirror", "s2", "{}", "mirror selfie fitting room дзеркалі повний зріст"),
        )
        listOf("Селфі в дзеркалі в повний зріст", "Скинь фото в цьому платті").forEach { text ->
            val selection = ImageReferentResolver.select(text, "mirror", listOf("mirror"), history, bySimilarity = false)
            assertFalse("$text: a new frame, not an edit", selection.explicit)
        }
        // Positions and demonstratives still name a photo.
        assertTrue(ImageReferentResolver.select("перше фото", "mirror", listOf("mirror"), history, bySimilarity = false).explicit)
        assertEquals("mirror", ImageReferentResolver.select("те фото в дзеркалі", "mirror", listOf("mirror"), history, bySimilarity = false).primary?.image)
        // «це буде наша фоточка» (Pixel 10, 8.5.3, 2026-11-11 13:29): «це» is the sentence's subject before a linking verb, no pointer;
        // the new frame went no further than «Уточніть зображення» between two older photos.
        listOf("Персонаж моя) а попу покажеш?) це буде наша фоточка)", "Це буде найкраще фото").forEach { text ->
            assertFalse("$text: a new frame", ImageReferentResolver.select(text, "mirror", listOf("mirror"), history, bySimilarity = false).explicit)
        }
        assertEquals("mirror", ImageReferentResolver.select("це фото в дзеркалі зроби ще раз", "mirror", listOf("mirror"), history, bySimilarity = false).primary?.image)
        // An edit or a lookup keeps matching by words.
        assertEquals("mirror", ImageReferentResolver.select("Селфі в дзеркалі в повний зріст", "mirror", listOf("mirror"), history).primary?.image)
    }
}
