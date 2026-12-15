package com.retra.emulator

import android.app.Dialog
import android.widget.LinearLayout

/**
 * Nintendo DS (DSperate / melonDS) session glue: DraStic-style screen layouts per
 * orientation, touch-screen input, X/Y buttons and DS-only menu actions.
 *
 * The native side composes both DS screens into one frame for the chosen
 * layout, so the regular presenter, shaders and screen-size editor work as-is.
 */
internal const val PLATFORM_DS = 2 // getPlatform() value; mGBA uses 0 = GBA, 1 = GB
internal const val KEY_X = 10 // Retra key bits 0-9 follow the GBA; DS adds X and Y
internal const val KEY_Y = 11
internal val DS_EXTENSIONS = setOf("nds", "dsi", "srl")

/** JNI entry points that only exist for the DS core (see native-lib.cpp). */
internal object DsNative {
    /** True when this build has a DS core (melonDS: arm64-v8a / x86_64; DSperate: also armeabi-v7a). */
    @JvmStatic external fun isDsCoreAvailable(): Boolean
    /** Cores in this build: bit 0 melonDS, bit 1 DSperate. */
    @JvmStatic external fun dsBuiltCores(): Int
    /** Core running the current game: [CORE_MELONDS], [CORE_DSPERATE], -1 none. Lock-free. */
    @JvmStatic external fun dsRunningCore(): Int

    const val CORE_MELONDS = 0
    const val CORE_DSPERATE = 1
    /**
     * Where the last shown DS frame went (lock-free): [FRAME_NONE] nothing new,
     * [FRAME_PIXELS] into the frame array, [FRAME_SURFACE] straight into the
     * game view's SurfaceTexture (HD on the GPU, no copy through Java).
     */
    @JvmStatic external fun dsLastFrame(): Int
    /** The game view's SurfaceTexture surface for HD frames, or null. */
    @JvmStatic external fun dsSetSurface(surface: android.view.Surface?)
    /** Whether that surface is on screen now (frames are read back otherwise). */
    @JvmStatic external fun dsSetSurfaceEnabled(enabled: Boolean)
    /** The current DS frame as ARGB_8888 (snapshots); false when none. */
    @JvmStatic external fun dsCaptureFrame(pixels: IntArray): Boolean

    const val FRAME_NONE = 0
    const val FRAME_PIXELS = 1
    const val FRAME_SURFACE = 2
    /** Touch at composed-frame pixel coordinates; true when it hit the touch screen. */
    @JvmStatic external fun dsTouch(frameX: Float, frameY: Float, down: Boolean): Boolean
    /**
     * Scale the running game renders at: 2 = HD on melonDS's OpenGL renderer
     * over OpenGL ES 3, 1 = native (software renderer) when the device has no
     * usable OpenGL ES 3.
     */
    @JvmStatic external fun dsRenderScale(): Int
    /** Frame timing is collected and drained on the emulation thread. */
    @JvmStatic external fun dsStartFrameTiming()
    @JvmStatic external fun dsDrainFrameTiming(stages: LongArray)
    /** Display-present timestamp for a previously drawn frame, on the game view GL thread. */
    @JvmStatic external fun dsSamplePresentationTime(): Long
    @JvmStatic external fun dsStopPresentationTiming()
    /** When the last rewind capture ran (System.nanoTime base), 0 = none yet. Lock-free. */
    @JvmStatic external fun dsLastRewindCaptureNs(): Long
    /** Thread ids of the DS core's worker threads (melonDS's 3D renderer), for the performance hint session. */
    @JvmStatic external fun dsWorkerThreadIds(): IntArray
}

/**
 * A mailbox frame with its pixels: a DS HD frame drawn straight into the game
 * view's SurfaceTexture is read back from the core (snapshots only: it takes
 * the core lock). Null when there is no picture to give.
 */
internal fun GameplayFrameMailbox.Frame.withDsPixels(): GameplayFrameMailbox.Frame? =
    if (!external) this
    else if (runCatching { DsNative.dsCaptureFrame(pixels) }.getOrDefault(false)) this
    else null

