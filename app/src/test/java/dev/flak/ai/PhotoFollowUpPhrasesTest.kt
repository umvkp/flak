package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.domain.visual.ShotCommands
import dev.flak.ai.domain.visual.ShotRelation
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The user, 2026-12-03: «покажи себе», «ще дай», «хочу ще», «зроби інакше» — and the same in English and Russian — each make her
 * photo from the conversation; «зроби інакше» / "do it differently" / «сделай иначе» is a new frame (angle, pose or setting), never
 * the same photo again.
 */
class PhotoFollowUpPhrasesTest {
    private val afterPhoto = RouterContext(ConversationType.CHARACTER, visualTopic = true, hasActiveImage = true, lastTurnWasImage = true,
        activeImageIsCharacter = true, photoInExchange = true)
    private val noPhotoYet = RouterContext(ConversationType.CHARACTER)

    private val show = listOf("покажи себе", "show yourself", "покажи себя")
    private val more = listOf("ще дай", "хочу ще", "send another one", "want more", "ещё дай", "хочу ещё")
    private val differently = listOf("зроби інакше", "do it differently", "сделай иначе")

    private fun photo(text: String, ctx: RouterContext): Boolean {
        val r = MultimodalIntentRouter.route(text, ctx)
        return r.intent.isImage || CharacterIntentDecisionPolicy.needsModel(r, ctx, text, false, false)
    }

    @Test fun showYourselfIsHerPhotoEvenAsTheFirstOne() {
        for (t in show) {
            assertTrue("$t (no photo yet): ${MultimodalIntentRouter.route(t, noPhotoYet)}", MultimodalIntentRouter.route(t, noPhotoYet).intent.isCharacter)
            assertTrue("$t (after a photo)", photo(t, afterPhoto))
        }
    }

    @Test fun moreAfterHerPhotoIsAnotherPhoto() {
        for (t in more) {
            val r = MultimodalIntentRouter.route(t, afterPhoto)
            assertTrue("$t: $r", r.intent.isImage)
        }
    }

    @Test fun differentlyIsANewFrameNotTheSamePhoto() {
        for (t in differently) {
            val r = MultimodalIntentRouter.route(t, afterPhoto)
            assertTrue("$t: $r", r.intent.isImage)
            assertNotEquals("$t: $r", ShotRelation.SAME_SHOT, r.shotRelation)
            assertNotEquals(t, ShotRelation.SAME_SHOT, ShotCommands.relation(t))
        }
    }
}
