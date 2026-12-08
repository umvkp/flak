package dev.flak.ai

import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.domain.ModelInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The photo pipeline of 8.5.8 is frozen by the user (2026-11-12, after the live photo at 02:16 on Pixel 10 matched references 1
 * and 2: «Так, коміть», «і саме ці зміни заморозь»): 8.3.3's pipeline with the three changes of IMG-116. The text sent to the scene
 * helper and the generator is pinned by `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText`; this test pins what
 * that text does not hold — the face crop the generator gets and the picture's shape for every kind of photo.
 *
 * A failure here is a change of the frozen pipeline: revert it or ask the user (docs/PHOTO_FREEZE.md). Never copy new numbers in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoFreezeTest {
    @Test
    fun theFaceCropIsTheOneOfReferencesOneAndTwo() {
        // ±1.3 eye distances to the sides, 1.0 above the eyes, 1.7 below (8.3.3, IMG-78 and before); a crop under 512 px a side is
        // scaled up to it, never widened into her body (IMG-126, the user's «довзовляю», 2026-11-13).
        assertEquals(512, IdentityImage.MIN_SIDE)
        val r = IdentityImage.region(2000, 2000, IdentityImage.Face(1000f, 1000f, 300f))!!
        assertEquals(listOf(610, 700, 1390, 1510), listOf(r.left, r.top, r.right, r.bottom))
        // A small face is forehead to chin too, never her shoulders.
        val small = IdentityImage.region(2000, 2000, IdentityImage.Face(1000f, 1000f, 100f))!!
        assertEquals(listOf(870, 900, 1130, 1170), listOf(small.left, small.top, small.right, small.bottom))
        val up = IdentityImage.atLeastMinSide(android.graphics.Bitmap.createBitmap(260, 270, android.graphics.Bitmap.Config.ARGB_8888))
        assertEquals(listOf(512, 532), listOf(up.width, up.height))
    }

    @Test
    fun everyPhotoOfHersIsThreeByFourExceptAPlace() {
        val info = ModelInfo.parse(
            """{"id":"m","_api":"images","supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","4:3","9:16","16:9","2:3","3:2","4:5"]},"quality":{"type":"enum","values":["low","high"]},"resolution":{"type":"enum","values":["1K","2K"]}}}""",
        )
        for (type in listOf("SELFIE", "PORTRAIT", "MIRROR", "FULL_BODY", "OUTFIT", "CANDID", "")) {
            assertEquals(type, "3:4", CharacterImagePromptCompiler.parameters("AUTO", type, info).getString("aspect_ratio"))
        }
        assertEquals("4:3", CharacterImagePromptCompiler.parameters("AUTO", "ENVIRONMENT", info).getString("aspect_ratio"))
        // IMG-128: the default asks no quality of its own and no size, except Seedream 4.x its largest (one price whatever the size).
        val auto = CharacterImagePromptCompiler.parameters("AUTO", "SELFIE", info)
        assertFalse("another generator keeps its own size and quality: $auto", auto.has("quality") || auto.has("resolution"))
        assertEquals("1K", CharacterImagePromptCompiler.parameters("FAST", "SELFIE", info).getString("resolution"))
        // Seedream 4.x bills one price whatever its size: its largest by default.
        val seedream = ModelInfo.parse(JSONObject(info.raw.toString()).put("id", "bytedance-seed/seedream-4.5")
            .put("supported_parameters", JSONObject(info.raw.optJSONObject("supported_parameters").toString()).put("resolution", JSONObject().put("type", "enum").put("values", org.json.JSONArray(listOf("1K", "2K", "4K"))))).toString())
        assertEquals("4K", CharacterImagePromptCompiler.parameters("AUTO", "SELFIE", seedream).getString("resolution"))
        assertFalse(CharacterImagePromptCompiler.parameters("AUTO", "SELFIE", seedream).has("quality"))
    }

    /** A new fingerprint comes with its row in the freeze document, so the approval and the hash never part again (ARC-04). */
    @Test
    fun theCurrentFingerprintIsRecordedInTheFreezeDocument() {
        val source = java.io.File("src/test/java/dev/flak/ai/MediaRecoveryTest.kt").readText()
        val fingerprint = Regex("FROZEN_PHOTO_FINGERPRINT = \"([0-9a-f]{64})\"").find(source)!!.groupValues[1]
        val document = java.io.File("../docs/PHOTO_FREEZE.md").readText()
        assertTrue("docs/PHOTO_FREEZE.md has no row for $fingerprint", document.lines().any { it.startsWith("|") && it.contains("`$fingerprint`") })
    }
}
