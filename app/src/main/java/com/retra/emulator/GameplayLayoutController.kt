package com.retra.emulator

import android.app.AlertDialog
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt
import com.retra.emulator.MainActivity.Companion.CONFIRM_CLOSE_RESET_PREF
import com.retra.emulator.MainActivity.Companion.FULLSCREEN_PREF
import com.retra.emulator.MainActivity.Companion.IMMERSIVE_PREF
import com.retra.emulator.MainActivity.Companion.ORIENTATION_PREF
import com.retra.emulator.MainActivity.Companion.STRETCH_TO_FIT_PREF

/**
 * Gameplay presentation: system bars, orientation, the game picture's frame
 * and rotation handling. The on-screen controller is TouchPadView
 * (GameplayPadController.kt).
 */
internal fun MainActivity.enterEmulatorPresentation() {
    gameplayOrientationActive = true
    preferredOrientationValue = prefs.getString(ORIENTATION_PREF, preferredOrientationValue) ?: preferredOrientationValue
    applyPreferredOrientation(preferredOrientationValue)

    applyGameplaySystemBars()
    applyGameplayVisualSettings()
}

/**
 * Gameplay system bars per Settings → Immersive fullscreen (on by default):
 * the status bar and the navigation bar are hidden, and a swipe from the edge
 * shows them only briefly. Android brings the bars back after a rotation, a
 * dialog, the notification shade or a trip to another app, so this is applied
 * again whenever the game window regains focus (see reapplyGameplaySystemBars).
 */
internal fun MainActivity.applyGameplaySystemBars() {
    if (!hasBinding()) return
    val fullscreen = prefs.getBoolean(FULLSCREEN_PREF, true)
    val immersive = prefs.getBoolean(IMMERSIVE_PREF, true)
    val controller = WindowInsetsControllerCompat(window, binding.root)
    if (fullscreen || immersive) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullscreen) controller.hide(WindowInsetsCompat.Type.statusBars()) else controller.show(WindowInsetsCompat.Type.statusBars())
        if (immersive) controller.hide(WindowInsetsCompat.Type.navigationBars()) else controller.show(WindowInsetsCompat.Type.navigationBars())
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(window, true)
    }
}

/** True while a game (or the gameplay-sized Screen Editor) is on screen. */
internal fun MainActivity.gameplaySystemBarsWanted(): Boolean =
    hasBinding() && binding.emulatorOverlay.visibility == View.VISIBLE

/**
 * Once, from onCreate: whenever the window gets focus back (after a dialog,
 * the notification shade, a permission prompt, recents or another app) and a
 * game is on screen, hide the system bars again. Android may have shown them
 * meanwhile, which is why they sometimes stayed visible during play.
 */
internal fun MainActivity.installGameplaySystemBarsKeeper() {
    window.decorView.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
        if (hasFocus) reapplyGameplaySystemBars()
    }
}

/**
 * Rotation, fold or split screen: re-read the safe area for Retra's pages. That
 * refresh shows the system bars, so a running game hides them again.
 */
internal fun MainActivity.refreshInsetsAfterConfigurationChange() {
    webUiInsetsManager.refresh()
    reapplyGameplaySystemBars()
}

/** Hides the bars again if a game is on screen; a no-op on normal Retra pages. */
internal fun MainActivity.reapplyGameplaySystemBars() {
    if (gameplaySystemBarsWanted()) applyGameplaySystemBars()
}

/**
 * Shows a dialog over a game without bringing the system bars back: the
 * dialog window starts not focusable (a focusable window makes Android show
 * the bars), gets the same hidden bars, then becomes focusable so its buttons
 * and text fields work as usual.
 */
internal fun MainActivity.showDialogKeepingGameplayFullscreen(dialog: android.app.Dialog) {
    val dialogWindow = dialog.window
    if (dialogWindow == null || !gameplaySystemBarsWanted()) {
        dialog.show()
        return
    }
    dialogWindow.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    dialog.show()
    val fullscreen = prefs.getBoolean(FULLSCREEN_PREF, true)
    val immersive = prefs.getBoolean(IMMERSIVE_PREF, true)
    WindowInsetsControllerCompat(dialogWindow, dialogWindow.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullscreen) hide(WindowInsetsCompat.Type.statusBars())
        if (immersive) hide(WindowInsetsCompat.Type.navigationBars())
    }
    dialogWindow.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
}