/** Per-session DS state kept on MainActivity. */
internal class DsSessionState {
    var appliedLayoutKey: String? = null // "layout/swap/gap" last sent to native
    var lidClosed = false
    /**
     * The core this launch booted because the save state it loads was made by
     * it (see prepareDsCoreForLaunch), or -1 when it is the chosen core.
     */
    var launchStateCore = -1
    /** Restart on the chosen core with the battery save only, no state (see restartDsOnChosenCore). */
    var freshStartRomId: String? = null
    /** Speed Mode speed the game really reaches on this phone (0 = not measured yet). */
    @Volatile var reachedSpeed = 0.0
    /**
     * Set by the UI thread after a state load or rewind; the emulation loop
     * then restarts its frame clock and drops audio from before the jump.
     */
    @Volatile var resyncRequested = false
    /** Latest performance window (see DsPerfMonitor). */
    val perf = DsPerfSnapshot()
    var glDrawTiming: DsGlDrawTiming? = null
    var overlayView: android.widget.TextView? = null
    var overlayTicker: Runnable? = null
}
// Nintendo DS refresh: 33.513982 MHz / (355 dots * 263 lines * 6) = 59.8261 Hz.
internal const val DS_FRAME_TIME_NS = 16_715_141L
// At 1x a DS game catches up on up to this many late frames (~100 ms) before
// the frame clock re-anchors (see EmulationFramePacer.catchUpFrames)...
internal const val DS_CATCH_UP_FRAMES = 6L
// ...drawing at least every third frame while it does.
internal const val DS_MAX_HIDDEN_IN_A_ROW = 2

/** DS Speed Mode draws at most this many frames a second (see turboSliceHz in the emulation loop). */
internal const val DS_TURBO_SLICE_HZ = 60.0
/** ...and this many while the phone cannot reach the selected speed. */
internal const val DS_TURBO_LIMITED_SLICE_HZ = 30.0
// The largest retail DS cartridges are 512 MiB.
internal const val MAX_DS_ROM_BYTES = 512L * 1024L * 1024L

internal object DsPrefs {
    const val LAYOUT_PORTRAIT = "ds_layout_portrait_v1"
    const val LAYOUT_LANDSCAPE = "ds_layout_landscape_v1"
    const val SWAP_SCREENS = "ds_swap_screens_v1"
    const val SCREEN_GAP = "ds_screen_gap_v1"
    const val THREADED_3D = "ds_threaded_3d_v1"
    const val JIT = "ds_jit_v1"
    const val FAST_MEMORY = "ds_fast_memory_v1"
    /** "auto" (DSperate, or melonDS where DSperate is not built), "melonds" or "dsperate". */
    const val CORE = "ds_core_v1"
    val CORE_VALUES = listOf("auto", "melonds", "dsperate")
    /**
     * JIT fast memory: on by default. The rebuilt core (PokeDaisy's melonDS
     * patches) turns it off by itself where it cannot work (16 KB pages, x86
     * translation).
     */
    const val FAST_MEMORY_DEFAULT = true
    const val AUDIO_INTERPOLATION = "ds_audio_interpolation_v1"
    /** Speed Mode sound: false = faster and higher (resampled), true = keep pitch (time stretch). */
    const val KEEP_PITCH = "ds_keep_pitch_v1"
    /** Performance overlay (speed, frame times, audio buffer, underruns) in DS games. */
    const val PERF_OVERLAY = "ds_perf_overlay_v1"

    /** Renderer choice: 0 = HD that adapts to the phone (dsAdaptiveScale), 1 = native, 2-4 = HD at that scale. */
    const val AUTO_SCALE = 0
    const val NATIVE_SCALE = 1
    const val HD_SCALE = 2
    const val MAX_SCALE = 4

    fun rendererKey(romId: String): String = "ds_renderer_v1_$romId"

    const val LAYOUT_STACKED = 0
    const val LAYOUT_SIDE_BY_SIDE = 1
    const val LAYOUT_SINGLE = 2
    const val LAYOUT_HYBRID = 3

    // DraStic-like defaults: stacked in portrait, large + small in landscape.
    const val DEFAULT_PORTRAIT_LAYOUT = LAYOUT_STACKED
    const val DEFAULT_LANDSCAPE_LAYOUT = LAYOUT_HYBRID

