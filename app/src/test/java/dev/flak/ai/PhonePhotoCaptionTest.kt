package dev.flak.ai

import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T2 (the user, 2026-12-03): the character's everyday photo opens with one caption of a real phone photo —
 * [Shot + Subject], [Light + Context/Background], [Skin & Hair], [Camera look] — and no spec-sheet labels for what it already says.
 */
class PhonePhotoCaptionTest {
    private val look = VisualIdentity(
        face = "oval face, slightly upturned nose, full lips, small mole above her left eyebrow",
        hair = "shoulder-length dark-blonde hair with darker roots",
        eyes = "grey-green eyes",
        body = "slim, 168 cm",
    )

    private fun spec(type: String, scene: VisualScene, cast: PhotoCast, refs: List<String> = emptyList()) = PhotoShotSpec(
        name = "Character 3",
        identity = look,
        scene = scene,
        request = PhotoRequest(type, "show the moment", "", null, null, true),
        currentRequest = "",
        referenceLabels = refs,
        freshScene = true,
        natural = true,
        compact = true,
        cast = cast,
        age = 23,
    )

    private val cafe = spec(
        "SELFIE",
        VisualScene(
            location = "a small cafe by the window on Podil",
            clothing = "a casual beige knit sweater",
            lighting = "soft overcast daylight from the window",
            action = "sitting at a wooden table",
            nearbyObjects = "a half-empty iced latte and a napkin on the table",
        ),
        PhotoCast(others = "", takenBy = "SELF", person = "a 23-year-old Ukrainian woman"),
    )
    private val bathroom = spec(
        "MIRROR",
        VisualScene(
            location = "a slightly steamy home bathroom",
            clothing = "a white bath towel wrapped around her",
            hair = "damp messy hair",
            lighting = "warm overhead bathroom light",
            nearbyObjects = "toiletries on the sink, water spots on the mirror",
            action = "standing in front of the mirror",
        ),
        PhotoCast(others = "", takenBy = "SELF", composition = "mirror selfie, waist-up", person = "a 23-year-old Ukrainian woman"),
        refs = listOf("IDENTITY_FACE"),
    )
    private val sofa = spec(
        "SELFIE",
        VisualScene(
            location = "a grey fabric sofa in her living room",
            clothing = "an oversized grey hoodie",
            hair = "loose messy ponytail with flyaway hairs",
            lighting = "a warm floor lamp and faint TV glow",
            nearbyObjects = "a throw blanket and cushions",
            action = "curled up on the sofa",
        ),
        PhotoCast(others = "", takenBy = "SELF", person = "a 23-year-old Ukrainian woman"),
    )

    @Test fun theCaptionComesFirstInTheFourSlotOrderAndTheSpecSheetIsGone() {
        for (s in listOf(cafe, bathroom, sofa)) {
            val prompt = PhotoPromptAssembler.render(s)
            println("----\n$prompt")
            val caption = prompt.lineSequence().first().removePrefix(PhotoPromptAssembler.REFERENCE_BINDING + " ")
            assertTrue(caption, caption.startsWith("Candid iPhone front-camera selfie of Character 3") || caption.startsWith("Candid iPhone mirror selfie of Character 3"))
            // [Shot + Subject] → [Light + Context/Background] → [Skin & Hair] → [Camera look]
            val light = caption.indexOf(s.scene.lighting.removePrefix("a ").split(" ").take(2).joinToString(" "))
            val skin = caption.indexOf("fine natural pores")
            val look = caption.indexOf("unedited iPhone")
            assertTrue(caption, caption.indexOf("23-year-old") in 0 until light && light < skin && skin < look)
            assertTrue(caption, caption.contains("skin tone across face, neck, and body"))
            val words = caption.split(Regex("\\s+")).size
            assertTrue("caption of $words words: $caption", words in 25..140)
            for (label in listOf("Subject:", "Capture: SELFIE", "Style:", "Skin and anatomy:", "Current scene:", "28mm")) assertFalse(prompt, prompt.contains(label))
            // Seedream's whole prompt is the caption and one reference line: nothing negative in it.
            assertTrue(prompt, prompt.split(Regex("\\s+")).size <= 170)
            assertFalse(prompt, Regex("(?i)\\b(no|not|never|without|avoid|don't)\\b").containsMatchIn(prompt))
        }
    }

