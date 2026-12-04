package dev.flak.ai

import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.domain.character.IdentitySet
import dev.flak.ai.domain.character.StateDelta
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.files.FileTools
import dev.flak.ai.ui.chat.parseMermaidFlowchart
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAuditFixesTest {
    @Test fun moodUnchangedIsIgnoredOnParseAndDescribe() {
        for (ignored in listOf("unchanged", "UNCHANGED", "none", "null", "n/a", "same", "clear", "reset")) {
            val delta = StateDelta.parse(JSONObject().put("mood", ignored))
            assertNull("Expected null mood delta for $ignored", delta.mood)

            val snap = StateSnapshot.parse(JSONObject().put("mood", ignored).toString())
            assertEquals("calm", snap.mood)
            assertFalse(StateSnapshot(mood = ignored).describe().contains("mood:"))
        }
        assertEquals("playful", StateDelta.parse(JSONObject().put("mood", "playful")).mood)
        assertTrue(StateSnapshot(mood = "playful").describe().contains("mood: playful"))
    }

    @Test fun identitySetPrefersRealFaceOverGeneratedDefault() {
        val generatedDefault = CharacterReference(
            id = "gen-1",
            characterId = "char-1",
            path = "/tmp/gen.png",
            role = "PRIMARY",
            tags = ReferenceTag.json(listOf(ReferenceTag.FACE)),
            inDefaultSet = true,
            sortOrder = 0,
        )
        val realNonDefault = CharacterReference(
            id = "real-1",
            characterId = "char-1",
            path = "/tmp/real.jpg",
            role = "OTHER",
            tags = ReferenceTag.json(listOf(ReferenceTag.FACE)),
            inDefaultSet = false,
            sortOrder = 1,
        )
        val identity = IdentitySet.of(
            listOf(generatedDefault, realNonDefault),
            generated = { it.id == "gen-1" },
        )
        assertEquals("real-1", identity.primaryFace?.id)
    }

    @Test fun mermaidBlankNodeLabelDoesNotThrow() {
        val parsed = parseMermaidFlowchart("flowchart TD\nA[\" \"] --> B[x]")
        assertNotNull(parsed)
        assertEquals(2, parsed!!.layers.flatten().size)
    }

    @Test fun createFileToolSpecExplicitlyRequiresUserRequest() {
        val spec = FileTools.specs.first { it.name == FileTools.CREATE }
        assertTrue(spec.description.contains("Use ONLY when the user explicitly asks"))
        assertTrue(spec.description.contains("NEVER call proactively"))
    }
}
