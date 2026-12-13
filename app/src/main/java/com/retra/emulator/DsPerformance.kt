package com.retra.emulator

import android.graphics.Color
import android.graphics.Typeface
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import java.util.Locale

/**
 * Nintendo DS performance numbers: what the game really achieves on this
 * phone, so sound and speed problems can be measured instead of guessed.
 *
 * [DsPerfMonitor] runs on the emulation thread: it only adds to plain fields
 * and, every [WINDOW_NS], copies the window's results into the volatile
 * [DsPerfSnapshot]. The UI thread formats them for the overlay (Settings →
 * Advanced → Nintendo DS → Performance overlay) and, while it is on, logs
 * them every 5 s under the `RetraPerf` tag (`adb logcat -s RetraPerf`).
 */
internal class DsPerfSnapshot {
    /** Emulated frames per second over the last window, as a share of 59.83 fps (1.0 = full speed). */
    @Volatile var speed = 0.0
    @Volatile var avgWorkMs = 0.0
    @Volatile var p95WorkMs = 0.0
    @Volatile var worstWorkMs = 0.0
    @Volatile var coreMs = 0.0
    @Volatile var videoMs = 0.0
    @Volatile var vsyncWaitMs = 0.0
    @Volatile var rewindMaxMs = 0.0
    @Volatile var rewindSamples = 0L
    /** Catch-up frames run without drawing in the last window. */
    @Volatile var hiddenFrames = 0
    /** Stalls too long to catch up on, since the game started. */
    @Volatile var reanchors = 0L
    @Volatile var windows = 0L
    /** Display rate the game is locked to at 1x (0 = its own 59.83 Hz clock). */
    @Volatile var lockedHz = 0.0
    /** When an emulated frame last took longer than a DS frame (System.nanoTime, 0 = never). */
    @Volatile var lastSlowFrameNs = 0L
}

internal class DsPerfMonitor(
    private val frameTimeNs: Long,
    private val snapshot: DsPerfSnapshot,
    private val nativeStages: LongArray? = null,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private var windowStartNs = 0L
    private var frames = 0L
    private var slices = 0L
    private var workNs = 0L
    private var worstNs = 0L
    private var vsyncWaitNs = 0L
    private var hidden = 0
    private val workHistogram = IntArray(129) // 0.5 ms buckets, with an overflow bucket.

    fun reset() {
        nativeStages?.let(DsNative::dsDrainFrameTiming)
        clearWindow(nanoTime())
    }

    private fun clearWindow(now: Long) {
        windowStartNs = now
        frames = 0L
        slices = 0L
        workNs = 0L
        worstNs = 0L
        vsyncWaitNs = 0L
        hidden = 0
        workHistogram.fill(0)
    }

    /**
     * One pass of the emulation loop: [emulatedFrames] DS frames ran in
     * [sliceWorkNs] ([hiddenFrame]: a catch-up frame that was not drawn).
     */
    fun onSlice(emulatedFrames: Int, sliceWorkNs: Long, hiddenFrame: Boolean, reanchors: Long, waitNs: Long = 0L) {
        if (windowStartNs == 0L) clearWindow(nanoTime())
        frames += emulatedFrames.coerceAtLeast(0)
        slices++
        workNs += sliceWorkNs.coerceAtLeast(0L)
        // Worst cost of one emulated frame (a fast-forward slice holds several).
        val perFrame = sliceWorkNs.coerceAtLeast(0L) / emulatedFrames.coerceAtLeast(1)
        if (perFrame > worstNs) worstNs = perFrame
        val bucket = (perFrame / BUCKET_NS).coerceAtMost(workHistogram.lastIndex.toLong()).toInt()
        workHistogram[bucket]++
        vsyncWaitNs += waitNs
        if (hiddenFrame) hidden++
        val now = nanoTime()
        if (perFrame > frameTimeNs) snapshot.lastSlowFrameNs = now
        val wallNs = now - windowStartNs
        if (wallNs < WINDOW_NS) return
        snapshot.speed = frames.toDouble() * frameTimeNs / wallNs
        snapshot.avgWorkMs = if (frames > 0) workNs / 1_000_000.0 / frames else 0.0
        snapshot.p95WorkMs = percentile95Ns() / 1_000_000.0
        snapshot.worstWorkMs = worstNs / 1_000_000.0
        snapshot.vsyncWaitMs = vsyncWaitNs / 1_000_000.0 / slices
        nativeStages?.let { stages ->
            DsNative.dsDrainFrameTiming(stages)
            snapshot.coreMs = stages[0] / 1_000_000.0 / stages[1].coerceAtLeast(1L)
            snapshot.videoMs = stages[2] / 1_000_000.0 / stages[3].coerceAtLeast(1L)
            snapshot.rewindMaxMs = maxOf(snapshot.rewindMaxMs, stages[4] / 1_000_000.0)
            snapshot.rewindSamples += stages[5]
        }
        snapshot.hiddenFrames = hidden
        snapshot.reanchors = reanchors
        snapshot.windows++
        clearWindow(now)
    }

    private fun percentile95Ns(): Long {
        var remaining = (slices * 95 + 99) / 100
        for (bucket in workHistogram.indices) {
            remaining -= workHistogram[bucket]
            if (remaining <= 0) {
                return if (bucket == workHistogram.lastIndex) worstNs
                else minOf((bucket + 1) * BUCKET_NS, worstNs)
            }
        }
        return worstNs
    }

    companion object {
        const val WINDOW_NS = 500_000_000L
        private const val BUCKET_NS = 500_000L
    }
}

