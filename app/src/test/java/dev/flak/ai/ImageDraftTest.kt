package dev.flak.ai

import dev.flak.ai.data.ImageDraft
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImageDraftTest {
    /**
     * SCR-01 (audit 9.5.0): «Як референс» twice on one image stored it twice; the list is keyed by the image, so the Images screen
     * crashed at every opening. A draft already stored that way is read with the image once.
     */
    @Test
    fun anImageStoredTwiceAsAReferenceIsReadOnce() {
        val cat = "cat.png" to "image/png|/media/cat.png"
        val dog = "dog.png" to "image/png|/media/dog.png"
        val stored = ImageDraft(prompt = "p", references = listOf(cat, dog, cat)).encode()
        assertEquals(listOf(cat, dog), ImageDraft.decode(stored).references)
    }
}
