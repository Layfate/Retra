package com.retra.emulator

import android.view.View
import android.widget.FrameLayout
import com.retra.emulator.MainActivity.Companion.FAST_FORWARD_BUTTON_MODE_PREF
import com.retra.emulator.MainActivity.Companion.PLATFORM_GBA
import com.retra.emulator.MainActivity.Companion.STRETCH_TO_FIT_PREF

/**
 * Connects [TouchPadView] (the on-screen controller) to the running game:
 * keys, haptics, the menu and extra buttons, DS touches and saved layouts.
 */
internal object PadPrefs {
    const val PRESET = "pad_preset_v1"
    const val LOOK = "pad_look_v1"
    const val SIZE = "pad_size_v1"
    const val FADE_IDLE = "pad_fade_idle_v1"
    const val EIGHT_WAY = "pad_eight_way_v1"
    const val SHOW_SPEED = "pad_show_speed_v1"
    const val SHOW_QUICK_SAVE = "pad_show_quick_save_v1"
    const val SHOW_QUICK_LOAD = "pad_show_quick_load_v1"
    const val SHOW_SCREENSHOT = "pad_show_screenshot_v1"
    const val SCREEN_MODE = "screen_mode_v2"

    val PRESETS = setOf("classic", "sides", "compact", "thumbs", "mirrored")
    val LOOKS = setOf("glass", "solid", "outline")
    val SIZES = setOf("small", "medium", "large")
    val SCREEN_MODES = setOf("fit", "compact", "stretch")

    /** Custom layouts are kept per orientation and per controller kind (the DS has X/Y). */
    fun layoutKey(ds: Boolean, portrait: Boolean) =
        "pad_layout_v1_${if (ds) "ds" else "gb"}_${if (portrait) "portrait" else "landscape"}"

    val LAYOUT_KEYS = listOf(true, false).flatMap { ds -> listOf(true, false).map { p -> layoutKey(ds, p) } }
}

internal fun MainActivity.installTouchPad() {
    if (touchPad != null) return
    val pad = TouchPadView(this)
    pad.host = object : TouchPadView.Host {
        override fun padKey(key: Int, held: Boolean) = setGameplayKeyHeld(key, held)

        override fun padDpadChanged(previousMask: Int, nextMask: Int) =
            controllerFeedback.performDpad(pad, previousMask, nextMask)

        override fun padAction(control: TouchPadView.Control, down: Boolean, inside: Boolean) =
            onPadAction(control, down, inside)

        override fun padScreenTouch(x: Float, y: Float, down: Boolean): Boolean = padTouchToDs(x, y, down)

        override fun padLayoutEdited(portrait: Boolean, json: String) {
            val key = PadPrefs.layoutKey(isDsSession(), portrait)
            prefs.edit().apply { if (json.isBlank()) remove(key) else putString(key, json) }.apply()
            padEditorClosed()
        }
    }
    binding.emulatorViewport.addView(pad, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
    ))
    touchPad = pad
    controllerFeedback.prepare()
}

/** Reads the settings into the pad. Cheap: an unchanged config does nothing. */
internal fun MainActivity.applyTouchPadConfig() {
    val pad = touchPad ?: return
    val ds = isDsSession()
    fun pick(key: String, allowed: Set<String>, fallback: String) =
        prefs.getString(key, fallback)?.takeIf { it in allowed } ?: fallback
    pad.setConfig(TouchPadView.Config(
        preset = pick(PadPrefs.PRESET, PadPrefs.PRESETS, "classic"),
        look = pick(PadPrefs.LOOK, PadPrefs.LOOKS, "glass"),
        size = pick(PadPrefs.SIZE, PadPrefs.SIZES, "medium"),
        opacity = preferredButtonsOpacity.coerceIn(0.25f, 1f),
        fadeIdle = prefs.getBoolean(PadPrefs.FADE_IDLE, false),
        eightWay = prefs.getBoolean(PadPrefs.EIGHT_WAY, true),
        ds = ds,
        shoulders = currentPlatform == PLATFORM_GBA || ds,
        showSpeed = prefs.getBoolean(PadPrefs.SHOW_SPEED, true),
        showQuickSave = prefs.getBoolean(PadPrefs.SHOW_QUICK_SAVE, false),
        showQuickLoad = prefs.getBoolean(PadPrefs.SHOW_QUICK_LOAD, false),
        showScreenshot = prefs.getBoolean(PadPrefs.SHOW_SCREENSHOT, false),
        speedActive = !EmulationSpeedPolicy.isNormal(activeEmulationSpeed),
        customPortrait = prefs.getString(PadPrefs.layoutKey(ds, true), "") ?: "",
        customLandscape = prefs.getString(PadPrefs.layoutKey(ds, false), "") ?: "",
    ))
}

