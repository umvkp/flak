package dev.flak.ai

import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.domain.character.IdentitySet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The user, 2026-10-19 (backup 13:31): Character 2's only enabled photo, «2340.jpg», showed no face; FlaK sent it as «Character 2's face — the
 * identity to keep exactly» and every photo came with another woman's face. A photo without a face is never the face (IMG-45).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FacelessReferenceTest {
    private val check = IdentityImage.faceCheck

    @After fun restore() { IdentityImage.faceCheck = check; IdentityImage.forgetFaces() }

    private fun ref(id: String, role: String = "OTHER", tags: List<ReferenceTag> = listOf(ReferenceTag.OTHER), order: Int = 0) =
        CharacterReference(id = id, characterId = "character2", path = "/x/$id.jpg", mime = "image/jpeg", name = "$id.jpg", role = role,
            tags = ReferenceTag.json(tags), sortOrder = order)

    @Test fun anUntaggedPhotoWithoutAFaceNeverStandsInForTheFace() {
        val body = ref("2340")
        assertNull("no face in it, nothing is the face", IdentitySet.of(listOf(body)) { false }.primaryFace)
    }

    @Test fun theFirstUntaggedPhotoThatShowsAFaceIsTheFace() {
        val body = ref("2340", order = 0)
        val face = ref("5311", order = 1)
        val set = IdentitySet.of(listOf(body, face)) { it.id == "5311" }
        assertEquals("5311", set.primaryFace?.id)
        assertTrue(set.assumed)
    }

    @Test fun aPhotoTaggedFaceWithNoFaceFoundIsNotTheFace() {
        val tagged = ref("x", role = "PRIMARY", tags = listOf(ReferenceTag.FACE))
        val other = ref("5271", order = 1)
        assertEquals("5271", IdentitySet.of(listOf(tagged, other)) { it.id != "x" }.primaryFace?.id)
    }

    @Test fun aFaceThatCannotBeCheckedStillCounts() {
        assertEquals("y", IdentitySet.of(listOf(ref("y")) ).primaryFace?.id)
    }

    @Test fun hasFaceReadsThePictureOnceAndSaysWhatTheCheckSays() {
        val file = java.io.File.createTempFile("face", ".png")
        android.graphics.Bitmap.createBitmap(40, 40, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, file.outputStream())
        var calls = 0
        IdentityImage.faceCheck = { calls++; false }
        assertEquals(false, IdentityImage.hasFace(file.path))
        assertEquals(false, IdentityImage.hasFace(file.path))
        assertEquals("remembered per file version", 1, calls)
        assertNull("a missing file decides nothing", IdentityImage.hasFace("/no/such.jpg"))
        file.delete()
    }
}