internal fun MainActivity.leaveEmulatorPresentation() {
    webUiInsetsManager.activateForWebUi()
    gameplayOrientationActive = false
    applyPreferredOrientation(preferredOrientationValue)
}

internal fun MainActivity.applyNativeEmulatorLayout() {
    val viewport = binding.emulatorViewport
    if (viewport.width <= 0 || viewport.height <= 0) {
        viewport.post { applyNativeEmulatorLayout() }
        return
    }

    val portrait = currentNativePortrait()
    // DS: each orientation has its own screen layout (and thus frame size).
    syncDsLayout(portrait)
    applyNativeScreenFrame(viewport.width, viewport.height, portrait)
    applyTouchPadConfig()
    syncTouchPadScreenRect()
}

internal fun MainActivity.applyNativeScreenFrame(parentWidth: Int, parentHeight: Int, portrait: Boolean) {
    val aspect =
        if (videoWidth > 0 && videoHeight > 0) videoWidth.toFloat() / videoHeight.toFloat()
        else 1.5f

    fun fitted(maxWidth: Float, maxHeight: Float): Pair<Int, Int> {
        var width = maxWidth.coerceAtLeast(1f)
        var height = width / aspect
        if (height > maxHeight) {
            height = maxHeight.coerceAtLeast(1f)
            width = height * aspect
        }
        return width.toInt().coerceAtLeast(1) to height.toInt().coerceAtLeast(1)
    }

    var width: Int
    var height: Int
    var left: Float
    var top: Float
    // Settings → Display → Screen size: Fit (largest in its own shape),
    // Compact (smaller, more room for the buttons) or Fill the screen.
    // Before 5.0 the only choice was the Stretch switch; it carries over.
    val chosen = prefs.getString(PadPrefs.SCREEN_MODE, null)
        ?: if (prefs.getBoolean(STRETCH_TO_FIT_PREF, false)) "stretch" else "fit"
    val mode = when (chosen) {
        "compact" -> "centered"
        "stretch" -> "stretch"
        else -> "best"
    }

    if (mode == "stretch" && !portrait) {
        width = parentWidth
        height = parentHeight
        left = 0f
        top = 0f
    } else if (mode == "stretch") {
        // Upright, fill the width and the top part; the buttons keep the rest.
        width = parentWidth
        height = (parentHeight * if (currentPlatform == PLATFORM_DS) 0.66f else 0.46f).toInt()
        left = 0f
        top = 0f
    } else if (portrait) {
        // Portrait keeps the screen wide and near the top. Best Fit leaves
        // a little more room for touch controls while preserving 3:2.
        val widthRatio = when (mode) {
            "centered" -> 0.78f
            "betterfit" -> 0.965f
            else -> 0.985f
        }
        // DS stacks two screens, so it gets most of the height; the
        // controller sits below and over the lower edge like DraStic.
        val heightRatio = when {
            currentPlatform == PLATFORM_DS -> if (mode == "betterfit") 0.66f else 0.62f
            mode == "betterfit" -> 0.46f
            else -> 0.42f
        }
        val fit = fitted(parentWidth * widthRatio, parentHeight * heightRatio)
        width = fit.first
        height = fit.second
        left = (parentWidth - width) / 2f
        top = if (mode == "centered") parentHeight * 0.035f else 0f
    } else {
        // Best Fit matches the Screen Editor reference: the 3:2 image uses
        // almost the full usable height and about 68% of landscape width,
        // leaving balanced controller zones on both sides.
        val ds = currentPlatform == PLATFORM_DS
        val widthRatio = when (mode) {
            "centered" -> 0.60f
            "betterfit" -> 0.68f
            // DS layouts are wide; keep side zones free for the controller.
            else -> if (ds) 0.64f else 0.90f
        }
        val heightRatio = when (mode) {
            "centered" -> 0.64f
            "betterfit" -> 1.00f
            else -> if (ds) 1.00f else 0.90f
        }
        val fit = fitted(parentWidth * widthRatio, parentHeight * heightRatio)
        width = fit.first
        height = fit.second
        left = (parentWidth - width) / 2f
        top = (parentHeight - height) / 2f
    }

    if (portrait) {
        binding.leftSideShade.visibility = View.GONE
        binding.rightSideShade.visibility = View.GONE
    } else {
        binding.leftSideShade.visibility = View.VISIBLE
        binding.rightSideShade.visibility = View.VISIBLE
    }

    binding.gameScreenFrame.layoutParams = FrameLayout.LayoutParams(width, height).apply {
        gravity = Gravity.NO_GRAVITY
        leftMargin = left.roundToInt().coerceAtLeast(0)
        topMargin = top.roundToInt().coerceAtLeast(0)
    }
    binding.gameScreenFrame.translationX = 0f
    binding.gameScreenFrame.translationY = 0f
    binding.gameScreen.scaleType =
        if (mode == "stretch") ImageView.ScaleType.FIT_XY
        else ImageView.ScaleType.FIT_CENTER

    if (!portrait) {
        val leftGap = left.toInt().coerceAtLeast(0)
        val rightGap = (parentWidth - (left + width)).toInt().coerceAtLeast(0)
        binding.leftSideShade.layoutParams =
            (binding.leftSideShade.layoutParams as FrameLayout.LayoutParams).apply {
                this.width = leftGap
                height = FrameLayout.LayoutParams.MATCH_PARENT
                gravity = Gravity.START
            }
        binding.rightSideShade.layoutParams =
            (binding.rightSideShade.layoutParams as FrameLayout.LayoutParams).apply {
                this.width = rightGap
                height = FrameLayout.LayoutParams.MATCH_PARENT
                gravity = Gravity.END
            }
    }
}

