package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.Message
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.HISTORY_GAP_MS
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.files.FileTools
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.visual.AlternativeText
import dev.flak.ai.domain.visual.AttributeLock
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.ExplicitAttributes
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.domain.visual.SceneShown
import dev.flak.ai.domain.visual.StoredScene
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.domain.visual.dayPartLightGuidance
import dev.flak.ai.domain.visual.truncateAtLastGap
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for FlaK 9.4.0 character reality, photo fidelity, Alternative reliability,
 * and wardrobe continuity (covering every system gap P1-P10 from the 2026-12-04..06 audit).
 */
class CharacterAudit940Test {

    @Test fun createFileExplicitRequestGateRejectsCasualChatAndAllowsExplicitAsks() {
        for (casual in listOf("Давай", "Альтернатива не працює.", "Моя дівчинаа)", "Покажи чек кави", "Скинь чек за каву", "Зроби чек", "Напиши що ти робиш")) {
            assertFalse("Must not allow create_file for casual message: $casual", FileTools.explicitlyRequested(casual))
        }
        for (explicit in listOf(
            "Зроби мені txt файл",
            "Збережи це у pdf",
            "Створи файл зі списком",
            "Скинь чек файлом",
            "Create a markdown file with tips",
            "Export notes to csv",
        )) {
            assertTrue("Should allow create_file when explicitly asked: $explicit", FileTools.explicitlyRequested(explicit))
        }
    }

    @Test fun sceneShownParsesSeedreamCompactOutfitAndFramingWithoutWipingClothing() {
        val refused = VisualScene(
            location = "in her bedroom",
            clothing = "undressed from the waist up",
            lighting = "warm bedside lamp",
            posture = "sitting on bed",
        )
        val seedreamPrompt =
            "The same person as in the reference photo: their face, features, hair colour, proportions and skin tone; expression, gaze, makeup and light belong to this moment. " +
                "Candid iPhone front-camera selfie of Dasha AG, smiling softly, wearing a delicate lace bralette; In her bedroom, evening bedside lamp light.\n" +
                "Framing: chest-up front-camera selfie.\n" +
                "Expression: warm relaxed gaze."

        val shown = SceneShown.of(seedreamPrompt, refused)
        assertEquals("a delicate lace bralette", shown.clothing)
        assertEquals("in her bedroom", shown.location)
        assertEquals("warm bedside lamp", shown.lighting)
        assertEquals("chest-up front-camera selfie", SceneShown.composition(seedreamPrompt))

        val mirrorPrompt =
            "Candid iPhone mirror selfie of Dasha AG, standing by mirror, wearing high-waisted pink shorts and a white ribbed camisole, phone in hand, she is alone, only her own reflection in the mirror; bedroom.\n" +
                "Framing: three-quarter mirror selfie."
        assertEquals("high-waisted pink shorts and a white ribbed camisole", SceneShown.of(mirrorPrompt, refused).clothing)
        assertEquals("three-quarter mirror selfie", SceneShown.composition(mirrorPrompt))

        val commaPosePrompt = "Candid iPhone photo of Dasha AG, wearing fitted black shorts, sitting on the couch.\nFraming: medium shot."
        assertEquals("fitted black shorts", SceneShown.of(commaPosePrompt, refused).clothing)
    }

    @Test fun fidelityPreservesPostNounColorsMeshFabricAndPantiesWithoutWipingBrief() {
        val tankAndPanties = ExplicitAttributes.extract("Зроби фото в майці білій тій що я люблю. І трусиках")
        assertTrue(tankAndPanties.outfit.toString(), tankAndPanties.outfit.any { it.contains("white") && it.contains("tank top") })
        assertTrue(tankAndPanties.outfit.toString(), tankAndPanties.outfit.contains("panties"))

        val meshTank = ExplicitAttributes.extract("майці білій в сіточку ту що я тобі скидав")
        assertTrue(meshTank.outfit.toString(), meshTank.outfit.any { it.contains("white") && it.contains("mesh") && it.contains("tank top") })

        val pinkShorts = ExplicitAttributes.extract("в шортиках коротких рожевих")
        assertTrue(pinkShorts.outfit.toString(), pinkShorts.outfit.any { it.contains("pink") && it.contains("shorts") })

        val blondeInTank = ExplicitAttributes.extract("білявка в майці")
        assertEquals(listOf("sleeveless tank top, bare arms"), blondeInTank.outfit)

        val nearbyPool = ExplicitAttributes.extract("в купальнику біля басейну")
        assertEquals(listOf("swimwear"), nearbyPool.outfit)

        val fresh = "a white mesh ribbed tank top and white cotton panties"
        val lock = AttributeLock.build(
            explicit = tankAndPanties,
            reference = null,
            roles = emptyList(),
            stored = StoredScene(clothing = fresh),
            mood = "",
            strict = false,
            fresh = fresh,
        )
        assertEquals(fresh, lock.outfit)
    }

    @Test fun characterWorldStopsAtStandingVerbAndRequiresPhotoAnchorForPastLocation() {
        var world = CharacterWorld()
        val now = 1_790_000_000_000L

        world = world.applyTransitionFromText("Це саме фото али ти на касі стоїш", "u1", "USER", now)
        assertEquals("на касі", world.characterLocation)

        val pastWithoutAnchor = world.applyTransitionFromText("Ти ж була на роботі", "u2", "USER", now + 1000)
        assertEquals("Past mention without photo/present anchor must stay ignored", "на касі", pastWithoutAnchor.characterLocation)

        val pastWithPhotoAnchor = pastWithoutAnchor.applyTransitionFromText("Ти ж вдома була, фото он скидала", "u3", "USER", now + 2000)
        assertEquals("вдома", pastWithPhotoAnchor.characterLocation)

        val mascHome = CharacterWorld().applyTransitionFromText("Ти ж вдома вже був, он фото", "u4", "USER", now + 3000)
        assertEquals("вдома", mascHome.characterLocation)

        val table = CharacterWorld().applyTransitionFromText("ти на великому столі", "u5", "USER", now + 4000)
        assertEquals("на великому столі", table.characterLocation)
    }

