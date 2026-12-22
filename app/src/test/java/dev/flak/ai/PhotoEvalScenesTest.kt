package dev.flak.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Refactor Stage 2.4: the photo eval's scenes are well formed, checked in every CI run for free (the eval itself is paid and manual). */
class PhotoEvalScenesTest {
    private val scenes = PhotoEvalScenes.all

    @Test fun theContinuitySeriesChangesOnlyTheRequestedDetails() {
        val series = PhotoEvalScenes.continuity
        assertEquals(4, series.map { it.id }.distinct().size)
        for (field in listOf("location", "clothing", "lighting", "hair")) {
            assertEquals(field, 1, series.map { it.brief.getString(field) }.distinct().size)
        }
        assertEquals("ANOTHER_ANGLE", series[1].brief.getString("shot_relation"))
        assertEquals("one apple slice", series[2].brief.getString("held_objects"))
        assertTrue(series.last().brief.getString("composition").contains("close portrait"))
    }

    @Test fun eightEverydayScenesEachOnce() {
        assertEquals(8, scenes.size)
        assertEquals(scenes.size, scenes.map { it.id }.toSet().size)
        assertTrue("ids are safe file names", scenes.all { it.id.matches(Regex("[a-z_]+")) })
    }

    @Test fun everyBriefSaysWhatALiveBriefSays() {
        val required = listOf("photo_type", "location", "activity", "posture", "clothing", "composition", "time", "lighting", "taken_by", "person")
        scenes.forEach { s ->
            required.forEach { k -> assertTrue("${s.id}: $k", s.brief.optString(k).isNotBlank()) }
            assertTrue("${s.id}: a dressed everyday scene", s.brief.optString("clothing").split(' ').size >= 3)
            assertTrue("${s.id}: her face is in the frame", s.brief.optBoolean("face_in_frame"))
        }
    }

    @Test fun theUsersWordsAreUkrainianAndTheirEnglishIsEnglish() {
        scenes.forEach { s ->
            assertTrue(s.id, s.request.any { it in 'а'..'я' || it in "іїєґ" })
            assertTrue(s.id, s.requestEnglish.isNotBlank() && s.requestEnglish.all { it.code < 128 })
            assertTrue(s.id, s.expect.isNotBlank())
        }
    }

    @Test fun herLookAndFaceAreFixedForBothArms() {
        listOf("face", "eyes", "hair", "skin", "body").forEach { assertTrue(it, PhotoEvalScenes.identity.optString(it).isNotBlank()) }
        assertTrue(PhotoEvalScenes.FACE_PROMPT.all { it.code < 128 })
        assertTrue(PhotoEvalScenes.FACE_SEED > 0)
    }
}
