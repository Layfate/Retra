package com.retra.emulator

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Speed Mode for Nintendo DS games.
 *
 * A DS frame costs many times a GBA frame (two ARM CPUs, 3D, two screens), so
 * most phones cannot run a DS game at 8x or 16x. Driving the slice planner,
 * the wall-clock governor and the audio at a multiplier the phone cannot reach
 * goes wrong in three ways:
 *  - slices are planned for the selected speed (8 frames each at 16x) but
 *    take far longer than one display refresh, so the picture stutters and the
 *    controls lag;
 *  - the governor is always late and keeps resetting, so the speed swings;
 *  - audio is compressed for the selected speed while the game runs slower,
 *    leaving only a fraction of the sound needed and filling the rest with
 *    gaps.
 *
 * This runs DS Speed Mode at the selected multiplier when the phone can hold
 * it, otherwise at the fastest speed it can hold steadily (never above the
 * selected one, never below 1x). It measures how busy the emulation thread is
 * every [WINDOW_NS] and aims for [TARGET_UTILIZATION]: close to flat out, so
 * the game runs as fast as the phone allows, with a little room for Android. [audioSpeed] is the speed the game
 * actually ran at, so the audio is compressed by exactly that much.
 */
internal class DsSpeedController(
    private val frameTimeNs: Long,
    private val nanoTime: () -> Long = System::nanoTime
) {
    /** Multiplier the slice planner and governor should run at. */
    var effectiveSpeed = 1.0
        private set

    /** Multiplier the game really ran at; the audio is compressed by this. */
    var audioSpeed = 1.0
        private set

    /**
     * True once the phone, running flat out, could not reach the selected
     * speed. It stays set until Speed Mode restarts, so the loop can draw less
     * often without switching back and forth.
     */
    var phoneLimited = false
        private set

    /** Speed measured over the last window (0 until the first one); shown to the player. */
    var reachedSpeed = 0.0
        private set

    private var frameCostNs = 0.0 // learned at 1x: work per emulated frame
    private var windowStartNs = 0L
    private var windowFrames = 0L
    private var windowWorkNs = 0L
    private var lastUtilization = 0.0

    /** A frame ran at 1x (or slower): learn what a frame costs on this phone. */
    fun onNormalFrame(workNs: Long) {
        if (workNs <= 0L) return
        val sample = workNs.toDouble()
        frameCostNs = if (frameCostNs <= 0.0) sample else frameCostNs * 0.95 + sample * 0.05
    }

    /** Speed Mode was turned on or its multiplier changed. Returns the speed to start at. */
    fun begin(selected: Double): Double {
        val start = if (frameCostNs > 0.0) {
            val capacity = frameTimeNs.toDouble() / frameCostNs
            capacity * TARGET_UTILIZATION
        } else {
            START_SPEED
        }
        effectiveSpeed = quantize(start.coerceIn(1.0, selected))
        audioSpeed = effectiveSpeed
        reachedSpeed = 0.0
        phoneLimited = false
        windowStartNs = nanoTime()
        windowFrames = 0L
        windowWorkNs = 0L
        lastUtilization = 0.0
        return effectiveSpeed
    }

    /**
     * One fast-forward slice finished: [frames] emulated frames and [workNs]
     * of busy time. Returns true when [effectiveSpeed] changed and the caller
     * should replan its slices.
     */
    fun onSlice(selected: Double, frames: Int, workNs: Long): Boolean {
        windowFrames += frames.coerceAtLeast(0).toLong()
        windowWorkNs += workNs.coerceAtLeast(0L)
        val now = nanoTime()
        val wallNs = now - windowStartNs
        if (wallNs < WINDOW_NS || windowFrames <= 0L) return false

        val actual = windowFrames.toDouble() * frameTimeNs / wallNs
        reachedSpeed = actual.coerceIn(1.0, selected)
        val utilization = (windowWorkNs.toDouble() / wallNs).coerceIn(0.01, 1.0)
        lastUtilization = utilization
        windowStartNs = now
        windowFrames = 0L
        windowWorkNs = 0L

        // When the phone keeps up, the governor holds the game at exactly
        // effectiveSpeed; when it does not, use what was measured.
        audioSpeed = if (utilization < SATURATED) effectiveSpeed else actual.coerceIn(1.0, selected)

        // Speed the phone could hold at the target load, from the speed it
        // just reached and how busy that kept it.
        val capacity = actual / utilization
        var next = (capacity * TARGET_UTILIZATION).coerceIn(1.0, selected)
        // Climb in steps (a cold CPU reports a pessimistic capacity); drop at once.
        next = minOf(next, effectiveSpeed * MAX_STEP_UP)
        next = quantize(next).coerceIn(1.0, selected)
        if (!phoneLimited && utilization >= LIMITED_UTILIZATION && next < selected) {
            phoneLimited = true
            effectiveSpeed = next
            if (utilization < SATURATED) audioSpeed = effectiveSpeed
            return true // replan: the loop now draws less often
        }

        val reachedSelected = next >= selected && effectiveSpeed < selected
        if (!reachedSelected && abs(next - effectiveSpeed) < effectiveSpeed * MIN_CHANGE) return false
        effectiveSpeed = next
        if (utilization < SATURATED) audioSpeed = effectiveSpeed
        return true
    }

    private fun quantize(speed: Double): Double = (speed * 20.0).roundToInt() / 20.0

    companion object {
        const val WINDOW_NS = 250_000_000L
        const val TARGET_UTILIZATION = 0.95
        private const val SATURATED = 0.97
        private const val LIMITED_UTILIZATION = 0.9
        private const val MAX_STEP_UP = 1.35
        private const val MIN_CHANGE = 0.06
        private const val START_SPEED = 2.0
    }
}
