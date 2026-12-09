package dev.flak.ai

import dev.flak.ai.domain.context.CharacterWorld
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CTX-20 (Pixel 10, 8.4.7, backup 2026-11-10 14:36): the user's «з роздягальні» of 12:35 stayed the character's place after her
 * photos at home (12:44, 14:21, 14:24), because her «куртка ще на мені … я в душ» of 14:25 set only clothes and action and moved the
 * world's one time; the 14:26 photo was «in the changing room before her shower». The place keeps its own time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CharacterWorldPlaceTimeTest {
    private fun scene(location: String = "", clothing: String = "", activity: String = "") =
        JSONObject().put("location", location).put("clothing", clothing).put("activity", activity)

    private val placed = CharacterWorld().applyUserDelta(
        JSONObject().put("subject", "CHARACTER").put("location", "роздягальня").put("source_quote", "з роздягальні").put("owner", "OTHER"),
        "Скинь фото з роздягальні", "u1", now = 1_000)

    @Test fun aPlaceSetBeforeHerPhotoIsNotNowWhenALaterLineSetOnlyHerClothes() {
        val later = placed.applyScene(scene(clothing = "куртка ще на ній", activity = "збирається в душ"), "a9", "CHARACTER", 9_000)
        assertEquals("the line itself keeps the place it did not name", "роздягальня", later.characterLocation)
        assertEquals(1_000, later.characterLocationAt)
        val now = CharacterWorld.parse(later.toJson()).now(photoAt = 5_000, lastMessageAt = 9_000, now = 9_500)
        assertEquals("the photo's own scene says where she is", "", now.characterLocation)
        assertEquals("куртка ще на ній", now.characterClothing)
        assertEquals("збирається в душ", now.characterActivity)
        assertFalse(now.describe("Персонаж 3").contains("роздягальня"))
    }

    @Test fun aSharedPlaceSetBeforeHerPhotoGoesWithHers() {
        val both = CharacterWorld().applyUserDelta(JSONObject().put("subject", "BOTH").put("location", "кафе").put("source_quote", "ми в кафе"), "ми в кафе", "u1", now = 1_000)
            .applyScene(scene(clothing = "куртка"), "a9", "CHARACTER", 9_000)
        val now = both.now(photoAt = 5_000, lastMessageAt = 9_000, now = 9_500)
        assertEquals("", now.characterLocation)
        assertEquals("", now.sharedLocation)
        assertEquals("where the user is stays", "кафе", now.userLocation)
    }

    /** Iteration 2 (independent verify of 8.4.9): a whole world older than her photo takes the place both were in with it. */
    @Test fun aWholeWorldOlderThanHerPhotoTakesTheSharedPlaceToo() {
        val both = CharacterWorld().applyUserDelta(JSONObject().put("subject", "BOTH").put("location", "кафе").put("source_quote", "ми в кафе"), "ми в кафе", "u1", now = 1_000)
        val now = both.since(5_000)
        assertEquals("", now.characterLocation)
        assertEquals("", now.sharedLocation)
        assertEquals("where the user is stays", "кафе", now.userLocation)
    }

    @Test fun aPlaceSetAfterHerPhotoStays() {
        val home = placed.applyScene(scene(location = "вдома, передпокій", clothing = "куртка"), "a9", "CHARACTER", 9_000)
        assertEquals(9_000, home.characterLocationAt)
        val now = CharacterWorld.parse(home.toJson()).now(photoAt = 5_000, lastMessageAt = 9_000, now = 9_500)
        assertEquals("вдома, передпокій", now.characterLocation)
        assertEquals("куртка", now.characterClothing)
    }

    @Test fun aWorldStoredWithoutThePlaceTimeReadsAsBefore() {
        val legacy = CharacterWorld.parse(JSONObject().put("characterLocation", "роздягальня").put("characterClothing", "куртка").put("updated", 9_000).toString())
        assertEquals(0, legacy.characterLocationAt)
        assertEquals(0, legacy.characterClothingAt)
        assertEquals("роздягальня", legacy.now(photoAt = 5_000, lastMessageAt = 9_000, now = 9_500).characterLocation)
        assertEquals("a world older than the photo is cleared as before", "", legacy.now(photoAt = 9_500, lastMessageAt = 9_600, now = 9_700).characterLocation)
    }

    @Test fun prePhotoClothingIsClearedWhenPhotoIsNewerAndNeverBumpedByNonClothingUpdates() {
        val dressed = CharacterWorld()
            .applyScene(scene(location = "кімната", clothing = "твоїй футболці", activity = "сидить"), "m1", "CHARACTER", 1_000)
        assertEquals(1_000L, dressed.characterClothingAt)

        // A post-photo activity or user-location update without clothing must not bump characterClothingAt.
        val postPhotoActivity = dressed.applyScene(scene(activity = "посміхається"), "m2", "CHARACTER", 8_000)
        assertEquals(1_000L, postPhotoActivity.characterClothingAt)
        val afterUserMove = postPhotoActivity.applyUserDelta(
            JSONObject().put("subject", "USER").put("location", "офіс").put("source_quote", "я в офісі"),
            "я в офісі", "u2", now = 8_500,
        )
        assertEquals(1_000L, afterUserMove.characterClothingAt)

        // Photo delivered at 5_000 > characterClothingAt (1_000): pre-photo clothing is cleared.
        val parsed = CharacterWorld.parse(afterUserMove.toJson())
        assertEquals(1_000L, parsed.characterClothingAt)
        val sincePhoto = parsed.since(photoAt = 5_000)
        assertEquals("", sincePhoto.characterClothing)
        assertEquals(0L, sincePhoto.characterClothingAt)

        // Clothing explicitly set after the photo survives since(photoAt).
        val postPhotoDressed = parsed.applyScene(scene(clothing = "чорна сукня"), "m3", "CHARACTER", 9_000)
        assertEquals(9_000L, postPhotoDressed.characterClothingAt)
        assertEquals("чорна сукня", postPhotoDressed.since(photoAt = 5_000).characterClothing)
    }

    @Test fun userArrivingBesideCharacterPromotesCoPresenceAndSurvivesLaterUpdates() {
        val separate = CharacterWorld()
            .applyUserDelta(JSONObject().put("subject", "CHARACTER").put("location", "вдома").put("owner", "CHARACTER").put("source_quote", "ти вдома"), "Ти вдома", "u0", now = 1_000, characterName = "Марина")
            .applyUserDelta(JSONObject().put("subject", "USER").put("location", "в дорозі").put("source_quote", "я в дорозі"), "я в дорозі", "u1", now = 2_000, characterName = "Марина")
        // Even if the decision model emits subject=USER with a proximity phrase ("біля Марини"), co-presence is established.
        val beside = separate.applyUserDelta(
            JSONObject().put("subject", "USER").put("location", "біля Марини").put("source_quote", "я знаходжусь біля марини"),
            "я знаходжусь біля марини", "u2", now = 3_000, characterName = "Марина",
        )
        assertEquals("вдома", beside.sharedLocation)
        assertEquals("вдома", beside.userLocation)
        assertEquals("вдома", beside.characterLocation)
        assertTrue(beside.present.contains("user"))
        val described = beside.describe("Марина")
        assertTrue(described, described.contains("together in person right now"))

        // If Extraction applies scene with present = "the user", userLocation/sharedLocation also update over stale remote location.
        val extracted = separate.applyScene(
            JSONObject().put("location", "на кухні").put("clothing", "халат").put("present", "the user"),
            "a1", "CHARACTER", 3_500,
        )
        assertEquals("на кухні", extracted.sharedLocation)
        assertEquals("на кухні", extracted.userLocation)
        // After a photo, characterLocation clears for photo scene rules, while userLocation keeps the synced home location.
        assertEquals("на кухні", extracted.since(4_000).userLocation)

        // When the user later physically leaves, sharedLocation and user presence clear cleanly.
        val left = beside.applyUserDelta(
            JSONObject().put("subject", "USER").put("location", "на роботі").put("source_quote", "я поїхав на роботу"),
            "я поїхав на роботу", "u3", now = 5_000, characterName = "Марина",
        )
        assertEquals("", left.sharedLocation)
        assertFalse(left.present.contains("user"))
        assertFalse(left.describe("Марина").contains("together in person right now"))
    }

    /** KON-02 (audit 9.5.0): «Все, я пішов на роботу, цілую» — they are no longer together, and she stays where she is. */
    @Test fun theUserLeavingEndsTheirTogetherness() {
        val together = CharacterWorld().applyScene(scene(location = "кухня").put("present", "the user"), "a1", "CHARACTER", 1_000)
        assertTrue(together.describe("Оля").contains("together"))
        val left = together.applyScene(JSONObject().put("user_left", true), "u2", "user", 2_000)
        assertEquals("кухня", left.characterLocation)
        assertEquals("", left.sharedLocation)
        assertFalse("no «together in person» once he left: ${left.describe("Оля")}", left.describe("Оля").contains("together"))
        // An empty «present» still means «not said».
        val unsaid = together.applyScene(scene(activity = "миє посуд"), "a3", "CHARACTER", 3_000)
        assertTrue(unsaid.describe("Оля").contains("together"))
    }

    /** KON-03 (audit 9.5.0): someone else's move, or a question, is not where she went. Phrases of uk, ru and en, both ways. */
    @Test fun onlyHerOwnMoveMovesHer() {
        val salon = CharacterWorld().applyScene(scene(location = "салон"), "a0", "CHARACTER", 1_000)
        fun her(text: String) = salon.applyTransitionFromText(text, "m", "CHARACTER", 2_000).characterLocation
        fun his(text: String) = salon.applyTransitionFromText(text, "m", "USER", 2_000).characterLocation
        for (stays in listOf("Ти вже вдома?", "Ти вже прийшов на роботу?", "Мама пішла в магазин, я сама.", "Ты уже дома?", "Мама ушла в магазин."))
            assertEquals("her line «$stays» does not move her", "салон", her(stays))
        for (stays in listOf("Поїхав на роботу, ти ще спиш?", "Пішов на роботу. Люблю тебе", "Ушёл на работу. Люблю тебя"))
            assertEquals("his line «$stays» does not move her", "салон", his(stays))
        assertEquals("вдома", her("Я вже прийшла додому, скидаю куртку"))
        assertEquals("вдома", her("Тільки що додому повернулась"))
        assertEquals("в душ", her("Пішла в душ"))
        assertEquals("в душ", his("Ти ж пішла в душ"))
    }
}