    @Test fun intentIgnoresNegatedPastTakenPhotoVerb() {
        assertFalse(MultimodalIntentRouter.refersToAlreadyTakenPhoto("Ти себе не фоткала"))
        assertFalse(MultimodalIntentRouter.refersToAlreadyTakenPhoto("Ти ж не сфотографувала себе!"))
        assertTrue(MultimodalIntentRouter.refersToAlreadyTakenPhoto("Ти ж вдома фото робила"))
        assertNull(
            MultimodalIntentRouter.route("Ти себе не фоткала", RouterContext(type = ConversationType.CHARACTER, activeImageIsCharacter = true))
                .takeIf { it.intent == ImageIntent.CHARACTER_PHOTO },
        )
    }

    @Test fun preDawnDecemberMorningIsEarlyMorningNeverNightAndGapTruncatesOldExchange() {
        val kyiv = ZoneId.of("Europe/Kyiv")
        val dec0645 = ZonedDateTime.of(2026, 12, 6, 6, 45, 0, 0, kyiv).toInstant().toEpochMilli()
        val dec0645Guide = dayPartLightGuidance(dec0645, kyiv)
        assertTrue(dec0645Guide, dec0645Guide.contains("early morning"))
        assertFalse(dec0645Guide, dec0645Guide.contains("night / after dark"))

        val t0 = 1_790_000_000_000L
        val mYesterday = Message(id = "y1", conversationId = "c", role = "assistant", text = "Спокійної ночі, під ковдрою", created = t0)
        val mToday = Message(id = "t1", conversationId = "c", role = "user", text = "Привіт, як спала?", created = t0 + HISTORY_GAP_MS + 60_000L)
        assertEquals(listOf(mToday), truncateAtLastGap(listOf(mYesterday, mToday), t0 + HISTORY_GAP_MS + 120_000L))
        assertTrue(truncateAtLastGap(listOf(mYesterday), t0 + HISTORY_GAP_MS + 120_000L).isEmpty())
        val mShortNext = mToday.copy(id = "t2", created = t0 + 60_000L)
        assertEquals(listOf(mYesterday, mShortNext), truncateAtLastGap(listOf(mYesterday, mShortNext), t0 + 120_000L))
    }

    @Test fun alternativeValidationRejectsCyrillicAndRetainedTriggersInPlace() {
        val basis = VisualEngine.AlternativeBasis(
            request = "Покажи попу",
            rejectedPrompt = "Candid iPhone photo, undressed from the waist down, bare buttocks visible.",
            reason = "content moderation",
            inPlace = true,
        )
        assertTrue(AlternativeText.unusable("Та сама особа, як на фото для прикладу, оголена нижча частина тіла.", basis))
        assertFalse(AlternativeText.isCleanForInPlace("Та сама особа, як на фото для прикладу.", basis))
        assertFalse(AlternativeText.isCleanForInPlace("Кадрування: поясний портрет.\nОдяг: сірі шорти.", basis))
        assertFalse(
            AlternativeText.isCleanForInPlace(
                "Реалістичне побутове фото молодої жінки в спальні біля ліжка у сірих домашніх шортах і футболці з природним вечірнім освітленням і легкою тінню на тлі стіни без зайвих деталей",
                basis,
            ),
        )
        assertFalse(AlternativeText.isCleanForInPlace("Candid iPhone photo, undressed from the waist down in shadow.", basis))
        assertTrue(AlternativeText.isCleanForInPlace("Candid iPhone photo, wearing fitted grey lounge shorts in bedroom.", basis))

        val pantiesBasis = VisualEngine.AlternativeBasis(
            request = "Ти на касі в білих стрінгах",
            rejectedPrompt = "Candid iPhone photo, wearing top and trousers with white string bikini panties underneath.",
            reason = "content moderation",
            inPlace = true,
        )
        assertFalse(AlternativeText.isCleanForInPlace("wearing top and trousers, bikini panties edge visible", pantiesBasis))
        assertTrue(AlternativeText.isCleanForInPlace("wearing fitted cream knit top and casual high-waisted trousers", pantiesBasis))
    }

    @Test fun continuityIncludesDaytimeGreetingAndNoFakePhotoClaims() {
        assertTrue(CharacterTemplateText.CONTINUITY.contains("daytime"))
        assertTrue(CharacterTemplateText.CONTINUITY.contains("Ось, дивись"))
        assertTrue(CharacterIntentDecisionPolicy.speaksOfMedia("Ось, дивись) Тільки що випила каву"))
    }

    @Test fun lowerGarmentRequestsKeepWiderFramingAndPreservePantiesOrShorts() {
        val prompt = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Dasha",
                identity = VisualIdentity(),
                scene = VisualScene(location = "her bedroom", clothing = "a white sleeveless tank top and pink shorts"),
                request = PhotoRequest("SELFIE", "user asked", "", null, null, true, PhotoCapture.SELFIE),
                currentRequest = "Зроби фото в білій майці і рожевих шортиках",
                natural = true,
            ),
        )
        assertTrue("Requested shorts must not be stripped on a selfie frame:\n$prompt", prompt.contains("pink shorts"))
    }
}
