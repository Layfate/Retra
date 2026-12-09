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
    @Volatile var worstWorkMs = 0.0
    /** Catch-up frames run without drawing in the last window. */
    @Volatile var hiddenFrames = 0
    /** Stalls too long to catch up on, since the game started. */
    @Volatile var reanchors = 0L
    @Volatile var windows = 0L
    /** Display rate the game is locked to at 1x (0 = its own 59.83 Hz clock). */
    @Volatile var lockedHz = 0.0
}

internal class DsPerfMonitor(
    private val frameTimeNs: Long,
    private val snapshot: DsPerfSnapshot,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private var windowStartNs = 0L
    private var frames = 0L
    private var slices = 0L
    private var workNs = 0L
    private var worstNs = 0L
    private var hidden = 0

    fun reset() {
        windowStartNs = nanoTime()
        frames = 0L
        slices = 0L
        workNs = 0L
        worstNs = 0L
        hidden = 0
    }

    /**
     * One pass of the emulation loop: [emulatedFrames] DS frames ran in
     * [sliceWorkNs] ([hiddenFrame]: a catch-up frame that was not drawn).
     */
    fun onSlice(emulatedFrames: Int, sliceWorkNs: Long, hiddenFrame: Boolean, reanchors: Long) {
        if (windowStartNs == 0L) reset()
        frames += emulatedFrames.coerceAtLeast(0)
        slices++
        workNs += sliceWorkNs.coerceAtLeast(0L)
        // Worst cost of one emulated frame (a fast-forward slice holds several).
        val perFrame = sliceWorkNs / emulatedFrames.coerceAtLeast(1)
        if (perFrame > worstNs) worstNs = perFrame
        if (hiddenFrame) hidden++
        val now = nanoTime()
        val wallNs = now - windowStartNs
        if (wallNs < WINDOW_NS) return
        snapshot.speed = frames.toDouble() * frameTimeNs / wallNs
        snapshot.avgWorkMs = if (frames > 0) workNs / 1_000_000.0 / frames else 0.0
        snapshot.worstWorkMs = worstNs / 1_000_000.0
        snapshot.hiddenFrames = hidden
        snapshot.reanchors = reanchors
        snapshot.windows++
        windowStartNs = now
        frames = 0L
        slices = 0L
        workNs = 0L
        worstNs = 0L
        hidden = 0
    }

    companion object {
        const val WINDOW_NS = 500_000_000L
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
            val text = dsPerfText()
            target.text = text
            if (++ticks % LOG_EVERY_TICKS == 0) Log.i(PERF_TAG, text.replace('\n', ' '))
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
    val view = dsState.overlayView ?: return
    dsState.overlayTicker?.let { view.removeCallbacks(it) }
    (view.parent as? android.view.ViewGroup)?.removeView(view)
    dsState.overlayView = null
    dsState.overlayTicker = null
}

internal fun MainActivity.dsPerfText(): String {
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
        append(speedLine).append('\n')
        append(String.format(Locale.US, "frame %.1f ms avg · %.1f worst", perf.avgWorkMs, perf.worstWorkMs)).append('\n')
        append("catch-up ").append(perf.hiddenFrames).append(" · lost-time ").append(perf.reanchors).append('\n')
        append(
            if (perf.lockedHz > 0.0) String.format(Locale.US, "pacing: display-locked %.2f fps", perf.lockedHz)
            else "pacing: DS clock 59.83 fps"
        ).append('\n')
        append(audioLine).append('\n')
        append("underruns ").append(audioController.underrunCount)
    }
}
