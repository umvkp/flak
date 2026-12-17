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
        assertTrue("other photos may still turn", (1..200).any { PoseEngine.vary("standing beside the window", "drinking tea", "cafe", false, listOf(Family.STANDING), random) == Family.TURNED })
    }
}
