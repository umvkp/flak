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
            val skin = caption.indexOf("real fine pores")
            val look = caption.indexOf("unedited iPhone")
            assertTrue(caption, caption.indexOf("23-year-old") in 0 until light && light < skin && skin < look)
            assertTrue(caption, caption.contains("authentic unretouched skin") && caption.contains("subtle under-eye creases"))
            assertFalse(caption, caption.contains("freckle-free") || caption.contains("even skin tone"))
            val words = caption.split(Regex("\\s+")).size
            assertTrue("caption of $words words: $caption", words in 25..155)
            for (label in listOf("Subject:", "Capture: SELFIE", "Style:", "Skin and anatomy:", "Current scene:", "28mm")) assertFalse(prompt, prompt.contains(label))
            // Seedream's whole prompt is the caption and one reference line: nothing negative in it.
            assertTrue(prompt, prompt.split(Regex("\\s+")).size <= 185)
            assertFalse(prompt, Regex("(?i)\\b(no|not|never|without|avoid|don't)\\b").containsMatchIn(prompt))
        }
    }

    @Test fun aFaceReferenceGivesItsFaceNotItsSkinTone() {
        val prompt = PhotoPromptAssembler.render(bathroom)
        assertTrue(prompt, prompt.contains("faint tonal variation"))
        assertFalse(prompt, prompt.contains("freckle-free") || prompt.contains("even skin tone"))
        // Her face reference comes first and decides who she is; no face, eye or hair colour words compete with it.
        assertTrue(prompt, prompt.startsWith(PhotoPromptAssembler.REFERENCE_BINDING))
        assertFalse(prompt, prompt.contains("skin tone, age"))
        assertFalse(prompt, Regex("(?i)\\b(blonde?|brunette|green eyes|grey-green)\\b").containsMatchIn(prompt))
        assertTrue(prompt, prompt.contains("authentic unretouched skin") && prompt.contains("subtle peach fuzz") && prompt.contains("individual eyebrow and hair strands") && prompt.contains("real fine pores") && prompt.contains("26mm smartphone wide lens, everyday background in focus") && prompt.contains("only the scene's own existing light") && prompt.contains("JPEG grain"))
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
        assertTrue(prompt, prompt.contains("her natural freckles"))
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
}
