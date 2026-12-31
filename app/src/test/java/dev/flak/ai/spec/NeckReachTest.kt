package dev.flak.ai.spec

import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.photo.NeckReach
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The owner, 2026-12-17 («повернулася але бік спав вниз або бедро занадто стиснуте»): lying face-down with the camera behind her,
 * a look back over the shoulder at the lens is past a real neck's reach, and the generator twisted her body to draw it.
 */
class NeckReachTest {
    private fun spec(posture: String, composition: String, expression: String) = PhotoShotSpec(
        name = "Dasha AG",
        identity = VisualIdentity(face = "oval face", hair = "long dark hair"),
        scene = VisualScene(location = "her bathroom, in the bath", clothing = "undressed in the bath", posture = posture),
        request = PhotoRequest("PORTRAIT", "show the moment", "", null, null, true),
        currentRequest = "",
        referenceLabels = listOf("IDENTITY_FACE"),
        freshScene = true,
        natural = true,
        compact = true,
        expression = expression,
        cast = PhotoCast(others = "", takenBy = "UNSEEN", composition = composition, faceInFrame = true),
        age = 22,
    )

    private val rear = PhotoCast("", "USER", composition = "waist up from behind, face turned back over her shoulder", faceInFrame = true)
    private val kitchen = VisualScene(location = "kitchen", clothing = "blue sweater", action = "holding a cup, looking at the camera",
        posture = "standing by the counter with her head turned back", emotional = "direct eye contact")

    @Test fun rearViewCanLeaveFaceHidden() {
        val (cast, scene) = requireNotNull(NeckReach.rearPose("Ще одне фото ззаду", rear, kitchen))
        assertTrue(cast.faceInFrame == false)
        assertTrue(cast.composition == "waist up from behind")
        assertTrue(scene.action == "holding a cup")
        assertTrue(scene.emotional.isEmpty())
        assertTrue(scene.posture, scene.posture.endsWith("standing by the counter"))
        assertTrue(scene.posture.contains("head aligned"))
        assertTrue(scene.clothing == kitchen.clothing)
    }

    @Test fun explicitLookBackTurnsUpperBodyToo() {
        val (cast, scene) = requireNotNull(NeckReach.rearPose("Фото зі спини, озирнись через плече", rear, kitchen))
        assertTrue(cast.faceInFrame == true)
        assertTrue(scene.posture.contains("partial side profile"))
        assertTrue(scene.posture.contains("upper torso"))
        assertFalse(scene.action.contains("camera"))
    }

    @Test fun frontAndMirrorAndLightingDoNotForceANeckCorrection() {
        assertTrue(NeckReach.rearPose("світло ззаду", rear.copy(composition = "front, light from behind"), kitchen) == null)
        assertTrue(NeckReach.rearPose("ззаду", rear.copy(composition = "from behind, facing the mirror"), kitchen) == null)
        assertTrue(NeckReach.rearPose("спереду", rear, kitchen) == null)
        assertTrue(NeckReach.rearPose("покажи груди спереду", rear.copy(composition = "eye-level portrait from the front"), kitchen) == null)
    }

