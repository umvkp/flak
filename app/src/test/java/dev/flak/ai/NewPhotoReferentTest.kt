package dev.flak.ai

import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.visual.ImageReferentMissing
import dev.flak.ai.domain.visual.ImageReferentResolver
import dev.flak.ai.domain.visual.VisualCandidate
import org.junit.Assert.*
import org.junit.Test

/**
 * «Юль, скинь фото в короткій маєчці і шортиках» was read as a pointer into image history: «фото в …»
 * looks like "the photo in …", the request's words matched two earlier photos equally, and FlaK
 * stopped with «кілька зображень підходять» before any provider call. The new-photo check that
 * prevents this anchored its verb at the very start, so an address («Юль,») or «будь ласка» in front
 * of «скинь» defeated it. New photo, continuing scene and editing one image stay distinct.
 */
class NewPhotoReferentTest {
    private val history = listOf(
        VisualCandidate("one", "s1", "{}", "селфі в маєчці і шортиках на кухні tank top shorts kitchen"),
        VisualCandidate("two", "s2", "{}", "фото в короткій маєчці і шортиках на балконі tank top shorts balcony"),
        VisualCandidate("three", "s3", "{}", "portrait in robe халат"),
    )

    private fun select(text: String) = ImageReferentResolver.select(text, "three", listOf("three"), history)

    @Test
    fun aNewPhotoRequestIsNeverAPointerIntoHistoryWhateverComesBeforeTheVerb() {
        listOf(
            "Юль, скинь фото в короткій маєчці і шортиках",
            "Юлю, будь ласка, скинь фото в короткій маєчці і шортиках",
            "Будь ласка, зроби фото в короткій маєчці і шортиках",
            "Сонце моє, сфоткай себе в маєчці і шортиках",
            "Юля, скинь фотку в маєчці",
            "Скинь фото в короткій маєчці і шортиках",
        ).forEach { text ->
            assertTrue(text, ImageReferentResolver.isFreshDescription(text))
            val selection = select(text)
            assertFalse("$text: not an explicit pointer", selection.explicit)
            assertNull(text, selection.primary?.takeIf { selection.explicit })
        }
    }

    @Test
    fun aRequestThatPointsAtAnEarlierPhotoStillResolvesIt() {
        // Editing a specific image: a demonstrative or a position, with or without an address.
        assertEquals("two", select("Юль, на тому фото з балкона зміни колір маєчки").primary?.image)
        assertEquals("two", select("Юль, попереднє фото зроби темнішим").primary?.image)
        assertEquals("one", select("перше фото").primary?.image)
        assertFalse(ImageReferentResolver.isFreshDescription("Юль, зміни те фото з балкона"))
        // A genuinely ambiguous pointer is still asked about, as before.
        assertThrows(ImageReferentMissing::class.java) { select("те фото в маєчці і шортиках") }
    }

    @Test
    fun continuingTheSceneIsNeitherANewPointerNorAnError() {
        val selection = select("а тепер з іншого ракурсу")
        assertFalse(selection.explicit)
    }

    @Test
    fun ambiguityIsFlaKsOwnQuestionNeverShownAsAProviderRefusal() {
        val view = FailurePresenter.present(NormalizedError(ErrorKind.AmbiguousReferent, "За описом підходять кілька зображень; уточніть номер або деталь"), FailureOperation.IMAGE)
        assertEquals(FailureCategory.AMBIGUOUS_REFERENT, view.category)
        assertEquals(FailureSource.LOCAL, view.source)
        assertNotEquals(FailureCategory.CONTENT_BLOCKED, view.category)
    }
}