    val LAYOUT_NAMES = listOf("Stacked", "Side by side", "One screen", "Large + small")
    val GAP_VALUES = listOf(0, 16, 48)

    /** Web Settings key -> preference handling. Returns false for non-DS keys. */
    fun store(prefs: RetraPreferences, key: String, value: String): Boolean {
        val editor = prefs.edit()
        when (key) {
            "dsLayoutPortrait" -> editor.putInt(LAYOUT_PORTRAIT, value.toIntOrNull()?.coerceIn(0, 3) ?: DEFAULT_PORTRAIT_LAYOUT)
            "dsLayoutLandscape" -> editor.putInt(LAYOUT_LANDSCAPE, value.toIntOrNull()?.coerceIn(0, 3) ?: DEFAULT_LANDSCAPE_LAYOUT)
            "dsSwapScreens" -> editor.putBoolean(SWAP_SCREENS, value.toBoolean())
            "dsScreenGap" -> editor.putInt(SCREEN_GAP, value.toIntOrNull()?.takeIf { it in GAP_VALUES } ?: 0)
            "dsThreaded3d" -> editor.putBoolean(THREADED_3D, value.toBoolean())
            "dsJit" -> editor.putBoolean(JIT, value.toBoolean())
            "dsFastMemory" -> editor.putBoolean(FAST_MEMORY, value.toBoolean())
            "dsCore" -> editor.putString(CORE, value.takeIf { it in CORE_VALUES } ?: "auto")
            "dsAudioInterpolation" -> editor.putInt(AUDIO_INTERPOLATION, value.toIntOrNull()?.coerceIn(0, 4) ?: 0)
            "dsSpeedSound" -> editor.putBoolean(KEEP_PITCH, value == "1")
            "dsPerfOverlay" -> editor.putBoolean(PERF_OVERLAY, value.toBoolean())
            else -> return false
        }
        editor.apply()
        return true
    }
}

internal fun MainActivity.isDsSession(): Boolean = romLoaded && currentPlatform == PLATFORM_DS

/**
 * Menu summary for Speed Mode: "Currently 8×", plus the speed a DS game really
 * runs at (measured, not the choice) when the phone cannot hold the chosen one
 * ("· this phone reaches 3.2×").
 */
internal fun MainActivity.speedModeSummary(): String {
    val chosen = EmulationSpeedPolicy.format(activeEmulationSpeed)
    val reached = dsState.reachedSpeed
    if (!isDsSession() || reached <= 0.0 || reached >= activeEmulationSpeed * 0.95) return "Currently $chosen"
    val digits = if (reached < 1.0) "%.2f" else "%.1f"
    return "Currently $chosen · this phone reaches ${String.format(java.util.Locale.US, digits, reached)}×"
}

internal fun MainActivity.dsLayoutFor(portrait: Boolean): Int =
    if (portrait) prefs.getInt(DsPrefs.LAYOUT_PORTRAIT, DsPrefs.DEFAULT_PORTRAIT_LAYOUT).coerceIn(0, 3)
    else prefs.getInt(DsPrefs.LAYOUT_LANDSCAPE, DsPrefs.DEFAULT_LANDSCAPE_LAYOUT).coerceIn(0, 3)

private fun MainActivity.dsRendererChoice(romId: String): Int =
    prefs.getInt(DsPrefs.rendererKey(romId), DsPrefs.AUTO_SCALE)
        .coerceIn(DsPrefs.AUTO_SCALE, DsPrefs.MAX_SCALE)

internal fun MainActivity.storeDsRenderer(value: String): Boolean {
    if (!isDsSession() || currentRomId.isBlank() || DsNative.dsRunningCore() != DsNative.CORE_MELONDS) return false
    val scale = value.toIntOrNull()?.takeIf { it in DsPrefs.AUTO_SCALE..DsPrefs.MAX_SCALE }
        ?: return false
    val romId = currentRomId
    runOnUiThread {
        prefs.edit().putInt(DsPrefs.rendererKey(romId), scale).apply()
        if (isDsSession() && currentRomId == romId && syncDsLayout()) scheduleNativeEmulatorLayout(0L)
        notifyWebSettingsState()
    }
    return true
}

