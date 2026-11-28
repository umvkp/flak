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
     * Character 1's «3988.png»: a 1080×2424 screen capture, the face in the upper middle, the status bar at the top (up to ~80 px),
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

    /**
     * IMG-126 (the user, 2026-11-13: «є треті руки і інші проблеми», «довзовляю»; changes 2026-10-17's «не стискати дрібне обличчя
     * до клаптика»): a small face is no longer grown to 512 px around it — on a half-length reference that took her shoulders, a
     * strap, her chest and the room, and her photos came with a third arm and another face. «2812.png» (1086×1448, eyes 64 px
     * apart): forehead to chin, cheek to cheek, nothing below her chin; it is scaled up to [IdentityImage.MIN_SIDE] instead.
     */
    @Test fun aSmallFaceIsTakenWithoutHerBodyAndMadeBigger() {
        val r = IdentityImage.region(1086, 1448, IdentityImage.Face(540f, 260f, 64f))!!
        assertTrue("the eyes are inside", r.contains(540, 260))
        assertTrue("the forehead stays: ${r.top}", r.top <= 260 - 64)
        assertTrue("nothing below her chin and neck: ${r.bottom}", r.bottom <= 260 + 1.7f * 64 + 1)
        assertTrue("cheek to cheek, not her shoulders: ${r.width()}", r.width() <= 2.6f * 64 + 2)
        val crop = android.graphics.Bitmap.createBitmap(r.width(), r.height(), android.graphics.Bitmap.Config.ARGB_8888)
        val big = IdentityImage.atLeastMinSide(crop)
        assertEquals(IdentityImage.MIN_SIDE, minOf(big.width, big.height))
        assertEquals("the same shape", r.width().toFloat() / r.height(), big.width.toFloat() / big.height, 0.02f)
        val already = android.graphics.Bitmap.createBitmap(600, 700, android.graphics.Bitmap.Config.ARGB_8888)
        assertSame("a crop big enough goes as it is", already, IdentityImage.atLeastMinSide(already))
    }

    @Test fun aPictureThatIsMostlyThePersonGoesAsItIs() {
        assertNull(IdentityImage.region(800, 1000, IdentityImage.Face(400f, 420f, 340f)))
        assertNull("too small to cut", IdentityImage.region(9, 9, IdentityImage.Face(4f, 4f, 2f)))
    }

    @Test fun aPreparedCopyNamesItsReference() {
        assertEquals("fd57a9bb-0cdd-4d30-932a-edc0263d0aaf", IdentityImage.sourceName("/c/identity/fd57a9bb-0cdd-4d30-932a-edc0263d0aaf${IdentityImage.MARK}2163356-1791950155057.jpg"))
        assertEquals("abc", IdentityImage.sourceName("/m/abc.png"))
    }

    /**
     * IMG-78 (the user, 2026-10-26: «зараз флак показує що обличчя анюші вигадане»; «дозволяю»): Character 1's only reference,
     * «6153.jpg», shows her face with her head tilted; Android's detector finds only upright faces, so it said «no face», and
     * her photos went with her look and an invented face. A face is looked for on tilted copies too, and found where it is
     * in the picture itself.
     */
    @Test fun aTiltedFaceIsFoundWhereItIs() {
        val picture = android.graphics.Bitmap.createBitmap(400, 300, android.graphics.Bitmap.Config.ARGB_8888)
        val tried = mutableListOf<Pair<Int, Int>>()
        // An upright-only detector that sees the face on a turned copy (bigger than the picture), at the copy's centre.
        val center = IdentityImage.anyTilt(picture) { b ->
            tried += b.width to b.height
            if (b.width != picture.width) IdentityImage.Face(b.width / 2f, b.height / 2f, 40f) else null
        }!!
        assertEquals(200f, center.midX, 1.5f)
        assertEquals(150f, center.midY, 1.5f)
        assertEquals("upright first, then a turned copy", 400 to 300, tried.first())
        // Off the centre: the point the turned copy shows is mapped back into the picture.
        val m = android.graphics.Matrix().apply { setRotate(IdentityImage.TILTS[1], 200f, 150f) }
        val bounds = android.graphics.RectF(0f, 0f, 400f, 300f).also { m.mapRect(it) }
        val seen = floatArrayOf(100f, 80f).also { m.mapPoints(it) }
        var calls = 0
        val off = IdentityImage.anyTilt(picture) { if (calls++ == 1) IdentityImage.Face(seen[0] - bounds.left, seen[1] - bounds.top, 40f) else null }!!
        assertEquals(100f, off.midX, 1.5f)
        assertEquals(80f, off.midY, 1.5f)
        // Upright stays upright: a face found as it is never goes through a turn.
        assertEquals(IdentityImage.Face(10f, 20f, 30f), IdentityImage.anyTilt(picture) { IdentityImage.Face(10f, 20f, 30f) })
        assertNull(IdentityImage.anyTilt(picture) { null })
    }
}
