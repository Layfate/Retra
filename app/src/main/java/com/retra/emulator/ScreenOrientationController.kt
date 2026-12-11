package com.retra.emulator

import android.content.pm.ActivityInfo
import java.util.Collections
import java.util.WeakHashMap

// Activities showing a game. Kept here (weakly) rather than as another
// MainActivity field, which is held to a line budget.
private val activitiesInGameplay: MutableSet<MainActivity> =
    Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

/** True while a game is on screen: only then does the Screen orientation setting apply. */
internal var MainActivity.gameplayOrientationActive: Boolean
    get() = this in activitiesInGameplay
    set(value) {
        if (value) activitiesInGameplay.add(this) else activitiesInGameplay.remove(this)
    }

/**
 * Settings > Screen orientation applies only inside a game (and in the Screen
 * Editor, which edits the portrait and landscape gameplay layouts). The Home
 * page, Library and Settings always stay in portrait, so turning the phone
 * there never rotates them.
 */
internal fun MainActivity.applyPreferredOrientation(value: String) {
    requestedOrientation = if (gameplayOrientationActive || screenEditorPresentationActive) {
        gameplayOrientationFor(value)
    } else {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
}

internal fun gameplayOrientationFor(value: String): Int = when (value) {
    // Sensor mode is Retra's explicit auto-rotate option. It follows the
    // physical device orientation instead of pinning the Activity.
    "Auto rotate" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
    "Landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    "Reverse landscape" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
    "Portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    // Let Android/windowing decide when the user explicitly requests the
    // system default (important for tablets, foldables and desktop modes).
    "System default" -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}