    @Test fun closeSelfieKeepsItsCropAndFocusWhenThePlannerOmitsFraming() {
        val shot = cafe.copy(currentRequest = "Зроби селфі зблизька трохи згори", referenceLabels = listOf("IDENTITY_FACE"))
        val text = PhotoPromptAssembler.render(shot)
        assertTrue(text, text.contains("Framing: close-up of the face"))
        assertTrue(text, text.contains("natural close-focus on the eyes") && text.contains("slightly from above"))
        assertTrue(text, text.contains("soft overcast daylight"))
        assertFalse(text, text.contains("background in focus"))
        val planned = PhotoPromptAssembler.render(shot.copy(cast = shot.cast!!.copy(composition = "shoulders-up, slightly from above")))
        assertTrue(planned, planned.contains("slightly from above") && planned.contains("natural close-focus on the eyes"))
        for (request in listOf("Селфі з близька без телефона", "Селфі зблизька щоб не було видно телефон", "Зблизька селфі")) {
            val variant = PhotoPromptAssembler.render(shot.copy(currentRequest = request))
            assertTrue(variant, variant.contains("natural close-focus on the eyes") && variant.contains("camera held outside the frame"))
        }
        val stale = PhotoPromptAssembler.render(shot.copy(cast = shot.cast!!.copy(composition = "eye-level selfie, chest-up framing")))
        assertTrue(stale, stale.contains("natural close-focus on the eyes") && stale.contains("slightly from above"))
        assertFalse(stale, stale.contains("chest-up") || stale.contains("eye-level"))
        for (request in listOf("Тільки не селфі зблизька", "Селфі зблизька по пояс")) {
            assertFalse(PhotoPromptAssembler.render(shot.copy(currentRequest = request)).contains("natural close-focus on the eyes"))
        }
        assertFalse(PhotoPromptAssembler.render(shot.copy(cast = shot.cast!!.copy(faceInFrame = false))).contains("natural close-focus on the eyes"))
    }

    @Test fun directSelfiesUseTheLensViewOnlyOnRequest() {
        val direct = cafe.copy(currentRequest = "Зроби селфі зверху", scene = cafe.scene.copy(
            heldObjects = "a black smartphone", posture = "leaning forward, holding a phone"))
        for (compact in listOf(true, false)) {
            val text = PhotoPromptAssembler.render(direct.copy(compact = compact))
            for (cue in listOf("slightly from above", "close arm's-length front-camera", "leaning forward", "outside the frame"))
                assertTrue(text, text.contains(cue))
            assertFalse(text, text.contains("one shoulder slightly forward"))
            for (cue in listOf("holding a phone", "black smartphone", "never from above", "eye-level"))
                assertFalse(text, text.contains(cue))
        }
        for (other in listOf(cafe, bathroom.copy(currentRequest = "Селфі в дзеркалі"), direct.copy(currentRequest = "селфі по пояс"))) {
            val rendered = PhotoPromptAssembler.render(other)
            assertFalse(rendered, rendered.contains("close arm's-length front-camera perspective"))
            assertFalse(rendered, rendered.contains("one shoulder slightly forward"))
        }
    }

