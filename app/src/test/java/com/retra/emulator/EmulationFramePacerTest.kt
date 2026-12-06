package com.retra.emulator

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmulationFramePacerTest {
    private val frame = 16_000_000L
    private val t0 = 1_000_000_000L // a deadline of 0 means "not started"
    private var now = t0

    private fun pacer(catchUp: Long) = EmulationFramePacer { now }.apply {
        catchUpFrames = catchUp
        reset()
    }

    @Test fun dsCatchesUpOnASlowFrameInsteadOfDroppingTheTime() {
        val pacer = pacer(DS_CATCH_UP_FRAMES)
        now = t0 + 40_000_000L // a 3D-heavy frame took 40 ms
        assertTrue("a full frame behind: run the next one hidden", pacer.waitForNext(frame, 0L))
        now = t0 + 45_000_000L
        assertFalse("less than a frame behind: run on, drawn, without waiting", pacer.waitForNext(frame, 0L))
        now = t0 + 50_000_000L
        assertFalse(pacer.waitForNext(frame, 0L))
        // Back on schedule: the 4th frame is due at 64 ms, the original timeline.
        now = t0 + 64_000_000L
        assertFalse(pacer.waitForNext(frame, 0L))
        now = t0 + 70_000_000L
        assertFalse(pacer.waitForNext(frame, 0L)) // due at 80 ms: waits, no catch-up
    }

    @Test fun dsReanchorsAfterALongPause() {
        val pacer = pacer(DS_CATCH_UP_FRAMES)
        now = t0 + 1_000_000_000L // backgrounded for a second
        assertFalse(pacer.waitForNext(frame, 0L))
        now += 2_000_000L
        assertFalse("no burst of catch-up frames after the pause", pacer.waitForNext(frame, 0L))
    }

    @Test fun gbaStillForgivesLateFrames() {
        val pacer = pacer(0L)
        now = t0 + 40_000_000L
        assertFalse(pacer.waitForNext(frame, 0L))
    }
}
