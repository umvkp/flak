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

    /**
     * Cost: a photo delivered once kept [RouterContext.hasActiveImage] true for the chat's whole life,
     * so every short line of a long companion chat bought a paid action decision. A short fragment is
     * a possible photo correction only while an image is among the recent turns.
     */
    @Test fun shortConversationWithoutARecentImageBuysNoDecision() {
        val old = context.copy(imageInRecentTurns = false, lastTurnWasImage = false)
        for (line in listOf("Добраніч, Юлю", "Сумую", "Цілую тебе", "Обіймаю", "Я втомився")) assertFalse(line, needs(line, old))
        val none = RouterContext(ConversationType.CHARACTER)
        assertFalse(needs("Добраніч, Юлю", none))
        // Right after a photo the same short fragment may correct it.
        assertTrue(needs("Ближче і в профіль", context.copy(imageInRecentTurns = true)))
        assertTrue(needs("Сумую", context.copy(imageInRecentTurns = true)))
        // A request to see the character never depends on an earlier photo.
        for (line in listOf("Хочу тебе побачити", "Покажись", "Як ти виглядаєш?", "А фото?")) assertTrue(line, needs(line, none))
    }
}