/**
 * Intervals between frames (GL draws, or display presents from EGL), per
 * [DsPerfMonitor.WINDOW_NS] window: rate, p95/p99 and the longest gap. A gap
 * over 1.5x the window's typical interval is a long gap (a visible hitch);
 * each one is put down to what happened just before it ([classify]).
 */
internal class DsFrameCadence(private val classify: ((gapStartNs: Long, gapEndNs: Long) -> Int)? = null) {
    private var lastFrameNs = 0L
    private var elapsedNs = 0L
    private var worstGapNs = 0L
    private var intervals = 0
    private val histogram = IntArray(HISTOGRAM_BUCKETS) // 0.25 ms buckets, the last one overflow
    private var typicalNs = 0L
    @Volatile var fps = 0.0
        private set
    @Volatile var worstGapMs = 0.0
        private set
    @Volatile var p95Ms = 0.0
        private set
    @Volatile var p99Ms = 0.0
        private set
    /** Long gaps since the game started, by cause (see [CAUSE_REWIND] and the others). */
    val longGaps = LongArray(CAUSES)

    /** Returns the number of intervals in a completed window, or zero. */
    fun add(timestampNs: Long): Int {
        if (timestampNs <= lastFrameNs) return 0
        val previous = lastFrameNs
        lastFrameNs = timestampNs
        if (previous == 0L) return 0
        val gap = timestampNs - previous
        elapsedNs += gap
        worstGapNs = maxOf(worstGapNs, gap)
        intervals++
        histogram[(gap / BUCKET_NS).coerceAtMost(HISTOGRAM_BUCKETS - 1L).toInt()]++
        val typical = typicalNs
        if (typical > 0L && gap * 2 > typical * 3) {
            val cause = classify?.invoke(previous, timestampNs) ?: CAUSE_OTHER
            longGaps[cause.coerceIn(0, CAUSES - 1)]++
        }
        if (elapsedNs < DsPerfMonitor.WINDOW_NS) return 0
        fps = intervals * 1e9 / elapsedNs
        worstGapMs = worstGapNs / 1e6
        typicalNs = percentileNs(50)
        p95Ms = percentileNs(95) / 1e6
        p99Ms = percentileNs(99) / 1e6
        elapsedNs = 0L
        worstGapNs = 0L
        histogram.fill(0)
        return intervals.also { intervals = 0 }
    }

