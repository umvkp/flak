package dev.flak.ai

import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T2 (the user, 2026-12-03): the character's everyday photo opens with one caption of a real phone photo —
 * [Shot + Subject], [Light + Context/Background], [Skin & Hair], [Camera look] — and no spec-sheet labels for what it already says.
 */
class PhonePhotoCaptionTest {
    private val dasha = VisualIdentity(
        face = "oval face, slightly upturned nose, full lips, small mole above her left eyebrow",
        hair = "shoulder-length dark-blonde hair with darker roots",
        eyes = "grey-green eyes",
        body = "slim, 168 cm",
    )

    private fun spec(type: String, scene: VisualScene, cast: PhotoCast, refs: List<String> = emptyList()) = PhotoShotSpec(
        name = "Dasha",
        identity = dasha,
        scene = scene,
        request = PhotoRequest(type, "show the moment", "", null, null, true),
        currentRequest = "",
        referenceLabels = refs,
        freshScene = true,
        natural = true,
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
            val caption = prompt.lineSequence().first()
            assertTrue(caption, caption.startsWith("iPhone 15 Pro front-camera selfie of Dasha") || caption.startsWith("iPhone 15 Pro mirror selfie of Dasha"))
            // [Shot + Subject] → [Light + Context/Background] → [Skin & Hair] → [Camera look]
            val light = caption.indexOf(s.scene.lighting.removePrefix("a ").split(" ").take(2).joinToString(" "))
            val skin = caption.indexOf("visible pores")
            val look = caption.indexOf("raw unedited photo")
            assertTrue(caption, caption.indexOf("23-year-old") in 0 until light && light < skin && skin < look)
            assertTrue(caption, caption.contains("one skin tone face to body"))
            val words = caption.split(Regex("\\s+")).size
            assertTrue("caption of $words words: $caption", words in 25..48)
            for (label in listOf("Subject:", "Capture: SELFIE", "Style:", "Skin and anatomy:", "Current scene:", "28mm")) assertFalse(prompt, prompt.contains(label))
        }
    }

    @Test fun aFaceReferenceGivesItsFaceNotItsSkinTone() {
        val prompt = PhotoPromptAssembler.render(bathroom)
        assertTrue(prompt, prompt.contains("Same person as the face references (face structure, eyes, age)"))
        assertFalse(prompt, prompt.contains("eyes, skin tone, age"))
    }

    @Test fun aStyleTheUserNamedKeepsTheEarlierLayout() {
        val prompt = PhotoPromptAssembler.render(cafe.copy(style = "CINEMATIC"))
        assertTrue(prompt, prompt.startsWith("Subject: Dasha"))
        assertTrue(prompt, prompt.contains("Style: cinematic photograph"))
    }
}
