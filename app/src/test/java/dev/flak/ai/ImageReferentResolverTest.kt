package dev.flak.ai

import dev.flak.ai.domain.visual.ImageReferentResolver
import dev.flak.ai.domain.visual.ImageReferentMissing
import dev.flak.ai.domain.visual.VisualCandidate
import org.junit.Assert.*
import org.junit.Test

/**
 * dev.20 section 52 item I (acceptance matrix — see [AcceptanceMatrixTest] for the full manifest):
 * multi-image referential continuity, picking a specific one of several images from the same
 * generation batch by an UNSEEN paraphrase (not the bare ordinal words themselves — those are this
 * resolver's own, deliberately small vocabulary, not a production intent router to route around).
 */
class ImageReferentResolverTest {
    private val batch = listOf("a.png", "b.png", "c.png")
    private val history = listOf(
        VisualCandidate("one", "s1", "{}", "kitchen photo blue dress кухня"),
        VisualCandidate("two", "s2", "{}", "selfie from bed morning ліжко"),
        VisualCandidate("three", "s3", "{}", "portrait in robe with phone халат телефон"),
        VisualCandidate("four", "s4", "{}", "beach photo sunset"),
        VisualCandidate("five", "s5", "{}", "latest selfie outdoors coat"),
    )

    private fun selected(text: String) = ImageReferentResolver.select(text, "five", listOf("five"), history)

    @Test
    fun relativeReferencesResolveAcrossTheFullSuccessfulHistory() {
        assertEquals("five", selected("останнє фото").primary?.image)
        assertEquals("four", selected("попереднє").primary?.image)
        assertEquals("four", selected("передостаннє").primary?.image)
        assertEquals("three", selected("два фото тому").primary?.image)
        assertEquals("four", selected("фото до цього").primary?.image)
    }

    @Test
    fun ordinalsAreAbsoluteAcrossBatches() {
        listOf("перше" to "one", "друге" to "two", "третє" to "three", "п’яте" to "five", "фото 2" to "two", "фото 3" to "three", "фото 5" to "five").forEach { (phrase, expected) ->
            assertEquals(phrase, expected, selected(phrase).primary?.image)
        }
    }

    /** Z4-01 (audit 9.5.0): «скинь 2 фото» is a count of new pictures, not picture №2; an ordinal or «№» still points at one. */
    @Test
    fun aCountBeforeThePictureWordIsNoPictureNumber() {
        for (count in listOf("Скинь 2 фото", "Send me 2 photos", "зроби 3 фото"))
            assertFalse(count, ImageReferentResolver.hasTargetedReference(count))
        listOf("2-ге фото" to "two", "№2 фото" to "two", "2nd photo" to "two", "3-тє фото" to "three").forEach { (phrase, expected) ->
            assertEquals(phrase, expected, selected(phrase).primary?.image)
        }
    }

    @Test
    fun semanticReferencesUseSuccessfulSceneTags() {
        assertEquals("one", selected("the kitchen photo").primary?.image)
        assertEquals("one", selected("те фото з кухні").primary?.image)
        assertEquals("two", selected("selfie from bed").primary?.image)
        assertEquals("three", selected("the one in the robe").primary?.image)
        assertEquals("three", selected("те, де вона в халаті").primary?.image)
        assertEquals("three", selected("фото з телефоном").primary?.image)
        assertEquals("two", selected("перше селфі").primary?.image)
        assertEquals("five", selected("останнє селфі").primary?.image)
    }

    @Test
    fun explicitOlderAndMultipleSourcesNeverBecomeLatestByAccident() {
        val first = selected("pose from image 2, clothes from the latest")
        assertEquals("two", first.primary?.image)
        assertEquals(listOf("POSE" to "two", "CLOTHING" to "five"), first.sources.map { it.field to it.candidate.image })
        val second = selected("візьми фото 3 як базу, фон з фото 5")
        assertEquals("three", second.primary?.image)
        assertEquals("five", second.sources.single().candidate.image)
        val third = selected("як на передостанньому, але обличчя/стиль з останнього")
        assertEquals("four", third.primary?.image)
        assertEquals("five", third.sources.single().candidate.image)
        assertEquals("FACE_STYLE", third.sources.single().field)
    }

    @Test
    fun unresolvedExplicitTargetDoesNotFallBack() {
        assertThrows(ImageReferentMissing::class.java) { selected("фото 6") }
        assertThrows(ImageReferentMissing::class.java) { selected("the studio photo") }
    }

    @Test
    fun fieldSourceResolvesThroughScoringWhenPointerWordsAreUnrecognized() {
        // Section 3: "одяг з фото зверху" names its source in words no pointer regex recognizes
        // ("з" + "зверху" defeats the cue's not-letter lookahead). The field source must still
        // resolve through the same token scoring against delivered history instead of dying with
        // "Не можу визначити джерело" while a matching delivered image exists.
        val overhead = listOf(
            VisualCandidate("one", "s1", "{}", "kitchen photo кухня"),
            VisualCandidate("two", "s2", "{}", "фото зверху з даху overhead"),
        )
        val selection = ImageReferentResolver.select("візьми одяг з фото зверху", null, emptyList(), overhead)
        assertTrue(selection.explicit)
        assertEquals("two", selection.primary?.image)
        assertEquals("CLOTHING", selection.sources.single().field)
        assertEquals("two", selection.sources.single().candidate.image)
    }

    @Test
    fun fieldSourceWithNoMatchingDeliveredImageStillFailsLoudly() {
        // A genuinely absent source stays an explicit miss (correct ReferentNotFound), never a
        // silent fallback to the latest image.
        assertThrows(ImageReferentMissing::class.java) { selected("візьми одяг з фото з гори") }
    }

