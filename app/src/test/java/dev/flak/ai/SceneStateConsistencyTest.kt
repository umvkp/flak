package dev.flak.ai

import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.visual.reconcilePulledDownGarments
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Verifies scene state continuity across multi-turn updates:
 * - carrying location/outfit/props across same-scene turns and clearing freed hands;
 * - pulling down or removing garments without leftover contradictory clothing items;
 * - contextual aspect ratio continuity (portrait default vs wide/reclining landscape and square).
 */
class SceneStateConsistencyTest {
    @Test
    fun visualSceneCarriesContinuityAndClearsHandsWhenBriefSaysFree() {
        val base = VisualScene(
            location = "nail salon desk",
            clothing = "white top and black work apron",
            action = "sitting in the black chair",
            posture = "relaxed seated posture",
            heldObjects = "nail polish bottle",
            nearbyObjects = "desk lamp, UV lamp",
        )

        val sameMomentDelta = VisualScene.from(
            JSONObject()
                .put("posture", "leaning forward slightly with legs stretched out")
                .put("held_objects", "none — her hands are free")
        )
        val afterMove = base.apply(sameMomentDelta)
        assertEquals("nail salon desk", afterMove.location)
        assertEquals("white top and black work apron", afterMove.clothing)
        assertEquals("desk lamp, UV lamp", afterMove.nearbyObjects)
        assertEquals("", afterMove.held)

        val newPlaceDelta = VisualScene.from(
            JSONObject()
                .put("location", "bedroom with rumpled white sheets")
                .put("clothing", "loose grey T-shirt")
        )
        val inBedroom = afterMove.apply(newPlaceDelta)
        assertEquals("bedroom with rumpled white sheets", inBedroom.location)
        assertEquals("loose grey T-shirt", inBedroom.clothing)
    }

    @Test
    fun pulledDownOrRemovedGarmentsAreReconciledCleanly() {
        val scene = VisualScene(
            location = "bedroom",
            clothing = "white top, black shorts, lace panties",
            action = "sitting on edge of the bed",
            posture = "shorts pulled down around her knees",
        )
        val reconciled = reconcilePulledDownGarments(
            scene = scene,
            composition = "three-quarter view from the front",
            change = "black shorts pulled down to knees",
        )
        assertFalse("pulled-down shorts removed from active worn outfit: ${reconciled.clothing}",
            reconciled.clothing.contains("shorts"))
        assertTrue("unaffected top stays: ${reconciled.clothing}", reconciled.clothing.contains("white top"))
        assertTrue("unaffected panties stay: ${reconciled.clothing}", reconciled.clothing.contains("lace panties"))
    }

    /** PHO-08 (audit 9.5.0): taking off one garment leaves the others she still wears. */
    @Test
    fun takingOffAJacketKeepsHerJeans() {
        val jeans = reconcilePulledDownGarments(VisualScene(clothing = "a grey sweater and blue jeans"), "", "jacket removed, now just the sweater and jeans")
        assertEquals("a grey sweater and blue jeans", jeans.clothing)
        val dress = reconcilePulledDownGarments(VisualScene(clothing = "a black slip dress", action = "in her dress, the curtain pulled aside"), "", "")
        assertEquals("a black slip dress", dress.clothing)
        val both = reconcilePulledDownGarments(VisualScene(clothing = "a white top, blue jeans", posture = "her jeans pulled down to her knees"), "", "")
        assertFalse(both.clothing, both.clothing.contains("jeans"))
    }

    @Test
    fun aspectRatioContinuityKeepsPortraitDefaultAndAdaptsToLandscapeScenes() {
        assertEquals("3:4", CharacterImagePromptCompiler.resolveAspectRatio("SELFIE", userText = "Скинь селфі"))
        assertEquals("3:4", CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Покажи фото в кріслі"))
        // IMG-162 (the user, 2026-11-24): lying down is landscape only with her whole length in the frame.
        assertEquals("3:4", CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Лежиш на животі на ліжку з котиком"))
        assertEquals("4:3", CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Лежиш на животі на ліжку, фото на весь зріст"))
        assertEquals("4:3", CharacterImagePromptCompiler.resolveAspectRatio("ENVIRONMENT", userText = "Вид з вікна на вечірнє місто"))
        assertEquals("1:1", CharacterImagePromptCompiler.resolveAspectRatio("PORTRAIT", userText = "Зроби квадратне фото 1:1"))
    }
}