    private fun percentileNs(percent: Int): Long {
        var remaining = (intervals.toLong() * percent + 99) / 100
        for (bucket in histogram.indices) {
            remaining -= histogram[bucket]
            if (remaining <= 0) {
                return if (bucket == histogram.lastIndex) worstGapNs
                else minOf((bucket + 1) * BUCKET_NS, worstGapNs)
            }
        }
        return worstGapNs
    }

    companion object {
        /** A rewind capture ran shortly before the gap. */
        const val CAUSE_REWIND = 0
        /** An emulated frame took longer than a DS frame (the core or its drawing fell behind). */
        const val CAUSE_SLOW_FRAME = 1
        /** Neither: the frames were on time, so the hitch is in presentation (VSync, mailbox, SurfaceTexture, compositor). */
        const val CAUSE_OTHER = 2
        const val CAUSES = 3
        private const val BUCKET_NS = 250_000L
        private const val HISTOGRAM_BUCKETS = 400
    }
}

/**
 * Software estimate of input latency (DS overlay only): from the touch
 * event's timestamp to the first emulated frame that samples it, to that
 * frame's GL draw and, where EGL reports it, to its display present. The game
 * itself usually reacts a frame or more after it reads the input, so these
 * are lower bounds of what the player feels, not the full latency.
 *
 * Every clock here is CLOCK_MONOTONIC (MotionEvent time, System.nanoTime,
 * EGL present time), so the times compare directly.
 */
internal object DsInputProbe {
    @Volatile var enabled = false
    /** Timestamp of the touch event being handled now (UI thread). */
    @Volatile var eventNs = 0L
    private val pending = java.util.concurrent.atomic.AtomicLong(0L)
    private val lock = Any()
    private var publishedNs = 0L
    private var publishedGeneration = 0L
    @Volatile private var hasPublished = false
    val toFrame = DsLatencyStats()
    val toDraw = DsLatencyStats()
    val toDisplay = DsLatencyStats()

    fun reset() {
        pending.set(0L)
        synchronized(lock) {
            publishedNs = 0L
            hasPublished = false
        }
        toFrame.clear()
        toDraw.clear()
        toDisplay.clear()
    }

    /** UI thread: a key changed or the DS screen was touched. Keeps the oldest input not yet sampled. */
    fun mark() {
        if (!enabled) return
        val at = eventNs.takeIf { it > 0L } ?: System.nanoTime()
        pending.compareAndSet(0L, at)
    }

    /** Emulation thread, just before a frame reads the input: the input it samples, or 0. */
    fun takeSampled(): Long {
        val input = pending.getAndSet(0L)
        if (input != 0L) toFrame.add(System.nanoTime() - input)
        return input
    }

    /** Emulation thread: the first shown frame that sampled [inputNs] is [generation]. */
    fun onPublished(generation: Long, inputNs: Long) {
        synchronized(lock) {
            if (publishedNs == 0L) publishedNs = inputNs
            publishedGeneration = generation
            hasPublished = true
        }
    }

    /** GL thread: the input [generation] (or an older frame) carries, or 0. */
    fun takeForDraw(generation: Long): Long {
        if (!hasPublished) return 0L
        synchronized(lock) {
            if (!hasPublished || generation < publishedGeneration) return 0L
            hasPublished = false
            return publishedNs.also { publishedNs = 0L }
        }
    }
}

/** The last [CAPACITY] latency samples; read on the UI thread. */
internal class DsLatencyStats {
    private val samples = LongArray(CAPACITY)
    private var count = 0
    private var next = 0
    private var total = 0L

    @Synchronized fun add(ns: Long) {
        if (ns <= 0L || ns > MAX_NS) return
        samples[next] = ns
        next = (next + 1) % CAPACITY
        if (count < CAPACITY) count++
        total++
    }

    @Synchronized fun clear() {
        count = 0
        next = 0
        total = 0L
    }

    /** Samples since the game started. */
    @get:Synchronized val totalSamples: Long get() = total

