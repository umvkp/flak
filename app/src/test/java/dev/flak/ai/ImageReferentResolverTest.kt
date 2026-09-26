package dev.flak.ai

import dev.flak.ai.domain.visual.ImageReferentResolver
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
}
