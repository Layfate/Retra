package com.retra.emulator

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Choreographer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Display-locked pacing for Nintendo DS games at 1x.
 *
 * A DS makes 59.8261 frames per second and a phone panel refreshes at 60 Hz
 * (or 120 Hz). Paced by its own clock, the game drifts against the panel and
 * about every 5.7 s one frame stays on screen twice: a small hitch while
 * walking or scrolling. Here each DS frame starts on a display VSync instead
 * (every VSync at 60 Hz, every second one at 120 Hz), so every frame is shown
 * for exactly the same time. The game runs 0.29% fast, which nobody can see;
 * the audio is read [clockRatio] faster to match (5 cents of pitch), and
 * the audio rate control absorbs anything left.
 *
 * Only when the panel rate is a whole multiple of the DS rate within
 * [MAX_MISMATCH] (60, 120, 59.94 Hz...). On 90 or 144 Hz the game keeps its
 * own clock (EmulationFramePacer).
 */
internal interface VsyncSource {
    /** VSyncs since start, counting ones whose callback was missed. */
    val vsyncCount: Long
    /** Timestamp of the latest VSync (System.nanoTime base). */
    val lastVsyncNs: Long
    /** Measured VSync period in ns (0 until known). */
    val periodNs: Double
    /** Clean single-period samples behind [periodNs]. */
    val samples: Int
    /** Blocks until [vsyncCount] reaches [target] or [timeoutNs] passes. */
    fun awaitVsync(target: Long, timeoutNs: Long): Boolean
}

internal class VsyncFramePacer(
    private val sourceFrameNs: Long,
    private val source: VsyncSource
) {
    /** VSyncs per emulated frame (0 = not locked). */
    var interval = 0
        private set

    /** Game time per real time while locked (e.g. 1.0029 on a 60 Hz panel). */
    var clockRatio = 1.0
        private set

    /** Frame rate the game runs at while locked, 0 otherwise. */
    var lockedHz = 0.0
        private set

    /** Stalls too long to catch up on (game time dropped), like EmulationFramePacer.reanchorCount. */
    var reanchorCount = 0L
        private set

    private var nextTarget = -1L
    private var frameStartNs = 0L
    private var frameStartVsync = -1L

    /** Speed change, resume or state load: the next frame starts on the next VSync. */
    fun reset() {
        nextTarget = -1L
        frameStartVsync = -1L
    }

    /** True when the display rhythm can drive the game now (call before [waitForNext]). */
    fun refreshLock(): Boolean {
        val period = source.periodNs
        if (source.samples < MIN_SAMPLES || period <= 0.0) return unlock()
        val n = (sourceFrameNs / period).roundToInt().coerceAtLeast(1)
        val frameNs = n * period
        if (abs(frameNs - sourceFrameNs) / sourceFrameNs > MAX_MISMATCH) return unlock()
        if (n != interval) {
            interval = n
            nextTarget = -1L
        }
        clockRatio = sourceFrameNs / frameNs
        lockedHz = 1e9 / frameNs
        return true
    }

    private fun unlock(): Boolean {
        interval = 0
        frameStartVsync = -1L
        clockRatio = 1.0
        lockedHz = 0.0
        nextTarget = -1L
        return false
    }

    /**
     * Waits for the VSync the next frame is due on. [BEHIND]: the game is at
     * least a frame late, run the next frame now (hidden). [STALLED]: no
     * VSync arrived in time; pace this frame by the game's own clock.
     */
    fun waitForNext(catchUpFrames: Long): Int {
        val n = interval
        if (n <= 0) return STALLED
        val now = source.vsyncCount
        if (nextTarget < 0L) nextTarget = now + 1
        val behind = now - nextTarget
        if (behind > catchUpFrames * n) {
            // Too far behind to catch up: drop that time and start from now.
            nextTarget = now
            reanchorCount++
        } else if (behind >= n) {
            start()
            return BEHIND
        }
        if (now < nextTarget) {
            val timeoutNs = ((nextTarget - now + 2) * source.periodNs).roundToLong()
            if (!source.awaitVsync(nextTarget, timeoutNs)) {
                nextTarget = -1L
                return STALLED
            }
        }
        start()
        return ON_TIME
    }

    private fun start() {
        frameStartNs = source.lastVsyncNs
        frameStartVsync = nextTarget
        nextTarget += interval
    }

    /**
     * VSync after which the frame that started last may be handed to the GPU
     * on the direct path: one VSync before the next frame starts (the start
     * itself at 60 Hz, start + 1 at 120 Hz). Every frame then reaches the
     * compositor at the same point of its slot, which keeps the rhythm even.
     */
    fun presentSlotVsync(): Long =
        if (interval <= 0 || frameStartVsync < 0L) -1L else frameStartVsync + interval - 1

    /**
     * Waits (on the emulation thread) for [presentSlotVsync]. Returns at once
     * at 60 Hz, or when the frame ran past its slot; false if no VSync came.
     */
    fun awaitPresentSlot(): Boolean {
        val target = presentSlotVsync()
        if (target < 0L) return false
        if (source.vsyncCount >= target) return true
        val timeoutNs = ((target - source.vsyncCount + 2) * source.periodNs).roundToLong()
        return source.awaitVsync(target, timeoutNs)
    }

    /**
     * Earliest VSync timestamp at which the frame that just started may be
     * shown: [interval] VSyncs after its start (half a period early, so
     * timestamp jitter never pushes it a VSync late). A frame that finishes
     * early on 120 Hz then still waits its turn instead of showing one VSync
     * early, which would make an uneven 1-3-1-3 rhythm.
     */
    fun presentNotBeforeNs(): Long =
        if (interval <= 0) 0L else frameStartNs + ((interval - 0.5) * source.periodNs).roundToLong()

    companion object {
        const val ON_TIME = 0
        const val BEHIND = 1
        const val STALLED = 2
        /** At most 0.4% faster/slower than a real DS (60 Hz panels need 0.29%). */
        const val MAX_MISMATCH = 0.004
        const val MIN_SAMPLES = 30
    }
}

