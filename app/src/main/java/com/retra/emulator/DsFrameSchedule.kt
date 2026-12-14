package com.retra.emulator

/**
 * Which DS frames run in each display slot, for every speed.
 *
 * A slot is one DS frame time on the display's clock (one VSync at 60 Hz,
 * two at 120 Hz; see VsyncFramePacer). At a speed of [multiplier]/[divisor]
 * the slots run [multiplier] frames every [divisor] slots, spread as evenly as
 * whole frames allow, and only the last frame of a slot is drawn:
 *
 *     0.25x  1/4  1 0 0 0 1 0 0 0   every frame shown for four slots
 *     0.5x   1/2  1 0 1 0           two slots
 *     1x     1/1  1 1 1 1
 *     1.5x   3/2  1 2 1 2           a new picture every slot, 90 frames a second
 *     3x     3/1  3 3 3 3           two hidden frames, one drawn, per slot
 *
 * The emulated clock is untouched: every frame still runs its CPUs, timers,
 * DMA, sound and input in full; a hidden frame only skips its 2D and 3D.
 * Counting in integers keeps the ratio exact over any length of play, and the
 * display gets one fresh picture per slot (or a steady 2 or 4 slots each in
 * slow motion), never a frame repeated by drift between two clocks.
 */
internal class DsFrameSchedule {
    var multiplier = 1
        private set
    var divisor = 1
        private set
    private var phase = 0

    /** The speed changed (or play resumed): start the pattern at a slot that runs a frame. */
    fun reset(speed: Double) {
        val ratio = EmulationSpeedPolicy.ratio(speed)
        multiplier = ratio.multiplier
        divisor = ratio.divisor
        phase = (divisor - multiplier).coerceAtLeast(0)
    }

    /** Frames to run in the next slot (0 in slow motion's waiting slots). */
    fun nextFrames(): Int {
        phase += multiplier
        val frames = phase / divisor
        phase -= frames * divisor
        return frames.coerceAtMost(MAX_FRAMES_PER_SLOT)
    }

    companion object {
        /** The native slice's limit (runTurboSlice): 16x on a 60 Hz slot. */
        const val MAX_FRAMES_PER_SLOT = 16
    }
}

/**
 * The speed the game really runs at: emulated frames over elapsed real time,
 * measured over [WINDOW_NS] windows from a monotonic clock. Shown to the
 * player and in the DS overlay instead of the selected multiplier.
 */
internal class EmulationSpeedMeter(
    private val frameTimeNs: Long,
    private val nanoTime: () -> Long = System::nanoTime
) {
    /** Last measured speed, 0 until the first window after [reset]. */
    var speed = 0.0
        private set

    private var windowStartNs = 0L
    private var windowFrames = 0L

    fun reset() {
        speed = 0.0
        windowStartNs = nanoTime()
        windowFrames = 0L
    }

    fun onFrames(frames: Int) {
        if (windowStartNs == 0L) reset()
        windowFrames += frames.coerceAtLeast(0)
        val now = nanoTime()
        val elapsed = now - windowStartNs
        if (elapsed < WINDOW_NS) return
        speed = windowFrames.toDouble() * frameTimeNs / elapsed
        windowStartNs = now
        windowFrames = 0L
    }

    companion object {
        const val WINDOW_NS = 500_000_000L
    }
}

/**
 * Whether display-locked Speed Mode still fits this phone. A slot's frames
 * must finish with room for the GPU before the next VSync, or its picture
 * reaches the screen together with the next slot's and one of them is never
 * seen (1.5x alternates 1- and 2-frame slots, so the long ones go first).
 * When more than [MAX_OVER] of [WINDOW] slots (10%) run over [BUDGET] of a
 * slot, the slots do not fit, and Speed Mode leaves the display clock until
 * the speed changes: it runs on the wall-clock governor instead, as it does
 * when the phone is the limit. A rare slow frame (a spike) costs one picture,
 * as it does at 1x, and does not count against the fit.
 */
internal class DsSlotFit {
    var fits = true
        private set
    private var slots = 0
    private var over = 0

    fun reset() {
        fits = true
        slots = 0
        over = 0
    }

    /** One display-locked Speed Mode slot of [slotNs] took [workNs] on the emulation thread. */
    fun onSlot(workNs: Long, slotNs: Double) {
        if (!fits || slotNs <= 0.0) return
        if (workNs > slotNs * BUDGET && ++over > MAX_OVER) fits = false
        if (++slots >= WINDOW) {
            slots = 0
            over = 0
        }
    }

    companion object {
        const val BUDGET = 0.75
        const val WINDOW = 120
        const val MAX_OVER = 12
    }
}
