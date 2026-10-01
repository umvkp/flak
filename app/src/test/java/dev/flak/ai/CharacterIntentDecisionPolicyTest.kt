package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import org.junit.Assert.*
import org.junit.Test

class CharacterIntentDecisionPolicyTest {
    private val context = RouterContext(ConversationType.CHARACTER, visualTopic = true, hasActiveImage = true, activeImageIsCharacter = true)
    private fun needs(text: String, ctx: RouterContext = context): Boolean =
        CharacterIntentDecisionPolicy.needsModel(MultimodalIntentRouter.route(text, ctx), ctx, text, false, false)

    @Test fun ordinaryProseDoesNotBuyAnImageDecision() {
        assertFalse(needs("Привіт, як минув день?"))
        assertFalse(needs("Test connection. Reply with one word."))
    }

    @Test fun worldAndContextualFollowUpsKeepSemanticDecision() {
        assertTrue(needs("Я біля дверей"))
        assertTrue(needs("Я в хаті вже"))
        assertTrue(needs("А тепер у парку"))
        assertTrue(needs("давай"))
        assertTrue(needs("Плечі навскіс, більше простору"))
        assertTrue(needs("From overhead, tighter crop"))
    }

    @Test fun pendingImageOperationKeepsSemanticDecision() {
        assertTrue(needs("Добре, продовжуй", context.copy(pendingCharacterPhoto = true)))
    }
}
