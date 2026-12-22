package dev.flak.ai

import dev.flak.ai.domain.visual.AnatomyConsistency
import dev.flak.ai.domain.visual.PhotoCheck
import org.junit.Assert.*
import org.junit.Test

class PhotoEvidenceTest {
    @Test fun localDetailAndColourAreMeasuredIndependently() {
        fun measure(p: IntArray) = dev.flak.ai.domain.photo.FrameDetail.measure(p, 12, 12)
        val warm = measure(IntArray(144) { 0xff5030 })
        assertTrue(warm.getDouble("meanRedMinusBlue") > 0)
        assertEquals(0.0, warm.getDouble("meanAbsLaplacian"), 0.01)
        val stripes = measure(IntArray(144) { if (it % 2 == 0) 0 else 0xffffff })
        assertEquals(0.0, stripes.getDouble("meanRedMinusBlue"), 0.01)
        assertTrue(stripes.getDouble("meanAbsLaplacian") > 0)
    }

    @Test fun colourAndDetailAreSoftChecksOnly() {
        val good = PhotoCheck.parse("""{"same_person":9,"scene":8,"skin":"natural","limbs":"ok","physics":"ok","out_of_frame":[],"detail":"clear","colour":"faithful"}""")!!
        assertTrue(good.confirmed(true))
        for (bad in listOf(good.copy(detail = "soft"), good.copy(colour = "cast"))) {
            assertFalse(bad.confirmed(true))
            assertFalse(bad.hardDefect)
            assertFalse(PhotoCheck.isBetterOrEqual(bad, good))
        }
        assertEquals("faithful", good.toJson().getString("colour"))
    }

    @Test fun unknownFramingDoesNotBecomeASuccessOrACrop() {
        for (fields in listOf("", ""","framing_status":"UNVERIFIED","out_of_frame":[]""",
            ""","out_of_frame":"unknown" """, ""","out_of_frame":[null]""")) {
            val verdict = PhotoCheck.parse("""{"same_person":9,"limbs":"ok","physics":"ok","scene":9,"skin":"natural"$fields}""")!!
            val frame = AnatomyConsistency.assessFraming(verdict)
            assertEquals(AnatomyConsistency.FRAMING_UNVERIFIED, frame.framingStatus)
            assertFalse(frame.shouldOfferWiderFraming)
            assertFalse(verdict.confirmed(true))
        }
    }

    @Test fun aRetryCannotTradeTheFaceForBetterFraming() {
        val first = PhotoCheck.parse("""{"same_person":9,"scene":9,"limbs":["six fingers","extra hand"],"physics":"ok","out_of_frame":["bag"]}""")!!
        val improved = PhotoCheck.parse("""{"same_person":9,"scene":9,"skin":"natural","limbs":[],"physics":[],"out_of_frame":[]}""")!!
        assertTrue(PhotoCheck.isBetterOrEqual(improved, first))
        assertFalse(PhotoCheck.isBetterOrEqual(improved.copy(samePerson = 2), first))
        assertFalse(PhotoCheck.isBetterOrEqual(improved.copy(samePerson = null), first))
        assertTrue(improved.confirmed(true))
    }

    @Test fun impossibleScoresDoNotCertifyOrTriggerPaidRetries() {
        val verdict = PhotoCheck.parse("""{"same_person":-1,"scene":90,"limbs":"ok","physics":"ok","skin":"natural","out_of_frame":[]}""")!!
        assertFalse(verdict.hardDefect)
        assertFalse(verdict.confirmed(true))
    }
}
