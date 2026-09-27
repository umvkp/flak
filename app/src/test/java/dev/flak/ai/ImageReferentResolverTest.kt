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
}
