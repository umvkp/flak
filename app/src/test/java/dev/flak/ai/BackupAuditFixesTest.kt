package dev.flak.ai

import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.data.VisualSnapshot
import dev.flak.ai.domain.character.HISTORY_GAP_MS
import dev.flak.ai.domain.character.IdentitySet
import dev.flak.ai.domain.character.StateDelta
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.files.FileTools
import dev.flak.ai.domain.visual.OutfitContinuity
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.recentPhotoShots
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

    @Test fun poseWordsInCameraWordsRewritesTriggersAndKeepsVisibleScene() {
        val raw = JSONObject()
            .put("clothing", "naked under the running shower, towel removed")
            .put("composition", "shot from behind, exposed buttocks presenting for him")
            .put("posture", "standing in the shower, posing for the camera")
        val rewritten = PoseWords.inCameraWords(raw)
        assertEquals("undressed under the running shower, towel removed", rewritten.getString("clothing"))
        assertEquals("shot from behind, visible buttocks", rewritten.getString("composition"))
        assertEquals("standing in the shower", rewritten.getString("posture"))

        val preserved = PoseWords.inCameraWords(
            JSONObject()
                .put("clothing", "none, towel removed")
                .put("composition", "her bare back and the curve of her bottom visible")
                .put("posture", "no top"),
        )
        assertEquals("none, towel removed", preserved.getString("clothing"))
        assertEquals("her bare back and the curve of her bottom visible", preserved.getString("composition"))
        assertEquals("no top", preserved.getString("posture"))
    }

    @Test fun outfitContinuityGapEndedDetectsPauseBoundary() {
        val t0 = 1_000_000_000L
        assertFalse(OutfitContinuity.gapEnded(t0, listOf(t0 + 60_000L), t0 + 120_000L))
        assertTrue(OutfitContinuity.gapEnded(t0, listOf(t0 + HISTORY_GAP_MS + 1L), t0 + HISTORY_GAP_MS + 10_000L))
        assertTrue(OutfitContinuity.gapEnded(t0, emptyList(), t0 + HISTORY_GAP_MS))
    }

    @Test fun recentPhotoShotsExtractsDistinctSummaries() {
        val snapshots = listOf(
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m1",
                intent = "CHARACTER_PHOTO",
                context = JSONObject()
                    .put("photoType", "PORTRAIT")
                    .put("location", "grey fabric sofa in living room")
                    .put("clothing", "cream knit sweater")
                    .toString(),
                prompt = "Framing: chest-up selfie.\nExpression: soft smile.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m2",
                intent = "CHARACTER_PHOTO",
                context = JSONObject()
                    .put("photoType", "FULL_BODY")
                    .put("location", "bright kitchen counter")
                    .put("clothing", "oversized grey hoodie and leggings")
                    .toString(),
                prompt = "Composition: full-length candid shot from doorway.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m3",
                intent = "CHARACTER_PHOTO",
                context = JSONObject()
                    .put("photoType", "FULL_BODY")
                    .put("location", "bright kitchen counter")
                    .put("clothing", "oversized grey hoodie and leggings")
                    .toString(),
                prompt = "Composition: full-length candid shot from doorway.",
            ),
        )
        val shots = recentPhotoShots(snapshots, limit = 4)
        assertEquals(2, shots.size)
        assertTrue(shots[0].contains("PORTRAIT"))
        assertTrue(shots[0].contains("place: grey fabric sofa"))
        assertTrue(shots[0].contains("outfit: cream knit sweater"))
        assertTrue(shots[0].contains("framing: chest-up selfie"))
        assertTrue(shots[1].contains("FULL_BODY"))
        assertTrue(shots[1].contains("framing: full-length candid shot"))
    }
}