    /** Average, p95 and worst of the recent samples in ms, or null with none. */
    @Synchronized fun summaryMs(): DoubleArray? {
        if (count == 0) return null
        val sorted = samples.copyOf(count).also { it.sort() }
        val p95 = sorted[((count * 95 + 99) / 100 - 1).coerceIn(0, count - 1)]
        return doubleArrayOf(sorted.average() / 1e6, p95 / 1e6, sorted.last() / 1e6)
    }

    private companion object {
        const val CAPACITY = 64
        const val MAX_NS = 1_000_000_000L
    }
}

/** Draw timing and, where EGL exposes the display fence, presentation timing. */
internal class DsGlDrawTiming(snapshot: DsPerfSnapshot) {
    private val classify: (Long, Long) -> Int = { start, end ->
        // A present lags its frame's emulation by the pipeline (about 2-3
        // refreshes), so look back a little before the gap starts.
        val from = start - CAUSE_LOOKBACK_NS
        val rewind = runCatching { DsNative.dsLastRewindCaptureNs() }.getOrDefault(0L)
        when {
            rewind in from..end -> DsFrameCadence.CAUSE_REWIND
            snapshot.lastSlowFrameNs in from..end -> DsFrameCadence.CAUSE_SLOW_FRAME
            else -> DsFrameCadence.CAUSE_OTHER
        }
    }
    val draws = DsFrameCadence(classify)
    val presents = DsFrameCadence(classify)
    private var timingStarted = false
    private var workNs = 0L
    // Input times of the last four draws: EGL reports a draw's present four draws later.
    private val inputRing = LongArray(4)
    private var drawIndex = 0
    @Volatile var drawMs = 0.0
        private set

    fun onDraw(startNs: Long, generation: Long) {
        val now = System.nanoTime()
        if (timingStarted) workNs += now - startNs
        timingStarted = true
        val intervals = draws.add(now)
        if (intervals > 0) {
            drawMs = workNs / 1e6 / intervals
            workNs = 0L
        }
        val inputNs = DsInputProbe.takeForDraw(generation)
        if (inputNs != 0L) DsInputProbe.toDraw.add(now - inputNs)
        val presentedNs = DsNative.dsSamplePresentationTime()
        val slot = drawIndex and 3
        val owedInputNs = inputRing[slot]
        inputRing[slot] = inputNs
        drawIndex++
        presents.add(presentedNs)
        if (owedInputNs != 0L && presentedNs > 0L) DsInputProbe.toDisplay.add(presentedNs - owedInputNs)
    }

    private companion object {
        const val CAUSE_LOOKBACK_NS = 100_000_000L
    }
}

private const val PERF_TAG = "RetraPerf"
private const val OVERLAY_TICK_MS = 500L
private const val LOG_EVERY_TICKS = 10 // 5 s

internal fun MainActivity.dsPerfOverlayEnabled(): Boolean =
    prefs.getBoolean(DsPrefs.PERF_OVERLAY, false)

/** Shows the overlay for a running DS game when the setting is on. UI thread. */
internal fun MainActivity.startDsPerfOverlay() {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
        runOnUiThread { startDsPerfOverlay() }
        return
    }
    stopDsPerfOverlay()
    if (!isDsSession() || !dsPerfOverlayEnabled() || !hasBinding()) return
    dsState.perf.windows = 0L
    dsState.perf.rewindMaxMs = 0.0
    dsState.perf.rewindSamples = 0L
    dsState.perf.lastSlowFrameNs = 0L
    DsInputProbe.reset()
    DsInputProbe.enabled = true
    dsState.glDrawTiming = DsGlDrawTiming(dsState.perf).also(binding.shaderGameScreen::setDsDrawTiming)
    val renderer = when {
        DsNative.dsRunningCore() == 1 -> "DSperate"
        dsRunningScale() >= 2 -> "melonDS OpenGL 2×"
        else -> "melonDS software 1×"
    }
    val frame = binding.gameScreenFrame
    val view = TextView(this).apply {
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.argb(170, 0, 0, 0))
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        val pad = (4 * resources.displayMetrics.density).toInt()
        setPadding(pad * 2, pad, pad * 2, pad)
        isClickable = false
        isFocusable = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        text = "DS performance…"
    }
    frame.addView(view, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.WRAP_CONTENT,
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.TOP or Gravity.START
    ))
    dsState.overlayView = view
    var ticks = 0
    val ticker = object : Runnable {
        override fun run() {
            val target = dsState.overlayView ?: return
            val text = dsPerfText(renderer)
            target.text = text
            if (++ticks % LOG_EVERY_TICKS == 0) {
                Log.i(PERF_TAG, text.replace('\n', ' '))
                // One key=value line for tools/ds-benchmark/ds_benchmark.py.
                Log.i(PERF_TAG, dsPerfKeyValues(renderer))
            }
            target.postDelayed(this, OVERLAY_TICK_MS)
        }
    }
    dsState.overlayTicker = ticker
    view.postDelayed(ticker, OVERLAY_TICK_MS)
}

