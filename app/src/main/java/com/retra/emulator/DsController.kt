package com.retra.emulator

import android.app.Dialog
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import com.retra.emulator.MainActivity.Companion.STRETCH_TO_FIT_PREF
import kotlin.math.roundToInt

/**
 * Nintendo DS (melonDS) session glue: DraStic-style screen layouts per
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
    /** True when this build includes melonDS (arm64-v8a / x86_64 only). */
    @JvmStatic external fun isDsCoreAvailable(): Boolean
    /** Touch at composed-frame pixel coordinates; true when it hit the touch screen. */
    @JvmStatic external fun dsTouch(frameX: Float, frameY: Float, down: Boolean): Boolean
    /**
     * Scale the running game renders at: 1 = native (software renderer), 2-4 =
     * HD on melonDS's OpenGL renderer over OpenGL ES 3. Can be below the chosen
     * resolution when the device has no usable OpenGL ES 3 or the layout's
     * frame would be too large to stream (3x/4x in Large + small).
     */
    @JvmStatic external fun dsRenderScale(): Int
}

/** Per-session DS state kept on MainActivity. */
internal class DsSessionState {
    var appliedLayoutKey: String? = null // "layout/swap/gap" last sent to native
    var lidClosed = false
    /** Speed Mode speed the game really reaches on this phone (0 = not measured yet). */
    @Volatile var reachedSpeed = 0.0
}
// Nintendo DS refresh: 33.513982 MHz / (355 dots * 263 lines * 6) = 59.8261 Hz.
internal const val DS_FRAME_TIME_NS = 16_715_141L
// At 1x a DS game catches up on up to this many late frames (~100 ms) before
// the frame clock re-anchors (see EmulationFramePacer.catchUpFrames)...
internal const val DS_CATCH_UP_FRAMES = 6L
// ...drawing at least every third frame while it does.
internal const val DS_MAX_HIDDEN_IN_A_ROW = 2
// The largest retail DS cartridges are 512 MiB.
internal const val MAX_DS_ROM_BYTES = 512L * 1024L * 1024L

internal object DsPrefs {
    const val RESOLUTION = "ds_resolution_v1"
    const val LAYOUT_PORTRAIT = "ds_layout_portrait_v1"
    const val LAYOUT_LANDSCAPE = "ds_layout_landscape_v1"
    const val SWAP_SCREENS = "ds_swap_screens_v1"
    const val SCREEN_GAP = "ds_screen_gap_v1"
    const val THREADED_3D = "ds_threaded_3d_v1"
    const val JIT = "ds_jit_v1"
    const val FAST_MEMORY = "ds_fast_memory_v1"
    const val AUDIO_INTERPOLATION = "ds_audio_interpolation_v1"

    /**
     * 0 = Auto (Retra picks the scale for this phone, see autoDsScale), 1 =
     * native 256x192 (software 3D), 2-4 = HD 3D at that multiple.
     */
    const val RESOLUTION_AUTO = 0
    const val DEFAULT_RESOLUTION = RESOLUTION_AUTO
    val RESOLUTION_NAMES = listOf("Native", "2× HD", "3× HD", "4× HD")
    fun resolutionName(scale: Int): String =
        if (scale == RESOLUTION_AUTO) "Auto" else RESOLUTION_NAMES.getOrElse(scale - 1) { "Native" }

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
            "dsResolution" -> editor.putInt(RESOLUTION, value.toIntOrNull()?.coerceIn(0, 4) ?: DEFAULT_RESOLUTION)
            "dsLayoutPortrait" -> editor.putInt(LAYOUT_PORTRAIT, value.toIntOrNull()?.coerceIn(0, 3) ?: DEFAULT_PORTRAIT_LAYOUT)
            "dsLayoutLandscape" -> editor.putInt(LAYOUT_LANDSCAPE, value.toIntOrNull()?.coerceIn(0, 3) ?: DEFAULT_LANDSCAPE_LAYOUT)
            "dsSwapScreens" -> editor.putBoolean(SWAP_SCREENS, value.toBoolean())
            "dsScreenGap" -> editor.putInt(SCREEN_GAP, value.toIntOrNull()?.takeIf { it in GAP_VALUES } ?: 0)
            "dsThreaded3d" -> editor.putBoolean(THREADED_3D, value.toBoolean())
            "dsJit" -> editor.putBoolean(JIT, value.toBoolean())
            "dsFastMemory" -> editor.putBoolean(FAST_MEMORY, value.toBoolean())
            "dsAudioInterpolation" -> editor.putInt(AUDIO_INTERPOLATION, value.toIntOrNull()?.coerceIn(0, 4) ?: 0)
            else -> return false
        }
        editor.apply()
        return true
    }
}

