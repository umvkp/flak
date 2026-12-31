package dev.flak.ai

import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.RepeatedWords
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.reconcilePrivateClothingAndPublicPlace
import dev.flak.ai.domain.character.seenFromBehind
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.context.resolveDeliveredOutfit
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.visual.AlternativeText
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.OutfitContinuity
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.domain.visual.asksForANewPhotoNotARetry
import dev.flak.ai.domain.visual.isNaturalRepeatWithoutEdit
import dev.flak.ai.domain.visual.isRearBodyAskWithoutUndress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for FlaK 9.5.0 P0+P1 photo/world/alternative fixes and context refactoring
 * derived from FLAK_940_AUDIT.md.
 */
class CharacterAudit950Test {

    @Test fun bareMoreAfterPhotoRoutesToImageAndPhotoPromiseAcceptsOk() {
        assertTrue(isNaturalRepeatWithoutEdit("А ще)"))
        assertFalse("bare Ще routes through semantic decision", isNaturalRepeatWithoutEdit("Ще"))
        assertTrue(isNaturalRepeatWithoutEdit("ще раз"))
        assertTrue(isNaturalRepeatWithoutEdit("давай ще"))
        assertTrue(isNaturalRepeatWithoutEdit("давай ещё"))
        assertFalse(isNaturalRepeatWithoutEdit("ще раз на каву"))

        assertTrue(CharacterIntentDecisionPolicy.offersMedia("Зараз зроблю щось гарненьке 😏"))
        assertTrue(CharacterIntentDecisionPolicy.speaksOfMedia("Зараз зроблю щось гарненьке"))
        assertFalse(CharacterIntentDecisionPolicy.offersMedia("Зробимо чай?"))
        assertFalse(CharacterIntentDecisionPolicy.offersMedia("Зараз зроблю каву з молоком"))

        assertTrue(asksForANewPhotoNotARetry("Попу покажи"))
        assertTrue(asksForANewPhotoNotARetry("Ззаду в джинсах"))
        assertFalse(asksForANewPhotoNotARetry("Повтори"))
    }

    @Test fun worldRecognizesReverseHomeArrivalAndDetectsEvasivePhotoExcuse() {
        val walk = CharacterWorld(characterLocation = "на прогулянку", updated = 1_000L)
        val backHome = walk.applyTransitionFromText("Тільки що додому повернулась", "m1", "CHARACTER", 2_000L)
        assertEquals("вдома", backHome.characterLocation)

        assertTrue(CharacterWorld.isEvasivePhotoExcuse("Зараз не вдома — пішла на прогулянку… коли повернусь, зроблю"))
        assertTrue(CharacterWorld.isEvasivePhotoExcuse("Не проти, якщо трохи переодягнусь у щось зручніше перед тим, як робити фото?"))
        assertFalse(CharacterWorld.isEvasivePhotoExcuse("Тільки що додому повернулась"))
        assertFalse(CharacterWorld.isEvasivePhotoExcuse("Я вже прийшла додому, скидаю куртку"))
    }

    @Test fun movedFromDetectsRealMovesPastGenericWordsAndGuardsPrivatePublicClothing() {
        val park = VisualScene(location = "park path, visible bench and trees in background")
        val bedroom = VisualScene(location = "bedroom at home, visible wooden table and warm lamp in background")
        assertTrue(bedroom.movedFrom(park))

        val cafe = VisualScene(location = "a small cafe with wooden table")
        val shower = VisualScene(location = "home shower with tiled wall")
        assertTrue(shower.movedFrom(cafe))

        assertFalse(VisualScene(location = "on the grey sofa").movedFrom(VisualScene(location = "on the cozy couch")))
        assertFalse(VisualScene(location = "a small café").movedFrom(VisualScene(location = "at the cafe")))

        val inheritedParkLingerie = VisualScene(
            location = "On a night street, a park path",
            clothing = "white lace bra and matching briefs",
        )
        val dressedPublic = reconcilePrivateClothingAndPublicPlace(inheritedParkLingerie, "Зроби фото")
        assertFalse(dressedPublic.clothing, dressedPublic.clothing.contains("bra") || dressedPublic.clothing.contains("briefs"))
        assertTrue(dressedPublic.clothing, dressedPublic.clothing.contains("outerwear"))

        val unlocatedLingerieOnStreetWorld = reconcilePrivateClothingAndPublicPlace(
            VisualScene(location = "street walk", clothing = "white lace lingerie", nearbyObjects = "park bench", lighting = "streetlight"),
            "Зроби фото в білій кружевній білизні",
        )
        assertEquals("her bedroom at home", unlocatedLingerieOnStreetWorld.location)
        assertEquals("", unlocatedLingerieOnStreetWorld.nearbyObjects)

        val explicitBoth = reconcilePrivateClothingAndPublicPlace(inheritedParkLingerie, "Зроби фото на вулиці в білій білизні")
        assertEquals("On a night street, a park path", explicitBoth.location)
        assertEquals("white lace bra and matching briefs", explicitBoth.clothing)

        // PHO-02 (audit 9.5.0): her bedroom with the city outside the window is her bedroom; her lingerie and the room stay.
        val bedroomCity = VisualScene(location = "bedroom, city lights outside the window", clothing = "black lace lingerie", lighting = "warm lamp light")
        assertEquals(bedroomCity, reconcilePrivateClothingAndPublicPlace(bedroomCity, "Ще одне фото"))
        assertEquals(bedroomCity, reconcilePrivateClothingAndPublicPlace(bedroomCity, "Скинь фото в білизні"))
        val cityFlat = VisualScene(location = "a city apartment living room", clothing = "white lingerie")
        assertEquals(cityFlat, reconcilePrivateClothingAndPublicPlace(cityFlat, "Ще фото"))
        val cafeNearHome = VisualScene(location = "a cafe near her home", clothing = "white lingerie")
        assertTrue("a cafe near her home is still a cafe", reconcilePrivateClothingAndPublicPlace(cafeNearHome, "Ще фото").clothing.contains("outerwear"))
    }

