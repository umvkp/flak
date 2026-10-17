package dev.flak.ai

import dev.flak.ai.domain.character.IdentityImage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** IMG-21: what a face reference sends is the person (docs/CHARACTER_ENGINE.md § 4.10). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IdentityImageTest {
    /**
     * Ksyusha's «3988.png»: a 1080×2424 screen capture, the face in the upper middle, the status bar at the top (up to ~80 px),
     * the thumbnails, player controls and the old prompt from ~1850 px down. The person stays; the interface goes.
     */
    @Test fun aScreenCaptureKeepsThePersonAndLosesTheInterface() {
        val r = IdentityImage.region(1080, 2424, IdentityImage.Face(467f, 734f, 398f))!!
        assertTrue("below the status bar: ${r.top}", r.top > 80)
        assertTrue("above the thumbnails and controls: ${r.bottom}", r.bottom < 1850)
        assertTrue("the eyes are inside", r.contains(467, 734))
    }

    /**
     * The user, 2026-10-17: «тісніший кадр обличчя без інтерфейсу й рук». «3988.png»: the viewer's «←» and «HD» at ~190–330 px above
     * her hair came into her photos (15.10 15:09, 16.10 08:10). «5363.png» (eyes at 635, 346 apart): a hand with a banana from
     * ~1380 px down. The face stays, forehead to chin; the interface above and the hand below are out.
     */
    @Test fun theFaceIsTakenWithoutTheInterfaceAboveOrAHandBelow() {
        val viewer = IdentityImage.region(1080, 2424, IdentityImage.Face(467f, 734f, 398f))!!
        assertTrue("the «←» / «HD» row is out: ${viewer.top}", viewer.top > 332)
        assertTrue("the forehead stays: ${viewer.top}", viewer.top < 734 - 0.8f * 398)
        assertTrue("the chin stays: ${viewer.bottom}", viewer.bottom > 734 + 1.5f * 398)
        val banana = IdentityImage.region(1080, 2424, IdentityImage.Face(540f, 635f, 346f))!!
        assertTrue("the status bar is out: ${banana.top}", banana.top > 90)
        assertTrue("the hand under the chin is out: ${banana.bottom}", banana.bottom < 1380)
    }

    @Test fun aPictureThatIsMostlyThePersonGoesAsItIs() {
        assertNull(IdentityImage.region(800, 1000, IdentityImage.Face(400f, 420f, 340f)))
        assertNull("too small to cut", IdentityImage.region(9, 9, IdentityImage.Face(4f, 4f, 2f)))
    }

    @Test fun aPreparedCopyNamesItsReference() {
        assertEquals("fd57a9bb-0cdd-4d30-932a-edc0263d0aaf", IdentityImage.sourceName("/c/identity/fd57a9bb-0cdd-4d30-932a-edc0263d0aaf${IdentityImage.MARK}2163356-1791950155057.jpg"))
        assertEquals("abc", IdentityImage.sourceName("/m/abc.png"))
    }
}