internal fun MainActivity.isDsSession(): Boolean = romLoaded && currentPlatform == PLATFORM_DS

/**
 * Menu summary for Speed Mode: "Currently 8×", plus the speed a DS game really
 * reaches when the phone cannot hold the chosen one ("· this phone reaches 3.2×").
 */
internal fun MainActivity.speedModeSummary(): String {
    val chosen = EmulationSpeedPolicy.format(activeEmulationSpeed)
    val reached = dsState.reachedSpeed
    if (!isDsSession() || reached <= 0.0 || reached >= activeEmulationSpeed * 0.95) return "Currently $chosen"
    return "Currently $chosen · this phone reaches ${String.format(java.util.Locale.US, "%.1f", reached)}×"
}

internal fun MainActivity.dsLayoutFor(portrait: Boolean): Int =
    if (portrait) prefs.getInt(DsPrefs.LAYOUT_PORTRAIT, DsPrefs.DEFAULT_PORTRAIT_LAYOUT).coerceIn(0, 3)
    else prefs.getInt(DsPrefs.LAYOUT_LANDSCAPE, DsPrefs.DEFAULT_LANDSCAPE_LAYOUT).coerceIn(0, 3)

/** The chosen resolution: 0 = Auto, 1-4 = a fixed scale. */
internal fun MainActivity.dsResolution(): Int =
    prefs.getInt(DsPrefs.RESOLUTION, DsPrefs.DEFAULT_RESOLUTION).coerceIn(0, 4)

/** The scale sent to the core: Auto resolved for this phone. */
internal fun MainActivity.dsRequestedScale(): Int =
    dsResolution().let { if (it == DsPrefs.RESOLUTION_AUTO) autoDsScale() else it }

/**
 * Auto resolution: 2x HD on most phones, 3x on recent flagships (Android media
 * performance class 13+ and 8 GB of RAM), native on low-RAM devices. A phone
 * without OpenGL ES 3.2 still falls back to native in the core.
 */
internal fun MainActivity.autoDsScale(): Int {
    val activityManager = getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        ?: return 2
    if (activityManager.isLowRamDevice) return 1
    val memory = android.app.ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
    val totalGiB = memory.totalMem / (1024.0 * 1024.0 * 1024.0)
    val performanceClass = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        android.os.Build.VERSION.MEDIA_PERFORMANCE_CLASS
    } else 0
    // A "8 GB" phone reports about 7.3-7.6 GiB.
    return if (performanceClass >= android.os.Build.VERSION_CODES.TIRAMISU && totalGiB >= 7.0) 3 else 2
}

/** Scale the running DS game renders at, or 0 when no DS game runs. */
internal fun MainActivity.dsRunningScale(): Int =
    if (isDsSession()) runCatching { DsNative.dsRenderScale() }.getOrDefault(1) else 0

internal fun MainActivity.putDsSettingsState(state: org.json.JSONObject) {
    state.put("dsAvailable", runCatching { DsNative.isDsCoreAvailable() }.getOrDefault(false))
    state.put("dsResolution", dsResolution().toString())
    state.put("dsAutoScale", autoDsScale())
    state.put("dsRenderScale", dsRunningScale())
    state.put("dsLayoutPortrait", dsLayoutFor(true).toString())
    state.put("dsLayoutLandscape", dsLayoutFor(false).toString())
    state.put("dsSwapScreens", prefs.getBoolean(DsPrefs.SWAP_SCREENS, false))
    state.put("dsScreenGap", prefs.getInt(DsPrefs.SCREEN_GAP, 0).toString())
    state.put("dsThreaded3d", prefs.getBoolean(DsPrefs.THREADED_3D, true))
    state.put("dsJit", prefs.getBoolean(DsPrefs.JIT, true))
    state.put("dsFastMemory", prefs.getBoolean(DsPrefs.FAST_MEMORY, false))
    state.put("dsAudioInterpolation", prefs.getInt(DsPrefs.AUDIO_INTERPOLATION, 0).toString())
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
    set("retra.ds.fastmem", if (prefs.getBoolean(DsPrefs.FAST_MEMORY, false)) "1" else "0")
    set("retra.ds.interpolation", prefs.getInt(DsPrefs.AUDIO_INTERPOLATION, 0).toString())
    if (!isDsSession()) {
        // No DS game running: the frame size can change freely.
        applyDsLayoutOptions(dsOrientationPortrait())
    }
}

