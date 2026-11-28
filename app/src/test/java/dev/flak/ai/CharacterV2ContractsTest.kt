package dev.flak.ai

import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.ImageRoutingMode
import dev.flak.ai.data.Message
import dev.flak.ai.domain.character.CharacterMemoryAuthority
import dev.flak.ai.domain.character.MemoryCandidate
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.context.imageEventNote
import dev.flak.ai.domain.visual.ImageReferentResolver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CharacterV2ContractsTest {
    @Test fun ordinalReferentsMatchWordsRatherThanSubstringsInsidePortrait() {
        assertFalse(ImageReferentResolver.hasTargetedReference("Зроби портрет"))
        assertNull(ImageReferentResolver.select("Зроби портрет", null, emptyList(), emptyList()).primary)
    }

    @Test fun freshModeIsPrimaryAndLegacyGeneratorMigratesWithoutCopyingThePrimaryId() {
        assertEquals(ImageRoutingMode.PRIMARY_MODEL, ImageRoutingMode.effective(ChatConfig(), null, emptyMap()))
        assertEquals(ImageRoutingMode.SEPARATE_GENERATOR, ImageRoutingMode.effective(ChatConfig(imageModel = "p|legacy"), null, emptyMap()))
        assertEquals(ImageRoutingMode.SEPARATE_GENERATOR, ImageRoutingMode.effective(ChatConfig(), "p|owner", emptyMap()))
        val settings = mapOf("imageModel" to "p|legacy", ImageRoutingMode.KEY to ImageRoutingMode.PRIMARY_MODEL.name)
        assertEquals(ImageRoutingMode.PRIMARY_MODEL, ImageRoutingMode.effective(ChatConfig(), null, settings))
        assertEquals(ImageRoutingMode.NONE, ImageRoutingMode.effective(ChatConfig(imageRoutingMode = ImageRoutingMode.NONE.name, imageModel = "p|saved"), null, settings))
        assertEquals("p|saved", ChatConfig.parse(ChatConfig(imageRoutingMode = ImageRoutingMode.PRIMARY_MODEL.name, imageModel = "p|saved").toJson()).imageModel)
    }

    @Test fun explicitUserWorldSupersedesOldPlaceAndSurvivesSerialization() {
        val outside = CharacterWorld().applyUserDelta(JSONObject().put("subject", "USER").put("location", "outside apartment").put("source_quote", "я під дверима"), "я під дверима", "u1", 1)
        val inside = outside.applyUserDelta(JSONObject().put("subject", "USER").put("location", "inside apartment").put("source_quote", "Я в хаті вже"), "Я в хаті вже", "u2", 2)
        assertEquals("inside apartment", inside.userLocation)
        assertEquals("u2", inside.sourceMessageId)
        assertFalse(inside.toJson().contains("outside apartment"))
        assertEquals(inside, CharacterWorld.parse(inside.toJson()))
        assertEquals(inside, inside.applyUserDelta(JSONObject().put("subject", "USER").put("location", "corridor").put("source_quote", "corridor"), "Інша репліка", "u3"))
    }

    @Test fun assistantProseAndCompilerMetadataCannotBecomeDurableMemoryOrScene() {
        val prose = Message(conversationId = "c", role = "assistant", text = "I'm in bed by a warm lamp with a mug")
        val user = Message(conversationId = "c", role = "user", text = "Гарне фото")
        assertNull(CharacterMemoryAuthority.source(MemoryCandidate("Character always holds a mug", "EVENT", "CONFIRMED", 5, "warm lamp"), listOf(prose, user)))
        assertEquals(user.id, CharacterMemoryAuthority.source(MemoryCandidate("User liked the photo", "EVENT", "CONFIRMED", 3, "Гарне фото"), listOf(prose, user))?.id)
        val note = imageEventNote(listOf("image/png|delivered"), JSONObject().put("visual", JSONObject().put("prompt", "mug and lamp")), "I'm in bed by a warm lamp with a mug", null)
        assertTrue(note.contains("successful photo"))
        assertFalse(note.contains("mug"))
        assertFalse(note.contains("lamp"))
    }
}
