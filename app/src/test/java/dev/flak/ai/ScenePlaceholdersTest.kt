package dev.flak.ai

import dev.flak.ai.domain.character.ScenePlaceholders
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.visual.Adaptation
import dev.flak.ai.domain.visual.AdaptationMode
import dev.flak.ai.domain.visual.ModerationCorrection
import dev.flak.ai.domain.visual.VisualContext
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Device case a46793a8bb0734f1-WAW: "place: shower", "action: unknown_activity_in_shower" went to
 * Seedream as is and was blocked. No undefined planner value may reach a generator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScenePlaceholdersTest {
    @Test fun undefinedPlannerValuesAreRecognisedAndRealOnesAreNot() {
        for (v in listOf("unknown_activity_in_shower", "unknown", "UNKNOWN_POSE", "unspecified_outfit", "generic_activity", "placeholder_location", "n/a", "N/A", "none", "?", "undefined", "tbd"))
            assertTrue(v, ScenePlaceholders.isUndefined(v))
        for (v in listOf("reading_book", "drinking coffee by the window", "shower", "unknown artist's painting on the wall", "kitchen", "у душі", ""))
            assertFalse(v, ScenePlaceholders.isUndefined(v))
        assertEquals("reading book", ScenePlaceholders.humanize("reading_book"))
        assertEquals("drinking coffee", ScenePlaceholders.humanize("drinking coffee"))
    }

    @Test fun theReportedCaseBecomesAConcreteNaturalAction() {
        val scene = VisualScene(location = "shower", action = "unknown_activity_in_shower")
        val (resolved, action) = ScenePlaceholders.resolve(scene, "unknown_activity_in_shower", "Я щойно з душу. Скинь фото, як ти зараз")
        assertEquals("the place the conversation names stays", "shower", resolved.location)
        assertFalse(action.contains("unknown"))
        assertTrue(action, action.contains("bathrobe") && action.contains("hair"))
        assertEquals(action, resolved.action)
    }

    @Test fun theCharactersOwnWordsBeatTheDefault() {
        val (_, action) = ScenePlaceholders.resolve(VisualScene(location = "душ"), "unknown_activity_in_shower",
            "скинь фото", listOf("Привіт! Щойно вийшла з душу, сушу волосся рушником і п'ю чай."))
        assertEquals("Щойно вийшла з душу, сушу волосся рушником і п'ю чай.", action)
    }

    @Test fun aComplimentDoesNotPutTheCharacterInAShower() {
        val (resolved, action) = ScenePlaceholders.resolve(VisualScene(location = "shower", action = "unknown_activity_in_shower"),
            "unknown_activity_in_shower", "Ти сьогодні така гаряча 🔥 скинь фото", listOf("Я на кухні, варю каву."))
        assertEquals("nobody talked about a shower", "", resolved.location)
        assertFalse(action, Regex("(?i)shower|душ|bath|ванн|towel").containsMatchIn(action))
        assertFalse(action.contains("unknown"))
    }

    @Test fun analogousUndefinedFieldsAreResolvedOrDropped() {
        val (resolved, action) = ScenePlaceholders.resolve(
            VisualScene(location = "kitchen", clothing = "unknown_outfit", posture = "unspecified_pose", heldObjects = "unknown_object", lighting = "n/a"),
            "generic_activity", "покажи себе")
        assertEquals("making coffee at the counter", action)
        assertEquals("", resolved.clothing)
        assertEquals("", resolved.posture)
        assertEquals("", resolved.heldObjects)
        assertEquals("", resolved.lighting)
        assertEquals("kitchen", resolved.location)
    }

    @Test fun concreteScenesAreNeverRewritten() {
        val scene = VisualScene(location = "кафе біля вікна", action = "п'є капучино", clothing = "синій кардиган")
        val (resolved, action) = ScenePlaceholders.resolve(scene, "п'є капучино", "покажи, де ти")
        assertEquals(scene, resolved)
        assertEquals("п'є капучино", action)
        // A continuing shot that states no action keeps none: nothing is invented.
        val (_, none) = ScenePlaceholders.resolve(VisualScene(location = "kitchen"), "", "ще одне")
        assertEquals("", none)
    }

    @Test fun storedScenesAndBriefsNeverCarryUndefinedTokens() {
        val stored = VisualScene.from(JSONObject().put("location", "shower").put("action", "unknown_activity_in_shower").put("clothing", "unspecified"))
        assertEquals("shower", stored.location)
        assertEquals("", stored.action)
        assertEquals("", stored.clothing)
        val ctx = VisualContext.from(JSONObject().put("action", "unknown_activity").put("environment", "city_park").put("text", "SALE_2026"))
        assertEquals("", ctx.action)
        assertEquals("city park", ctx.environment)
        assertEquals("text in the image stays literal", "SALE_2026", ctx.text)
    }

    @Test fun theCorrectionKeepsTheRequestAndRemovesOnlyAmbiguousWords() {
        val first = Adaptation("x", "Subject: Yulia. Place: shower. Action: so hot, sexy look while towel-drying the hair. Holding: a mug of hot chocolate. Clothing: white bathrobe.", AdaptationMode.SAFE)
        val corrected = ModerationCorrection.afterRejection(first).adapted
        for (kept in listOf("Subject: Yulia", "Place: shower", "towel-drying the hair", "hot chocolate", "white bathrobe")) assertTrue(kept, corrected.contains(kept))
        assertFalse(corrected.contains("sexy"))
        assertFalse(corrected.contains("so hot"))
        assertTrue(corrected.contains("non-explicit everyday photo"))
        assertTrue(corrected.contains("Keep any outfit named above"))
    }

    @Test fun onlyTheUsersOwnSensualIntentMakesABlockFinal() {
        for (t in listOf("скинь сексуальне фото", "покажи себе в білизні", "a sexy photo please", "send a nude"))
            assertTrue(t, ModerationCorrection.userAskedForSensual(t))
        for (t in listOf("ти сьогодні така гаряча, скинь фото", "покажи, що ти робиш", "скинь фото після душу", "hot chocolate selfie"))
            assertFalse(t, ModerationCorrection.userAskedForSensual(t))
    }
}
