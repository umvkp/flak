package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.domain.character.IdentitySet
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoRealismProfile
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.WardrobeRelation
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoSharpnessAndFramingFixTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val savedDetector = IdentityImage.detector

    @After
    fun restore() {
        IdentityImage.detector = savedDetector
        IdentityImage.forgetFaces()
    }

    @Test
    fun chestUpSelfieStripsOutOfFrameLowerGarmentsAndLegStanceWithoutMutatingScene() {
        val originalScene = VisualScene(
            location = "Night street just off the porch of a house; behind her the closed front door with a small porch mat, a porch light above",
            clothing = "A fitted black long-sleeve top, a short dark skirt, black tights, ankle boots, and a dark jacket left unzipped over the top",
            action = "Taking one more selfie before heading in",
            posture = "Standing facing the front camera, one arm raised holding the phone slightly above eye level, the other arm relaxed at her side; head tilted a little, chin slightly down, a wide genuine smile",
            physical = "Standing on the street just off the porch, weight on one leg, the other slightly forward",
            lighting = "Warm yellow porch light from above falls on her face and shoulders, beyond it the dark street, the cool white glow of the streetlamp",
        )
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Liera",
                identity = VisualIdentity(eyes = "expressive dark hazel-green eyes", skin = "clean even natural skin without freckles"),
                scene = originalScene,
                request = PhotoRequest("SELFIE", "user asked", "Taking one more selfie before heading in", null, null, true, PhotoCapture.SELFIE),
                currentRequest = "Ще одну фоточку маленька",
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE"),
                freshScene = false,
                shotRelation = ShotRelation.ANOTHER_FRAME,
                wardrobeRelation = WardrobeRelation.KEEP,
                natural = true,
                change = "Another selfie frame from the same moment on the street",
                cast = PhotoCast(
                    others = "",
                    takenBy = "SELF",
                    composition = "Chest-up selfie, front camera close in front of her at about eye level, slightly above, three-quarter front angle; her face and shoulders fill the frame",
                    faceInFrame = true,
                    person = "a young adult woman",
                ),
                age = 22,
                aspectRatio = "3:4",
            )
        )
        assertTrue(prompt, prompt.contains("fitted black long-sleeve top"))
        assertTrue(prompt, prompt.contains("dark jacket left unzipped over the top"))
        listOf("skirt", "tights", "boots", "weight on one leg", "slightly forward").forEach { hidden ->
            assertFalse("Chest-up selfie must omit out-of-frame «$hidden»:\n$prompt", prompt.contains(hidden, ignoreCase = true))
        }
        assertTrue(prompt, prompt.contains("Only Liera is in the photo. One single continuous person, no second figure in the background and no detached limbs."))
        // Stored VisualScene stays intact for later full/rear shots
        assertTrue(originalScene.clothing.contains("skirt"))
        assertTrue(originalScene.physical.contains("weight on one leg"))

        // Conjunction "t-shirt and jeans" also drops lower-only item
        assertEquals("a plain grey t-shirt", PhotoPromptAssembler.upperFrameClothing("a plain grey t-shirt and jeans"))
    }

    @Test
    fun rearThreeQuarterPortraitPreservesLowerGarmentsAndLegStance() {
        val scene = VisualScene(
            location = "Night street just off the porch of a house",
            clothing = "A fitted black long-sleeve top, a short dark skirt pulled up slightly over her hips so her buttocks in black tights are in clear view, ankle boots",
            action = "Standing turned away from the camera and glancing back over her shoulder",
            posture = "Standing with her back to the camera, hips pushed slightly back",
            physical = "Standing on the street just off the porch, weight on her forward leg, the other slightly bent",
        )
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Liera",
                identity = VisualIdentity(),
                scene = scene,
                request = PhotoRequest("PORTRAIT", "user asked", "Standing turned away", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
                currentRequest = "покажи попку",
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
                shotRelation = ShotRelation.ANOTHER_FRAME,
                natural = true,
                cast = PhotoCast(
                    others = "",
                    takenBy = "UNSEEN",
                    composition = "Three-quarter shot from behind and slightly to her side, camera at hip level about a step away, framing her from the shoulders down with her buttocks centered",
                    faceInFrame = true,
                    person = "a young adult woman",
                ),
                age = 22,
                aspectRatio = "3:4",
            )
        )
        assertTrue(prompt, prompt.contains("short dark skirt"))
        assertTrue(prompt, prompt.contains("black tights"))
        assertTrue(prompt, prompt.contains("ankle boots"))
        assertTrue(prompt, prompt.contains("weight on her forward leg"))
    }

    @Test
    fun threeQuarterFrontAngleDoesNotTriggerWiderSelfieMode() {
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Liera",
                identity = VisualIdentity(eyes = "green"),
                scene = VisualScene(location = "porch at night", clothing = "a black sweater and dark skirt"),
                request = PhotoRequest("SELFIE", "user asked", "", null, null, true, PhotoCapture.SELFIE),
                currentRequest = "Ще фото",
                cast = PhotoCast(
                    others = "",
                    takenBy = "SELF",
                    composition = "Chest-up selfie, three-quarter front angle, face and shoulders filling the frame",
                    faceInFrame = true,
                    person = "a young adult woman",
                ),
                natural = true,
            )
        )
        assertTrue("three-quarter front angle must keep chest-up selfie framing:\n$prompt",
            prompt.contains("Capture: SELFIE — natural front-camera selfie at eye level, chest-up portrait"))
        assertFalse("Must not fall back to widerSelfie generic body framing:\n$prompt",
            prompt.contains("framing matching the requested composition"))
        assertFalse("Chest-up selfie must drop out-of-frame dark skirt:\n$prompt",
            prompt.contains("dark skirt"))
    }

    @Test
    fun identitySetPrefersHigherFaceResolutionUnlessExplicitPrimaryIsSet() {
        val smallFace = CharacterReference(
            id = "small_7009", characterId = "l", path = "/tmp/7009.jpg", mime = "image/jpeg",
            role = "OTHER", tags = ReferenceTag.json(listOf(ReferenceTag.FACE)), sortOrder = 0,
        )
        val sharpFace = CharacterReference(
            id = "sharp_7232", characterId = "l", path = "/tmp/7232.png", mime = "image/png",
            role = "OTHER", tags = ReferenceTag.json(listOf(ReferenceTag.FACE)), sortOrder = 1,
        )
        val scores = mapOf("small_7009" to 120, "sharp_7232" to 420)
        val autoPicked = IdentitySet.of(listOf(smallFace, sharpFace), faceScore = { scores[it.id] ?: 0 })
        assertEquals("sharp_7232", autoPicked.primaryFace?.id)
        assertEquals(listOf("sharp_7232", "small_7009"), autoPicked.faces.map { it.id })

        val explicitPrimary = IdentitySet.of(
            listOf(smallFace.copy(role = "PRIMARY"), sharpFace),
            faceScore = { scores[it.id] ?: 0 },
        )
        assertEquals("small_7009", explicitPrimary.primaryFace?.id)

        // Verify IdentityImage.faceScore scales detected eyesDistance back to native image pixels
        val f = File(context.cacheDir, "face_score_test.png")
        Bitmap.createBitmap(1600, 1600, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(Color.GRAY)
            compress(Bitmap.CompressFormat.PNG, 100, f.outputStream())
            recycle()
        }
        IdentityImage.detector = { b -> IdentityImage.Face(b.width / 2f, b.height / 2f, 200f) }
        val score = IdentityImage.faceScore(f.absolutePath)
        assertTrue("Expected native pixel score >= 200, was $score", score >= 200)
        f.delete()
    }

    @Test
    fun naturalStyleUsesGentleDepthFalloffAndSceneContinuityAvoids140CharTruncation() {
        val style = PhotoRealismProfile.NATURAL_STYLE
        assertTrue(style, style.contains("clean natural focus on her eyes and face"))
        assertTrue(style, style.contains("gentle natural depth falloff"))
        assertFalse(style, style.contains("to the room behind her"))
        assertFalse(style, style.contains("everyday snapshot"))
        assertFalse(style, style.contains("skin", ignoreCase = true))
        assertFalse(style, style.contains("pores", ignoreCase = true))

        val longPlace = "Night street just off the porch of a house, behind her the closed front door with a small porch mat, a warm porch light overhead and the paved sidewalk outside"
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Liera",
                identity = VisualIdentity(),
                scene = VisualScene(location = longPlace, clothing = "black long-sleeve sweater"),
                request = PhotoRequest("PORTRAIT", "user asked", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
                currentRequest = "Зроби фото",
                freshScene = false,
                natural = true,
                cast = PhotoCast(others = "", takenBy = "UNSEEN", composition = "medium portrait", faceInFrame = true, person = "a young adult woman"),
            )
        )
        assertTrue("170+ char place should not truncate at 140:\n$prompt", prompt.contains("paved sidewalk outside"))
    }
}