/**
 * Display VSync on its own thread (Choreographer of a HandlerThread), so
 * work on the UI thread never delays or hides a VSync. Measures the real
 * period from the timestamps and follows refresh-rate changes.
 */
internal class VsyncClock : VsyncSource, Choreographer.FrameCallback {
    private val lock = Object()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var running = false
    private var offPeriod = 0

    @Volatile override var vsyncCount = 0L
        private set
    @Volatile override var lastVsyncNs = 0L
        private set
    @Volatile override var periodNs = 0.0
        private set
    @Volatile override var samples = 0
        private set

    fun start() {
        if (running) return
        vsyncCount = 0L
        lastVsyncNs = 0L
        periodNs = 0.0
        samples = 0
        offPeriod = 0
        running = true
        val t = HandlerThread("Retra-Vsync", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        thread = t
        handler = Handler(t.looper).also { h ->
            h.post { if (running) Choreographer.getInstance().postFrameCallback(this) }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        handler?.post { Choreographer.getInstance().removeFrameCallback(this) }
        thread?.quitSafely()
        thread = null
        handler = null
        synchronized(lock) { lock.notifyAll() }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val last = lastVsyncNs
        if (last > 0L) {
            val delta = (frameTimeNanos - last).toDouble()
            val period = periodNs
            if (period <= 0.0) {
                if (delta in MIN_PERIOD_NS..MAX_PERIOD_NS) {
                    periodNs = delta
                    samples = 1
                }
                vsyncCount++
            } else {
                val steps = (delta / period).roundToLong().coerceAtLeast(1L)
                if (steps == 1L && abs(delta - period) < period * 0.25) {
                    periodNs = period + (delta - period) * PERIOD_SMOOTHING
                    samples++
                    offPeriod = 0
                } else if (++offPeriod >= RESEED_AFTER && delta in MIN_PERIOD_NS..MAX_PERIOD_NS) {
                    // The panel changed refresh rate (e.g. 120 -> 60 Hz): measure again.
                    periodNs = delta
                    samples = 1
                    offPeriod = 0
                }
                vsyncCount += steps
            }
        }
        lastVsyncNs = frameTimeNanos
        synchronized(lock) { lock.notifyAll() }
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun awaitVsync(target: Long, timeoutNs: Long): Boolean {
        val deadline = System.nanoTime() + timeoutNs.coerceAtLeast(0L)
        synchronized(lock) {
            while (running && vsyncCount < target) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) return false
                try {
                    lock.wait(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
                } catch (_: InterruptedException) {
                    return false
                }
            }
        }
        return vsyncCount >= target
    }

    private companion object {
        const val MIN_PERIOD_NS = 4_000_000.0  // 250 Hz
        const val MAX_PERIOD_NS = 40_000_000.0 // 25 Hz
        const val PERIOD_SMOOTHING = 0.02
        const val RESEED_AFTER = 8
    }
}
