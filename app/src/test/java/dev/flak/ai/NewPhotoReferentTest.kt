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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * «Галь, скинь фото в короткій маєчці і шортиках» was read as a pointer into image history: «фото в …»
 * looks like "the photo in …", the request's words matched two earlier photos equally, and FlaK
 * stopped with «кілька зображень підходять» before any provider call. The new-photo check that
 * prevents this anchored its verb at the very start, so an address («Галь,») or «будь ласка» in front
 * of «скинь» defeated it. New photo, continuing scene and editing one image stay distinct.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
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
            "Галь, скинь фото в короткій маєчці і шортиках",
            "Галю, будь ласка, скинь фото в короткій маєчці і шортиках",
            "Будь ласка, зроби фото в короткій маєчці і шортиках",
            "Сонце моє, сфоткай себе в маєчці і шортиках",
            "Character 2, скинь фотку в маєчці",
            "Скинь фото в короткій маєчці і шортиках",
        ).forEach { text ->
            assertTrue(text, ImageReferentResolver.isFreshDescription(text))
            val selection = select(text)
            assertFalse("$text: not an explicit pointer", selection.explicit)
            assertNull(text, selection.primary?.takeIf { selection.explicit })
        }
    }

    /**
     * Device: «Character 2 зроби фото в бікіні на пляжі» stopped with «Уточніть зображення — підходять
     * кілька зображень» and never reached Seedream. An address without a comma kept the verb from
     * being seen as a new-photo request, «фото в …» became a pointer and the words tied two earlier
     * beach photos. A wanted new photo never asks to pick an old one, whatever the order of words.
     */
    @Test
    fun aNewPhotoWithAnAddressWithoutACommaOrAVerbLaterNeverAsksToPickAnOldPhoto() {
        val beach = listOf(
            VisualCandidate("b1", "s1", "{}", "фото в бікіні на пляжі bikini beach"),
            VisualCandidate("b2", "s2", "{}", "селфі в бікіні на пляжі bikini beach sunset"),
            VisualCandidate("r", "s3", "{}", "portrait in robe халат"),
        )
        listOf(
            "Character 2 зроби фото в бікіні на пляжі",
            "Character 2, зроби фото в бікіні на пляжі",
            "Галечка моя зроби фото в бікіні на пляжі",
            "зай, а зроби фото в бікіні на пляжі",
            "фото в бікіні на пляжі зроби",
            "Можеш зробити фото в бікіні на пляжі?",
            "хочу фото в бікіні на пляжі",
            "Character 2 сделай фото в бикини на пляже",
            "Character 2 take a photo in a bikini on the beach",
            "фото в бікіні на пляжі",
        ).forEach { text ->
            val selection = ImageReferentResolver.select(text, "r", listOf("r"), beach)
            assertFalse("$text: a new photo, not a pointer", selection.explicit)
        }
        // A real pointer at one of them still resolves, and a real tie is still asked about.
        assertEquals("b1", ImageReferentResolver.select("Character 2, перше фото з пляжу зроби яскравішим", "r", listOf("r"), beach).primary?.image)
        assertThrows(ImageReferentMissing::class.java) { ImageReferentResolver.select("те фото в бікіні на пляжі", "r", listOf("r"), beach) }
    }

    @Test
    fun aRequestThatPointsAtAnEarlierPhotoStillResolvesIt() {
        // Editing a specific image: a demonstrative or a position, with or without an address.
        assertEquals("two", select("Галь, на тому фото з балкона зміни колір маєчки").primary?.image)
        assertEquals("two", select("Галь, попереднє фото зроби темнішим").primary?.image)
        assertEquals("one", select("перше фото").primary?.image)
        assertFalse(ImageReferentResolver.isFreshDescription("Галь, зміни те фото з балкона"))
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