    @Test
    fun descriptiveMissIsAWantedPhotoNotAFailedPointer() {
        // Device fail: «Тепер романтичне фото в білизні» (and the character's own autonomous
        // photo retry) hard-failed with ReferentNotFound before any provider call, although
        // successful photos existed in the chat, because the descriptive cue matched no
        // delivered image. A wanted-new-photo description must proceed on the non-explicit
        // latest base instead of killing the turn.
        val fresh = selected("Тепер романтичне фото в білизні")
        assertFalse(fresh.explicit)
        assertEquals("five", fresh.primary?.image)
        assertFalse(selected("Романтичне фото в білизні на подіумі").explicit)
    }

    @Test
    fun demonstrativePointerMissStillFailsLoudly() {
        // "те фото в білизні" names an existing artifact that is not there: keep the error,
        // never silently edit the latest image instead.
        assertThrows(ImageReferentMissing::class.java) { selected("те фото в білизні") }
    }

    @Test
    fun genericSelfieWordDoesNotTieEveryCandidateIntoAmbiguity() {
        // The selfie word appears in every delivered request, so as a scoring token it ties all
        // candidates and produced a false AMBIGUOUS for a wanted-new-photo phrase.
        val selfies = listOf(
            VisualCandidate("one", "s1", "{}", "Скинь селфі у червоній сукні"),
            VisualCandidate("two", "s2", "{}", "Скинь селфі у спідниці"),
        )
        assertFalse(ImageReferentResolver.select("Романтичне селфі в білизні", null, emptyList(), selfies).explicit)
        // Real continuation matching still works without the generic word.
        assertEquals("two", ImageReferentResolver.select("ще одне селфі з ліжка", null, emptyList(),
            listOf(VisualCandidate("one", "s1", "{}", "Скинь селфі у червоній сукні"),
                VisualCandidate("two", "s2", "{}", "селфі з ліжка вранці"))).primary?.image)
    }

    @Test
    fun freshPhotoDescriptionsDoNotSelectAnOlderSemanticMatch() {
        assertFalse(ImageReferentResolver.select("покажи фото на пляжі", "five", listOf("five"), history).explicit)
        assertFalse(ImageReferentResolver.select("зроби фото з телефоном", "five", listOf("five"), history).explicit)
        assertEquals("three", selected("перероби те фото з телефоном").primary?.image)
    }

    @Test
    fun picksTheSecondOfSeveralByAnUnseenSurroundingPhrase() {
        assertEquals("b.png", ImageReferentResolver.resolve("мені найбільше імпонує саме другий варіант, зроби на його основі ще", "a.png", batch))
    }

    @Test
    fun picksTheThirdOfSeveralByAnUnseenSurroundingPhrase() {
        assertEquals("c.png", ImageReferentResolver.resolve("оцей третій, з ним і попрацюємо далі", "a.png", batch))
    }

    @Test
    fun picksTheFirstOfSeveralByAnUnseenSurroundingPhrase() {
        assertEquals("a.png", ImageReferentResolver.resolve("перший з них виглядає найкраще, лишаємось на ньому", "b.png", batch))
    }

    @Test
    fun fallsBackToTheActiveImageWhenOnlyOneImageEverExisted() {
        // No ordinal ambiguity to resolve when there was never more than one image to pick from.
        assertEquals("a.png", ImageReferentResolver.resolve("другий варіант", "a.png", listOf("a.png")))
    }

    @Test
    fun fallsBackToTheActiveImageWhenTheRequestNamesNoOrdinalAtAll() {
        assertEquals("a.png", ImageReferentResolver.resolve("зроби це трохи світлішим", "a.png", batch))
    }

    @Test
    fun previousRefersToAnEarlierSuccessfulImageAcrossBatches() {
        assertEquals("older.png", ImageReferentResolver.resolve("поверни попередній варіант", "current.png", listOf("current.png"), listOf("current.png", "older.png")))
        assertEquals("current.png", ImageReferentResolver.resolve("поверни попередній", "current.png", listOf("current.png"), listOf("current.png")))
    }

    /**
     * Defect `main-image-prompt-ordinal-word` (Pixel 10, 8.6.2, 13.11 05:41): a described new picture whose «first» is far from its
     * «shot»/«photo» names no picture of the chat; an ordinal next to the picture's word still does, in either order.
     */
    @Test
    fun anOrdinalNamesAPictureOnlyNextToThePicturesWord() {
        val described = "Composition: three-quarter shot from a step back at her eye level (this framing comes first). Same place, a new moment, " +
            "her face and figure in frame, shot at f/5.6."
        assertFalse("a description's own «first» points at nothing", ImageReferentResolver.select(described, "five", listOf("five"), history, newPicture = true).explicit)
        assertFalse(ImageReferentResolver.select("Make the second attempt brighter: a new photo of a lake at dawn", "five", listOf("five"), history, newPicture = true).explicit)
        // The same reading where a request is asked whether it names a picture at all (`isFreshDescription`).
        assertTrue(ImageReferentResolver.isFreshDescription("Make a new photo of a lake at dawn; the light comes first, shot at f/5.6"))
        assertFalse(ImageReferentResolver.isFreshDescription("Зроби перше фото темнішим"))
        listOf("Візьми перше фото і зроби небо синім" to "one", "друге зображення, але світліше" to "two", "use the third photo" to "three",
            "фото четверте зроби темнішим" to "four", "the second shot, warmer" to "two", "перше моє фото" to "one").forEach { (phrase, expected) ->
            val choice = ImageReferentResolver.select(phrase, "five", listOf("five"), history)
            assertEquals(phrase, expected, choice.primary?.image)
            assertTrue(phrase, choice.explicit)
        }
    }
}