private fun MainActivity.dsRequestedScale(romId: String): Int =
    if (getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true) DsPrefs.NATIVE_SCALE
    else dsRendererChoice(romId).let { if (it == DsPrefs.AUTO_SCALE) dsAdaptiveScale() else it }

/**
 * The HD scale for this phone (melonDS's OpenGL renderer; DSperate draws at
 * the DS's own resolution). A DS screen is 256 pixels wide and fills the
 * screen's short side upright, so the scale that matches the phone's pixels is
 * about shortSide / 256: 2x on 720p, 3x on 900p, 4x on 1080p and up. Memory
 * and the phone's performance class cap it, since every step up draws and
 * moves more pixels each frame.
 */
internal fun MainActivity.dsAdaptiveScale(): Int {
    val am = getSystemService(android.app.ActivityManager::class.java)
    if (am?.isLowRamDevice == true) return DsPrefs.NATIVE_SCALE
    val (width, height) = if (android.os.Build.VERSION.SDK_INT >= 30) {
        windowManager.maximumWindowMetrics.bounds.let { it.width() to it.height() }
    } else {
        android.util.DisplayMetrics().also {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(it)
        }.let { it.widthPixels to it.heightPixels }
    }
    val shortSide = minOf(width, height).coerceAtLeast(1)
    val byScreen = kotlin.math.round(shortSide / 256f).toInt().coerceIn(DsPrefs.HD_SCALE, DsPrefs.MAX_SCALE)
    val memory = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }.totalMem
    val gib = 1024L * 1024L * 1024L
    val byMemory = when {
        memory in 1 until 3L * gib -> 2   // 3 GB phones and below report under 3 GiB
        memory in 1 until 5L * gib -> 3   // 4 GB phones
        else -> 4
    }
    // Phones that declare a media performance class (Android 12+) are the
    // current fast ones; the rest stop at 3x.
    val byClass = if (android.os.Build.VERSION.SDK_INT >= 31 &&
        android.os.Build.VERSION.MEDIA_PERFORMANCE_CLASS >= 31) 4 else 3
    return minOf(byScreen, byMemory, byClass)
}

/** Scale the running DS game renders at, or 0 when no DS game runs. */
internal fun MainActivity.dsRunningScale(): Int =
    if (isDsSession()) runCatching { DsNative.dsRenderScale() }.getOrDefault(1) else 0

internal fun MainActivity.putDsSettingsState(state: org.json.JSONObject) {
    state.put("dsAvailable", runCatching { DsNative.isDsCoreAvailable() }.getOrDefault(false))
    state.put("dsRenderScale", dsRunningScale())
    state.put("dsRenderer", dsRendererChoice(currentRomId).toString())
    state.put("dsAutoScale", runCatching { dsAdaptiveScale() }.getOrDefault(DsPrefs.HD_SCALE))
    state.put("dsLayoutPortrait", dsLayoutFor(true).toString())
    state.put("dsLayoutLandscape", dsLayoutFor(false).toString())
    state.put("dsSwapScreens", prefs.getBoolean(DsPrefs.SWAP_SCREENS, false))
    state.put("dsScreenGap", prefs.getInt(DsPrefs.SCREEN_GAP, 0).toString())
    state.put("dsThreaded3d", prefs.getBoolean(DsPrefs.THREADED_3D, true))
    state.put("dsJit", prefs.getBoolean(DsPrefs.JIT, true))
    state.put("dsFastMemory", prefs.getBoolean(DsPrefs.FAST_MEMORY, DsPrefs.FAST_MEMORY_DEFAULT))
    state.put("dsCore", dsCoreChoice())
    state.put("dsBuiltCores", runCatching { DsNative.dsBuiltCores() }.getOrDefault(0))
    state.put("dsRunningCore", if (isDsSession()) runCatching { DsNative.dsRunningCore() }.getOrDefault(-1) else -1)
    state.put("dsAudioInterpolation", prefs.getInt(DsPrefs.AUDIO_INTERPOLATION, 0).toString())
    state.put("dsSpeedSound", if (prefs.getBoolean(DsPrefs.KEEP_PITCH, false)) "1" else "0")
    state.put("dsPerfOverlay", prefs.getBoolean(DsPrefs.PERF_OVERLAY, false))
}

