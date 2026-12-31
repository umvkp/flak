package dev.flak.ai.spec

import dev.flak.ai.domain.photo.PoseEngine
import dev.flak.ai.domain.photo.PoseEngine.Family
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Refactor stage 3.2, RR-05 (INV-P01): in a row of photos no pose repeats one of the three before it, whatever the brief wrote. */
class PoseEngineTest {
    @Test fun aPostureIsReadIntoItsFamily() {
        assertEquals(Family.LYING_FRONT, PoseEngine.familyOf("lying on her stomach, propped on her forearms"))
        assertEquals(Family.LYING, PoseEngine.familyOf("lying on her side on the bed"))
        assertEquals(Family.CURLED_UP, PoseEngine.familyOf("curled up on the sofa, legs tucked under her"))
        assertEquals(Family.SITTING_FLOOR, PoseEngine.familyOf("sitting on the floor against the bed"))
        assertEquals(Family.PERCHED, PoseEngine.familyOf("perched on the kitchen counter"))
        assertEquals(Family.SITTING, PoseEngine.familyOf("sitting at the table, elbows resting on it"))
        assertEquals(Family.LEANING, PoseEngine.familyOf("leaning against the doorframe"))
        assertEquals(Family.STANDING, PoseEngine.familyOf("standing at the counter, turned slightly toward the camera"))
        assertNull(PoseEngine.familyOf(""))
        for (f in Family.entries) assertEquals("its own words read back: $f", f, PoseEngine.familyOf(f.words))
    }

    @Test fun aRepeatedPoseBecomesAnotherThatFitsThePlace() {
        val random = Random(2026_12_12)
        repeat(500) {
            val recent = listOf(Family.STANDING, Family.LEANING, Family.SITTING)
            val next = PoseEngine.vary("standing by the window", "looking outside", "her living room", false, recent, random)
            assertNotNull(next)
            assertFalse("$next repeats", next in recent)
            assertTrue("$next fits a living room", next!!.needs == null || next.needs!!.containsMatchIn("her living room"))
            assertFalse("no bed pose without a bed", next == Family.LYING_FRONT || next == Family.KNEELING)
        }
    }

    @Test fun aPoseThatCarriesTheShotStays() {
        assertNull("a mirror selfie", PoseEngine.vary("standing", "taking a photo", "bedroom", true, listOf(Family.STANDING)))
        assertNull("her phone", PoseEngine.vary("standing, holding her phone up at chest height", "", "bathroom", false, listOf(Family.STANDING)))
        assertNull("a view from behind", PoseEngine.vary("standing with her back to the camera", "", "bathroom", false, listOf(Family.STANDING)))
    }

    @Test fun aNewPoseOrABodySetByTheActionStays() {
        assertNull("not a repeat", PoseEngine.vary("sitting on the sofa", "watching TV", "living room", false, listOf(Family.STANDING)))
        assertNull("cooking sets the body", PoseEngine.vary("standing at the stove", "cooking pasta", "kitchen", false, listOf(Family.STANDING)))
        assertNull("an action that names the pose", PoseEngine.vary("lying on her side", "lying close to Oleh, holding him", "bed", false, listOf(Family.LYING)))
        assertNull("walking sets the body", PoseEngine.vary("walking along the street", "walking home", "street", false, listOf(Family.WALKING)))
    }

    @Test fun theUsersPoseWordsDecide() {
        listOf("Скинь фото лежачи", "покажи як ти сидиш", "стань біля вікна", "зміни позу", "show me standing", "сядь на диван", "покажи ззаду", "а попку?").forEach {
            assertTrue(it, PoseEngine.asksPose(it))
        }
        listOf("Скинь фото", "що робиш? покажи", "належать мені", "позавчора було гарно").forEach { assertFalse(it, PoseEngine.asksPose(it)) }
    }

    /** CI 50024132271: a selfie in a cafe got «half-turned away … over the shoulder», read as a view from behind; no longer a selfie. */
    @Test fun aSelfieIsNeverTurnedAwayFromItsOwnCamera() {
        val random = Random(1)
        repeat(500) {
            val next = PoseEngine.vary("standing beside the window", "drinking tea", "cafe", false, listOf(Family.STANDING), random, selfie = true)
            assertTrue("$next", next != Family.TURNED)
            assertFalse("a selfie pose is never a view from behind: $next", next != null && dev.flak.ai.domain.character.seenFromBehind(next.words))
        }
    }

    /**
     * The owner, 2026-12-17 («повернулася але бік спав вниз або бедро занадто стиснуте»): the engine never gives a twisted pose under
     * the brief's camera — no «half-turned away … over the shoulder» for any photo, no «sitting sideways, one leg crossed», no
     * «hips angled» — and a selfie with one free hand is never propped on both forearms.
     */
    @Test fun theEngineNeverGivesATwistedPose() {
        val random = Random(7)
        repeat(1000) {
            val recent = listOf(Family.STANDING)
            val photo = PoseEngine.vary("standing beside the bed", "reading", "her bedroom", false, recent, random)
            assertTrue("$photo", photo != Family.TURNED)
            val selfie = PoseEngine.vary("standing beside the bed", "reading", "her bedroom", false, recent, random, selfie = true)
            assertTrue("$selfie", selfie != Family.TURNED && selfie != Family.LYING_FRONT)
        }
        for (f in Family.entries) assertFalse("$f: ${f.words}", Regex("(?i)sideways|crossed over|hips slightly angled|propped up on an elbow|legs tucked under|armrest").containsMatchIn(f.words))
    }