    @Test fun rearViewAndLingerieAlternativeValidationHoldAcrossAllFormats() {
        assertTrue(seenFromBehind("three-quarters rear view by the window"))
        assertTrue(seenFromBehind("3/4 rear angle"))
        assertTrue(seenFromBehind("her back fully turned to the camera"))

        assertTrue(isRearBodyAskWithoutUndress("Де перчинка, покажи попу"))
        assertFalse(isRearBodyAskWithoutUndress("Покажи попу в білизні"))
        assertFalse(isRearBodyAskWithoutUndress("Покажи попу гола"))

        val lingerieBasis = VisualEngine.AlternativeBasis(
            request = "Покажи попу",
            rejectedPrompt = "Candid iPhone photo of Dasha, wearing white lace bra and matching briefs; in her bedroom.",
            reason = "content moderation",
            inPlace = true,
        )
        assertFalse(
            "Retained lingerie/briefs must fail clean check",
            AlternativeText.isCleanForInPlace("Candid iPhone photo of Dasha, wearing white lace bra and matching briefs in soft shadow.", lingerieBasis),
        )
        assertTrue(
            "Clean dressed version must pass clean check",
            AlternativeText.isCleanForInPlace("Candid iPhone photo of Dasha, wearing fitted blue jeans and a white knit top; in her bedroom.", lingerieBasis),
        )
    }