private fun MainActivity.dsLayoutKey(portrait: Boolean): String =
    "${dsLayoutFor(portrait)}/${prefs.getBoolean(DsPrefs.SWAP_SCREENS, false)}/${prefs.getInt(DsPrefs.SCREEN_GAP, 0)}/${dsRequestedScale()}"

private fun MainActivity.applyDsLayoutOptions(portrait: Boolean) {
    // Resolution first: the layout options then lay the frame out at that scale.
    runCatching { setCoreConfigOption("retra.ds.resolution", dsRequestedScale().toString()) }
    runCatching { setCoreConfigOption("retra.ds.layout", dsLayoutFor(portrait).toString()) }
    runCatching { setCoreConfigOption("retra.ds.swap", if (prefs.getBoolean(DsPrefs.SWAP_SCREENS, false)) "1" else "0") }
    runCatching { setCoreConfigOption("retra.ds.gap", prefs.getInt(DsPrefs.SCREEN_GAP, 0).toString()) }
    dsState.appliedLayoutKey = dsLayoutKey(portrait)
}

/**
 * Applies the DS screen layout and resolution for [portrait] to a running
 * session. The frame size can change, so the emulation thread is paused while the video buffers
 * are resized. Returns true when the frame size changed.
 */
internal fun MainActivity.syncDsLayout(portrait: Boolean = dsOrientationPortrait()): Boolean {
    if (!isDsSession()) return false
    if (dsState.appliedLayoutKey == dsLayoutKey(portrait)) return false
    val wasRunning = emulatorRunning
    if (wasRunning) stopEmulation()
    applyDsLayoutOptions(portrait)
    val width = runCatching { getVideoWidth() }.getOrDefault(videoWidth)
    val height = runCatching { getVideoHeight() }.getOrDefault(videoHeight)
    val changed = width != videoWidth || height != videoHeight
    if (changed) configureVideoSurfaceFromNative()
    if (wasRunning) startEmulation()
    return changed
}

/** Shared layout this session falls back to: the DS layout or the GB/GBC/GBA one. */
internal fun MainActivity.layoutFallbackId(): String =
    if (isDsSession()) GameplayLayoutRepository.DS_LAYOUT_ID else GameplayLayoutRepository.DEFAULT_LAYOUT_ID

/** System layout behind a layout id the web editor sends ("" / "_default", "_ds" or a ROM id). */
internal fun MainActivity.layoutFallbackFor(romId: String): String = when {
    romId == GameplayLayoutRepository.DS_LAYOUT_ID -> GameplayLayoutRepository.DS_LAYOUT_ID
    romId.isNotBlank() && romId == currentRomId && isDsSession() -> GameplayLayoutRepository.DS_LAYOUT_ID
    else -> GameplayLayoutRepository.DEFAULT_LAYOUT_ID
}

/** Whether a saved layout for [romId] can change what the running game shows. */
internal fun MainActivity.layoutAffectsRunningGame(romId: String, portrait: Boolean): Boolean {
    if (!hasBinding() || binding.emulatorOverlay.visibility != View.VISIBLE) return false
    if (currentNativePortrait() != portrait) return false
    return romId == currentRomId || romId.ifBlank { GameplayLayoutRepository.DEFAULT_LAYOUT_ID } == layoutFallbackId()
}

/** Shows X/Y and L/R for DS; hides X/Y for every other system. */
internal fun MainActivity.updateDsControlsVisibility() {
    if (!hasBinding()) return
    binding.xyContainer.visibility = if (isDsSession()) View.VISIBLE else View.GONE
}

/** Puts X and Y back into their group (the default, like A/B). */
internal fun MainActivity.ensureGroupedXyButtons() {
    fun moveIntoGroup(view: View, isX: Boolean) {
        (view.parent as? android.view.ViewGroup)?.takeIf { it !== binding.xyContainer }?.removeView(view)
        val lp = android.widget.FrameLayout.LayoutParams(dp(54f).roundToInt(), dp(54f).roundToInt()).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL or if (isX) android.view.Gravity.END else android.view.Gravity.START
        }
        if (view.parent !== binding.xyContainer) binding.xyContainer.addView(view, lp) else view.layoutParams = lp
        view.translationX = 0f
        view.translationY = 0f
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.alpha = 1f
        view.visibility = View.VISIBLE
    }
    moveIntoGroup(binding.buttonY, false)
    moveIntoGroup(binding.buttonX, true)
}

/** Moves X and Y out of their group so each can be placed on its own. */
private fun MainActivity.ensureSeparatedXyButtons() {
    listOf(binding.buttonY, binding.buttonX).forEach { view ->
        if (view.parent !== binding.emulatorViewport) {
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            binding.emulatorViewport.addView(
                view,
                android.widget.FrameLayout.LayoutParams(dp(48f).roundToInt(), dp(48f).roundToInt())
            )
        }
    }
}