    @Test fun aViewFromBehindInTheCompositionKeepsThePose() {
        assertNull(PoseEngine.vary("lying on the bed", "resting", "bedroom", false, listOf(Family.LYING), composition = "three-quarters view from behind and slightly above"))
        assertNull(PoseEngine.vary("sitting on the bed", "resting", "bedroom", false, listOf(Family.SITTING), composition = "a mirror shot, her phone at chest height"))
    }

    @Test fun compositionPoseAndTightCropsAreRespectedAndBathroomNeverPerches() {
        assertNull("composition names its own pose", PoseEngine.vary("standing", "resting", "bedroom", false, listOf(Family.STANDING), composition = "sitting on the edge of the bed, waist-up"))
        val random = Random(99)
        repeat(500) {
            val bath = PoseEngine.vary("standing", "drying hair", "bathroom", false, listOf(Family.STANDING), random)
            assertTrue("never perched in bathroom: $bath", bath != Family.PERCHED)
            val close = PoseEngine.vary("standing", "smiling", "her bedroom", false, listOf(Family.STANDING), random, composition = "close-up chest-up frame")
            assertTrue("tight crop never gets wide pose: $close",
                close !in setOf(Family.SITTING_FLOOR, Family.KNEELING, Family.LYING_FRONT, Family.WALKING))
        }
    }

    @Test fun everydayActionsAndMediumFramesArePreserved() {
        for (action in listOf("sipping coffee", "reading a book", "working at her desk", "taking a selfie")) {
            assertNull("preserves $action", PoseEngine.vary("sitting on the sofa", action, "living room", false, listOf(Family.SITTING)))
        }
        val random = Random(123)
        repeat(300) {
            for (comp in listOf("waist-up portrait", "medium shot in the living room")) {
                val next = PoseEngine.vary("standing", "smiling", "her bedroom", false, listOf(Family.STANDING), random, composition = comp)
                assertTrue("$comp never gets wide pose: $next",
                    next !in setOf(Family.SITTING_FLOOR, Family.KNEELING, Family.LYING_FRONT, Family.WALKING))
            }
        }
        assertNull(
            "physical chair contact blocks standing override",
            PoseEngine.vary(
                posture = "standing relaxed",
                action = "glancing up",
                place = "office",
                mirror = false,
                recent = listOf(Family.STANDING),
                physical = "her weight settled on the chair, one knee loosely crossed",
            ),
        )
    }

    @Test fun allPoseVariantsReadBackCleanlyAndObeySafetyRules() {
        val bannedTwist = Regex("(?i)sideways|crossed over|hips slightly angled|propped up on an elbow|legs tucked under|armrest")
        val negatives = Regex("(?i)\\b(no|not|never|without|avoid|don't)\\b")
        val twoHands = Regex("(?i)\\b(both\\s+(?:arms|hands|forearms|palms)|two\\s+(?:arms|hands)|folded\\s+hands)\\b")
        val total = PoseEngine.variants.values.sumOf { it.size }
        assertTrue("Expected 30+ grounded variants, got $total", total >= 30)
        for ((family, options) in PoseEngine.variants) {
            assertTrue("family $family needs variants", options.isNotEmpty())
            for (opt in options) {
                assertEquals("variant reads back to $family: ${opt.text}", family, PoseEngine.familyOf(opt.text))
                assertFalse("banned twist in $family: ${opt.text}", bannedTwist.containsMatchIn(opt.text))
                assertFalse("negative word in $family: ${opt.text}", negatives.containsMatchIn(opt.text))
                if (opt.selfieSafe) {
                    assertFalse("selfie variant seen from behind: ${opt.text}", dev.flak.ai.domain.character.seenFromBehind(opt.text))
                    assertFalse("selfie variant uses two hands: ${opt.text}", twoHands.containsMatchIn(opt.text))
                }
            }
        }
    }

    @Test fun varyPhraseMatchesPlaceMoodAndAvoidsRecentPostures() {
        val random = Random(42)
        val first = PoseEngine.varyPhrase(
            posture = "standing relaxed",
            action = "glancing up",
            place = "her bedroom",
            mirror = false,
            recent = listOf(Family.STANDING),
            random = random,
            moodHint = "cozy sleepy evening",
        )
        assertNotNull(first)
        assertTrue(first!!.first != Family.STANDING)
        assertEquals(first.first, PoseEngine.familyOf(first.second))

        val cafeSelfie = PoseEngine.varyPhrase(
            posture = "standing by the window",
            action = "smiling",
            place = "cafe",
            mirror = false,
            recent = listOf(Family.STANDING),
            random = random,
            selfie = true,
            composition = "close-up chest-up frame",
            moodHint = "warm playful teasing",
        )
        assertNotNull(cafeSelfie)
        assertFalse(dev.flak.ai.domain.character.seenFromBehind(cafeSelfie!!.second))

        val outdoor = PoseEngine.varyPhrase(
            posture = "standing on the sidewalk",
            action = "glancing aside",
            place = "city street outside",
            mirror = false,
            recent = listOf(Family.STANDING),
            random = random,
            moodHint = "casual walk",
        )
        assertNotNull(outdoor)
        assertTrue(outdoor!!.first != Family.STANDING)

        val avoided = mutableListOf<String>()
        repeat(3) {
            val pick = PoseEngine.varyPhrase(
                posture = "standing",
                action = "resting",
                place = "her living room",
                mirror = false,
                recent = listOf(Family.STANDING),
                random = random,
                recentPostures = avoided,
            )
            assertNotNull(pick)
            avoided += pick!!.second
        }
        assertTrue("consecutive phrases should vary", avoided.toSet().size >= 2)
    }
}
