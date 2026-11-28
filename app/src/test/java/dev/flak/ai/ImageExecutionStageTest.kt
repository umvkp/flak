package dev.flak.ai

import dev.flak.ai.domain.visual.ImageExecutionStage
import dev.flak.ai.domain.visual.ImageTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageExecutionStageTest {
    @Test fun stagesAreReportedOnlyWhenReachedWithARealStartTime() {
        val events = mutableListOf<Pair<ImageExecutionStage, Long>>()
        val trace = ImageTrace("test-request") { stage, at, _ -> events += stage to at }

        trace.start()
        trace.stage(ImageExecutionStage.REFERENCES)
        trace.stage(ImageExecutionStage.REQUEST)
        trace.stage(ImageExecutionStage.SENDING)
        trace.stage(ImageExecutionStage.UPLOAD)
        trace.stage(ImageExecutionStage.WAITING_NETWORK)
        trace.stage(ImageExecutionStage.PROVIDER_WAIT)
        trace.stage(ImageExecutionStage.RESPONSE)
        trace.stage(ImageExecutionStage.DOWNLOAD)
        trace.stage(ImageExecutionStage.FINALIZING)
        trace.stage(ImageExecutionStage.FINALIZING)

        assertEquals(ImageExecutionStage.entries, events.map { it.first })
        assertTrue(events.zipWithNext().all { (a, b) -> b.second >= a.second })
        assertEquals(ImageExecutionStage.FINALIZING, trace.currentStage)
        assertEquals(events.last().second, trace.stageStartedAt)
    }
}
