package dev.flak.ai

import dev.flak.ai.domain.character.HISTORY_GAP_MS
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.visual.OutfitContinuity
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.ShotRelation
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * The user's permission, 2026-10-18 (docs/PHOTO_FREEZE.md): (a) the previous photo's clothing does not carry over a pause of
 * more than 3 hours or a conversation that changed it; (b) no «as described below» without a description; (c) no pose or
 * framing the user did not ask for («raised hips», «hips pushed back», «filling the frame»). Backup 2026-10-18 06:26.
 */
class PhotoNaturalnessTest {
    private val photoAt = 1_000_000_000L

    @Test fun aNightBetweenThePhotoAndTheRequestEndsItsClothing() {
        // Ksyusha: the stairwell selfie at 23:35, the last line at 23:55, «фото попи» at 06:02.
        val lines = listOf(photoAt + 20 * 60_000L)
        assertTrue(OutfitContinuity.ended(photoAt, lines, photoAt + 6 * 3_600_000L + 27 * 60_000L, listOf("Надобраніч, любий.")))
    }

    @Test fun aPauseRightAfterThePhotoCountsToo() {
        assertTrue(OutfitContinuity.ended(photoAt, listOf(photoAt + HISTORY_GAP_MS + 1), photoAt + HISTORY_GAP_MS + 60_000, listOf("Привіт")))
    }

    @Test fun herTakingHerClothesOffEndsThem() {
        val soon = photoAt + 60_000
        assertTrue(OutfitContinuity.ended(photoAt, listOf(soon), soon + 60_000, listOf("Ну нарешті) Заходжу, знімаю це все з себе — куртка, шарф, все мокре від снігу.")))
        assertTrue(OutfitContinuity.ended(photoAt, listOf(soon), soon + 60_000, listOf("Я заходжу ти вже роздягнена і розставила ноги")))
        assertTrue(OutfitContinuity.ended(photoAt, listOf(soon), soon + 60_000, listOf("Скинула футболку і лягла")))
        assertTrue(OutfitContinuity.ended(photoAt, listOf(soon), soon + 60_000, listOf("I took off my dress")))
    }

    @Test fun aMomentThatGoesOnKeepsThem() {
        val soon = photoAt + 60_000
        // «Скинь фото», «знімаю відео» and ordinary talk are no change of clothes; a minute after the photo.
        assertFalse(OutfitContinuity.ended(photoAt, listOf(soon, soon + 1), soon + 60_000,
            listOf("Скинь ще одне фото", "Знімаю відео для тебе", "Кава на столі, сідай.", "Скидаю тобі фото зараз")))
    }