internal fun MainActivity.stopDsPerfOverlay() {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
        runOnUiThread { stopDsPerfOverlay() }
        return
    }
    DsInputProbe.enabled = false
    val view = dsState.overlayView ?: return
    dsState.glDrawTiming = null
    binding.shaderGameScreen.setDsDrawTiming(null)
    dsState.overlayTicker?.let { view.removeCallbacks(it) }
    (view.parent as? android.view.ViewGroup)?.removeView(view)
    dsState.overlayView = null
    dsState.overlayTicker = null
}

private fun MainActivity.dsPerfText(renderer: String): String {
    val perf = dsState.perf
    val baseFps = 1_000_000_000.0 / DS_FRAME_TIME_NS
    val chosen = EmulationSpeedPolicy.sanitize(activeEmulationSpeed)
    val speedLine = if (perf.windows == 0L) {
        "DS measuring…"
    } else if (EmulationSpeedPolicy.isNormal(chosen)) {
        String.format(Locale.US, "DS %.1f%% · %.2f fps", perf.speed * 100.0, perf.speed * baseFps)
    } else {
        String.format(Locale.US, "DS %.2f× (chosen %s) · %.0f fps", perf.speed, EmulationSpeedPolicy.format(chosen), perf.speed * baseFps)
    }
    val buffered = audioController.bufferedMs
    val audioLine = if (buffered < 0.0) {
        "audio —"
    } else {
        String.format(
            Locale.US, "audio %.0f ms (target %d) · rate %+.2f%%",
            buffered, audioController.targetBufferMs, (audioController.rateCorrection - 1.0) * 100.0
        )
    }
    return buildString {
        append(renderer).append(" · ").append(speedLine).append('\n')
        if (perf.windows > 0L) {
            append(String.format(Locale.US, "work %.1f avg · %.1f p95 · %.1f peak ms",
                perf.avgWorkMs, perf.p95WorkMs, perf.worstWorkMs)).append('\n')
            append(String.format(Locale.US, "core %.1f · submit %.1f · VSync wait %.1f ms",
                perf.coreMs, perf.videoMs, perf.vsyncWaitMs)).append('\n')
            if (perf.rewindSamples > 0L) {
                append(String.format(Locale.US, "rewind %.1f ms peak (%d captures)",
                    perf.rewindMaxMs, perf.rewindSamples)).append('\n')
            }
        }
        dsState.glDrawTiming?.takeIf { it.draws.fps > 0.0 }?.let { draw ->
            append(String.format(Locale.US, "GL %.1f fps · %.1f ms draw · p95 %.1f · p99 %.1f · max %.1f ms",
                draw.draws.fps, draw.drawMs, draw.draws.p95Ms, draw.draws.p99Ms, draw.draws.worstGapMs)).append('\n')
            if (draw.presents.fps > 0.0) {
                append(String.format(Locale.US, "display %.1f fps · p95 %.1f · p99 %.1f · max %.1f ms",
                    draw.presents.fps, draw.presents.p95Ms, draw.presents.p99Ms, draw.presents.worstGapMs)).append('\n')
            }
            // Hitches on screen (display presents when EGL reports them, else GL draws), by cause.
            val gaps = if (draw.presents.fps > 0.0) draw.presents.longGaps else draw.draws.longGaps
            append(String.format(Locale.US, "long gaps %d: rewind %d · slow frame %d · other %d",
                gaps.sum(), gaps[DsFrameCadence.CAUSE_REWIND], gaps[DsFrameCadence.CAUSE_SLOW_FRAME],
                gaps[DsFrameCadence.CAUSE_OTHER])).append('\n')
        }
        latencyLine()?.let { append(it).append('\n') }
        append("catch-up ").append(perf.hiddenFrames).append(" · lost-time ").append(perf.reanchors).append('\n')
        append(
            if (perf.lockedHz > 0.0) String.format(Locale.US, "pacing: display-locked %.2f fps", perf.lockedHz)
            else "pacing: DS clock 59.83 fps"
        ).append('\n')
        append(audioLine).append('\n')
        append("underruns ").append(audioController.underrunCount)
    }
}

