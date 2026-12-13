package com.retra.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DsFrameCadenceTest {
    private val frameNs = 16_666_667L

    @Test
    fun steadyFramesHaveNoLongGapsAndTightPercentiles() {
        val cadence = DsFrameCadence()
        var t = 1_000_000_000L
        repeat(120) { cadence.add(t); t += frameNs }
        assertEquals(60.0, cadence.fps, 0.5)
        assertTrue(cadence.p99Ms < 17.0)
        assertEquals(0L, cadence.longGaps.sum())
    }

    @Test
    fun aDroppedFrameIsALongGapWithItsCause() {
        val cadence = DsFrameCadence { _, _ -> DsFrameCadence.CAUSE_REWIND }
        var t = 1_000_000_000L
        // One full window first, so the cadence knows the typical interval.
        repeat(40) { cadence.add(t); t += frameNs }
        t += frameNs // one frame shown twice: a 33 ms gap
        repeat(40) { cadence.add(t); t += frameNs }
        assertEquals(1L, cadence.longGaps[DsFrameCadence.CAUSE_REWIND])
        assertEquals(1L, cadence.longGaps.sum())
        assertEquals(33.3, cadence.worstGapMs, 0.5)
    }

    @Test
    fun theInputProbeFollowsAnInputToTheFirstFrameDrawnAfterIt() {
        DsInputProbe.reset()
        DsInputProbe.enabled = true
        try {
            DsInputProbe.eventNs = System.nanoTime() - 5_000_000L
            DsInputProbe.mark()
            DsInputProbe.eventNs = 0L
            DsInputProbe.mark() // older input still waiting: kept
            val sampled = DsInputProbe.takeSampled()
            assertTrue(sampled > 0L)
            assertEquals(0L, DsInputProbe.takeSampled())
            DsInputProbe.onPublished(generation = 7L, inputNs = sampled)
            assertEquals(0L, DsInputProbe.takeForDraw(6L))
            assertEquals(sampled, DsInputProbe.takeForDraw(8L))
            assertEquals(0L, DsInputProbe.takeForDraw(9L))
            val toFrame = DsInputProbe.toFrame.summaryMs()!!
            assertTrue(toFrame[0] >= 5.0)
        } finally {
            DsInputProbe.enabled = false
            DsInputProbe.reset()
        }
    }

    @Test
    fun latencyStatsReportAveragePercentileAndWorst() {
        val stats = DsLatencyStats()
        for (ms in 1..20) stats.add(ms * 1_000_000L)
        val summary = stats.summaryMs()!!
        assertEquals(10.5, summary[0], 0.01)
        assertEquals(19.0, summary[1], 0.01)
        assertEquals(20.0, summary[2], 0.01)
        assertEquals(20L, stats.totalSamples)
    }
}
