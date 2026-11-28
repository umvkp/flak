package dev.flak.ai

import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.character.visualSceneSummary
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.ShotRelation
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * 8.6.12's photos of 13.11 23:04–23:22 (backup 2026-11-13-8.6.12-issues), the user: «вода не справжня на шкірі також далеко від лійки
 * душа а вода з лампи лється», «куча рук», «все має бути логічно і правильно».
 */
class PhotoWaterArmsTest {
    private fun shower(cast: PhotoCast?) = characterPhotoInput(
        name = "Character 2", identity = VisualIdentity(), scene = VisualScene(location = "in the bathroom shower, tiled walls and a shower head visible",
            lighting = "the bathroom's ceiling light, steam in the air"),
        request = PhotoRequest("PORTRAIT", "", "", null, null, true), currentRequest = "фото під душем", referenceLabels = listOf("IDENTITY_PRIMARY"),
        freshScene = true, shotRelation = ShotRelation.UNSPECIFIED, style = "RAW_PHONE", natural = true, avoid = emptyList(), cast = cast,
    )

    /**
     * IMG-131: the brief says whether water runs onto her (`running_water`); then the water comes from its source and wet skin and hair
     * are said as water makes them. Never a word rule over the brief's English (IMG-106; the independent verify of 8.6.13 found every
     * rule too wide or too narrow on real briefs).
     */
    @Test fun waterRunningOntoHerIsTheBriefsAnswer() {
        val running = PhotoCast.from(JSONObject().put("taken_by", "SELF").put("running_water", true))!!
        assertTrue(running.runningWater)
        assertTrue(PhotoCast.from(JSONObject().put("running_water", "true"))!!.runningWater)
        assertFalse(PhotoCast.from(JSONObject().put("taken_by", "SELF").put("running_water", false))!!.runningWater)
        assertFalse("not said is no running water", PhotoCast.from(JSONObject().put("taken_by", "SELF"))!!.runningWater)
        val wet = shower(running)
        assertTrue(wet, wet.contains("comes only from its real source, a shower head or a tap") && wet.contains("wet hair heavy, darker and clinging"))
        // A shower in the place alone (after a shower, the shower behind her) is no water running onto her: 8.6.12's line, no sheen.
        for (cast in listOf(PhotoCast.from(JSONObject().put("taken_by", "SELF").put("running_water", false)), null)) {
            val dry = shower(cast)
            assertFalse(dry, dry.contains("wet skin glistening"))
            assertTrue(dry, dry.contains(CharacterImagePromptCompiler.MATERIALS))
        }
        // A style the user named gets no photographic water line (IMG-128).
        assertFalse(CharacterImagePromptCompiler.body(freckles = false, photographic = false, water = true).contains("water"))
    }

    /** IMG-132: one arm folded across her chest is laid there; both arms folded stay (23:12: a third hand held the folded arm). */
    @Test fun oneArmFoldedAcrossHerChestIsLaidThere() {
        assertEquals("one arm raised to her hair and the other arm laid across her chest",
            PoseWords.oneArmLaid("one arm raised to her hair and the other arm folded across her chest"))
        assertEquals("her left hand resting at her hair and her right forearm laid across her chest",
            PoseWords.oneArmLaid("her left hand resting at her hair and her right forearm folded across her chest"))
        assertEquals("one arm laid over her chest", PoseWords.oneArmLaid("one arm crossed over her chest"))
        assertEquals("her arm laid across her chest, the other at her hair", PoseWords.oneArmLaid("her arm folded across her chest, the other at her hair"))
        listOf("her arms folded across her chest", "arms crossed over her knees", "her left hand folded across the sheet at her chest",
            "her left arm crossed over her right arm")
            .forEach { assertEquals(it, PoseWords.oneArmLaid(it)) }
        val summary = visualSceneSummary(VisualScene(posture = "standing three-quarters to the camera, her right forearm folded across her chest"))
        assertTrue(summary, summary.contains("her right forearm laid across her chest"))
    }

    /** IMG-130: what a rewritten prompt shows is read from it alone; what it does not say is never the refused attempt's. */
    @Test fun aRewrittenPromptShowsItsOwnSceneAndFraming() {
        val refused = VisualScene(location = "on a bed", clothing = "undressed, her bare breasts in view", posture = "propped on one elbow", lighting = "the lamp")
        val prompt = "Subject: X.\nComposition: three-quarter shot from her right (this framing comes first).\nScene continuity: place: on a bed in a bedroom; outfit: the sheet drawn up across her chest; light: the nightstand lamp.\nStyle: real."
        val shown = dev.flak.ai.domain.visual.SceneShown.of(prompt, refused)
        assertEquals("the sheet drawn up across her chest", shown.clothing)
        assertEquals("on a bed in a bedroom", shown.location)
        assertEquals("not said, not kept from the refused attempt", "", shown.posture)
        assertEquals("three-quarter shot from her right", dev.flak.ai.domain.visual.SceneShown.composition(prompt))
        val prose = dev.flak.ai.domain.visual.SceneShown.of("She lies on the bed under the sheet, warm lamp light.", refused)
        assertEquals("a prompt with no scene line keeps no refused outfit", "", prose.clothing)
        assertEquals("on a bed", prose.location)
        val perField = dev.flak.ai.domain.visual.SceneShown.of("Subject: X.\nPlace: her kitchen.\nClothing: an oversized sweater.\nPose: sitting at the table.", refused)
        assertEquals("an oversized sweater", perField.clothing)
        assertEquals("sitting at the table", perField.posture)
        assertEquals("her kitchen", perField.location)
        assertEquals("", dev.flak.ai.domain.visual.SceneShown.composition("She lies on the bed."))
    }
}
