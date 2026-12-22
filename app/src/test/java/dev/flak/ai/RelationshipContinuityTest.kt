package dev.flak.ai

import dev.flak.ai.domain.character.EmotionalEpisode
import dev.flak.ai.domain.character.Relationship
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RelationshipContinuityTest {
    private val hour = 3_600_000L
    private fun reload(r: Relationship) = Relationship.parse(r.toJson().toString())

    @Test fun timeAloneReturnsTheSameTrustAcrossRestarts() {
        val hurt = Relationship(trust = 0.35, tension = 0.7, strain = 0.30)
        var often = hurt
        repeat(48) { often = reload(often.decay(hour, hasUnrepairedRupture = true)) }
        val once = hurt.decay(48 * hour, hasUnrepairedRupture = true)
        assertEquals(once.trust, often.trust, 1e-8)
        assertEquals(once.tension, often.tension, 1e-8)
        assertTrue(often.trust <= 0.50)
        assertTrue(often.decay(48 * hour).trust > 0.64)
    }

    @Test fun manyPositiveReadingsInOneConversationDoNotInstantlyBuildFullTrust() {
        val gain = JSONObject().put("trust", 0.1).put("closeness", 0.1)
        var r = Relationship()
        repeat(20) { r = reload(r.nudge(gain, now = hour + it * 1000L)) }
        assertTrue(r.trust in 0.49..0.51)
        assertTrue(r.closeness in 0.29..0.31)
        assertTrue(r.nudge(gain, now = 25 * hour).trust > r.trust + 0.09)
        val hurt = r.nudge(JSONObject().put("trust", -0.1).put("tension", 0.1), now = hour + 21000)
        assertEquals(r.trust, hurt.nudge(JSONObject().put("tension", -0.1), now = hour + 22000).trust, 1e-8)
    }

    @Test fun shortBurstsBuildFamiliarityMoreSlowlyThanReturningOverDays() {
        val r = Relationship()
        assertTrue(r.afterInteraction(3000L).familiarity < r.afterInteraction(24 * hour).familiarity)
        assertEquals(r.trust, r.afterInteraction(24 * hour).trust, 0.0)
    }

    @Test fun genericApologyAddressesTheRightConversation() {
        fun hurt(chat: String) = EmotionalEpisode(id = chat, kind = "RUPTURE", topic = "delay", summary = "late", conversationId = chat)
        val first = EmotionalEpisode.merge(listOf(hurt("a")), listOf(hurt("b")), hour, "b", false)
        val next = EmotionalEpisode.merge(first, listOf(EmotionalEpisode(id = "repair", kind = "REPAIR", topic = "apology", summary = "sorry")), 2 * hour, "a", false)
        assertTrue(next.first { it.conversationId == "a" && it.kind == "RUPTURE" }.repaired)
        assertFalse(next.first { it.conversationId == "b" }.repaired)
    }
}
