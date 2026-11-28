package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import org.junit.Assert.*
import org.junit.Test

/**
 * The local half of the ROUTE scenarios of the Character System 5.0 research package (`FLAK_SCENARIOS.jsonl`,
 * docs/CHARACTER_SYSTEM_5_PLAN.md § 4): what FlaK does before any model reads the turn. DIRECT starts a paid photo on the
 * words alone, DECISION asks the character's decision (which reads the exchange), TEXT answers in words. A short
 * consent or a question never starts a photo by itself; a turn that may be one reaches the decision.
 */
class RouteScenariosTest {
    private enum class Local { DIRECT, DECISION, TEXT }

    private val plain = RouterContext(ConversationType.CHARACTER, characterName = "Character 2")
    private val afterPhoto = plain.copy(hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true, visualTopic = true)
    private val oldPhoto = plain.copy(hasActiveImage = true, activeImageIsCharacter = true)
    private val dressTalk = plain.copy(visualTopic = true)

    private fun local(text: String, ctx: RouterContext, offer: Boolean = false): Local {
        val routed = MultimodalIntentRouter.route(text, ctx)
        if (routed.direct && routed.intent != ImageIntent.TEXT_RESPONSE) return Local.DIRECT
        return if (CharacterIntentDecisionPolicy.needsModel(routed, ctx, text, false, false, offer)) Local.DECISION else Local.TEXT
    }

    private data class Case(val id: String, val text: String, val ctx: RouterContext, val offer: Boolean, val allowed: Set<Local>)

    private val cases = listOf(
        // «Хочеш фото цієї сукні?» → «Давай»: the live offer is the decision's to accept, exactly once (Visual consumes it).
        Case("ROUTE-01", "Давай", dressTalk, true, setOf(Local.DECISION)),
        // «Зробимо чай?» → «Давай», an old photo in the history: words.
        Case("ROUTE-02", "Давай", oldPhoto, false, setOf(Local.TEXT)),
        Case("ROUTE-03", "Так", oldPhoto, false, setOf(Local.TEXT)),
        // Nothing pending to cancel after a delivered photo: words or the decision, never a photo.
        Case("ROUTE-04", "Стоп, не треба", afterPhoto, false, setOf(Local.TEXT, Local.DECISION)),
        Case("ROUTE-05", "Так, але просто опиши словами", afterPhoto, true, setOf(Local.TEXT, Local.DECISION)),
        // A compliment right after a photo may still be a correction; the decision reads it, no photo on the words.
        Case("ROUTE-06", "Гарна)", afterPhoto, false, setOf(Local.TEXT, Local.DECISION)),
        // The user is the subject: never the character's photo on the words.
        Case("ROUTE-07", "Сфоткай мене", plain, false, setOf(Local.TEXT, Local.DECISION)),
        Case("ROUTE-07b", "сфоткай нас разом на тлі моря", plain, false, setOf(Local.TEXT, Local.DECISION)),
        Case("ROUTE-07c", "take a photo of me", plain, false, setOf(Local.TEXT, Local.DECISION)),
        Case("ROUTE-08", "Скинь своє селфі", plain, false, setOf(Local.DIRECT)),
        Case("ROUTE-08b", "Сфоткайся в дзеркалі", plain, false, setOf(Local.DIRECT)),
        Case("ROUTE-08c", "Скинь мені фото", plain, false, setOf(Local.DIRECT)),
        Case("ROUTE-08d", "send me a photo", plain, false, setOf(Local.DIRECT)),
        Case("ROUTE-09", "Покажи саме цю", afterPhoto, false, setOf(Local.DIRECT, Local.DECISION, Local.TEXT)),
        Case("ROUTE-10", "Зроби", plain, false, setOf(Local.TEXT)),
        Case("ROUTE-12", "Скинь фото", plain, false, setOf(Local.DIRECT)),
        // Multimodal Scene Continuity (user, 2026-10-13): «Я купила сукню й приміряю» → «Скинеш? Я теж гляну».
        Case("SCENE-dress", "Скинеш? Я теж гляну", dressTalk, false, setOf(Local.DECISION)),
        Case("SCENE-dress-short", "Скинеш?", dressTalk, false, setOf(Local.DECISION)),
        // A name or a pet name alone is an address: words, no media, no paid decision (Character 1, Pixel 10, 2026-10-13: «Анюнь»).
        Case("ADDR-1", "Анюнь", plain, false, setOf(Local.TEXT)),
        Case("ADDR-2", "Галь", dressTalk, false, setOf(Local.TEXT)),
        Case("ADDR-3", "Мась?", plain, false, setOf(Local.TEXT)),
        Case("ADDR-4", "Зай", afterPhoto, false, setOf(Local.TEXT, Local.DECISION)),
        // Questions are talk (rc.16/rc.17).
        Case("TALK-1", "Зай що ти зробиш?", afterPhoto, false, setOf(Local.TEXT, Local.DECISION)),
        Case("TALK-2", "Як минув день?", plain, false, setOf(Local.TEXT)),
        Case("TALK-3", "Ти скучала?", dressTalk, false, setOf(Local.TEXT)),
    )

    @Test fun theLocalRouteOfEveryScenarioIsOneItAllows() {
        val wrong = cases.mapNotNull { c -> local(c.text, c.ctx, c.offer).takeIf { it !in c.allowed }?.let { "${c.id} «${c.text}»: $it, allowed ${c.allowed}" } }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}