    @Test fun referenceToneWinsOverLegacySmoothingWithoutNeutralisingTheRoom() {
        val shot = bathroom.copy(
            scene = bathroom.scene.copy(physical = "lean shoulders, smooth fair-warm skin", lighting = "warm bedside light"),
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"))
        val prompt = PhotoPromptAssembler.render(shot)
        assertFalse(prompt, prompt.contains("fair-warm") || prompt.contains("smooth skin"))
        assertTrue(prompt, prompt.contains("warm bedside light"))
        assertFalse(prompt, prompt.contains("soft shadow transitions"))
        assertFalse(prompt, prompt.contains("reference undertone"))
        val labelled = shot.copy(compact = false, identity = look.copy(
            face = "", body = "", visualCanon = "uniform natural fair-warm skin tone across face and body"))
        assertFalse(PhotoPromptAssembler.render(labelled).contains("fair-warm"))
        assertTrue(PhotoPromptAssembler.render(shot.copy(currentRequest = "теплий тон шкіри")).contains("fair-warm"))
        assertTrue(PhotoPromptAssembler.render(shot.copy(referenceLabels = emptyList())).contains("fair-warm"))
    }

    @Test fun sceneAttachmentsKeepDetailAndSourceLightInTheLongLayout() {
        for (light in listOf("neutral overhead light", "low side light from the car window")) {
            val shot = bathroom.copy(scene = bathroom.scene.copy(lighting = light),
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "USER_REFERENCE:SCENE"))
            val text = PhotoPromptAssembler.render(shot)
            assertTrue(text, text.contains(light))
            assertTrue(text, text.contains("sensor noise"))
            assertFalse(text, text.contains("soft shadow transitions"))
        }
    }

    @Test fun primaryFaceWinsRegardlessOfAttachmentOrder() {
        val text = PhotoPromptAssembler.render(cafe.copy(referenceLabels = listOf(
            "NEW_PHOTO_CANVAS", "IDENTITY_FACE", "IDENTITY_PRIMARY_FACE", "CHARACTER_REFERENCE:STYLE")))
        assertTrue(text, text.startsWith("The same person as in reference image 3:"))
        assertTrue(text, text.contains("Other views in images 2") && text.contains("distinctive features from image 3"))
        val bodyOnly = PhotoPromptAssembler.render(cafe.copy(compact = false, referenceLabels = listOf("IDENTITY_BODY")))
        assertFalse(bodyOnly, bodyOnly.contains("same person as the face references"))
    }

    @Test fun styleAndFaceStaySeparateWithCanvasAndMultipleViews() {
        val prompt = PhotoPromptAssembler.render(bathroom.copy(referenceLabels = listOf(
            "NEW_PHOTO_CANVAS", "IDENTITY_PRIMARY_FACE", "IDENTITY_FACE", "CHARACTER_REFERENCE:STYLE")))
        assertTrue(prompt, prompt.contains("reference image 2"))
        assertTrue(prompt, prompt.contains("Other views in images 3"))
        assertTrue(prompt, prompt.contains("reference 4 for colour response"))
        assertTrue(prompt, prompt.contains("phone sensor noise"))
        assertTrue(prompt, prompt.contains("subtle iPhone JPEG grain"))
        assertFalse(prompt, prompt.contains("crisp subject detail"))
    }

    @Test fun aFaceReferenceGivesItsFaceNotItsSkinTone() {
        val prompt = PhotoPromptAssembler.render(bathroom)
        assertTrue(prompt, prompt.contains("skin tone across face, neck, and body"))
        // Her face reference comes first and decides who she is; no face, eye or hair colour words compete with it.
        assertTrue(prompt, prompt.startsWith(PhotoPromptAssembler.REFERENCE_BINDING))
        assertFalse(prompt, prompt.contains("skin tone, age"))
        assertFalse(prompt, Regex("(?i)\\b(blonde?|brunette|green eyes|grey-green)\\b").containsMatchIn(prompt))
        assertTrue(prompt, prompt.contains("natural unretouched") && prompt.contains("subtle peach fuzz") && prompt.contains("individual eyebrow and hair strands") && prompt.contains("fine natural pores") && prompt.contains("skin tone across face, neck, and body") && prompt.contains("26mm smartphone wide lens, everyday background in focus") && prompt.contains("only the scene's own existing light") && prompt.contains("phone sensor noise") && prompt.contains("subtle iPhone JPEG grain"))
        // A face lit evenly in a dark room and beauty sheen read as AI (backup 2026-12-04): none of it.
        assertFalse(prompt, Regex("(?i)seamlessly lighting|sheen on cheekbones|high-resolution|phone HDR|Exact same person").containsMatchIn(prompt))
        // Any other generator keeps the labelled layout.
        assertTrue(PhotoPromptAssembler.render(bathroom.copy(compact = false)).startsWith("Subject: Character 3"))
    }