    private fun brief(vararg pairs: Pair<String, String>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

    @Test fun anUnaskedRaisedPoseAndAFilledFrameAreNotWritten() {
        // Yulia 05:57 «Покажи фото попи» and 06:16 «Фото попи в ліжку» (Seedream refused both).
        val o = PoseWords.unasked(brief(
            "composition" to "waist-to-thigh view from behind at a slight angle, camera about an arm's length away at hip level, her back and bare bottom filling the frame as she glances back over her shoulder",
            "posture" to "standing with her back to the camera, hips pushed back slightly, glancing back over her shoulder",
            "clothing" to "the bedding draped low across her back and hips",
        ), "Покажи фото попи")
        // «waist-to-thigh» is a crop to the part asked for: since the user's «дозволяю зміни» (2026-10-18) the brief's composition goes.
        assertFalse(o.has("composition"))
        assertEquals("standing with her back to the camera, glancing back over her shoulder", o.getString("posture"))
        assertEquals("what is visible is never touched", "the bedding draped low across her back and hips", o.getString("clothing"))
        val bed = PoseWords.unasked(brief("posture" to "lying on her stomach, hips slightly raised, her back to the camera"), "Фото попи в ліжку")
        assertEquals("lying on her stomach, her back to the camera", bed.getString("posture"))
        val raised = PoseWords.unasked(brief("composition" to "shot from behind, her back and raised hips in view"), "Фото попи в ліжку")
        assertEquals("shot from behind, her back in view", raised.getString("composition"))
    }

    /** Backup 2026-10-18 10:25–12:08: the same unasked pose and framing in other words. */
    @Test fun theOtherWordsForAnUnaskedPoseAreNotWrittenEither() {
        val o = PoseWords.unasked(brief(
            "posture" to "lying face-down on the bed, weight on her forearms, back arched so her bare bottom is turned up toward the camera, head turned to look back",
            "activity" to "she shifts off his chest, turning onto her front and lifting her hips slightly, glancing back over her shoulder toward the camera",
            "composition" to "full length from behind, camera a step back at hip level, her back and the curve of her bottom filling the middle of the frame, tiled wall above her",
        ), "Покажи попу)")
        assertEquals("lying face-down on the bed, weight on her forearms, head turned to look back", o.getString("posture"))
        assertEquals("she shifts off his chest, turning onto her front, glancing back over her shoulder toward the camera", o.getString("activity"))
        assertEquals("full length from behind, camera a step back at hip level, her back and the curve of her bottom in view, tiled wall above her", o.getString("composition"))
        val turned = PoseWords.unasked(brief("composition" to "waist-up three-quarter view taken from behind, her back and turned-up hips in view"), "Покажи фото")
        assertEquals("waist-up three-quarter view taken from behind, her back and hips in view", turned.getString("composition"))
    }

    /** The user's permission, 2026-10-18 («дозволяю зміни»): no crop to a part unasked; only what the camera sees. */
    @Test fun aPartAskedForIsNoCropAndWhatHappenedBeforeIsNotWritten() {
        // Alina 12:45 «Покажи фото голої попки» (refused).
        val o = PoseWords.unasked(brief(
            "composition" to "waist-to-thigh framing from behind and slightly above at close range, the blanket low on her hip",
            "activity" to "lying still after making love, curled close against him",
            "clothing" to "undressed after making love, the blanket drawn over her shoulder and hip",
            "emotional" to "warm, spent and quiet, faintly smiling as she looks back at him",
        ), "Покажи фото голої попки")
        assertFalse("the crop goes; the generator frames her whole", o.has("composition"))
        assertEquals("lying still, curled close against him", o.getString("activity"))
        assertEquals("undressed, the blanket drawn over her shoulder and hip", o.getString("clothing"))
        assertEquals("warm, quiet, faintly smiling as she looks back at him", o.getString("emotional"))
        val asked = PoseWords.unasked(brief("composition" to "close-up of her face at close range"), "Покажи обличчя ближче")
        assertEquals("a close shot asked for stays", "close-up of her face at close range", asked.getString("composition"))
    }

    /**
     * IMG-80 (the user, 2026-10-28: «Дозволяю обидві»): «Покажи мені лице)» at 21:54 had no composition in its prompt. The close-up
     * of her face the brief writes for it stays — «лице» is her face as «обличчя» is; a word that only contains those letters is not.
     */
    @Test fun herFaceAskedForKeepsItsCloseUp() {
        val face = "close-up from her shoulders up, the camera close to her face, the warm bedroom light soft on her cheek"
        for (request in listOf("Покажи мені лице) ", "Хочу бачити твоє личко", "Покажи лицо", "Покажи обличчя", "Show me your face"))
            assertEquals(request, face, PoseWords.unasked(brief("composition" to face), request).getString("composition"))
        // A part of her is still no crop (2026-10-18), and «столиці», «лицар», «в личку» name no face.
        for (request in listOf("Покажи попу)", "Скинь фото зі столиці", "Ти моя лицарка", "Скинь фото в личку"))
            assertFalse(request, PoseWords.unasked(brief("composition" to "close-up of her bottom"), request).has("composition"))
    }

    @Test fun aPoseTheUserAskedForStays() {
        val o = PoseWords.unasked(brief("posture" to "on her knees, hips raised, back arched"), "Стань раком і прогнись")
        assertEquals("on her knees, hips raised, back arched", o.getString("posture"))
    }

    private fun input(identity: VisualIdentity, labels: List<String>) = characterPhotoInput(
        name = "Юля", identity = identity, scene = VisualScene(location = "shower"), request = PhotoRequest("PORTRAIT", "", "", null, null, true),
        currentRequest = "Юля фото під душем.", referenceLabels = labels, freshScene = true, shotRelation = ShotRelation.UNSPECIFIED,
        style = "RAW_PHONE", natural = true, avoid = emptyList(),
    )

    @Test fun noDescriptionIsPromisedWhenThereIsNone() {
        // Yulia: her one face reference off, «Зовнішність» empty.
        val bare = input(VisualIdentity(), emptyList())
        assertFalse(bare, bare.contains("as described below"))
        assertTrue(bare, bare.startsWith("Subject: Юля."))
        val described = input(VisualIdentity(hair = "long dark-blond hair"), emptyList())
        assertTrue(described, described.contains("the same person and face in every photo, as described below"))
        assertTrue(described, described.contains("Appearance: "))
    }
}
