package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import org.junit.Assert.*
import org.junit.Test

class CharacterIntentDecisionPolicyTest {
    /** Right after a photo of the character. */
    private val context = RouterContext(ConversationType.CHARACTER, visualTopic = true, hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true)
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
     * a possible photo correction only right after the photo; once the character answered in words, it
     * answers that line (semantic audit, 2026-10-12: up to 16 messages after a photo bought decisions).
     */
    @Test fun shortConversationWithoutARecentImageBuysNoDecision() {
        val old = context.copy(lastTurnWasImage = false, visualTopic = false)
        for (line in listOf("Добраніч, Юлю", "Сумую", "Цілую тебе", "Обіймаю", "Я втомився")) assertFalse(line, needs(line, old))
        val none = RouterContext(ConversationType.CHARACTER)
        assertFalse(needs("Добраніч, Юлю", none))
        // Right after a photo the same short fragment may correct it.
        assertTrue(needs("Ближче і в профіль", context))
        assertTrue(needs("Сумую", context))
        // A photo a few turns back, the character has answered since: the fragment answers that line.
        val since = context.copy(lastTurnWasImage = false)
        for (line in listOf("Увімкни в мене камеру", "Ти маєш доступ до камери", "А зараз?", "Встав свої трусики мені в рот")) assertFalse(line, needs(line, since))
        // A request to see the character never depends on an earlier photo.
        for (line in listOf("Хочу тебе побачити", "Покажись", "Як ти виглядаєш?", "А фото?")) assertTrue(line, needs(line, none))
    }

    /** «Зай ти в чому зараз?» (Pixel 10, 2026-10-12) bought a 3.9 s decision as if it named a place; it asks what she wears. */
    @Test fun askingWhatSheWearsIsNoPlace() {
        val none = RouterContext(ConversationType.CHARACTER)
        for (line in listOf("Зай ти в чому зараз?", "А ти в чому?", "Ты в чём сейчас?")) assertFalse(line, needs(line, none))
        for (line in listOf("Я в парку", "Ти в ліжку?")) assertTrue(line, needs(line, none))
        // A request to see what she wears still asks.
        assertTrue(needs("Покажи, в чому ти зараз", none))
    }
}