/** Tells the pad where the picture is so presets can keep clear of it. */
internal fun MainActivity.syncTouchPadScreenRect() {
    val pad = touchPad ?: return
    val frame = binding.gameScreenFrame
    val lp = frame.layoutParams as? FrameLayout.LayoutParams ?: return
    val left = lp.leftMargin.toFloat()
    val top = lp.topMargin.toFloat()
    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(binding.root)
        ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemGestures())
    pad.setScreenRect(left, top, left + lp.width, top + lp.height, (insets?.bottom ?: 0).toFloat() * 0.5f)
}

private fun MainActivity.onPadAction(control: TouchPadView.Control, down: Boolean, inside: Boolean) {
    when (control) {
        TouchPadView.Control.SPEED -> {
            val hold = (prefs.getString(FAST_FORWARD_BUTTON_MODE_PREF, "Press to toggle") ?: "")
                .equals("Hold down to activate", ignoreCase = true)
            if (hold) {
                if (down && isLocalLinkSpeedRestricted()) {
                    RetraNotice.makeText(this, "Speed changes are disabled during Local Link", RetraNotice.LENGTH_SHORT).show()
                    return
                }
                activeEmulationSpeed = if (down && !isLocalLinkSpeedRestricted()) preferredEmulationSpeed else 1.0
                updateFastForwardUi()
            } else if (!down && inside) {
                toggleFastForward()
            }
        }
        else -> if (!down && inside) when (control) {
            TouchPadView.Control.MENU -> showGameplayMenu()
            TouchPadView.Control.QUICK_SAVE -> quickSave()
            TouchPadView.Control.QUICK_LOAD -> quickLoad()
            TouchPadView.Control.SCREENSHOT -> {
                val saved = saveGameplayScreenshot()
                RetraNotice.makeText(this, if (saved) "Screenshot saved" else "Could not save screenshot", RetraNotice.LENGTH_SHORT).show()
            }
            else -> Unit
        }
    }
}

/**
 * A touch that missed every control, in the pad's coordinates: on the DS it
 * is a stylus touch if it lands on the picture (the same aspect-fit mapping as
 * ShaderGameView).
 */
private fun MainActivity.padTouchToDs(x: Float, y: Float, down: Boolean): Boolean {
    if (!isDsSession()) return false
    val frame = binding.gameScreenFrame
    val w = frame.width.toFloat()
    val h = frame.height.toFloat()
    if (w <= 0f || h <= 0f || videoWidth <= 0 || videoHeight <= 0) return false
    var contentW = w
    var contentH = h
    if (!prefs.getBoolean(STRETCH_TO_FIT_PREF, false)) {
        val source = videoWidth.toFloat() / videoHeight
        if (w / h > source) contentW = h * source else contentH = w / source
    }
    val localX = x - frame.left - (w - contentW) / 2f
    val localY = y - frame.top - (h - contentH) / 2f
    if (down && (localX < 0f || localY < 0f || localX > contentW || localY > contentH) && !dsTouchActive) return false
    val fx = (localX / contentW * videoWidth).coerceIn(0f, videoWidth - 1f)
    val fy = (localY / contentH * videoHeight).coerceIn(0f, videoHeight - 1f)
    val taken = runCatching { DsNative.dsTouch(fx, fy, down) }.getOrDefault(false)
    dsTouchActive = down && taken
    return taken
}

/** From the in-game menu: the layout editor, right on the game screen. */
internal fun MainActivity.openPadLayoutEditor(dialog: android.app.Dialog? = null) {
    val pad = touchPad ?: return
    gameplayModalPauseActive = true
    dialog?.dismiss()
    stopEmulation()
    releaseAllKeys()
    pad.startEditing()
}

private fun MainActivity.padEditorClosed() {
    gameplayModalPauseActive = false
    applyTouchPadConfig()
    if (romLoaded && binding.emulatorOverlay.visibility == View.VISIBLE) startEmulation()
}

/** Back while editing: leave without saving. True if the editor was open. */
internal fun MainActivity.cancelPadLayoutEditor(): Boolean {
    val pad = touchPad ?: return false
    if (!pad.editing) return false
    pad.finishEditing(save = false)
    padEditorClosed()
    return true
}

/** Settings → Reset layout: every saved placement goes. */
internal fun MainActivity.resetPadLayouts() {
    prefs.edit().apply { PadPrefs.LAYOUT_KEYS.forEach { remove(it) } }.apply()
    if (hasBinding()) applyTouchPadConfig()
}

/**
 * Retra's light or dark theme (Settings → Appearance; the web page decides,
 * following the system when set to System): window colour and system-bar icons.
 */
internal fun MainActivity.applyUiTheme(dark: Boolean) {
    if (!hasBinding()) return
    val background = if (dark) 0xFF1D1C1A.toInt() else 0xFFF8F7F4.toInt()
    window.decorView.setBackgroundColor(background)
    binding.webView.setBackgroundColor(background)
    webUiInsetsManager.darkUi = dark
    if (!gameplaySystemBarsWanted()) webUiInsetsManager.activateForWebUi()
}

/** The theme to start with: the last one the page reported, else the system's. */
internal fun MainActivity.initialUiDark(): Boolean {
    val systemDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    return prefs.getBoolean(MainActivity.UI_DARK_PREF, systemDark)
}