/** Input-to-screen estimate (software timing, see DsInputProbe), or null before the first input. */
private fun latencyLine(): String? {
    val frame = DsInputProbe.toFrame.summaryMs() ?: return null
    val draw = DsInputProbe.toDraw.summaryMs()
    val display = DsInputProbe.toDisplay.summaryMs()
    return buildString {
        append(String.format(Locale.US, "input est. → frame %.1f", frame[0]))
        if (draw != null) append(String.format(Locale.US, " · draw %.1f", draw[0]))
        if (display != null) append(String.format(Locale.US, " · display %.1f (p95 %.1f)", display[0], display[1]))
        append(" ms")
    }
}

private fun MainActivity.dsPerfKeyValues(renderer: String): String {
    val perf = dsState.perf
    val draw = dsState.glDrawTiming
    val values = linkedMapOf<String, Any>(
        "renderer" to renderer.replace(' ', '_').replace('×', 'x'),
        "speed" to perf.speed,
        "work_avg_ms" to perf.avgWorkMs,
        "work_p95_ms" to perf.p95WorkMs,
        "work_peak_ms" to perf.worstWorkMs,
        "core_ms" to perf.coreMs,
        "submit_ms" to perf.videoMs,
        "rewind_peak_ms" to perf.rewindMaxMs,
        "catchup" to perf.hiddenFrames,
        "lost_time" to perf.reanchors,
        "locked_hz" to perf.lockedHz,
        "audio_ms" to audioController.bufferedMs,
        "underruns" to audioController.underrunCount
    )
    draw?.let {
        values["gl_fps"] = it.draws.fps
        values["gl_p95_ms"] = it.draws.p95Ms
        values["gl_p99_ms"] = it.draws.p99Ms
        values["gl_max_ms"] = it.draws.worstGapMs
        values["display_fps"] = it.presents.fps
        values["display_p95_ms"] = it.presents.p95Ms
        values["display_p99_ms"] = it.presents.p99Ms
        values["display_max_ms"] = it.presents.worstGapMs
        val gaps = if (it.presents.fps > 0.0) it.presents.longGaps else it.draws.longGaps
        values["gaps_rewind"] = gaps[DsFrameCadence.CAUSE_REWIND]
        values["gaps_slow_frame"] = gaps[DsFrameCadence.CAUSE_SLOW_FRAME]
        values["gaps_other"] = gaps[DsFrameCadence.CAUSE_OTHER]
    }
    DsInputProbe.toFrame.summaryMs()?.let { values["input_frame_ms"] = it[0] }
    DsInputProbe.toDraw.summaryMs()?.let { values["input_draw_ms"] = it[0] }
    DsInputProbe.toDisplay.summaryMs()?.let {
        values["input_display_ms"] = it[0]
        values["input_display_p95_ms"] = it[1]
    }
    values["input_samples"] = DsInputProbe.toFrame.totalSamples
    return "kv " + values.entries.joinToString(" ") { (key, value) ->
        key + "=" + if (value is Double) String.format(Locale.US, "%.2f", value) else value.toString()
    }
}
