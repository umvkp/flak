package dev.flak.ai

import dev.flak.ai.data.Character
import dev.flak.ai.data.CharacterReference
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.appearanceLines
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.character.characterVideoInput
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.ui.chat.PromptInspection
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CharacterVideoInputTest {
    private val character = Character(id = "y", name = "Character 2", canon = "Зелені очі. Веснянки на щоках.",
        visualIdentity = VisualIdentity(defaultAppearance = "Natural red hair and freckles").toJson().toString())
    private val refs = listOf(
        CharacterReference(id = "face", characterId = "y", path = "/test/face.png", role = "PRIMARY"),
        CharacterReference(id = "body", characterId = "y", path = "/test/body.png", role = "BODY"),
        CharacterReference(id = "off", characterId = "y", path = "/test/off.png", enabled = false),
    )
    private val imageVideo = ModelInfo.parse("""{"id":"video","_api":"videos","architecture":{"input_modalities":["text","image"],"output_modalities":["video"]},"supported_durations":[4]}""")
    private val textVideo = ModelInfo.parse("""{"id":"video","_api":"videos","supported_durations":[4]}""")

    @Test fun textToVideoKeepsAppearanceAndActiveReferences() {
        val input = characterVideoInput(character, "Зніми коротке відео на вулиці", refs, imageVideo)
        assertTrue(input.prompt.contains("Natural red hair and freckles"))
        // Canon and biography can contain private chat facts; only the visual profile is exported.
        assertFalse(input.prompt.contains("Зелені очі"))
        assertTrue(input.prompt.contains("Зніми коротке відео на вулиці"))
        // Z3-04 (audit 9.5.0): a dressed street video takes her face; her figure reference only for a frame that shows her figure.
        assertEquals(listOf("face"), input.references.map { it.id })
        assertEquals("INPUT_REFERENCES", input.transport)
        assertFalse(input.prompt.contains("off.png"))
    }

    @Test fun photoThenVideoUsesSameStableAppearanceWithoutPreviousGeneratedShot() {
        val first = characterVideoInput(character, "Character 2 йде кімнатою", refs, imageVideo)
        val second = characterVideoInput(character, "Тепер виходить на вулицю", refs, imageVideo)
        assertEquals(first.references.map { it.id }, second.references.map { it.id })
        assertTrue(first.prompt.contains("Natural red hair and freckles"))
        assertTrue(second.prompt.contains("Natural red hair and freckles"))
    }

    @Test fun textOnlyVideoFallsBackToAppearanceWithoutPretendingToSendPhotos() {
        val input = characterVideoInput(character, "Скажи привіт на відео", refs, textVideo)
        assertTrue(input.prompt.contains("Natural red hair and freckles"))
        assertEquals("TEXT", input.transport)
        assertTrue(input.references.isEmpty())
    }

    @Test fun textOnlyVideoWithoutAppearanceDoesNotInventACharacter() {
        val blank = character.copy(canon = "", visualIdentity = "{}")
        assertThrows(IllegalStateException::class.java) {
            characterVideoInput(blank, "Зніми відео", refs, textVideo)
        }
    }

    @Test fun firstFrameOnlyModelUsesFrameTransportAndRejectsSilentReferenceLoss() {
        val frameOnly = ModelInfo.parse("""{"id":"frame","_api":"videos","architecture":{"input_modalities":["text","image"],"output_modalities":["video"]},"supported_frame_images":["first_frame"],"supported_durations":[4]}""")
        val single = characterVideoInput(character, "Іди вулицею", refs.take(1), frameOnly)
        assertEquals("FIRST_FRAME", single.transport)
        assertEquals(listOf("face"), single.references.map { it.id })
        // Pixel 10 RC11: every OpenRouter video model is first-frame only, so a character with
        // several references could not get any video. Its PRIMARY reference is the frame.
        val several = characterVideoInput(character, "Іди вулицею", refs, frameOnly)
        assertEquals("FIRST_FRAME", several.transport)
        assertEquals(listOf("face"), several.references.map { it.id })
        // An image attached to this request competes with the character's frame: refused, not dropped.
        assertThrows(IllegalStateException::class.java) {
            characterVideoInput(character, "Іди вулицею", refs, frameOnly, currentReferences = listOf("image/png|/test/scene.png"))
        }
    }

    @Test fun videoPromptInspectorShowsExactlyThePersistedProviderPrompt() {
        val input = characterVideoInput(character, "Зніми коротке відео", refs, imageVideo)
        val meta = JSONObject().put("videoRequest", "Зніми коротке відео")
            .put("videoPrompt", input.prompt).put("videoReferenceCount", input.references.size)
        val inspection = PromptInspection.fromVideo(meta)!!
        assertEquals(input.prompt, inspection.final)
        assertEquals("Зніми коротке відео", inspection.original)
        assertEquals(1, inspection.referenceCount)
    }

    /** Z3-04 (audit 9.5.0, the owner 2026-12-10): the photo's choice and order stand; a figure reference goes with a figure frame. */
    @Test fun theReferencesKeepThePhotosChoiceAndOrder() {
        val chosen = listOf(CharacterReference(id = "real", characterId = "y", path = "/test/real.png", role = "FACE"),
            CharacterReference(id = "made", characterId = "y", path = "/test/made.png", role = "PRIMARY"))
        assertEquals("a real face the photo put first stays first", listOf("real", "made"), characterVideoInput(character, "Іди вулицею", chosen, imageVideo).references.map { it.id })
        assertEquals(listOf("face", "body"), characterVideoInput(character, "Зніми відео, де ти гола в душі", refs, imageVideo).references.map { it.id })
    }

    @Test fun characterPhotoAndRepeatDoNotDropAppearanceWhenFaceReferenceExists() {
        val identity = VisualIdentity.parse(character.visualIdentity)
        fun prompt() = CharacterImagePromptCompiler.compile(identity, VisualScene(), StateSnapshot(),
            PhotoRequest("PORTRAIT", "", "standing outdoors", null, null, true), emptyList(), "",
            name = character.name, hasReferences = true, fallbackAppearance = appearanceLines(character)).first
        repeat(2) {
            assertTrue(prompt().contains("Appearance: Natural red hair and freckles"))
            assertTrue(prompt().contains("Зелені очі"))
            assertTrue(prompt().contains("standing outdoors"))
        }
    }

    @Test fun structuredHairFieldReachesThePhotoPrompt() {
        val identity = VisualIdentity(face = "oval face", hair = "short copper hair")
        val prompt = CharacterImagePromptCompiler.compile(identity, VisualScene(), StateSnapshot(),
            PhotoRequest("PORTRAIT", "", "standing outdoors", null, null, true), emptyList(), "",
            name = character.name, hasReferences = true).first
        assertTrue(prompt.contains("oval face"))
        assertTrue(prompt.contains("short copper hair"))
    }

    /** VIDEO-03: the request is the scene the video shows, never a line she reads aloud. */
    @Test fun theRequestIsTheSceneNotHerLine() {
        val prompt = characterVideoInput(character, "Анюш, зніми відео як ти лежиш на ліжку і посміхаєшся", refs, imageVideo).prompt
        assertFalse(prompt.contains("Current request:"))
        assertTrue(prompt.contains("Scene asked for (what the video shows, not words to be spoken): Анюш, зніми відео як ти лежиш на ліжку і посміхаєшся"))
        assertTrue(prompt.contains("Speech: she says only what this description asks her to say; she never reads the description aloud."))
    }

    @Test fun outboundPhotoPacketKeepsCurrentRequestReferencesAndShortSceneButNotPrivateDesignSections() {
        val visualCanon = JSONObject().put("character_design", JSONObject()
            .put("face", JSONObject().put("face_shape", "oval face"))
            .put("scene", JSONObject().put("private_chat_fact", "PRIVATE_CHAT_SENTINEL"))
            .put("prompt_anchor", JSONObject().put("short_identity_description", "oval face and green eyes")
                .put("short_outfit_description", "PRIVATE_OUTFIT_SENTINEL"))).toString()
        val prompt = characterPhotoInput(
            name = "Character 2", identity = VisualIdentity(visualCanon = visualCanon),
            scene = VisualScene(location = "garden", action = "reading"),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "Зроби фото в саду", referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE"),
            freshScene = false, shotRelation = ShotRelation.UNSPECIFIED, style = "RAW_PHONE",
            natural = true, avoid = emptyList(),
        )
        assertTrue(prompt.contains("Current request: Зроби фото в саду"))
        assertTrue(prompt.contains("References: 1=character identity, 2=character identity"))
        assertTrue(prompt.contains("oval face and green eyes"))
        assertTrue(prompt.contains("place: garden"))
        assertFalse(prompt.contains("PRIVATE_CHAT_SENTINEL"))
        assertFalse(prompt.contains("PRIVATE_OUTFIT_SENTINEL"))
        assertFalse(prompt.contains("character_design"))
        // Compact budget: the packet carries the full device-proven instruction lines (identity
        // lock, capture guidance, style, continuity) but never the 15k visual JSON or private data.
        assertTrue(prompt.length < 1600)
    }
}
