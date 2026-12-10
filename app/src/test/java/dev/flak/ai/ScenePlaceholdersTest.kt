package dev.flak.ai

import dev.flak.ai.domain.character.ScenePlaceholders
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.visual.Adaptation
import dev.flak.ai.domain.visual.AdaptationMode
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

    /** IMG-131: the placeholder says where she is; a bathroom is no bath and no running water (the independent verify of 8.6.13). */
    @Test fun aPlaceholderNeverSaysWaterRunsOntoHer() {
        assertEquals("standing in the bathroom", ScenePlaceholders.everydayAction("in the bathroom after a shower"))
        assertEquals("standing in the bathroom", ScenePlaceholders.everydayAction("у ванній"))
        assertEquals("lying in the bath", ScenePlaceholders.everydayAction("in the bath, foam around her"))
        // Z3-07 (audit 9.5.0): a place starts a word.
        assertFalse(ScenePlaceholders.everydayAction("on the soft carpet by the window").contains("passenger seat"))
        assertFalse(ScenePlaceholders.everydayAction("на вокзалі").contains("between sets"))
        assertEquals("sitting in the passenger seat, looking at the camera", ScenePlaceholders.everydayAction("in her car at night"))
        assertEquals("resting between sets", ScenePlaceholders.everydayAction("у спортзалі"))
        assertEquals("standing in the shower", ScenePlaceholders.everydayAction("in the bathroom shower, tiled walls"))
        for (place in listOf("shower", "in the bath", "bathroom", "душ"))
            assertFalse(place, ScenePlaceholders.everydayAction(place).contains("water"))
    }

    @Test fun theReportedCaseBecomesAConcreteNaturalAction() {
        val scene = VisualScene(location = "shower", action = "unknown_activity_in_shower")
        val (resolved, action) = ScenePlaceholders.resolve(scene, "unknown_activity_in_shower", "Я щойно з душу. Скинь фото, як ти зараз")
        assertEquals("the place the conversation names stays", "shower", resolved.location)
        assertFalse(action.contains("unknown"))
        // Where she is, never what covers her (the user, 2026-11-11: «нехай контекст розуміє»): the brief says what she wears.
        // Whether water runs onto her is the brief's answer (`running_water`, IMG-131), never this placeholder's.
        assertEquals("standing in the shower", action)
        assertFalse(action, Regex("(?i)hand|towel-drying").containsMatchIn(action))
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
        assertEquals("standing at the kitchen counter", action)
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

    /**
     * SCN-05 (the user, 2026-10-22: «ЗНОВУ ПО ТРИ РУКИ НА ФОТО І ЗНОВУ ЗГАДКИ ПРО КАВУ ПОСТІЙНІ»). An action FlaK fills in for a place says
     * where and how she is, never a thing in her hands: «making coffee», «a cup of tea», «a book» took a hand nobody had given and
     * came back in her words through the photo's note.
     */
    @Test fun aFilledInActionPutsNoThingInHerHands() {
        for (place in listOf("kitchen", "кухня", "bedroom", "ліжко", "cafe", "кав'ярня", "living room", "диван", "gym", "office", "beach", "park", "car", "somewhere"))
            assertFalse("$place: ${ScenePlaceholders.everydayAction(place)}",
                Regex("(?i)coffee|tea\\b|cup|mug|book|bottle|laptop|phone|glass|drink").containsMatchIn(ScenePlaceholders.everydayAction(place)))
    }

    /** The review of 2026-11-15: a washing place is a whole word, never «душ» inside a pillow, the soul or a name. */
    @Test fun aWashingPlaceIsAWholeWord() {
        val p = dev.flak.ai.domain.character.ScenePlaceholders
        for (place in listOf("на дивані з подушкою", "душно в кімнаті", "душевно на кухні", "Іванна вдома", "in her bathrobe on the bed"))
            assertFalse(place, p.everydayAction(place).contains("shower") || p.everydayAction(place).contains("bath"))
        assertEquals("standing in the shower", p.everydayAction("в душі"))
        assertEquals("standing in the shower", p.everydayAction("under the shower"))
        assertEquals("standing in the bathroom", p.everydayAction("у ванній"))
        assertEquals("lying in the bath", p.everydayAction("in the bath"))
        assertFalse("a pillow is no private place", p.ungroundedPrivatePlace("на подушці", "привіт"))
        assertTrue(p.ungroundedPrivatePlace("в душі", "привіт"))
    }
}
