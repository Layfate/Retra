package com.retra.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simulates the DS audio path over 30 minutes of play: the emulator produces
 * one DS frame of audio per frame-pacer tick, Android plays it on a sound
 * clock that differs by [driftPpm], and the writer re-primes after an
 * underrun exactly like AudioController (wait for the prebuffer, then play).
 * Compares v1.2.5 (no rate control) with AudioRateControl.
 */
class AudioRateControlTest {
    private val rate = 48_000.0
    private val frameSeconds = DS_FRAME_TIME_NS / 1e9
    private val gameAudioPerFrame = rate * frameSeconds // ~802 output frames at 1x
    private val targetFrames = rate * 0.064             // DS prebuffer, 64 ms
    private val capFrames = rate * 0.200                // MAX_PENDING_AUDIO_MS

    private data class Result(
        val gaps: Int,
        val minMs: Double,
        val maxMs: Double,
        val maxCorrection: Double
    )

    /**
     * [lossEveryS]/[lossMs]: a stall too long to catch up on, which the pacer
     * drops (game time, and its audio, never produced) while the sound chip
     * keeps playing from the buffer.
     */
    private fun simulate(
        driftPpm: Double,
        control: Boolean,
        minutes: Double = 30.0,
        lossEveryS: Double = 0.0,
        lossMs: Double = 0.0
    ): Result {
        val rc = AudioRateControl().apply { targetFrames = this@AudioRateControlTest.targetFrames }
        val consumePerFrame = rate * (1.0 + driftPpm / 1e6) * frameSeconds
        val frames = (minutes * 60.0 / frameSeconds).toLong()
        val warmup = (20.0 / frameSeconds).toLong()
        val lossEvery = if (lossEveryS > 0) (lossEveryS / frameSeconds).toLong() else 0L
        var buffer = 0.0
        var playing = false
        var primeTarget = targetFrames
        var gaps = 0
        var minMs = Double.MAX_VALUE
        var maxMs = 0.0
        var maxCorrection = 0.0
        for (i in 0 until frames) {
            val factor = if (control) rc.update(buffer) else 1.0
            if (i > warmup) maxCorrection = maxOf(maxCorrection, kotlin.math.abs(factor - 1.0))
            buffer += gameAudioPerFrame / factor
            if (buffer > capFrames) { // enqueueOutput clears a stale backlog
                buffer = 0.0
                playing = false
                primeTarget = targetFrames
                gaps++
            }
            if (!playing && buffer >= primeTarget) playing = true
            if (playing) {
                buffer -= consumePerFrame
                if (lossEvery > 0 && i % lossEvery == lossEvery - 1) buffer -= rate * lossMs / 1000.0
                if (buffer < 0.0) {
                    buffer = 0.0
                    playing = false
                    // v1.2.5 re-primes the full 64 ms; v1.3.0 half (see AudioController).
                    primeTarget = if (control) targetFrames / 2 else targetFrames
                    gaps++
                }
            }
            if (i > warmup && playing) {
                minMs = minOf(minMs, buffer * 1000 / rate)
                maxMs = maxOf(maxMs, buffer * 1000 / rate)
            }
        }
        return Result(gaps, minMs, maxMs, maxCorrection)
    }

    @Test
    fun clockDriftEmptiesTheBufferWithoutRateControl() {
        // Before: a sound clock 200 ppm fast drains 64 ms in ~5 minutes, over and over.
        val fast = simulate(driftPpm = 200.0, control = false)
        println("before, +200 ppm, 30 min: $fast")
        assertTrue("expected gaps without rate control, got ${fast.gaps}", fast.gaps >= 4)
        // ...and a slow one fills the queue to the 200 ms cap, which is cleared.
        val slow = simulate(driftPpm = -200.0, control = false)
        println("before, -200 ppm, 30 min: $slow")
        assertTrue("expected the backlog cap to trip, got ${slow.gaps}", slow.gaps >= 1)
    }