    @Test fun photoPromptAssemblerPreservesRealismQualitySanitizesMetaAndHandlesRearView() {
        val spec = PhotoShotSpec(
            name = "Dasha",
            identity = VisualIdentity(),
            scene = VisualScene(
                location = "a small sunlit kitchen with a wooden table",
                clothing = "a fitted ribbed top and dark jeans, in the process of being changed into",
                posture = "leaning her hip softly against the kitchen counter, one hand tucking loose hair behind her ear, looking back over her shoulder at the camera",
                action = "pouring morning tea in the kitchen",
                lighting = "bright morning daylight from the side window",
                nearbyObjects = "ceramic mug, kettle, a plate of toast on the counter",
            ),
            request = PhotoRequest("PORTRAIT", "show the moment", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Покажи попу",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            natural = true,
            compact = true,
            cast = PhotoCast(others = "", takenBy = "USER", composition = "three-quarter shot from behind at hip level", faceInFrame = true, person = "a 23-year-old woman"),
            expression = "warm teasing half-smile over her shoulder for him",
            change = "user requests a general photo",
            age = 23,
        )
        val prompt = PhotoPromptAssembler.render(spec)
        // Quality anchors preserved verbatim
        assertTrue(prompt, prompt.startsWith(PhotoPromptAssembler.REFERENCE_BINDING))
        assertTrue(prompt, prompt.contains("Candid iPhone rear-view photo"))
        assertTrue(prompt, prompt.contains("natural unretouched freckle-free skin"))
        assertTrue(prompt, prompt.contains("fine natural pores"))
        assertTrue(prompt, prompt.contains("slight natural tone variation"))
        assertTrue(prompt, prompt.contains("subtle peach fuzz"))
        assertTrue(prompt, prompt.contains("individual eyebrow and hair strands"))
        assertTrue(prompt, prompt.contains("skin tone across face, neck, and body"))
        assertTrue(prompt, prompt.contains("natural human anatomy and proportions"))
        assertTrue(prompt, prompt.contains("lived-in fabric with natural folds at bends"))
        assertTrue(prompt, prompt.contains("only the scene's own existing light"))
        assertTrue(prompt, prompt.contains("26mm smartphone wide lens, everyday background in focus"))
        assertTrue(prompt, prompt.contains("phone sensor noise") && prompt.contains("subtle iPhone JPEG grain"))
        // Noise removed and rear framing preserved
        assertFalse(prompt, prompt.contains("in the process of being changed into"))
        assertFalse(prompt, prompt.contains("Asked for: user requests"))
        assertTrue(prompt, prompt.contains("seen from behind"))
        assertTrue(prompt, prompt.contains("Expression: warm teasing half-smile over her shoulder for him"))

        // Hanging words & comma cutting
        val cut = PhotoPromptAssembler.cap("a sunny park path with green trees, a wooden bench near a quiet pond", 8)
        assertFalse("Cut should not end on a hanging preposition/article: $cut", cut.endsWith(" a") || cut.endsWith(" under") || cut.endsWith(" few"))
        assertEquals("Outfit continuity moment window is 30 min", 30 * 60_000L, OutfitContinuity.MOMENT_WINDOW_MS)
    }

    /** PHO-09 (audit 9.5.0): «Попробуй» is a retry, «Попозуй мені» and «задоволена» no view from behind; «покажи попку» still is. */
    @Test fun wordsThatBeginLikeARearAskAreNotOne() {
        assertTrue(dev.flak.ai.domain.visual.asksAgain("Попробуй"))
        assertFalse(dev.flak.ai.domain.visual.asksForANewPhotoNotARetry("Попробуй ще"))
        listOf("Попозуй мені", "Я задоволена", "Попробуй інакше", "Попкорн будеш?").forEach { assertFalse(it, isRearBodyAskWithoutUndress(it)) }
        listOf("Покажи попку", "Скинь фото ззаду", "А попу покажеш?", "фото задом до камери").forEach { assertTrue(it, isRearBodyAskWithoutUndress(it)) }
    }

    /** PHO-04 (audit 9.5.0): taking out people nobody asked for keeps her place, her action and her clothes. */
    @Test fun withoutOthersKeepsHerPlaceActionAndClothes() {
        val home = PoseWords.withoutOthers(JSONObject().put("location", "the user's kitchen").put("others_in_frame", "Oleh"), "Dasha")
        assertEquals("the kitchen", home.optString("location"))
        assertEquals("inside the car at night", PoseWords.withoutOthers(JSONObject().put("location", "inside his car at night"), "Dasha").optString("location"))
        val evening = JSONObject().put("activity", "watching Netflix under a blanket").put("clothing", "red Christmas pajamas")
            .put("location", "living room, a Christmas tree by the window").put("held_objects", "decorating the Christmas tree")
        assertFalse(PoseWords.namesSomeone(JSONObject(evening.toString()), "Dasha"))
        val kept = PoseWords.withoutOthers(evening, "Dasha")
        assertEquals("watching Netflix under a blanket", kept.optString("activity"))
        assertEquals("red Christmas pajamas", kept.optString("clothing"))
        assertEquals("living room, a Christmas tree by the window", kept.optString("location"))
        assertEquals("decorating the Christmas tree", kept.optString("held_objects"))
        // Someone she holds is still someone.
        assertFalse(PoseWords.withoutOthers(JSONObject().put("activity", "on the couch, cuddling Oleh"), "Dasha").optString("activity").contains("Oleh"))
    }

    @Test fun contextAndPoseWordsPreserveAddressableWarmthAndStopFalseUndressedState() {
        val json = JSONObject().put("emotional", "warm teasing gaze for him").put("activity", "leaning for the viewer")
        val cleaned = PoseWords.inCameraWords(PoseWords.withoutOthers(json, "Dasha"))
        assertTrue(cleaned.optString("emotional").contains("for him"))
        assertFalse(cleaned.optString("activity").contains("for the viewer"))

        val sweaterPromptVisual = JSONObject()
            .put("photoType", "SELFIE")
            .put("outfit", "")
            .put("prompt", "Candid iPhone front-camera selfie of Dasha, wearing a casual beige sweater; in her room.")
        assertEquals("outfit: a casual beige sweater", resolveDeliveredOutfit(sweaterPromptVisual))

        val bareNoPromptVisual = JSONObject().put("photoType", "SELFIE").put("outfit", "")
        assertEquals("outfit: none / undressed", resolveDeliveredOutfit(bareNoPromptVisual))

        val note = RepeatedWords.note(
            replies = listOf(
                "Привіт, як твої справи?",
                "Зараз переодягнусь у щось зручніше і напишу.",
                "Давай спершу перевдягнусь у щось зручніше, добре?",
            ),
            own = "",
            userLines = listOf("Як ти?", "Ти де?", "Покажи фото"),
        )
        assertTrue("Repeated comfortable-change motif must be flagged: $note", note?.contains("change into something more comfortable") == true)
        assertTrue(CharacterTemplateText.CONTINUITY.contains("do not stall"))
    }
}