/**
 * Places X/Y from the Screen Editor's DS layout, the same way as A/B: the
 * grouped "xy" control, or separate "buttonX" / "buttonY" controls when the
 * group was removed. Without a saved position the group sits above A/B.
 */
internal fun MainActivity.applySavedXyControls(portrait: Boolean) {
    if (!hasBinding()) return
    ensureGroupedXyButtons()
    if (!isDsSession()) {
        binding.xyContainer.visibility = View.GONE
        return
    }
    val raw = gameplayLayouts.controllerJson(currentRomId, portrait, layoutFallbackId())
    val controls = runCatching { if (raw.isNullOrBlank()) null else org.json.JSONObject(raw) }
        .getOrNull()?.optJSONObject("controls")
    val grouped = controls?.optJSONObject("xy")
    if (grouped == null) {
        binding.xyContainer.visibility = View.VISIBLE
        placeDsFaceButtons()
        return
    }
    if (!grouped.optBoolean("hidden", false)) {
        applySavedControlState("xy", binding.xyContainer, portrait)
        return
    }

    var xState: org.json.JSONObject? = null
    var yState: org.json.JSONObject? = null
    val names = controls.keys()
    while (names.hasNext()) {
        val control = controls.optJSONObject(names.next()) ?: continue
        if (control.optBoolean("base", false) || control.optBoolean("hidden", false)) continue
        when (control.optString("type", "")) {
            "buttonX" -> if (xState == null) xState = control
            "buttonY" -> if (yState == null) yState = control
        }
    }
    binding.xyContainer.visibility = View.GONE
    if (xState == null && yState == null) return
    ensureSeparatedXyButtons()
    applySavedIndependentAbButton(binding.buttonX, xState)
    applySavedIndependentAbButton(binding.buttonY, yState)
}

/** Default X/Y spot: directly above wherever the A/B group ended up. */
internal fun MainActivity.placeDsFaceButtons() {
    if (!hasBinding() || !isDsSession()) return
    val xy = binding.xyContainer
    // Controls are positioned through layout margins (placeNativeControl), so
    // read the anchor from its LayoutParams: view.x is stale until next layout.
    val grouped = binding.buttonA.parent === binding.abContainer
    val anchor: View = if (grouped) binding.abContainer else binding.buttonA
    val lp = anchor.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
    val scale = anchor.scaleX
    val xyWidth = viewUnscaledWidth(xy) * scale
    val xyHeight = viewUnscaledHeight(xy) * scale
    val anchorRight = lp.leftMargin + viewUnscaledWidth(anchor) * scale
    val x = if (grouped) lp.leftMargin.toFloat() else anchorRight - xyWidth
    val y = lp.topMargin - xyHeight * 0.92f
    placeNativeControl(xy, x.coerceAtLeast(0f), y.coerceAtLeast(0f), scale)
}