    @Test
    fun rateControlHoldsTheBufferUnderClockDrift() {
        for (drift in listOf(-200.0, -50.0, 0.0, 50.0, 200.0)) {
            val r = simulate(driftPpm = drift, control = true)
            println("after, $drift ppm, 30 min: $r")
            assertEquals("gaps at $drift ppm", 0, r.gaps)
            assertTrue("buffer fell to ${r.minMs} ms at $drift ppm", r.minMs > 40.0)
            assertTrue("buffer rose to ${r.maxMs} ms at $drift ppm", r.maxMs < 90.0)
            assertTrue("correction ${r.maxCorrection} at $drift ppm", r.maxCorrection <= AudioRateControl.MAX_DEVIATION + 1e-12)
        }
    }

    @Test
    fun rateControlRefillsAfterLostTime() {
        // A 30 ms stretch of audio lost every 20 s (stalls the pacer could not
        // catch up on) with a slightly fast sound clock.
        val before = simulate(driftPpm = 100.0, control = false, lossEveryS = 20.0, lossMs = 30.0)
        val after = simulate(driftPpm = 100.0, control = true, lossEveryS = 20.0, lossMs = 30.0)
        println("lost time, before: $before")
        println("lost time, after:  $after")
        assertTrue("expected repeated gaps before, got ${before.gaps}", before.gaps >= 10)
        assertEquals("gaps with rate control", 0, after.gaps)
    }

    @Test
    fun correctionIsBoundedAndCentred() {
        val rc = AudioRateControl().apply { targetFrames = 1000.0 }
        assertEquals(1.0, rc.update(1000.0), 1e-12)
        rc.reset()
        assertEquals(1.0 + AudioRateControl.MAX_DEVIATION, rc.update(50_000.0), 1e-12)
        rc.reset()
        assertEquals(1.0 - AudioRateControl.MAX_DEVIATION, rc.update(0.0), 1e-12)
        rc.reset()
        assertEquals(-1.0, rc.smoothedFrames, 0.0)
        assertEquals(1.0, rc.factor, 0.0)
    }

    @Test
    fun perfMonitorMeasuresRealSpeed() {
        var now = 1_000L
        val snapshot = DsPerfSnapshot()
        val monitor = DsPerfMonitor(DS_FRAME_TIME_NS, snapshot) { now }
        monitor.reset()
        // One 500 ms window (30 frames) at exactly the DS rate, 4 ms of work each, one hidden.
        repeat(30) { i ->
            now += DS_FRAME_TIME_NS
            monitor.onSlice(1, 4_000_000L, hiddenFrame = i == 10, reanchors = 2L)
        }
        assertEquals(1.0, snapshot.speed, 0.01)
        assertEquals(4.0, snapshot.avgWorkMs, 0.01)
        assertEquals(4.0, snapshot.p95WorkMs, 0.01)
        assertEquals(1, snapshot.hiddenFrames)
        assertEquals(2L, snapshot.reanchors)
        // A phone holding 3.2x in a 4-frame-per-slice Speed Mode.
        repeat(40) {
            now += (4 * DS_FRAME_TIME_NS / 3.2).toLong()
            monitor.onSlice(4, 12_000_000L, hiddenFrame = false, reanchors = 2L)
        }
        assertEquals(3.2, snapshot.speed, 0.05)
        assertEquals(3.0, snapshot.worstWorkMs, 0.01)
    }

    @Test
    fun perfMonitorReportsVsyncWaitSeparatelyAndKeepsOutliersOutOfP95() {
        var now = 1_000L
        val snapshot = DsPerfSnapshot()
        val monitor = DsPerfMonitor(DS_FRAME_TIME_NS, snapshot) { now }
        monitor.reset()
        repeat(30) { i ->
            now += DS_FRAME_TIME_NS
            val work = if (i == 0) 19_000_000L else 5_000_000L
            monitor.onSlice(1, work, hiddenFrame = false, reanchors = 0L, waitNs = 7_000_000L)
        }
        assertEquals(5.5, snapshot.p95WorkMs, 0.01)
        assertEquals(19.0, snapshot.worstWorkMs, 0.01)
        assertEquals(7.0, snapshot.vsyncWaitMs, 0.01)
    }
}