internal fun MainActivity.dsCoreChoice(): String =
    prefs.getString(DsPrefs.CORE, "auto")?.takeIf { it in DsPrefs.CORE_VALUES } ?: "auto"

internal fun dsCoreName(core: Int): String = if (core == DsNative.CORE_DSPERATE) "DSperate" else "melonDS"

private fun dsCoreBuilt(core: Int): Boolean {
    val built = runCatching { DsNative.dsBuiltCores() }.getOrDefault(0)
    return built and (1 shl core) != 0
}

/** The core a DS game starts on: the chosen one, DSperate for Automatic. */
internal fun MainActivity.dsChosenCore(): Int = when (dsCoreChoice()) {
    "melonds" -> if (dsCoreBuilt(DsNative.CORE_MELONDS)) DsNative.CORE_MELONDS else DsNative.CORE_DSPERATE
    else -> if (dsCoreBuilt(DsNative.CORE_DSPERATE)) DsNative.CORE_DSPERATE else DsNative.CORE_MELONDS
}

/**
 * Which core made a DS save state file: [DsNative.CORE_MELONDS],
 * [DsNative.CORE_DSPERATE], or -1 when it is not a DS state. Reads the
 * "RNDS" header retra_nds.cpp writes (magic, version, core); a raw "MELN"
 * state is an older Retra's melonDS state.
 */
internal fun dsStateCore(file: java.io.File): Int = try {
    val head = ByteArray(8)
    java.io.DataInputStream(file.inputStream()).use { it.readFully(head) }
    val buffer = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    when (buffer.getInt(0)) {
        0x53444E52 -> buffer.getShort(6).toInt().takeIf { it == DsNative.CORE_MELONDS || it == DsNative.CORE_DSPERATE } ?: -1
        0x4E4C454D -> DsNative.CORE_MELONDS
        else -> -1
    }
} catch (_: Exception) {
    -1
}

/**
 * Before a DS game boots. Both cores share the battery save (.sav), but a save
 * state only loads on the core that made it, so a game whose resume state or
 * chosen slot was made by the other core boots that core this time: the game
 * continues where it was instead of starting over. Afterwards
 * [restoreDsCoreChoice] puts the chosen core back for the next start.
 */
internal fun MainActivity.prepareDsCoreForLaunch(state: java.io.File?) {
    val chosen = dsChosenCore()
    val stateCore = state?.takeIf { it.isFile && it.length() > 0L }?.let { dsStateCore(it) } ?: -1
    val core = if (stateCore >= 0 && stateCore != chosen && dsCoreBuilt(stateCore)) stateCore else chosen
    dsState.launchStateCore = if (core != chosen) core else -1
    runCatching { setCoreConfigOption("retra.ds.core", if (core == DsNative.CORE_DSPERATE) "dsperate" else "melonds") }
}

internal fun MainActivity.restoreDsCoreChoice() {
    runCatching { setCoreConfigOption("retra.ds.core", dsCoreChoice()) }
}

/** After a DS game started: says when it runs on another core than the chosen one, and why. */
internal fun MainActivity.noticeDsCoreAfterLaunch(stateLoaded: Boolean) {
    val running = runCatching { DsNative.dsRunningCore() }.getOrDefault(-1)
    val chosen = dsChosenCore()
    val forced = dsState.launchStateCore
    dsState.launchStateCore = -1
    if (running < 0 || running == chosen) return
    val message = if (forced == running && stateLoaded) {
        "Continued on ${dsCoreName(running)}, which made this save state. Save in the game, then Reset to play on ${dsCoreName(chosen)}"
    } else if (forced != running) {
        "${dsCoreName(chosen)} could not open this game or its save, so it runs on ${dsCoreName(running)}"
    } else {
        "Running on ${dsCoreName(running)} this time. Reset to play on ${dsCoreName(chosen)}"
    }
    RetraNotice.makeText(this, message, RetraNotice.LENGTH_LONG).show()
}

