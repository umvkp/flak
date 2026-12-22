package dev.flak.ai

import dev.flak.ai.domain.character.CharacterLife
import dev.flak.ai.domain.character.CharacterProfile
import org.junit.Assert.*
import org.junit.Test

class CharacterLifeTest {
    @Test fun optionalProfileDataRoundTripsAndOlderProfilesRemainUnset() {
        val old = CharacterProfile.parse("{}")
        assertFalse(old.shortMessages)
        assertFalse(old.toJson().has("life"))
        val c = old.copy(stateAnalysis = "detailed", life = CharacterLife("cycling", "Olia", "2027-01-06 lunch", "loft", "scarf"), shortMessages = true)
        assertEquals(c, CharacterProfile.parse(c.toJson().toString()))
    }

    @Test fun closeFriendsAndCouplesDoNotReceiveAutomaticRomanticPhotoDirection() {
        val neutral = dev.flak.ai.domain.character.StateSnapshot()
        for (label in listOf("friend", "spouse", "colleague", "partner")) {
            val moment = dev.flak.ai.domain.character.CharacterMoment(neutral,
                dev.flak.ai.domain.character.Relationship(label = label, closeness = 0.95), null)
            assertEquals("", moment.photoDirection())
            assertTrue(moment.copy(feelings = neutral.copy(irritation = 0.7)).photoDirection().contains("restrained"))
            assertEquals("", moment.copy(feelings = neutral.copy(willingness = "declining", mood = "warm")).photoDirection())
        }
    }

    @Test fun photoBriefAndFrameAgreeOnReconciliationAndPersonalSpace() {
        val state = dev.flak.ai.domain.character.state.EngineState(now = 1000, hurt = 0.6, recoveringUntil = 2000)
        val moment = dev.flak.ai.domain.character.CharacterMoment(
            dev.flak.ai.domain.character.StateSnapshot(irritation = 0.6, enthusiasm = 0.9),
            dev.flak.ai.domain.character.Relationship(tension = 0.5), state)
        assertTrue(moment.expression().contains("softening"))
        assertTrue(moment.photoDirection().contains(moment.expression()))
        val calm = moment.copy(feelings = moment.feelings.copy(irritation = 0.0, willingness = "declining"),
            relationship = dev.flak.ai.domain.character.Relationship(), body = state.copy(hurt = 0.0, recoveringUntil = 0))
        assertEquals("", calm.expression())
        assertEquals("", calm.photoDirection())
    }
}