    @Test fun buttocksAsksEnforceRearHipFramingEvenWhenBriefOmittedFromBehind() {
        val frontal = PhotoCast("", "USER", composition = "eye-level portrait from the front", faceInFrame = true)
        for (ask in listOf("фото сідниць", "покажи сідниці", "фото попи", "Попу покажи", "Сідниці покажи", "Попку зай", "Попой к камере")) {
            val (cast, scene) = requireNotNull(NeckReach.rearPose(ask, frontal, kitchen))
            assertTrue("$ask should hide face by default", cast.faceInFrame == false)
            assertTrue("$ask framing: ${cast.composition}", cast.composition.contains("from behind") && cast.composition.contains("hip level") && cast.composition.contains("buttocks"))
            assertFalse("$ask strips camera gaze: ${scene.action}", scene.action.contains("camera"))
        }
        assertTrue(NeckReach.rearPose("Світло ззаду", frontal, kitchen) == null)
        assertTrue(NeckReach.rearPose("Спереду, покажи попу", frontal, kitchen) == null)
        val (capLookBack, capLookBackScene) = requireNotNull(NeckReach.rearPose("Озирнись через плече, ззаду", rear, kitchen))
        assertTrue(capLookBack.faceInFrame == true)
        assertTrue(capLookBackScene.posture.contains("partial side profile"))
        val (lookBackCast, lookBackScene) = requireNotNull(NeckReach.rearPose("покажи сідниці, озирнись", frontal, kitchen))
        assertTrue(lookBackCast.faceInFrame == true)
        assertTrue(lookBackScene.posture.contains("partial side profile"))
    }

    /** The 2026-12-17 bath photo, as its brief wrote it. */
    @Test fun aFaceDownPoseFromBehindNeverLooksBackAtTheLens() {
        val prompt = PhotoPromptAssembler.render(spec(
            posture = "lying face-down in the shallow water with her chest low, hips lifted a little, weight settled through her chest and knees",
            composition = "portrait-format close three-quarter rear view from low at the foot of the tub, her raised backside and lower back centered in the frame, " +
                "bent knees and the waterline leading down, the tiled wall beyond, her face turned back over her shoulder near the upper edge",
            expression = "a small teasing grin over her shoulder, eyes peeking back at the lens, one brow faintly lifted",
        ))
        assertFalse(prompt, Regex("(?i)over her shoulder|peeking back|back at the lens|turned back").containsMatchIn(prompt))
        assertTrue("her face rests to the side: $prompt", prompt.contains("face resting sideways"))
        assertTrue("the asked view stays: $prompt", prompt.contains("rear view from low at the foot of the tub"))
        assertTrue("the rest of her face stays: $prompt", prompt.contains("one brow faintly lifted"))
    }

    @Test fun aStandingViewFromBehindKeepsItsLookBack() {
        val prompt = PhotoPromptAssembler.render(spec(
            posture = "standing under the shower, glancing back over her shoulder",
            composition = "three-quarters view from behind in the steamy shower",
            expression = "a soft smile over her shoulder",
        ))
        assertTrue(prompt, prompt.contains("over her shoulder"))
    }

    @Test fun aFaceDownPoseFromTheFrontIsUntouched() {
        val prompt = PhotoPromptAssembler.render(spec(
            posture = "lying on her stomach on the bed, propped on her forearms, looking up",
            composition = "medium shot from the front at the height of the bed",
            expression = "a playful smile, looking back at the lens",
        ))
        assertTrue(prompt, prompt.contains("looking back at the lens"))
    }

    @Test fun aBentOverRearPoseDropsImpossibleLookBack() {
        val prompt = PhotoPromptAssembler.render(spec(
            posture = "bent over the bed edge, hips lifted",
            composition = "rear view from behind her, face turned back over her shoulder",
            expression = "eyes peeking back at the lens",
        ))
        assertFalse(prompt, Regex("(?i)over her shoulder|peeking back|back at the lens").containsMatchIn(prompt))
        assertTrue(prompt, prompt.contains("face resting sideways"))
    }

    @Test fun aStandingBentForwardRearPoseDropsImpossibleLookBack() {
        val prompt = PhotoPromptAssembler.render(spec(
            posture = "standing, bent slightly forward at the waist toward the work table, turning her head back",
            composition = "shot from behind, camera low at hip height, looking back over her shoulder toward the camera",
            expression = "a teasing half-smile as she looks back over her shoulder",
        ))
        assertFalse(prompt, Regex("(?i)over her shoulder|turning her head back").containsMatchIn(prompt))
        assertTrue(prompt, prompt.contains("head aligned naturally with her shoulders"))
    }
}