/** True when Reset should move the game onto the chosen core instead of restarting the same one. */
internal fun MainActivity.dsResetSwitchesCore(): Boolean =
    isDsSession() && runCatching { DsNative.dsRunningCore() }.getOrDefault(-1).let { it >= 0 && it != dsChosenCore() }

/**
 * Reset for a game that runs on the other core (it continued a state that core
 * made): starts the game again on the chosen core with the battery save, the
 * same .sav both cores use, and no state.
 */
internal fun MainActivity.restartDsOnChosenCore(): Boolean {
    if (!isDsSession() || currentRomPath.isNullOrBlank()) return false
    val rom = java.io.File(currentRomPath!!)
    if (!rom.isFile) return false
    dsState.freshStartRomId = currentRomId
    loadRomFile(rom, currentRomTitle, null, currentRomId)
    return romLoaded && runCatching { DsNative.dsRunningCore() }.getOrDefault(-1) == dsChosenCore()
}

/**
 * A slot made by the other core than the one running: the game boots that
 * core and loads the slot there (see prepareDsCoreForLaunch). Returns false
 * when the slot is this core's own, or the other core is not in this build.
 */
internal fun MainActivity.reloadDsForStateSlot(slot: Int, state: java.io.File): Boolean {
    if (!isDsSession() || currentRomPath.isNullOrBlank()) return false
    val stateCore = dsStateCore(state)
    val running = runCatching { DsNative.dsRunningCore() }.getOrDefault(-1)
    if (stateCore < 0 || running < 0 || stateCore == running || !dsCoreBuilt(stateCore)) return false
    val rom = java.io.File(currentRomPath!!)
    if (!rom.isFile) return false
    pendingStateLoadRomId = currentRomId
    pendingStateLoadSlot = slot
    loadRomFile(rom, currentRomTitle, null, currentRomId)
    return romLoaded
}

private fun MainActivity.dsOrientationPortrait(): Boolean =
    if (hasBinding()) currentNativePortrait()
    else resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE

/** Layout-independent DS options. Safe to call at any time. */
internal fun MainActivity.applyDsCoreOptions() {
    fun set(key: String, value: String) = runCatching { setCoreConfigOption(key, value) }
    set("retra.ds.localDir", filesDir.resolve("ds").apply { mkdirs() }.absolutePath)
    set("retra.ds.threaded3d", if (prefs.getBoolean(DsPrefs.THREADED_3D, true)) "1" else "0")
    set("retra.ds.jit", if (prefs.getBoolean(DsPrefs.JIT, true)) "1" else "0")
    set("retra.ds.fastmem", if (prefs.getBoolean(DsPrefs.FAST_MEMORY, DsPrefs.FAST_MEMORY_DEFAULT)) "1" else "0")
    set("retra.ds.core", dsCoreChoice())
    set("retra.ds.interpolation", prefs.getInt(DsPrefs.AUDIO_INTERPOLATION, 0).toString())
    set("retra.ds.keeppitch", if (prefs.getBoolean(DsPrefs.KEEP_PITCH, false)) "1" else "0")
    if (!isDsSession()) {
        // No DS game running: the frame size can change freely.
        applyDsLayoutOptions(dsOrientationPortrait(), dsRequestedScale(""))
    }
}

private fun MainActivity.dsLayoutKey(portrait: Boolean, scale: Int): String =
    "${dsLayoutFor(portrait)}/${prefs.getBoolean(DsPrefs.SWAP_SCREENS, false)}/${prefs.getInt(DsPrefs.SCREEN_GAP, 0)}/$scale"

internal fun MainActivity.prepareDsVideoForLaunch(romId: String) =
    applyDsLayoutOptions(dsOrientationPortrait(), dsRequestedScale(romId))

