package dev.flak.ai

import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.character.personWithoutName
import dev.flak.ai.domain.character.withSavedAge
import dev.flak.ai.domain.visual.GeneratorEnglish
import dev.flak.ai.domain.visual.ShotRelation
import org.junit.Assert.*
import org.junit.Test

/**
 * IMG-118 (the user on Pixel 10, 2026-11-12, of 8.5.9's photos 11:52 and 11:53: «якість фото жахлива всі фото аішні з спотвореними
 * обличчями а також персонаж 7 пишу кирилицею», then «даю» to the three changes): the prompt of 11:52 replayed through the builder.
 */
class PhotoPromptLatinTest {
    private val legend = "Reference images, in order: 1: Персонаж 7's face — the identity to keep exactly, not its clothes or any freckles."

    private fun selfie(currentRequest: String, person: String = "Персонаж 7, a young adult woman", type: String = "SELFIE", brief: Boolean = true, age: Int? = null) = characterPhotoInput(
        name = "Персонаж 7",
        identity = VisualIdentity(eyes = "green", skin = "natural", body = "slim"),
        scene = VisualScene(location = "A workplace changing room, lockers and a bench along the wall", clothing = "a fitted top and trousers"),
        request = PhotoRequest(type, "", "She is now in the changing room at work, taking a quick selfie before her client arrives", null, null, true),
        currentRequest = currentRequest, referenceLabels = listOf("IDENTITY_PRIMARY_FACE"), freshScene = false, shotRelation = ShotRelation.UNSPECIFIED,
        style = "RAW_PHONE", natural = true, avoid = emptyList(), legend = legend,
        cast = PhotoCast(others = "", takenBy = "SELF", composition = "waist-up framing, the changing room's lockers and hangers visible behind her", person = person)
            .takeIf { brief },
        age = age,
    )

    @Test fun herNameIsSaidOnceAndInLatinLetters() {
        val prompt = selfie("Ну давай зай")
        // 11:52: «Subject: Персонаж 7, Персонаж 7, a young adult woman» — the brief's «who she is» began with her name.
        assertTrue(prompt, prompt.startsWith("Subject: Personazh 7, a young adult woman — her face exactly as in the face references"))
        assertTrue(prompt, prompt.contains("1: Personazh 7's face — the identity to keep exactly"))
        assertTrue(prompt, prompt.contains("Only Personazh 7 is in the photo."))
        assertEquals("said once in the Subject", 1, Regex("Personazh 7").findAll(prompt.lines().first()).count())
    }

    @Test fun theUsersCyrillicWordsAreNotSentAndTheBriefsEnglishIs() {
        val prompt = selfie("Ну давай зай")
        assertFalse("no Cyrillic in what the generator gets: $prompt", GeneratorEnglish.cyrillic(prompt))
        assertFalse(prompt, prompt.contains("Current request:"))
        assertTrue("the brief's English of the request stays: $prompt", prompt.contains("taking a quick selfie before her client arrives"))
        // Words written in English are the user's as typed, as before.
        assertTrue(selfie("Send me a selfie from work").contains("Current request: Send me a selfie from work\n"))
        // The user's words still decide the camera height for someone else's photo, though they are not sent.
        val below = selfie("Сфоткай мене знизу", type = "PORTRAIT")
        assertFalse(below, below.contains("Camera height: her eye level or lower"))
        assertTrue(selfie("Сфоткай мене", type = "PORTRAIT").contains("Camera height: her eye level or lower, never above her."))
    }