/** Maps touches on the game screen to the DS touch screen. */
internal fun MainActivity.bindDsTouchScreen() {
    var activePointer = MotionEvent.INVALID_POINTER_ID
    binding.gameScreenFrame.setOnTouchListener { view, event ->
        if (!isDsSession()) return@setOnTouchListener false

        fun send(index: Int, down: Boolean): Boolean {
            val w = view.width.toFloat()
            val h = view.height.toFloat()
            if (w <= 0f || h <= 0f || videoWidth <= 0 || videoHeight <= 0) return false
            // Same fit rule as ShaderGameView: aspect-fit unless Stretch is on.
            var contentW = w
            var contentH = h
            if (!prefs.getBoolean(STRETCH_TO_FIT_PREF, false)) {
                val source = videoWidth.toFloat() / videoHeight
                if (w / h > source) contentW = h * source else contentH = w / source
            }
            val left = (w - contentW) / 2f
            val top = (h - contentH) / 2f
            val fx = (event.getX(index) - left) / contentW * videoWidth
            val fy = (event.getY(index) - top) / contentH * videoHeight
            return runCatching { DsNative.dsTouch(fx, fy, down) }.getOrDefault(false)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (send(event.actionIndex, true)) {
                    activePointer = event.getPointerId(event.actionIndex)
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointer != MotionEvent.INVALID_POINTER_ID) {
                    val index = event.findPointerIndex(activePointer)
                    if (index >= 0) send(index, true)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointer) {
                    send(event.actionIndex, false)
                    activePointer = MotionEvent.INVALID_POINTER_ID
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activePointer != MotionEvent.INVALID_POINTER_ID) send(0, false)
                activePointer = MotionEvent.INVALID_POINTER_ID
                view.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        true
    }
}

/** DS-only rows in the in-game menu. */
internal fun MainActivity.addDsGameplayActions(parent: LinearLayout, dialog: Dialog) {
    if (!isDsSession()) return
    val portrait = dsOrientationPortrait()
    val orientationName = if (portrait) "Portrait" else "Landscape"
    addMenuAction(parent, "Resolution", dsResolutionSummary()) {
        renderDsResolutionScreen(dialog)
    }
    addMenuAction(parent, "Screen layout", "$orientationName: ${DsPrefs.LAYOUT_NAMES[dsLayoutFor(portrait)]}") {
        renderDsLayoutScreen(dialog)
    }
    val swapped = prefs.getBoolean(DsPrefs.SWAP_SCREENS, false)
    addMenuAction(parent, "Swap screens", if (swapped) "Touch screen is in the top position" else "Top screen is in the top position") {
        prefs.edit().putBoolean(DsPrefs.SWAP_SCREENS, !swapped).apply()
        syncDsLayout()
        scheduleNativeEmulatorLayout(0L)
        dialog.dismiss()
    }
    addMenuAction(parent, if (dsState.lidClosed) "Open lid" else "Close lid", "Some games react to closing the DS") {
        dsState.lidClosed = !dsState.lidClosed
        runCatching { setCoreConfigOption("retra.ds.lid", if (dsState.lidClosed) "1" else "0") }
        dialog.dismiss()
    }
    addMenuAction(parent, "Blow into microphone", "Sends a short breath to the game") {
        dialog.dismiss()
        runCatching { setCoreConfigOption("retra.ds.mic", "1") }
        binding.emulatorViewport.postDelayed({
            runCatching { setCoreConfigOption("retra.ds.mic", "0") }
        }, 1500L)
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
        addMenuAction(content, if (index == current) "✓  $name" else name, hint) {
            prefs.edit().putInt(if (portrait) DsPrefs.LAYOUT_PORTRAIT else DsPrefs.LAYOUT_LANDSCAPE, index).apply()
            syncDsLayout(portrait)
            scheduleNativeEmulatorLayout(0L)
            dialog.dismiss()
        }
    }
    dialog.setContentView(panel)
    sizeGameplayDialog(dialog)
}

/** "2× HD", "Auto · 2× HD", or "4× HD (running at 2×)" when the game renders below the choice. */
private fun MainActivity.dsResolutionSummary(): String {
    val chosen = dsResolution()
    val requested = dsRequestedScale()
    val running = dsRunningScale()
    val name = if (chosen == DsPrefs.RESOLUTION_AUTO) "Auto · ${DsPrefs.resolutionName(requested)}" else DsPrefs.resolutionName(chosen)
    return when {
        running <= 0 || running == requested -> name
        running == 1 -> "$name (not supported on this phone, running native)"
        else -> "$name (running at $running× for this layout)"
    }
}

internal fun MainActivity.renderDsResolutionScreen(dialog: Dialog) {
    gameplayMenuSubscreen = true
    gameplayMenuBackHandler = { renderGameplayMainMenu(dialog) }
    val (panel, content) = buildMenuShell("Resolution", showBack = true)
    val current = dsResolution()
    val auto = autoDsScale()
    (0..4).forEach { scale ->
        val name = if (scale == DsPrefs.RESOLUTION_AUTO) "Auto (recommended)" else DsPrefs.resolutionName(scale)
        val hint = when (scale) {
            DsPrefs.RESOLUTION_AUTO -> "Picks the best for this phone: ${DsPrefs.resolutionName(auto)} right now"
            1 -> "Original 256×192 3D. Most accurate, lightest on the phone"
            2 -> "3D drawn at 512×384 on the GPU. Sharp and smooth on most phones"
            3 -> "3D drawn at 768×576 on the GPU. Needs a fast phone"
            else -> "3D drawn at 1024×768 on the GPU. Needs a flagship phone"
        }
        addMenuAction(content, if (scale == current) "✓  $name" else name, hint) {
            prefs.edit().putInt(DsPrefs.RESOLUTION, scale).apply()
            syncDsLayout()
            scheduleNativeEmulatorLayout(0L)
            dialog.dismiss()
            val running = dsRunningScale()
            if (dsRequestedScale() > 1 && running == 1) {
                RetraNotice.show(
                    this,
                    "HD needs OpenGL ES 3 support this phone doesn't have; playing at native resolution.",
                    RetraNotice.Kind.WARNING,
                    RetraNotice.LENGTH_LONG
                )
            }
        }
    }
    dialog.setContentView(panel)
    sizeGameplayDialog(dialog)
}
