package dev.flak.ai

import dev.flak.ai.domain.character.HISTORY_GAP_MS
import dev.flak.ai.domain.character.PhotoCast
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
        // Character 1: the stairwell selfie at 23:35, the last line at 23:55, «фото попи» at 06:02.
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
        // 9.3.16 removes PoseWords crop/posture censorship so explicit user/brief compositions reach the generator faithfully.
        val o = PoseWords.unasked(brief(
            "composition" to "waist-to-thigh view from behind at a slight angle, camera about an arm's length away at hip level, her back and bare bottom filling the frame as she glances back over her shoulder",
            "posture" to "standing with her back to the camera, hips pushed back slightly, glancing back over her shoulder",
            "clothing" to "the bedding draped low across her back and hips",
        ), "Покажи фото попи")
        assertTrue(o.has("composition"))
        assertEquals("standing with her back to the camera, hips pushed back slightly, glancing back over her shoulder", o.getString("posture"))
        assertEquals("what is visible is never touched", "the bedding draped low across her back and hips", o.getString("clothing"))
        val bed = PoseWords.unasked(brief("posture" to "lying on her stomach, hips slightly raised, her back to the camera"), "Фото попи в ліжку")
        assertEquals("lying on her stomach, hips slightly raised, her back to the camera", bed.getString("posture"))
        val raised = PoseWords.unasked(brief("composition" to "shot from behind, her back and raised hips in view"), "Фото попи в ліжку")
        assertEquals("shot from behind, her back and raised hips in view", raised.getString("composition"))
    }

    /** 9.3.16: explicit posture/activity/composition fields remain unstripped while still single-owner arm formatted. */
    @Test fun theOtherWordsForAnUnaskedPoseAreNotWrittenEither() {
        val o = PoseWords.unasked(brief(
            "posture" to "lying face-down on the bed, weight on her forearms, back arched so her bare bottom is turned up toward the camera, head turned to look back",
            "activity" to "she shifts off his chest, turning onto her front and lifting her hips slightly, glancing back over her shoulder toward the camera",
            "composition" to "full length from behind, camera a step back at hip level, her back and the curve of her bottom filling the middle of the frame, tiled wall above her",
        ), "Покажи попу)")
        assertEquals("lying face-down on the bed, weight on her forearms, back arched so her bare bottom is turned up toward the camera, head turned to look back", o.getString("posture"))
        assertEquals("she shifts off his chest, turning onto her front and lifting her hips slightly, glancing back over her shoulder toward the camera", o.getString("activity"))
        assertEquals("full length from behind, camera a step back at hip level, her back and the curve of her bottom filling the middle of the frame, tiled wall above her", o.getString("composition"))
        val turned = PoseWords.unasked(brief("composition" to "waist-up three-quarter view taken from behind, her back and turned-up hips in view"), "Покажи фото")
        assertEquals("waist-up three-quarter view taken from behind, her back and turned-up hips in view", turned.getString("composition"))
    }

    /** 9.3.16: PoseWords.unasked no longer strips composition/activity/clothing/emotional wording. */
    @Test fun aPartAskedForIsNoCropAndWhatHappenedBeforeIsNotWritten() {
        val o = PoseWords.unasked(brief(
            "composition" to "waist-to-thigh framing from behind and slightly above at close range, the blanket low on her hip",
            "activity" to "lying still after making love, curled close against him",
            "clothing" to "undressed after making love, the blanket drawn over her shoulder and hip",
            "emotional" to "warm, spent and quiet, faintly smiling as she looks back at him",
        ), "Покажи фото голої попки")
        assertEquals("waist-to-thigh framing from behind and slightly above at close range, the blanket low on her hip", o.getString("composition"))
        assertEquals("lying still after making love, curled close against him", o.getString("activity"))
        assertEquals("undressed after making love, the blanket drawn over her shoulder and hip", o.getString("clothing"))
        assertEquals("warm, spent and quiet, faintly smiling as she looks back at him", o.getString("emotional"))
        val asked = PoseWords.unasked(brief("composition" to "close-up of her face at close range"), "Покажи обличчя ближче")
        assertEquals("a close shot asked for stays", "close-up of her face at close range", asked.getString("composition"))
    }

    /**
     * 9.3.16: all brief composition close-ups are preserved cleanly without silent deletion.
     */
    @Test fun herFaceAskedForKeepsItsCloseUp() {
        val face = "close-up from her shoulders up, the camera close to her face, the warm bedroom light soft on her cheek"
        for (request in listOf("Покажи мені лице) ", "Хочу бачити твоє личко", "Покажи лицо", "Покажи обличчя", "Show me your face"))
            assertEquals(request, face, PoseWords.unasked(brief("composition" to face), request).getString("composition"))
        assertEquals("close-up of her bottom", PoseWords.unasked(brief("composition" to "close-up of her bottom"), "Покажи попу)").getString("composition"))
    }

    @Test fun aPoseTheUserAskedForStays() {
        val o = PoseWords.unasked(brief("posture" to "on her knees, hips raised, back arched"), "Стань раком і прогнись")
        assertEquals("on her knees, hips raised, back arched", o.getString("posture"))
    }

    private fun input(identity: VisualIdentity, labels: List<String>) = characterPhotoInput(
        name = "Character 2", identity = identity, scene = VisualScene(location = "shower"), request = PhotoRequest("PORTRAIT", "", "", null, null, true),
        currentRequest = "Character 2 фото під душем.", referenceLabels = labels, freshScene = true, shotRelation = ShotRelation.UNSPECIFIED,
        style = "RAW_PHONE", natural = true, avoid = emptyList(),
    )

    @Test fun noDescriptionIsPromisedWhenThereIsNone() {
        // Character 2: her one face reference off, «Зовнішність» empty.
        val bare = input(VisualIdentity(), emptyList())
        assertFalse(bare, bare.contains("as described below"))
        assertTrue(bare, bare.startsWith("Subject: Character 2.")) // IMG-118: her name in Latin letters
        val described = input(VisualIdentity(hair = "long dark-blond hair"), emptyList())
        assertTrue(described, described.contains("the same person and face in every photo, as described below"))
        assertTrue(described, described.contains("Appearance: "))
    }

    /**
     * IMG-81 (the user, 2026-11-05: «знову стала зявлятися третя рука і фото не такі хороші і натуральні як раніше», «нехай шкіра буде
     * без веснушок», «щоб не відрізнити від живої людини»; permission «Стиль rc.22 + руки раз, Шкіра без веснянок, Світло і фон
     * натуральні»): rc.22's natural style without a phone word; skin said once, clear, no freckles; hands named once.
     */
    @Test fun aNaturalPhotoIsRc22sSnapshotWithClearSkinAndHandsSaidOnce() {
        val prompt = characterPhotoInput(
            name = "Character 1", identity = VisualIdentity(eyes = "green", skin = "natural", body = "slim"),
            scene = VisualScene.from(JSONObject().put("location", "at home").put("activity", "sitting relaxed")
                .put("posture", "seated, one hand resting on the table near the phone").put("held_objects", "none — her hands are free, one resting on the table")),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true), currentRequest = "Скинь фото анюш", referenceLabels = listOf("IDENTITY_PRIMARY"),
            freshScene = true, shotRelation = ShotRelation.UNSPECIFIED, style = "RAW_PHONE", natural = true, avoid = emptyList(),
        )
        assertTrue(prompt, prompt.contains("Style: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.NATURAL_STYLE + "\n"))
        assertFalse("no phone word in the style (IMG-72/74): $prompt", prompt.lines().first { it.startsWith("Style:") }.contains("phone"))
        assertTrue(prompt, prompt.contains("Skin and anatomy: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.body(false)))
        assertFalse("no limb count: $prompt", prompt.contains("Anatomy: two arms") || prompt.contains("extra or merged limbs"))
        assertFalse("an empty hand is no props clause: $prompt", prompt.contains("props:"))
        assertEquals("her hand on the table said once: $prompt", 1, Regex("resting on the table").findAll(prompt).count())
    }

    @Test fun freckleSheHasStayHers() {
        val prompt = input(VisualIdentity(skin = "fair, light freckles across her nose"), emptyList())
        assertFalse(prompt, prompt.contains("no freckles"))
        assertTrue(prompt, prompt.contains("Skin and anatomy: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.body(true)) && prompt.contains("her own freckles"))
        assertFalse(input(VisualIdentity(defaultAppearance = "русява, з веснянками"), emptyList()).contains("no freckles"))
    }

    @Test fun somethingInHerHandsIsStillSaid() {
        val prompt = characterPhotoInput(
            name = "Character 1", identity = VisualIdentity(), scene = VisualScene(location = "kitchen", heldObjects = "a paper bag with two croissants"),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true), currentRequest = "", referenceLabels = emptyList(),
            freshScene = true, shotRelation = ShotRelation.UNSPECIFIED, style = "RAW_PHONE", natural = true, avoid = emptyList(),
        )
        assertTrue(prompt, prompt.contains("props: a paper bag with two croissants"))
    }

    /** IMG-81: no preset asks for skin texture (freckles and pores came with it) or a lens's blur; RAW_PHONE names no phone (IMG-72). */
    @Test fun noPresetAsksForSkinTextureOrABlur() {
        for (selfie in listOf(false, true)) for (preset in dev.flak.ai.domain.visual.ImagePreset.entries) {
            val line = dev.flak.ai.domain.visual.ImagePresetCompiler.styleLine(setOf(preset), selfie).orEmpty()
            assertFalse("$preset: $line", line.contains("texture") || line.contains("shallow depth of field") || line.contains("bokeh") || line.contains("freckle"))
        }
        assertFalse(dev.flak.ai.domain.visual.ImagePresetCompiler.styleLine(setOf(dev.flak.ai.domain.visual.ImagePreset.RAW_PHONE)).orEmpty().contains("phone"))
    }

    /** Independent review of 8.3.0: «…, her right hand free» is still something in her other hand (IMG-59); freckles in any word. */
    @Test fun aFreeHandBesideAHeldThingKeepsTheThing() {
        for (held in listOf("a paper bag with two croissants in her left hand, her right hand free", "the towel in one hand, the other hand free",
                "empty wine glass in her right hand", "nothing but the towel she holds", "her hand is free, the other holds a mug"))
            assertTrue(held, dev.flak.ai.domain.character.holdsSomething(held))
        for (held in listOf("none — her hands are free, one resting on the table", "nothing", "None.", "her hands are free", "Hands free", "",
                "nothing in her hands", "empty", "empty-handed", "(none)", "Both hands empty", "her hand is free."))
            assertFalse(held, dev.flak.ai.domain.character.holdsSomething(held))
        val c = dev.flak.ai.domain.character.CharacterImagePromptCompiler
        assertTrue(c.namesFreckles("світла шкіра з ластовинням"))
        assertTrue(c.namesFreckles("light freckles across her nose"))
        assertFalse(c.namesFreckles("чиста шкіра без веснянок"))
        assertFalse(c.namesFreckles("no freckles, fair skin"))
    }

    /** FLUX reads no negation: forGenerator keeps positive photograph, clean natural focus, and living skin. */
    @Test fun fluxGetsTheNaturalStyleWithoutItsNegations() {
        val prompt = input(VisualIdentity(), emptyList())
        val flux = dev.flak.ai.domain.visual.ImagePromptBudget.forGenerator(prompt,
            dev.flak.ai.domain.ModelInfo.parse(JSONObject().put("id", "black-forest-labs/flux-3-image")))
        assertTrue(flux, flux.contains("Style: unposed candid everyday snapshot"))
        assertTrue(flux, flux.contains("Skin and anatomy: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.NATURAL_SKIN))
        assertFalse(flux, flux.contains("photoshoot") || flux.contains("polish") || flux.contains("plastic") || flux.contains("studio") || flux.contains("freckles"))
    }

    /** A frame whose brief says her hands are free ends the previous frame's object, and no reader sees «none» as one. */
    @Test fun handsFreeEndsThePreviousObjectForEveryReader() {
        val next = VisualScene(heldObjects = "a mug of tea").apply(VisualScene.from(JSONObject().put("held_objects", "none — her hands are free")))
        assertEquals("", next.held)
        assertEquals("a mug of tea", VisualScene(heldObjects = "a mug of tea").apply(VisualScene()).held)
    }

    /** Whether she holds the phone is read through the same owner: a free-hands value naming a phone is no phone in her hand. */
    @Test fun aFreeHandsValueNamingAPhoneIsNoPhoneHeld() {
        val scene = VisualScene.from(JSONObject().put("held_objects", "none — her hands are free, the phone on the table"))
        assertEquals("", scene.held)
        val capture = dev.flak.ai.domain.character.PhotoCapture.Companion
        val holdingPhone = dev.flak.ai.domain.character.PhotoCapture.CHARACTER_HOLDING_PHONE
        val ofHer = dev.flak.ai.domain.character.PhotoCapture.PHOTO_OF_CHARACTER
        assertEquals("the raw value would put a phone in her hand", holdingPhone, capture.resolve("Скинь фото, де видно телефон", "PORTRAIT", scene.heldObjects))
        assertEquals(ofHer, capture.resolve("Скинь фото, де видно телефон", "PORTRAIT", scene.held))
    }

    /**
     * IMG-82 (backup 2026-11-06, Character 1 05.11 22:28, the user: «в анюші вчора знову була третя рука»; permission «так»): a selfie's pose
     * said «arm extended in front of her, her other hand resting lightly against her own shoulder», the composition «front-camera selfie
     * at arm's length» — Seedream drew both arms reaching to the lens and a hand on her shoulder. 23:01: the action «one hand raised
     * toward her face» and the props «the other hand raised near her face» — two raised hands and none for the phone.
     * The phone's arm is said by the Capture line only; the scene gives her one free hand.
     */
    @Test fun aSelfieSaysThePhonesArmOnceAndOneFreeHand() {
        fun selfie(scene: VisualScene, composition: String = "") = characterPhotoInput(
            name = "Character 1", identity = VisualIdentity(), scene = scene, request = PhotoRequest("SELFIE", "", "", null, null, true),
            currentRequest = "Покажи фото ще", referenceLabels = emptyList(), freshScene = false, shotRelation = ShotRelation.ANOTHER_FRAME,
            style = "RAW_PHONE", natural = true, avoid = emptyList(), cast = PhotoCast(others = "", takenBy = "", composition = composition),
        )
        val hug = selfie(VisualScene(location = "an everyday indoor room",
            posture = "standing, arm extended in front of her, her other hand resting lightly against her own shoulder from the hug"),
            composition = "front-camera selfie at arm's length, camera at about her eye level, close medium shot from the front")
        assertFalse(hug, hug.contains("arm extended"))
        assertTrue(hug, hug.contains("her other hand resting lightly against her own shoulder"))
        assertTrue(hug, hug.contains("Composition: camera at about her eye level, close medium shot from the front"))
        assertFalse(hug, hug.contains("arm's length"))
        val raised = selfie(VisualScene(action = "lying back and taking a selfie, one hand raised toward her face",
            posture = "on her back under the blanket",
            heldObjects = "the other hand raised near her face, more white fluid wet on her fingers"))
        assertTrue(raised, raised.contains("one hand raised toward her face"))
        assertFalse(raised, raised.contains("the other hand raised"))
        assertTrue(raised, raised.contains("more white fluid wet on her fingers"))
        // Someone else's photo of her keeps both her hands and her arms as the brief wrote them.
        val other = characterPhotoInput(
            name = "Character 1", identity = VisualIdentity(), scene = VisualScene(action = "one hand raised toward her face",
                heldObjects = "the other hand raised near her face"), request = PhotoRequest("PORTRAIT", "", "", null, null, true),
            currentRequest = "Покажи", referenceLabels = emptyList(), freshScene = true, shotRelation = ShotRelation.UNSPECIFIED,
            style = "RAW_PHONE", natural = true, avoid = emptyList(),
        )
        assertTrue(other, other.contains("the other hand raised near her face"))
    }

    /** IMG-99, restored by IMG-117: only a view of her from behind is one; words that share «from behind» or «back to» are not. */
    @Test fun aViewFromBehindIsReadOnlyAsAView() {
        listOf("front-camera selfie from the back seat of the minibus, close on her face", "a selfie from the back row of the cinema",
            "close selfie, her face peeking out from behind the shower curtain", "close on her face as she looks back to the camera, smiling",
            "her eyes come back to the lens, a close selfie", "her hair tucked from behind her ear", "close on her face, her sister hugging her from behind",
            "the bed behind her, hair falling down her back", "close on her face, warm light from behind her through the window",
            "sitting against the headboard, her back to it, a close selfie", "leaning on the door with her back to it", "the mirror behind her, her back to it").forEach {
            assertFalse(it, dev.flak.ai.domain.character.seenFromBehind(it))
        }
        listOf("standing at the window with her back to the camera", "a dimly lit hallway seen from behind", "in the daylight she is photographed from behind",
            "three-quarter shot from behind her", "full-length shot from behind, the camera a few steps back",
            "the phone propped on the shelf, her back to it").forEach {
            assertTrue(it, dev.flak.ai.domain.character.seenFromBehind(it))
        }
    }

    /** IMG-117: a value cut at a word with nothing hanging; never cut back to a comma that loses what the frame shows. */
    @Test fun aSceneValueIsCutAtAWordWithNothingHanging() {
        val towel = "short towel barely reaching hips, from behind it rides up and parts slightly, leaving the upper curve of her bare bottom just peeking out below the towel edge"
        val cut = dev.flak.ai.domain.character.wholePhrase(towel, 140)
        assertTrue(cut, cut.contains("leaving the upper curve of her bare bottom"))
        assertTrue(cut.length <= 140)
        val room = "in a changing room, a bench along the wall, hooks with her clothes, a curtain half drawn and a mirror on the opposite wall of the room"
        val placed = dev.flak.ai.domain.character.wholePhrase(room, 120)
        assertFalse(placed, Regex("(?i)\\b(the|a|an|of|on|and|with)$").containsMatchIn(placed))
        assertEquals("short", dev.flak.ai.domain.character.wholePhrase("short", 140))
        // A phrase cut in half loses its half (the independent verify): «…of her bare» or «…a warm» never ends a value.
        val curve = "standing in the doorway, the soft lamp behind her outlining the upper curve of her bare shoulders and back"
        val half = dev.flak.ai.domain.character.wholePhrase(curve, curve.indexOf(" shoulders") + 1)
        assertEquals("standing in the doorway, the soft lamp behind her outlining the upper curve", half)
        assertEquals("brushing her hair", dev.flak.ai.domain.character.wholePhrase("brushing her hair over her shoulder slowly", 22))
        // A cut at a comma keeps its whole phrase.
        assertEquals("by the window, a warm glow", dev.flak.ai.domain.character.wholePhrase("by the window, a warm glow, the city behind", 27))
    }

    /** IMG-117: a new place keeps its own light and things; the previous place's stay there and no «same place» is said. */
    @Test fun aNewPlaceLeavesThePreviousPlacesLightBehind() {
        val home = VisualScene(location = "her bedroom", lighting = "warm bedside lamp", action = "lying in bed", nearbyObjects = "the bedside table")
        val bath = home.copy(location = "the bathroom")
        assertTrue(bath.movedFrom(home))
        val left = bath.leftBehind(home)
        assertEquals("", left.lighting)
        assertEquals("", left.action)
        assertEquals("", left.nearbyObjects)
        val ownLight = bath.copy(lighting = "cold light over the mirror").leftBehind(home)
        assertEquals("cold light over the mirror", ownLight.lighting)
        assertFalse(home.copy(lighting = "dim").movedFrom(home))
        // One place said twice is no move; two places that share only a word every place has are two (the independent verify).
        assertFalse(VisualScene(location = "bathroom after a shower").movedFrom(VisualScene(location = "the bathroom")))
        assertFalse(VisualScene(location = "her small kitchen in the morning").movedFrom(VisualScene(location = "kitchen")))
        assertTrue(VisualScene(location = "a changing room in the mall").movedFrom(VisualScene(location = "a storage room with a bare bulb")))
        assertTrue(VisualScene(location = "her apartment, the bedroom").movedFrom(VisualScene(location = "her apartment, the living room")))
        // The same place in other words is no move (iteration 1's verify): a short place word counts, home is home.
        listOf("in bed" to "on the bed", "on the bed, under the blanket" to "on the bed", "at home" to "her apartment", "home, on the couch" to "at home",
            "the gym locker area" to "at the gym", "in the car" to "her car", "in bed" to "her bedroom", "near the window" to "by the door").forEach { (a, b) ->
            assertFalse("$a / $b", VisualScene(location = a).movedFrom(VisualScene(location = b)))
        }
        assertTrue(VisualScene(location = "a small café").movedFrom(VisualScene(location = "at home")))
        // The old light as the lock restates it, with a time after it, stays behind too; a light that adds the new place's own does not.
        val storage = VisualScene(location = "a small storage room", lighting = "the bare bulb overhead", time = "evening")
        val mall = VisualScene(location = "a changing room at the mall")
        assertEquals("", mall.copy(lighting = "the bare bulb overhead, evening", time = "evening").leftBehind(storage).lighting)
        assertEquals("", mall.copy(lighting = "the bare bulb overhead, late evening", time = "late evening").leftBehind(storage).lighting)
        assertEquals("the bare bulb overhead, the mall's neon", mall.copy(lighting = "the bare bulb overhead, the mall's neon").leftBehind(storage).lighting)
        val prompt = characterPhotoInput("Персонаж 1", VisualIdentity(), left, PhotoRequest("PORTRAIT", "", "", null, null, true), "", emptyList(),
            freshScene = false, shotRelation = ShotRelation.ANOTHER_FRAME, style = "", natural = true, avoid = emptyList(), moved = true)
        assertFalse(prompt, prompt.contains("Same place"))
        assertTrue(prompt, prompt.contains("Current scene: place: the bathroom"))
    }

    /** IMG-117 (IMG-94's mechanism): her look reaches a generator in English; one translation per saved text, never a refusal. */
    @Test fun herLookIsEnglishOrTranslatedOnce() = kotlinx.coroutines.runBlocking {
        val look = dev.flak.ai.domain.visual.EnglishLook
        look.forget()
        val saved = "eyes: зелені; skin: природна; body: струнка"
        assertTrue(look.needed(saved))
        assertFalse(look.needed("eyes: green"))
        assertFalse(look.english(saved))
        assertTrue(look.english("eyes: green; skin: natural; Персонаж 1 smiles"))
        // A capitalised value is no name, and one field left in Ukrainian is no English look (iteration 1's verify).
        assertFalse(look.english("eyes: Зелені; skin: Природна; body: Струнка"))
        assertFalse(look.english("eyes: green; skin: natural; body: slender, Пишні груди"))
        assertFalse(look.english("eyes: green; skin: natural; hair: русяве"))
        var calls = 0
        assertEquals("eyes: green; skin: natural; body: slim", look.of(saved) { calls++; "eyes: green; skin: natural; body: slim" })
        assertEquals("eyes: green; skin: natural; body: slim", look.of(saved) { calls++; "other" })
        assertEquals(1, calls)
        look.forget()
        assertNull("an answer still in Ukrainian is no English look", look.of(saved) { "очі: зелені" })
        assertNull("a translator that declines writes no look", look.of(saved) { "I'm sorry, I can't help with that." })
        look.forget()
    }
}
