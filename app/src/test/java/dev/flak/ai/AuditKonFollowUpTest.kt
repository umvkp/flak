package dev.flak.ai

import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.data.Autonomy
import dev.flak.ai.domain.proactive.ChatPulse
import dev.flak.ai.domain.proactive.ProactivePolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Audit 9.5.0 follow-ups that had a fix but no guard of their own (CTX-12 = KON-12). */
@RunWith(RobolectricTestRunner::class)
class AuditKonFollowUpTest {
    /**
     * CTX-12 / KON-12: «together in person» is the world's, never a word search; with her at home and him at work a second message of
     * hers may go (MAX_UNANSWERED = 2), and the local pre-gate holds it back only when they really are in one place.
     */
    @Test fun herSecondMessageGoesWhenTheyAreApart() {
        val apart = CharacterWorld(userLocation = "at work in the office", characterLocation = "at home in her flat")
        assertFalse("apart is not together", apart.together("Ann"))
        val pulse = ChatPulse(lastUserAt = 100L, lastMessageAt = 200L, unanswered = 1, sentToday = 1, lastConsideredAt = 0L)
        assertFalse("apart, her second message is considered", ProactivePolicy.shouldSkipLocally(Autonomy.NORMAL.name, pulse, StateSnapshot(), false, apart.together("Ann")))
        val shared = CharacterWorld(sharedLocation = "her flat, on the sofa")
        assertTrue(shared.together("Ann"))
        assertTrue("side by side, no second text", ProactivePolicy.shouldSkipLocally(Autonomy.NORMAL.name, pulse, StateSnapshot(), false, shared.together("Ann")))
        assertFalse("no world at all is not together", CharacterWorld.parse(null).together("Ann"))
    }
}
