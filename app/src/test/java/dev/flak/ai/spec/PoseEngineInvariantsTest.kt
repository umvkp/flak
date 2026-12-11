package dev.flak.ai.spec

import dev.flak.ai.domain.photo.PhotoPromptAssembler
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import java.util.Random

/**
 * INV-F02 (STAGE2_TEST_PLAN_2026-12-11 § 3, RFC § 5.3): poses vary and fit the place and the shot. INV-F03 (PHO-11): a word limit
 * never cuts what she is doing in the photo; it runs on today's [PhotoPromptAssembler.cap].
 */
class PoseEngineInvariantsTest {
    private val engine = PoseEngines.current()

    private fun same(a: Pose, b: Pose) = a.stance == b.stance && a.hands == b.hands && a.framing == b.framing

    @Test fun invF02_fivePhotosInARowNeverRepeatTheLastThreeAndAlwaysFit() {
        val random = Random(2026_12_11)
        repeat(2_000) { chat ->
            val recent = mutableListOf<Pose>()
            repeat(5) { n ->
                val context = PoseContext(Place.entries[random.nextInt(Place.entries.size)], Shot.entries[random.nextInt(Shot.entries.size)])
                val pose = engine.pick(context, recent, random)
                assertTrue("chat $chat photo $n: $pose does not fit $context", engine.allowed(pose, context))
                for (earlier in recent.takeLast(3)) assertFalse("chat $chat photo $n: $pose repeats $earlier", same(pose, earlier))
                if (context.shot == Shot.SELFIE_ARM) {
                    assertTrue("an arm's-length selfie below the waist: $pose", pose.framing in setOf(Framing.CLOSE_UP, Framing.CHEST_UP, Framing.WAIST_UP))
                }
                if (pose.stance == Stance.LYING) assertTrue("lying in $context", context.place in setOf(Place.BED, Place.SOFA, Place.FLOOR))
                recent += pose
            }
        }
    }

    @Test fun invF02_aChatSeesManyStancesNotOne() {
        val random = Random(7)
        val recent = mutableListOf<Pose>()
        repeat(12) { recent += engine.pick(PoseContext(Place.SOFA, Shot.TAKEN_BY_SOMEONE), recent, random) }
        assertTrue("stances on one sofa: ${recent.map { it.stance }}", recent.map { it.stance }.toSet().size >= 3)
        assertTrue("framings: ${recent.map { it.framing }}", recent.map { it.framing }.toSet().size >= 3)
    }

    /** Long actions as scene briefs write them, and what she does in each: the part a limit must keep. */
    private val actions = listOf(
        "standing at the stove and stirring a pot of borscht with a wooden spoon while the kettle starts to boil" to "stirring a pot",
        "sitting cross-legged on the sofa, scrolling her phone with one thumb and laughing at something on the screen" to "scrolling her phone",
        "leaning against the kitchen counter, sipping coffee from a big white mug and looking out of the window at the rain" to "sipping coffee",
        "walking down a wet street under an umbrella, holding a paper bag of groceries against her hip" to "walking down",
        "sitting at a cafe table by the window, cutting a slice of cake with a fork and smiling at the camera" to "cutting a slice",
        "brushing her hair in front of the bathroom mirror after a shower, steam still on the glass and a towel on her shoulders" to "brushing her hair",
        "kneeling on the balcony floor, watering the small pots of basil and mint with a green plastic watering can" to "watering",
        "standing in the hallway, pulling on her boots with one hand on the wall for balance before going out" to "pulling on her boots",
        "curled up in an armchair under a blanket, holding a mug of tea with both hands and watching a film on the laptop" to "holding a mug of tea",
        "dancing barefoot in the living room to music from a small speaker, arms up and hair flying, laughing" to "dancing barefoot",
        "sitting on the floor among moving boxes, taping one shut with a roll of brown tape and blowing hair out of her face" to "taping one shut",
    )

    @Test fun invF03_aWordLimitKeepsWhatSheIsDoing() {
        for ((action, doing) in actions) {
            val cut = PhotoPromptAssembler.cap(action, 16)
            assertTrue("«$cut» lost «$doing»", cut.contains(doing))
            assertFalse("«$cut» ends on a hanging word", Regex("(?i)\\s(the|a|an|of|and|with|while|her)$").containsMatchIn(cut))
        }
    }

    /** Found while writing INV-F03: the action comes after a long place, and the cut keeps the place. Stage 3 step 3 turns this on. */
    @Ignore("INV-F03 pending: Stage 3 step 3 (the main action before the place)")
    @Test fun invF03_aLongPlaceBeforeTheActionDoesNotPushItOut() {
        val cut = PhotoPromptAssembler.cap("lying on her stomach on the bed with a book open in front of her, reading and swinging her feet in the air", 16)
        assertTrue("«$cut» lost «reading»", cut.contains("reading"))
    }
}
