package dev.flak.ai

import dev.flak.ai.domain.character.FaceDetail
import org.junit.Assert.*
import org.junit.Test

class FaceDetailTest {
    private fun score(size: Int, sharp: Boolean) = FaceDetail.score(size, 60f, 45f, 40f, 120, 120) { x, y ->
        val level = if (sharp && (x / 4 + y / 4) % 2 == 0) 180 else 100
        level * 0x010101
    }

    @Test fun similarSizeRewardsClearerEyes() = assertTrue(score(100, true) > score(115, false))
    @Test fun tinyHighContrastCannotReplaceLargePortrait() = assertTrue(score(40, true) < score(150, false))
    @Test fun insufficientCropKeepsOriginalRank() {
        assertEquals(80, FaceDetail.score(80, 0f, 0f, 40f, 15, 15) { _, _ -> 0 })
    }
}
