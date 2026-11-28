package dev.flak.ai

import dev.flak.ai.data.Character
import dev.flak.ai.domain.character.PhotoDecision
import dev.flak.ai.domain.character.PhotoDecisionEngine
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.context.imageEventNote
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Contracts IMG-08 and IMG-10 (docs/BEHAVIOR_CONTRACTS.md). Pixel 10, 2026-10-14 (Character 1): two photos of her failed, the
 * second with its status unknown, and to «Киць яке фото ти кидала» she said «Та нічого я тобі не кидала». A photo is made
 * only on the user's request or their agreement to the character's offer (the user, 2026-10-14).
 */
class MediaConsentTest {
    private fun request() = PhotoRequest.from(JSONObject().put("photo_type", "PORTRAIT").put("scene_intent", "drinking coffee on the balcony")
        .put("purpose", "show the morning").toString())

    /** IMG-10. On every own-initiative level the character's photo waits for the user's agreement; the user's request makes it. */
    @Test fun theCharactersOwnPhotoWaitsForTheUsersAgreement() {
        listOf("RARE", "NATURAL", "FREQUENT", "CUSTOM").forEach { level ->
            val c = Character(id = "c-$level", name = "Character 2", photoAutonomy = level)
            val own = PhotoDecisionEngine.decide(c, request(), "Роби все на свій розсуд", emptyList(), 0)
            assertTrue("$level: $own", own is PhotoDecision.NoPhoto && own.offerable)
            assertTrue(PhotoDecisionEngine.decide(c, request(), "Скинь фото", emptyList(), 0, userAction = true) is PhotoDecision.Generate)
        }
    }

    private fun failed(kind: String, delivery: String, imageKind: String = "") = JSONObject().put("mode", "image").put("imageFailure", JSONObject()
        .put("kind", kind).put("remoteRequestState", delivery).put("intent", "CHARACTER_PHOTO").put("imageKind", imageKind)
        .put("originalIntent", "Скинь фото з душу")
        .put("request", JSONObject().put("photoType", "PORTRAIT")
            .put("scene", JSONObject().put("location", "small home bathroom").put("clothing", "a towel"))))

    /** IMG-08. The request may have reached the service before the connection broke: nobody knows whether it made the photo. */
    @Test fun anAttemptWhoseFateIsUnknownIsNeverToldAsNotSent() {
        val note = imageEventNote(emptyList(), failed("RecoveryRequired", "UNKNOWN"), "", null)
        assertTrue(note, note.contains("not known whether"))
        assertFalse(note, note.contains("No photo was actually sent"))
        assertTrue("which photo it was: $note", note.contains("Скинь фото з душу") && note.contains("small home bathroom") && note.contains("a towel"))
    }

    /** IMG-08. A refused photo: which photo it was, and that it was not sent. */
    @Test fun aRefusedPhotoSaysWhichPhotoItWasAndThatItWasNotSent() {
        val note = imageEventNote(emptyList(), failed("ProviderError", "PROVIDER_RESPONSE", "CONTENT_POLICY"), "", null)
        assertTrue(note, note.contains("Скинь фото з душу") && note.contains("small home bathroom"))
        assertTrue(note, note.contains("No photo was actually sent"))
        assertTrue(note, note.contains("content moderation"))
    }
}