private fun MainActivity.applyDsLayoutOptions(portrait: Boolean, scale: Int) {
    // Resolution first: the layout options then lay the frame out at that scale.
    runCatching { setCoreConfigOption("retra.ds.resolution", scale.toString()) }
    runCatching { setCoreConfigOption("retra.ds.layout", dsLayoutFor(portrait).toString()) }
    runCatching { setCoreConfigOption("retra.ds.swap", if (prefs.getBoolean(DsPrefs.SWAP_SCREENS, false)) "1" else "0") }
    runCatching { setCoreConfigOption("retra.ds.gap", prefs.getInt(DsPrefs.SCREEN_GAP, 0).toString()) }
    dsState.appliedLayoutKey = dsLayoutKey(portrait, scale)
}

/**
 * Applies the DS screen layout and resolution for [portrait] to a running
 * session. The frame size can change, so the emulation thread is paused while the video buffers
 * are resized. Returns true when the frame size changed.
 */
internal fun MainActivity.syncDsLayout(portrait: Boolean = dsOrientationPortrait()): Boolean {
    if (!isDsSession()) return false
    val scale = dsRequestedScale(currentRomId)
    if (dsState.appliedLayoutKey == dsLayoutKey(portrait, scale)) return false
    val wasRunning = emulatorRunning
    if (wasRunning) stopEmulation()
    applyDsLayoutOptions(portrait, scale)
    val width = runCatching { getVideoWidth() }.getOrDefault(videoWidth)
    val height = runCatching { getVideoHeight() }.getOrDefault(videoHeight)
    val changed = width != videoWidth || height != videoHeight
    if (changed) configureVideoSurfaceFromNative()
    if (wasRunning) startEmulation()
    return changed
}

/** DS-only rows in the in-game menu. */
internal fun MainActivity.addDsGameplayActions(parent: LinearLayout, dialog: Dialog) {
    if (!isDsSession()) return
    val portrait = dsOrientationPortrait()
    val orientationName = if (portrait) "Portrait" else "Landscape"
    addMenuAction(parent, "Screen layout", "$orientationName: ${DsPrefs.LAYOUT_NAMES[dsLayoutFor(portrait)]}", R.drawable.ic_menu_columns_2) {
        renderDsLayoutScreen(dialog)
    }
    val swapped = prefs.getBoolean(DsPrefs.SWAP_SCREENS, false)
    addMenuAction(parent, "Swap screens", if (swapped) "Touch screen is in the top position" else "Top screen is in the top position", R.drawable.ic_menu_arrow_up_down) {
        prefs.edit().putBoolean(DsPrefs.SWAP_SCREENS, !swapped).apply()
        syncDsLayout()
        scheduleNativeEmulatorLayout(0L)
        dialog.dismiss()
    }
}

internal fun MainActivity.renderDsLayoutScreen(dialog: Dialog) {
    gameplayMenuSubscreen = true
    gameplayMenuBackHandler = { renderGameplayMainMenu(dialog) }
    val portrait = dsOrientationPortrait()
    val (panel, content) = buildMenuShell(if (portrait) "Portrait screens" else "Landscape screens", showBack = true)
    val current = dsLayoutFor(portrait)
    DsPrefs.LAYOUT_NAMES.forEachIndexed { index, name ->
        val hint = when (index) {
            DsPrefs.LAYOUT_STACKED -> "Top screen above the touch screen"
            DsPrefs.LAYOUT_SIDE_BY_SIDE -> "Both screens next to each other"
            DsPrefs.LAYOUT_SINGLE -> "One screen; Swap screens picks which"
            else -> "One large screen with the other beside it"
        }
        addMenuAction(content, name, hint, if (index == current) R.drawable.ic_menu_check else R.drawable.ic_menu_columns_2) {
            prefs.edit().putInt(if (portrait) DsPrefs.LAYOUT_PORTRAIT else DsPrefs.LAYOUT_LANDSCAPE, index).apply()
            syncDsLayout(portrait)
            scheduleNativeEmulatorLayout(0L)
            dialog.dismiss()
        }
    }
    dialog.setContentView(panel)
    sizeGameplayDialog(dialog)
}

/**
 * A DS state load or rewind replaced the machine: ask the emulation loop to
 * restart its frame clock and drop audio from before the jump.
 */
internal fun MainActivity.requestDsResyncIfNeeded(changed: Boolean) {
    if (changed && isDsSession()) dsState.resyncRequested = true
}