    /** PHO-03 (audit 9.5.0): a character whose saved look has freckles keeps them on Seedream; she was asked «freckle-free skin». */
    @Test fun herFrecklesAreKeptOnSeedream() {
        val freckled = bathroom.copy(identity = look.copy(skin = "fair skin with light freckles"))
        val prompt = PhotoPromptAssembler.render(freckled)
        assertFalse(prompt, prompt.contains("freckle-free"))
        assertTrue(prompt, prompt.contains("natural freckles"))
        assertTrue("without freckles the text is as before", PhotoPromptAssembler.render(bathroom).contains(PhotoPromptAssembler.SEEDREAM_SKIN))
    }

    /** RR-02 (docs/REGRESSION_REGISTRY.md): her freckles are never written away, in Seedream's caption or the labelled layout, styled or not. */
    @Test fun rr02FrecklesAreNeverRemovedInAnyLayout() {
        val freckledLook = look.copy(skin = "fair skin with light freckles")
        for (base in listOf(cafe, bathroom)) for (compact in listOf(true, false)) for (style in listOf<String?>(null, "CINEMATIC")) {
            val variant = base.copy(identity = freckledLook, compact = compact).let { if (style == null) it else it.copy(style = style) }
            val prompt = PhotoPromptAssembler.render(variant)
            assertFalse("compact=$compact style=$style: $prompt", Regex("(?i)freckle[- ]free|no freckles|without freckles").containsMatchIn(prompt))
        }
    }

    /** PHO-06 (audit 9.5.0): someone asked into the frame is in Seedream's caption; a frame without others reads as before. */
    @Test fun othersInTheFrameAreNamedOnSeedream() {
        val together = cafe.copy(cast = cafe.cast!!.copy(others = "her friend, a young woman with short red hair"))
        val prompt = PhotoPromptAssembler.render(together)
        assertTrue(prompt, prompt.contains("together with her friend, a young woman with short red hair"))
        assertFalse(PhotoPromptAssembler.render(cafe).contains("together with"))
        val mirrorWithFriend = PhotoPromptAssembler.render(bathroom.copy(cast = bathroom.cast!!.copy(others = "her friend")))
        assertFalse("a friend in the mirror shot: she is not alone", mirrorWithFriend.contains("she is alone"))
        assertTrue(PhotoPromptAssembler.render(bathroom).contains("she is alone"))
    }

    /** PHO-11 (audit 9.5.0): a long action keeps its main verb; a cut ends on a whole word. */
    @Test fun aLongActionKeepsWhatSheDoes() {
        val action = PhotoPromptAssembler.cap("standing at the stove and stirring a pot of borscht with a wooden spoon while the kettle starts to boil", 16)
        assertTrue(action, action.contains("stirring a pot of borscht"))
        assertFalse(action, action.endsWith(" while") || action.endsWith(" the"))
        assertEquals("a late pair is still cut whole", "parked cars along the wet street under the lamps",
            PhotoPromptAssembler.cap("parked cars along the wet street under the lamps and wet leaves", 10))
    }

    @Test fun aStyleTheUserNamedKeepsTheEarlierLayout() {
        val prompt = PhotoPromptAssembler.render(cafe.copy(style = "CINEMATIC"))
        assertTrue(prompt, prompt.startsWith("Subject: Character 3"))
        assertTrue(prompt, prompt.contains("Style: cinematic photograph"))
    }

