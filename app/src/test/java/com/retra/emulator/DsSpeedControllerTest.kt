package com.retra.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DsSpeedControllerTest {
    private var now = 1_000_000_000L
    private val frame = DS_FRAME_TIME_NS

    /** Runs [seconds] of Speed Mode on a phone where one DS frame costs [costNs]. */
    private fun DsSpeedController.run(selected: Double, costNs: Long, seconds: Double) {
        val end = now + (seconds * 1e9).toLong()
        while (now < end) {
            val speed = effectiveSpeed
            val frames = 2
            val work = costNs * frames
            // The governor waits out the rest of the slice when the phone is ahead.
            val target = (frames * frame / speed).toLong()
            now += maxOf(work, target)
            onSlice(selected, frames, work)
        }
    }

    @Test fun slowPhoneSettlesBelowSelectedSpeedInsteadOfStarvingAudio() {
        val controller = DsSpeedController(frame) { now }
        repeat(120) { controller.onNormalFrame(frame / 3) } // ~3x capacity
        val start = controller.begin(8.0)
        assertTrue("starts near capacity, not at 8x: $start", start in 2.0..3.0)
        controller.run(8.0, frame / 3, 4.0)
        val settled = controller.effectiveSpeed
        assertTrue("holds about 95% of 3x: $settled", settled in 2.6..3.0)
        assertEquals(settled, controller.audioSpeed, 0.15)
        assertTrue("a phone that cannot reach 8x is marked as the limit", controller.phoneLimited)
    }

    @Test fun fastPhoneReachesTheSelectedSpeedAndStopsThere() {
        val controller = DsSpeedController(frame) { now }
        repeat(120) { controller.onNormalFrame(frame / 4) } // pessimistic 1x estimate
        controller.begin(4.0)
        controller.run(4.0, frame / 12, 3.0) // the CPU clocks up: ~12x capacity
        assertEquals(4.0, controller.effectiveSpeed, 1e-9)
        assertEquals(4.0, controller.audioSpeed, 1e-9)
        assertFalse("reaching the selected speed is not phone-limited", controller.phoneLimited)
    }

    @Test fun neverDropsBelowNormalSpeed() {
        val controller = DsSpeedController(frame) { now }
        repeat(120) { controller.onNormalFrame(frame * 2) }
        assertEquals(1.0, controller.begin(16.0), 1e-9)
        controller.run(16.0, frame * 2, 2.0)
        assertEquals(1.0, controller.effectiveSpeed, 1e-9)
    }

    @Test fun smallWobbleDoesNotReplan() {
        val controller = DsSpeedController(frame) { now }
        repeat(120) { controller.onNormalFrame(frame / 3) }
        controller.begin(8.0)
        controller.run(8.0, frame / 3, 3.0)
        val settled = controller.effectiveSpeed
        now += DsSpeedController.WINDOW_NS
        val work = (DsSpeedController.WINDOW_NS * DsSpeedController.TARGET_UTILIZATION * 1.02).toLong()
        val frames = (DsSpeedController.WINDOW_NS * settled / frame).toInt()
        assertFalse(controller.onSlice(8.0, frames, work))
        assertEquals(settled, controller.effectiveSpeed, 1e-9)
    }
}