    @Test fun withoutABriefTheUsersWordsAreTheOnlyRequestAndGoAsTyped() {
        // No brief, nothing says the request in English: dropping the words would lose it (the plain fallback of an unparsable brief).
        val prompt = selfie("Скинь фото в червоній сукні", brief = false)
        assertTrue(prompt, prompt.contains("Current request: Скинь фото в червоній сукні\n"))
        assertTrue("her name is Latin still: $prompt", prompt.startsWith("Subject: Personazh 7 —"))
        // A brief that answered but said nothing of this photo (no composition, moment or change) carries nothing either.
        val empty = characterPhotoInput(name = "Персонаж 7", identity = VisualIdentity(), scene = VisualScene(location = "home"),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true), currentRequest = "Скинь фото в червоній сукні", referenceLabels = emptyList(),
            freshScene = false, shotRelation = ShotRelation.UNSPECIFIED, style = "RAW_PHONE", natural = true, avoid = emptyList(),
            cast = PhotoCast(others = "", takenBy = "USER"))
        assertTrue(empty, empty.contains("Current request: Скинь фото в червоній сукні\n"))
    }

    @Test fun aSelfieIsLevelWithHerEyesWithNoWideAngle() {
        val prompt = selfie("Ну давай зай")
        val camera = prompt.lines().first { it.startsWith("Camera:") }
        assertTrue(camera, camera.contains("the front camera at eye level in front of her: chest-up portrait with natural head-to-shoulder proportions and natural lens perspective"))
        assertTrue(camera, camera.contains("looking into the lens or at the screen"))
        assertTrue(camera, camera.contains("never a view of her from above, from the side, from behind or from a distance"))
        // The phone is still said only by the Capture line and the never-clause (IMG-57/72).
        assertFalse(camera, camera.contains("phone lens"))
        assertEquals(PhotoCapture.SELFIE, PhotoRequest("SELFIE", "", "", null, null, true).capture)
    }

    @Test fun whoSheIsLosesOnlyHerNameAtItsStart() {
        assertEquals("a young adult woman", personWithoutName("Персонаж 7, a young adult woman", "Персонаж 7"))
        assertEquals("a young adult woman", personWithoutName("Personazh 7 — a young adult woman", "Персонаж 7"))
        assertEquals("a young adult woman", personWithoutName("a young adult woman", "Персонаж 7"))
        assertEquals("", personWithoutName("Персонаж 7", "Персонаж 7"))
        // A longer word that only starts with her name is no name.
        assertEquals("Mirabelle-like, a woman", personWithoutName("Mirabelle-like, a woman", "Mira"))
    }

    /**
     * IMG-138 (the user, 2026-11-15: «дозволяю», «міняй як потрібно»): Venice drew the character younger than her face reference beside «a young
     * adult woman»; with her saved age the Subject says the age itself. No saved age leaves the brief's words as they were.
     */
    @Test fun herSavedAgeIsTheSubjectsAge() {
        assertTrue(selfie("Скинь фото", age = 21).startsWith("Subject: Personazh 7, a 21-year-old woman — her face exactly as in the face references"))
        assertTrue(selfie("Скинь фото").startsWith("Subject: Personazh 7, a young adult woman — "))
        assertTrue(selfie("Скинь фото", brief = false, age = 21).startsWith("Subject: Personazh 7, 21 years old — "))
        assertEquals("a 27-year-old woman", withSavedAge("a young woman", 27))
        assertEquals("a 30-year-old man", withSavedAge("a young adult male", 30))
        assertEquals("a 19-year-old man", withSavedAge("a young boy", 19))
        assertEquals("a tall redhead, 24 years old", withSavedAge("a tall redhead", 24))
        assertEquals("a young adult woman", withSavedAge("a young adult woman", null))
    }

    /** IMG-137: water is said where it runs onto her, never in a dry frame («без нерелевантних деталей», the user, 2026-11-15). */
    @Test fun aDryFrameSaysNothingOfWater() {
        val dry = selfie("Скинь фото")
        assertFalse(dry, dry.contains("water", ignoreCase = true))
        assertTrue(dry, dry.contains("hair in separate strands with light flyaways; fabric with its weave, seams and creases; correct human anatomy and hands"))
        val wet = dev.flak.ai.domain.character.CharacterImagePromptCompiler.body(freckles = false, water = true)
        assertTrue(wet, wet.contains("water, wherever there is any, comes only from its real source"))
        // MATERIALS is now the start of WATER_MATERIALS: the short form must still say the water, not cut it off (IMG-133's order).
        val short = dev.flak.ai.domain.character.CharacterImagePromptCompiler.compact(wet)
        assertTrue(short, short.contains("water only from its real source"))
        assertFalse(short, short.contains("fabric with its weave"))
    }
}