    @Test fun seedreamPromptFixesGenderPlaceHeldAndMixedRefs() {
        assertFalse(PhotoPromptAssembler.REFERENCE_BINDING.contains("woman", ignoreCase = true))
        assertFalse(Regex("(?i)\\bher\\b").containsMatchIn(PhotoPromptAssembler.SEEDREAM_CAMERA))

        val livingRoom = spec(
            "SELFIE",
            VisualScene(
                location = "a living room",
                clothing = "a warm sweater",
                lighting = "daylight from a window",
                action = "taking a selfie",
                heldObjects = "held up in front of her",
            ),
            PhotoCast(others = "", takenBy = "SELF", composition = "chest-up selfie, camera at eye level", person = "a 22-year-old woman"),
            refs = listOf("IDENTITY_PRIMARY_FACE"),
        ).copy(freshScene = false, shotRelation = dev.flak.ai.domain.visual.ShotRelation.ANOTHER_FRAME)
        val livingPrompt = PhotoPromptAssembler.render(livingRoom)
        assertTrue(livingPrompt, livingPrompt.contains("in a living room"))
        assertFalse(livingPrompt, livingPrompt.contains("at a living room"))
        assertFalse(livingPrompt, livingPrompt.contains("holding held"))
        assertFalse(livingPrompt, livingPrompt.contains("A new frame of the same moment: another camera angle"))
        assertTrue(livingPrompt, livingPrompt.contains("natural human anatomy and proportions"))

        // Z3-01: mixed refs (identity + scene/user) fall back to the labelled layout with References: legend.
        val mixed = livingRoom.copy(referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "PREVIOUS_SHOT_SCENE_ONLY"))
        val mixedPrompt = PhotoPromptAssembler.render(mixed)
        assertTrue(mixedPrompt, mixedPrompt.startsWith("Subject: Character 3"))
        assertTrue(mixedPrompt, mixedPrompt.contains("References: 1=character identity, 2=previous scene only"))
    }
    @Test fun veniceNewPhotoCanvasKeepsSeedreamCompactModeAndBindsFaceIndex() {
        val withCanvas = bathroom.copy(referenceLabels = listOf("NEW_PHOTO_CANVAS", "IDENTITY_PRIMARY_FACE"))
        val prompt = PhotoPromptAssembler.render(withCanvas)
        assertTrue(prompt, prompt.startsWith("The same person as in reference image 2:"))
        assertTrue(prompt, prompt.contains("Candid iPhone mirror selfie"))
        assertTrue(prompt, prompt.contains(PhotoPromptAssembler.SEEDREAM_SKIN))
        assertFalse(prompt, prompt.startsWith("Subject:"))
    }

    @Test fun rearViewButtocksLeadsWithRearFramingAndOmitsMultiViewFacePreserve() {
        val rear = spec(
            "PORTRAIT",
            VisualScene(
                location = "her bedroom",
                clothing = "fitted blue jeans and a white top",
                lighting = "window light from the side",
                action = "standing by the window",
            ),
            PhotoCast(
                others = "",
                takenBy = "USER",
                composition = "three-quarter rear view from behind at hip level",
                faceInFrame = true,
                person = "a 23-year-old woman",
            ),
            refs = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE"),
        ).copy(currentRequest = "фото сідниць")
        val prompt = PhotoPromptAssembler.render(rear)
        assertTrue(prompt, prompt.contains("Candid iPhone rear-view photo"))
        assertFalse(prompt, prompt.contains("Preserve facial geometry"))
        assertTrue(prompt, prompt.contains("Framing: three-quarter rear view from behind at hip level"))
    }

    @Test fun rearViewWithFaceRefAndFaceHiddenBindsBodyAndToneWithoutOrphaningImage1() {
        val rearHidden = spec(
            "PORTRAIT",
            VisualScene(
                location = "her bedroom",
                clothing = "oversized sleep T-shirt bunched up at her lower back",
                lighting = "warm bedside lamp light",
                action = "standing beside the bed",
            ),
            PhotoCast(
                others = "",
                takenBy = "UNSEEN",
                composition = "three-quarter rear view from behind at hip level",
                faceInFrame = false,
                person = "a 23-year-old woman",
            ),
            refs = listOf("IDENTITY_PRIMARY_FACE"),
        ).copy(currentRequest = "Покажи попу голу")
        val prompt = PhotoPromptAssembler.render(rearHidden)
        assertTrue(prompt, prompt.startsWith(PhotoPromptAssembler.REFERENCE_BINDING_BODY_ONLY))
        assertFalse(prompt, prompt.contains("Preserve facial geometry"))
        assertFalse(prompt, Regex("(?i)\\b(no|not|never|without|avoid|don't)\\b").containsMatchIn(prompt))
        assertTrue(prompt, prompt.contains("Candid iPhone rear-view photo"))
    }

    @Test fun calendarDateInSceneTimeIsStrippedFromSeedreamCaption() {
        val dated = cafe.copy(scene = cafe.scene.copy(time = "Wednesday, 23 December 2026"))
        val datedPrompt = PhotoPromptAssembler.render(dated)
        assertFalse(datedPrompt, datedPrompt.contains("Wednesday") || datedPrompt.contains("December") || datedPrompt.contains("2026"))

        val tod = cafe.copy(scene = cafe.scene.copy(time = "early morning"))
        val todPrompt = PhotoPromptAssembler.render(tod)
        assertTrue(todPrompt, todPrompt.contains("early morning"))

        val morningSun = cafe.copy(scene = cafe.scene.copy(time = "morning sun"))
        assertTrue(PhotoPromptAssembler.render(morningSun).contains("morning sun"))

        val mixedDate = cafe.copy(scene = cafe.scene.copy(time = "early morning light, 23 December 2026"))
        assertFalse(PhotoPromptAssembler.render(mixedDate).contains("early morning light"))
    }

    @Test fun clothedCaptionAddsLivedInFabricAndLiveExpressionWithoutNegatives() {
        val clothed = cafe.copy(expression = "slight asymmetric half-smile with warm crinkles by the eyes")
        val clothedPrompt = PhotoPromptAssembler.render(clothed)
        assertTrue(clothedPrompt, clothedPrompt.contains("lived-in fabric with natural folds at bends"))
        assertTrue(clothedPrompt, clothedPrompt.contains("slight asymmetric half-smile"))
        assertFalse(clothedPrompt, Regex("(?i)\\b(no|not|never|without|avoid|don't)\\b").containsMatchIn(clothedPrompt))

        val undressed = cafe.copy(
            scene = cafe.scene.copy(clothing = "undressed under the running shower"),
            expression = "calm sideways glance",
        )
        val undressedPrompt = PhotoPromptAssembler.render(undressed)
        assertFalse(undressedPrompt, undressedPrompt.contains("lived-in fabric with natural folds"))
    }

    @Test fun unrequestedPhoneInHeldObjectsIsStrippedAndPoseFillerIsDeduplicated() {
        val photo = spec(
            "PORTRAIT",
            VisualScene(
                location = "living room by the window",
                clothing = "oversized cream knit sweater",
                lighting = "soft daylight",
                action = "standing by the window",
                posture = "standing, weight on her right leg, relaxed posture, natural stance",
                heldObjects = "her smartphone in her right hand",
            ),
            PhotoCast(others = "", takenBy = "USER", person = "a 22-year-old woman"),
            refs = listOf("IDENTITY_PRIMARY_FACE"),
        ).copy(currentRequest = "Покажи себе вдома")
        val prompt = PhotoPromptAssembler.render(photo)
        assertFalse("unrequested smartphone must be stripped: $prompt", prompt.contains("smartphone in her right hand"))
        assertFalse("duplicate standing verb must be dropped: $prompt", prompt.contains("standing by the window, standing,"))
        assertFalse("hollow filler must be dropped: $prompt", prompt.contains("relaxed posture") || prompt.contains("natural stance"))
    }
}
