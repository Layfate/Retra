package com.retra.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VsyncFramePacerTest {
    /** A panel with a fixed period; waiting advances simulated time to the target VSync. */
    private class FakePanel(val period: Double, override val samples: Int = 100) : VsyncSource {
        override var vsyncCount = 0L
        override val lastVsyncNs: Long get() = (vsyncCount * period).toLong()
        override val periodNs: Double get() = period
        var stalled = false
        override fun awaitVsync(target: Long, timeoutNs: Long): Boolean {
            if (stalled) return false
            if (vsyncCount < target) vsyncCount = target
            return true
        }
        /** Simulated time passes while a frame runs. */
        fun spend(ns: Double, fromNs: Long) {
            val until = fromNs + ns
            while ((vsyncCount + 1) * period <= until) vsyncCount++
        }
    }

    private fun hz(rate: Double) = 1e9 / rate

    @Test
    fun locksOnPanelsThatAreWholeMultiplesOfTheDsRate() {
        for ((rate, interval) in listOf(60.0 to 1, 120.0 to 2, 59.94 to 1, 240.0 to 4)) {
            val pacer = VsyncFramePacer(DS_FRAME_TIME_NS, FakePanel(hz(rate)))
            assertTrue("$rate Hz should lock", pacer.refreshLock())
            assertEquals(interval, pacer.interval)
            assertEquals(rate / interval, pacer.lockedHz, 0.001)
        }
        // 60 Hz: the game runs 0.29% fast and its audio is read as much faster.
        val sixty = VsyncFramePacer(DS_FRAME_TIME_NS, FakePanel(hz(60.0))).apply { refreshLock() }
        assertEquals(60.0 / 59.8261, sixty.clockRatio, 0.0001)
    }

    @Test
    fun keepsTheDsClockOnOtherPanels() {
        for (rate in listOf(90.0, 144.0, 165.0, 75.0, 50.0)) {
            val pacer = VsyncFramePacer(DS_FRAME_TIME_NS, FakePanel(hz(rate)))
            assertFalse("$rate Hz should not lock", pacer.refreshLock())
            assertEquals(0, pacer.interval)
            assertEquals(1.0, pacer.clockRatio, 0.0)
        }
        // Not measured yet.
        assertFalse(VsyncFramePacer(DS_FRAME_TIME_NS, FakePanel(hz(60.0), samples = 3)).refreshLock())
    }

    /**
     * Before: the game on its own 59.83 Hz clock, the panel showing the newest
     * finished frame at each VSync. After: VsyncFramePacer. Counts VSyncs that
     * repeat the previous frame where a new one was due (a visible hitch).
     */
    private fun hitchesPerMinute(rate: Double, locked: Boolean, workNs: Double = 6_000_000.0): Int {
        val period = hz(rate)
        val n = Math.round(DS_FRAME_TIME_NS / period).toInt().coerceAtLeast(1)
        val shownAt = HashMap<Long, Long>() // vsync -> frame shown
        if (!locked) {
            // Frame k finishes at k * 16.715 ms + work; shown at the next VSync.
            var k = 0L
            while (k * DS_FRAME_TIME_NS < 60e9) {
                val done = k * DS_FRAME_TIME_NS + workNs
                val vsync = Math.ceil(done / period).toLong()
                shownAt[vsync] = k
                k++
            }
        } else {
            val panel = FakePanel(period)
            val pacer = VsyncFramePacer(DS_FRAME_TIME_NS, panel)
            assertTrue(pacer.refreshLock())
            var k = 0L
            while (panel.lastVsyncNs < 60e9) {
                assertEquals(VsyncFramePacer.ON_TIME, pacer.waitForNext(DS_CATCH_UP_FRAMES))
                val start = panel.lastVsyncNs
                val notBefore = pacer.presentNotBeforeNs()
                panel.spend(workNs, start)
                val done = start + workNs
                val vsync = maxOf(Math.ceil(done / period).toLong(), Math.ceil(notBefore / period).toLong())
                shownAt[vsync] = k
                k++
            }
        }
        // Walk VSyncs: the panel keeps the last frame until a newer one is due.
        val first = shownAt.keys.min() + 10
        val last = shownAt.keys.max() - 10
        var current = -1L
        var heldFor = 0
        var hitches = 0
        for (v in first..last) {
            val next = shownAt[v]
            if (next != null && next != current) {
                if (current >= 0 && heldFor != n) hitches++
                current = next
                heldFor = 1
            } else {
                heldFor++
            }
        }
        return hitches
    }

    @Test
    fun displayLockRemovesTheRepeatedFrameEverySixSeconds() {
        val before60 = hitchesPerMinute(60.0, locked = false)
        val after60 = hitchesPerMinute(60.0, locked = true)
        val before120 = hitchesPerMinute(120.0, locked = false, workNs = 4_000_000.0)
        val after120 = hitchesPerMinute(120.0, locked = true, workNs = 4_000_000.0)
        // 120 Hz with a frame cost that wanders around one VSync (8.3 ms).
        val after120Slow = hitchesPerMinute(120.0, locked = true, workNs = 9_000_000.0)
        println("uneven frames per minute, 60 Hz:  before $before60, after $after60")
        println("uneven frames per minute, 120 Hz: before $before120, after $after120 (9 ms frames: $after120Slow)")
        assertTrue("expected ~10 hitches a minute before, got $before60", before60 >= 8)
        assertEquals(0, after60)
        assertTrue("expected hitches at 120 Hz before, got $before120", before120 >= 8)
        assertEquals(0, after120)
        assertEquals(0, after120Slow)
    }

    @Test
    fun lateFramesCatchUpAndLongStallsDropTime() {
        val panel = FakePanel(hz(60.0))
        val pacer = VsyncFramePacer(DS_FRAME_TIME_NS, panel)
        assertTrue(pacer.refreshLock())
        assertEquals(VsyncFramePacer.ON_TIME, pacer.waitForNext(DS_CATCH_UP_FRAMES))
        // A 3-frame hiccup: the next frames run at once, hidden, until on time.
        panel.vsyncCount += 3
        assertEquals(VsyncFramePacer.BEHIND, pacer.waitForNext(DS_CATCH_UP_FRAMES))
        assertEquals(VsyncFramePacer.BEHIND, pacer.waitForNext(DS_CATCH_UP_FRAMES))
        assertEquals(VsyncFramePacer.ON_TIME, pacer.waitForNext(DS_CATCH_UP_FRAMES))
        assertEquals(0L, pacer.reanchorCount)
        // A long stall (app hitch): too much to catch up on, so that time is dropped.
        panel.vsyncCount += 30
        assertEquals(VsyncFramePacer.ON_TIME, pacer.waitForNext(DS_CATCH_UP_FRAMES))
        assertEquals(1L, pacer.reanchorCount)
        // No VSync arriving (screen off): fall back to the game's own clock.
        panel.stalled = true
        assertEquals(VsyncFramePacer.STALLED, pacer.waitForNext(DS_CATCH_UP_FRAMES))
    }

    @Test
    fun directPresentIsSentAtTheSamePointOfEverySlot() {
        // 60 Hz: one VSync per frame, so the GPU gets the frame as soon as it is done.
        val panel60 = FakePanel(hz(60.0))
        val pacer60 = VsyncFramePacer(DS_FRAME_TIME_NS, panel60)
        assertEquals(-1L, pacer60.presentSlotVsync())
        assertTrue(pacer60.refreshLock())
        assertEquals(VsyncFramePacer.ON_TIME, pacer60.waitForNext(DS_CATCH_UP_FRAMES))
        val start60 = panel60.vsyncCount
        assertEquals(start60, pacer60.presentSlotVsync())
        assertTrue(pacer60.awaitPresentSlot())
        assertEquals(start60, panel60.vsyncCount) // no wait

        // 120 Hz: two VSyncs per frame; a frame done early is sent one VSync after
        // its start, so early and late frames reach the compositor together.
        val panel120 = FakePanel(hz(120.0))
        val pacer120 = VsyncFramePacer(DS_FRAME_TIME_NS, panel120)
        assertTrue(pacer120.refreshLock())
        repeat(5) {
            assertEquals(VsyncFramePacer.ON_TIME, pacer120.waitForNext(DS_CATCH_UP_FRAMES))
            val start = panel120.vsyncCount
            assertEquals(start + 1, pacer120.presentSlotVsync())
            assertTrue(pacer120.awaitPresentSlot())
            assertEquals(start + 1, panel120.vsyncCount)
        }
        // A frame that ran past its slot is sent at once.
        assertEquals(VsyncFramePacer.ON_TIME, pacer120.waitForNext(DS_CATCH_UP_FRAMES))
        val late = panel120.vsyncCount
        panel120.vsyncCount += 1
        assertTrue(pacer120.awaitPresentSlot())
        assertEquals(late + 1, panel120.vsyncCount)
        // Unlocked or reset: no direct present slot.
        pacer120.reset()
        assertEquals(-1L, pacer120.presentSlotVsync())
        assertFalse(pacer120.awaitPresentSlot())
    }

    @Test
    fun refreshRateChangeRelocks() {
        val panel120 = FakePanel(hz(120.0))
        val pacer = VsyncFramePacer(DS_FRAME_TIME_NS, panel120)
        assertTrue(pacer.refreshLock())
        assertEquals(2, pacer.interval)
        // The same pacer on a source now at 60 Hz picks one VSync per frame.
        val switching = object : VsyncSource by panel120 {
            override val periodNs: Double get() = hz(60.0)
        }
        val pacer2 = VsyncFramePacer(DS_FRAME_TIME_NS, switching)
        assertTrue(pacer2.refreshLock())
        assertEquals(1, pacer2.interval)
    }
}
