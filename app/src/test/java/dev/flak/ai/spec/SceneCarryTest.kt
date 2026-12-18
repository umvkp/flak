package dev.flak.ai.spec

import dev.flak.ai.domain.photo.SceneCarry
import dev.flak.ai.domain.visual.ShotRelation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The owner, 2026-12-18 («шкіра … лице не те»): along a series her clean face references lead; a previous photo goes beside them only
 * where its pixels are the point, and never a photo that was itself made from an earlier one (no copy of a copy).
 */
class SceneCarryTest {
    private val clean = "[\"ref-face\"]"
    private val chained = "[\"previous_shot\",\"ref-face\"]"

    @Test fun anotherFrameOrAnOpenRelationTakesTheSceneFromWords() {
        assertFalse(SceneCarry.mayCarry(false, true, ShotRelation.ANOTHER_FRAME, clean))
        assertFalse(SceneCarry.mayCarry(false, true, ShotRelation.UNSPECIFIED, clean))
        assertFalse("a new scene never", SceneCarry.mayCarry(false, false, ShotRelation.SAME_SHOT, clean))
    }

    @Test fun theSameShotOrAnotherAngleCarriesOnlyAPhotoMadeFromCleanReferences() {
        assertTrue(SceneCarry.mayCarry(false, true, ShotRelation.SAME_SHOT, clean))
        assertTrue(SceneCarry.mayCarry(false, true, ShotRelation.ANOTHER_ANGLE, clean))
        assertFalse("no copy of a copy", SceneCarry.mayCarry(false, true, ShotRelation.SAME_SHOT, chained))
        assertFalse("no copy of a copy", SceneCarry.mayCarry(false, true, ShotRelation.ANOTHER_ANGLE, chained))
        assertTrue("an old snapshot with no record", SceneCarry.mayCarry(false, true, ShotRelation.SAME_SHOT, null))
        assertTrue("«повтори позу» asks for those pixels", SceneCarry.mayCarry(false, true, ShotRelation.SAME_SHOT, chained, asked = true))
        assertTrue("«інший ракурс» asks for them too", SceneCarry.mayCarry(false, true, ShotRelation.ANOTHER_ANGLE, chained, asked = true))
        assertFalse("asked words never carry another frame", SceneCarry.mayCarry(false, true, ShotRelation.ANOTHER_FRAME, clean, asked = true))
    }

    @Test fun aPhotoTheUserPickedOrAsksToChangeIsAlwaysItsBase() {
        assertTrue(SceneCarry.mayCarry(true, false, ShotRelation.ANOTHER_FRAME, chained))
        assertTrue(SceneCarry.mayCarry(false, true, ShotRelation.EDIT, chained))
    }

    @Test fun aChainIsReadFromTheSnapshot() {
        assertTrue(SceneCarry.chained(chained))
        assertFalse(SceneCarry.chained(clean))
        assertFalse(SceneCarry.chained("not json"))
    }
}