internal fun MainActivity.dp(value: Float): Float = value * resources.displayMetrics.density

internal fun MainActivity.configureBackHandling() {
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (binding.emulatorOverlay.visibility == View.VISIBLE) {
                if (cancelPadLayoutEditor()) return
                if (prefs.getBoolean(CONFIRM_CLOSE_RESET_PREF, true)) {
                    AlertDialog.Builder(this@configureBackHandling)
                        .setTitle("Close game?")
                        .setMessage("Your current auto-save will be written before the game closes.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Close") { _, _ -> closeEmulator() }
                        .show()
                } else {
                    closeEmulator()
                }
                return
            }

            binding.webView.evaluateJavascript(
                "window.retraHandleAndroidBack ? window.retraHandleAndroidBack() : false"
            ) { result ->
                if (result != "true") {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        }
    })
}

internal fun MainActivity.configureNativeLayoutRotationHandling() {
    binding.emulatorViewport.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        val width = right - left
        val height = bottom - top
        val oldWidth = oldRight - oldLeft
        val oldHeight = oldBottom - oldTop

        if (binding.emulatorOverlay.visibility == View.VISIBLE &&
            width > 0 && height > 0 &&
            (width != oldWidth || height != oldHeight)
        ) {
            scheduleNativeEmulatorLayout(90L)
        }
    }
}

internal fun MainActivity.scheduleNativeEmulatorLayout(delayMs: Long = 80L) {
    if (!hasBinding() || binding.emulatorOverlay.visibility != View.VISIBLE) return
    val generation = ++nativeLayoutGeneration
    binding.emulatorViewport.postDelayed({
        if (generation != nativeLayoutGeneration) return@postDelayed
        if (binding.emulatorOverlay.visibility != View.VISIBLE) return@postDelayed
        if (binding.emulatorViewport.width <= 0 || binding.emulatorViewport.height <= 0) {
            scheduleNativeEmulatorLayout(60L)
            return@postDelayed
        }
        applyNativeEmulatorLayout()
    }, delayMs)
}

internal fun MainActivity.currentNativePortrait(): Boolean {
    // The measured emulator viewport is the source of truth. During an Android
    // rotation Configuration.orientation can briefly describe the old state while
    // the new viewport is already being measured. Using the viewport prevents a
    // portrait layout from ever being applied to a landscape frame (and vice versa).
    val viewport = binding.emulatorViewport
    if (viewport.width > 0 && viewport.height > 0) {
        return viewport.height >= viewport.width
    }

    return resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
}
