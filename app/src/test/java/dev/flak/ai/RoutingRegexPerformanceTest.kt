package dev.flak.ai

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every routing regex runs on every user turn before anything else happens. One of them
 * (MultimodalIntentRouter.abandon) backtracked exponentially on a long message with commas:
 * 15 s of CPU for a 150-character photo request, and the turn looked hung. Each pattern and the
 * whole router stay fast on long, punctuated, mixed-language messages.
 */
class RoutingRegexPerformanceTest {
    private val texts = listOf(
        "Скинь селфі на кухні з чашкою кави, ранкове світло з вікна, на тобі світлий светр, деталі кухні: дерев'яний стіл, рослини на підвіконні, теплі тони",
        "Character 2, ну будь ласка, давай, зроби, ще, раз, так, само, як, учора, на, пляжі, в, бікіні, з, коктейлем, на, заході, сонця, і, щоб, фото, було, справжнім",
        "Скинь мне, пожалуйста, фото, где ты, в красном платье, на балконе, вечером, с бокалом вина, и чтобы, свет, был, тёплым, и мягким, без фильтров",
        "Send me a photo, please, of you, at the beach, in a bikini, at sunset, with a cocktail, and make it, look, natural, not, staged, or, edited, at, all",
        ("не " + "фото, ".repeat(40)) + "скасуй",
        "а".repeat(400) + ", " + "б ".repeat(200),
    )

    private fun regexes(owner: Any) = owner.javaClass.declaredFields.filter { it.type == Regex::class.java }.map { f ->
        f.isAccessible = true
        "${owner.javaClass.simpleName}.${f.name}" to (f.get(owner) as Regex)
    }

    @Test fun everyRoutingPatternIsFastOnLongPunctuatedMessages() {
        val owners = listOf(dev.flak.ai.domain.visual.MultimodalIntentRouter, dev.flak.ai.domain.visual.TurnConstraints,
            dev.flak.ai.domain.visual.ExplicitAttributes, dev.flak.ai.domain.visual.ImageReferentResolver, dev.flak.ai.domain.visual.ShotCommands,
            dev.flak.ai.domain.visual.ReferenceModes, dev.flak.ai.domain.visual.RequestedStyle, dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy,
            dev.flak.ai.domain.character.CharacterVoiceIntent)
        val slow = owners.flatMap(::regexes).flatMap { (name, regex) ->
            texts.mapNotNull { t ->
                val started = System.nanoTime()
                regex.containsMatchIn(t)
                val ms = (System.nanoTime() - started) / 1_000_000
                if (ms > 250) "$name ${ms}ms on «${t.take(40)}…»" else null
            }
        }
        assertTrue(slow.joinToString("\n"), slow.isEmpty())
    }

    @Test fun theWholeRouterAnswersQuickly() {
        val ctx = dev.flak.ai.domain.visual.RouterContext(type = dev.flak.ai.data.ConversationType.CHARACTER, characterName = "Character 2",
            hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true)
        texts.forEach { t ->
            val started = System.nanoTime()
            dev.flak.ai.domain.visual.MultimodalIntentRouter.route(t, ctx)
            dev.flak.ai.domain.visual.ImageReferentResolver.select(t, null, emptyList(), emptyList())
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue("route took ${ms}ms on «${t.take(40)}…»", ms < 1000)
        }
    }
}
