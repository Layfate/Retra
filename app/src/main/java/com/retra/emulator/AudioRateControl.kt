package com.retra.emulator

import android.media.AudioTrack

/**
 * Dynamic rate control for Nintendo DS audio (the method RetroArch uses).
 *
 * The emulator makes audio on the frame pacer's clock (the CPU's monotonic
 * clock) and Android plays it on the sound chip's clock. The two never match
 * exactly (50-200 ppm apart is normal), and a DS frame that is badly late
 * makes the pacer drop that time, so without correction the buffer slowly
 * empties (a gap) or fills up to the cap (the queue is cleared: also a gap).
 *
 * This turns the buffer level into a tiny change of the rate the game's audio
 * is read at: above [targetFrames] the native resampler reads a little faster
 * and makes fewer output frames, below it a little slower. The change is at
 * most [maxDeviation] (0.5%, about 8 cents of pitch: inaudible), which is far
 * more than any real clock difference, so the buffer settles at the target
 * and quietly refills after a stall (32 ms takes roughly 6-13 s).
 *
 * Updated on the emulation thread without allocating; [factor] and
 * [smoothedFrames] are volatile so the performance overlay can read them.
 */
internal class AudioRateControl(
    private val maxDeviation: Double = MAX_DEVIATION,
    private val smoothing: Double = SMOOTHING
) {
    /** Buffer level to hold, in output frames (the start-up prebuffer). */
    var targetFrames = 0.0

    /** Multiplier for the game-audio read rate: 1 ± [maxDeviation]. */
    @Volatile
    var factor = 1.0
        private set

    /** Smoothed buffer level in frames (-1 until the first sample). */
    @Volatile
    var smoothedFrames = -1.0
        private set

    fun reset() {
        factor = 1.0
        smoothedFrames = -1.0
    }

    /** One audio pump: [bufferedFrames] are queued or not yet played. Returns [factor]. */
    fun update(bufferedFrames: Double): Double {
        if (targetFrames <= 0.0) return factor
        val level = bufferedFrames.coerceAtLeast(0.0)
        // Per-frame samples jitter by a whole DS frame of audio (the writer
        // hands AudioTrack one packet at a time); smooth over ~1/3 s.
        smoothedFrames = if (smoothedFrames < 0.0) level else smoothedFrames + (level - smoothedFrames) * smoothing
        val error = ((smoothedFrames - targetFrames) / targetFrames).coerceIn(-1.0, 1.0)
        factor = 1.0 + maxDeviation * error
        return factor
    }

    companion object {
        const val MAX_DEVIATION = 0.005
        const val SMOOTHING = 0.05
    }
}

/**
 * Audio handed to AudioTrack but not played yet, for the rate control: frames
 * written since the last flush minus the playback head's progress since then.
 * Writer thread for every call; [pendingFrames] is read by the emulation thread.
 */
internal class AudioTrackLevel {
    var framesWritten = 0L
    private var headBaseline = 0L

    @Volatile
    var pendingFrames = 0L
        private set

    /** Right after AudioTrack was flushed or (re)built: nothing is pending. */
    fun rebaseline(track: AudioTrack?) {
        framesWritten = 0L
        headBaseline = head(track)
        pendingFrames = 0L
    }

    fun publish(track: AudioTrack?) {
        val head = head(track)
        var played = head - headBaseline
        if (played < 0L) {
            // Some HALs reset the head lazily (at play() rather than flush()).
            headBaseline = head
            played = 0L
        } else if (played > framesWritten) {
            headBaseline = head - framesWritten
            played = framesWritten
        }
        pendingFrames = framesWritten - played
    }

    private fun head(track: AudioTrack?): Long = try {
        (track?.playbackHeadPosition ?: 0).toLong() and 0xFFFFFFFFL
    } catch (_: Throwable) {
        0L
    }
}
