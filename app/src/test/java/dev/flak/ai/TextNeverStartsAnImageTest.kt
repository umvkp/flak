package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.HiddenBlocks
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import org.junit.Assert.*
import org.junit.Test

/**
 * Extra direction 11 (FlaK 3.0): an ordinary text turn must never start a paid Seedream request,
 * also right after a character photo, in uk/ru/en; and FlaK's service blocks never reach the
 * visible reply. Positive controls keep the real requests routing.
 */
class TextNeverStartsAnImageTest {
    private val afterPhoto = RouterContext(ConversationType.CHARACTER, characterName = "Character 2", hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true)
    private val character = RouterContext(ConversationType.CHARACTER, characterName = "Character 2")
    private fun intent(text: String, ctx: RouterContext) = MultimodalIntentRouter.route(text, ctx).intent
    /** A paid image starts only on a direct route; anything else is the text model's decision. */
    private fun starts(text: String, ctx: RouterContext) = MultimodalIntentRouter.route(text, ctx).let { it.direct && it.intent != ImageIntent.TEXT_RESPONSE }

    @Test fun ordinaryTextAfterAPhotoStaysText() {
        listOf(
            "дякую, дуже гарно", "ти така гарна на цьому фото", "як пройшов твій день?", "я сьогодні втомився",
            "розкажи мені щось цікаве", "що будеш робити ввечері?", "мені подобається твоя усмішка",
            "ти знаєш, я вчора фотографувався на паспорт", "я бачив твоє фото, класне", "а де це знімали?",
            "спасибо, очень красиво", "как прошёл твой день?", "мне нравится это фото",
            "thanks, that's lovely", "how was your day?", "where was this taken?", "I love that photo",
            "не треба фото, просто поговоримо", "не скидай фото, давай просто поговоримо",
        ).map { it to afterPhoto }.plus(listOf("доброго ранку", "як ти?", "я скучив", "what are you doing?", "я вчора фотографувався на паспорт").map { it to character })
            .filter { (text, ctx) -> starts(text, ctx) }
            .let { wrong -> assertTrue(wrong.joinToString("\n") { (t, c) -> "$t -> ${intent(t, c)}" }, wrong.isEmpty()) }
    }

    /**
     * A question to the character is no photo (Pixel 10, 4.2.0-rc.15: «Зай що ти зробиш?» started Seedream). A bare «ти» is the
     * one who acts, «зробиш» asks; an address before a question word still opens a question.
     */
    @Test fun aQuestionWithTiAndZrobyshIsNoPhoto() {
        listOf("Зай що ти зробиш?", "Зай, що ти зробиш?", "Галь, що ти мені покажеш?", "А ти що зробиш?", "а ти зробиш це?", "can you make me laugh?", "will you show me how?")
            .flatMap { listOf(it to afterPhoto, it to character) }
            .filter { (text, ctx) -> starts(text, ctx) }
            .let { wrong -> assertTrue(wrong.joinToString("\n") { (t, c) -> "$t -> ${MultimodalIntentRouter.route(t, c)}" }, wrong.isEmpty()) }
        // Still a photo: the character as the picture, or an imperative of the user's own with «ти».
        listOf("покажи себе", "зроби своє селфі", "скинь де ти зараз", "зробиш селфі?", "Зай, скинь фото", "show me yourself").forEach { assertTrue(it, starts(it, character)) }
    }

    /** Pixel 10, 6.0.0-rc.2, 10:55: «Тебе хтось фоткав» after her photo started a new paid one. A question about a photo taken is talk. */
    @Test fun aQuestionAboutAPhotoAlreadyTakenIsNoPhoto() {
        listOf("Тебе хтось фоткав", "Тебе хтось фоткав?", "А хто це тебе фоткав?", "хто тебе сфотографував", "Кто тебя фотографировал?", "who took this photo?", "ти сама фоткала?")
            .flatMap { listOf(it to afterPhoto, it to character) }
            .filter { (text, ctx) -> starts(text, ctx) }
            .let { wrong -> assertTrue(wrong.joinToString("\n") { (t, c) -> "$t -> ${MultimodalIntentRouter.route(t, c)}" }, wrong.isEmpty()) }
        // A request with an imperative stays a request.
        listOf("скинь фото", "Character 2, фото на кухні з кавою", "зробиш селфі?").forEach { assertTrue(it, starts(it, character)) }
    }

    @Test fun realPhotoRequestsStillRoute() {
        listOf("Character 2 зроби фото в бікіні на пляжі", "скинь селфі", "покажи себе", "send me a selfie", "фото в парку", "Character 2, фото на кухні з кавою", "хочу твоє фото з моря").forEach {
            assertTrue(it, starts(it, character))
        }
    }

    @Test fun serviceBlocksNeverReachTheVisibleReply() {
        val raw = "<internal_state>{\"mood\":\"calm\"}</internal_state>Привіт! " + HiddenBlocks.runtime("[FlaK runtime fact]") + "Як ти?"
        val visible = HiddenBlocks.split(raw).visible
        assertFalse(visible, visible.contains("internal_state"))
        assertFalse(visible, visible.contains("FlaK runtime fact"))
        assertTrue(visible, visible.contains("Привіт!") && visible.contains("Як ти?"))
    }
}
