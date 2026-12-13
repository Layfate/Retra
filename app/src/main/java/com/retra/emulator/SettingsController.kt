package com.retra.emulator

import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.view.View
import android.widget.ImageView
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File
import com.retra.emulator.MainActivity.Companion.ARTWORK_WIFI_ONLY_PREF
import com.retra.emulator.MainActivity.Companion.AUTO_ARTWORK_PREF
import com.retra.emulator.MainActivity.Companion.AUTO_SAVE_LOAD_PREF
import com.retra.emulator.MainActivity.Companion.BIOS_GBA_PATH_PREF
import com.retra.emulator.MainActivity.Companion.BIOS_GBC_PATH_PREF
import com.retra.emulator.MainActivity.Companion.BIOS_GB_PATH_PREF
import com.retra.emulator.MainActivity.Companion.BIOS_LAST_LABEL_PREF
import com.retra.emulator.MainActivity.Companion.BOOT_BIOS_PREF
import com.retra.emulator.MainActivity.Companion.BUTTON_OPACITY_PREF
import com.retra.emulator.MainActivity.Companion.CARTRIDGE_SAVE_TYPE_PREF
import com.retra.emulator.MainActivity.Companion.CLOUD_SYNC_ACCOUNT_PREF
import com.retra.emulator.MainActivity.Companion.CLOUD_SYNC_ENABLED_PREF
import com.retra.emulator.MainActivity.Companion.CLOUD_SYNC_URI_PREF
import com.retra.emulator.MainActivity.Companion.COLOR_STYLE_PREF
import com.retra.emulator.MainActivity.Companion.CONFIRM_CLOSE_RESET_PREF
import com.retra.emulator.MainActivity.Companion.CONTROLLER_HAPTICS_PREF
import com.retra.emulator.MainActivity.Companion.CONTROLLER_HAPTIC_STRENGTH_PREF
import com.retra.emulator.MainActivity.Companion.ENABLE_CHEATS_PREF
import com.retra.emulator.MainActivity.Companion.ENABLE_SOUND_PREF
import com.retra.emulator.MainActivity.Companion.FAST_FORWARD_BUTTON_MODE_PREF
import com.retra.emulator.MainActivity.Companion.FULLSCREEN_PREF
import com.retra.emulator.MainActivity.Companion.IMMERSIVE_PREF
import com.retra.emulator.MainActivity.Companion.LINEAR_FILTERING_PREF
import com.retra.emulator.MainActivity.Companion.MUTE_FAST_FORWARD_PREF
import com.retra.emulator.MainActivity.Companion.ORIENTATION_PREF
import com.retra.emulator.MainActivity.Companion.ROM_PATCHING_PREF
import com.retra.emulator.MainActivity.Companion.STRETCH_TO_FIT_PREF
import com.retra.emulator.MainActivity.Companion.USE_BIOS_PREF
import com.retra.emulator.MainActivity.Companion.VOLUME_PREF

/**
 * Settings, cloud-picker coordination and runtime preference application.
 * Extracted from MainActivity without changing preference keys or behavior.
 */
internal fun MainActivity.persistTreePermission(uri: Uri): Boolean {
    val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val persisted = runCatching {
        contentResolver.takePersistableUriPermission(uri, readWrite)
        true
    }.getOrDefault(false)

    // Some document providers are picky about the exact mode passed to
    // takePersistableUriPermission. Retra requires durable write access; retry
    // with write-only before rejecting the folder.
    if (!persisted) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    }
    return hasPersistedTreeWriteAccess(uri)
}

internal fun MainActivity.hasPersistedTreeWriteAccess(uri: Uri): Boolean {
    val hasPersistedWrite = runCatching {
        contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isWritePermission
        }
    }.getOrDefault(false)
    if (!hasPersistedWrite) return false
    return runCatching {
        DocumentFile.fromTreeUri(this, uri)?.let { it.exists() && it.isDirectory && it.canWrite() } == true
    }.getOrDefault(false)
}

internal fun MainActivity.settingsStateJson(): String = JSONObject().apply {
    put("cloudSync", prefs.getBoolean(CLOUD_SYNC_ENABLED_PREF, false))
    put("automaticArtwork", prefs.getBoolean(AUTO_ARTWORK_PREF, true))
    put("artworkWifiOnly", prefs.getBoolean(ARTWORK_WIFI_ONLY_PREF, false))
    val cloudMode = cloudSync.mode()
    val cloudAccount = prefs.getString(CLOUD_SYNC_ACCOUNT_PREF, "") ?: ""
    put("cloudSyncMode", cloudMode)
    put("cloudFolderConnected", cloudAccount.isNotBlank())
    put("cloudAccount", cloudAccount)
    put("cloudLastBackupAt", cloudSync.lastSuccessfulSyncAt())
    put("cloudLastRestoreAt", cloudSync.lastRestoreAt())
    put("cloudLastSyncError", cloudSync.lastSyncError())
    put("cloudLastUploaded", cloudSync.lastUploadedCount())
    put("cloudLastDownloaded", cloudSync.lastDownloadedCount())
    put("cloudLastConflicts", cloudSync.lastConflictCount())
    put("cloudTransferActive", cloudSync.transferActive())
    put("cloudTransferLabel", cloudSync.transferLabel())
    put("cloudTransferProgress", cloudSync.transferProgress())
    put("cloudWifiOnly", cloudSync.isWifiOnly())
    put("enableCheats", prefs.getBoolean(ENABLE_CHEATS_PREF, true))
    put("romPatching", prefs.getBoolean(ROM_PATCHING_PREF, true))
    put("autoSaveLoad", prefs.getBoolean(AUTO_SAVE_LOAD_PREF, true))
    put("confirmCloseReset", prefs.getBoolean(CONFIRM_CLOSE_RESET_PREF, true))
    put("controllerHaptics", prefs.getBoolean(CONTROLLER_HAPTICS_PREF, true))
    put(
        "controllerHapticStrength",
        prefs.getInt(CONTROLLER_HAPTIC_STRENGTH_PREF, ControllerFeedbackManager.HAPTIC_STRENGTH_DEFAULT)
            .coerceIn(ControllerFeedbackManager.HAPTIC_STRENGTH_MIN, ControllerFeedbackManager.HAPTIC_STRENGTH_MAX)
    )
    // One modern toggle hides both system bars during play (formerly "Full screen" + "Immersive").
    put("immersiveFullscreen", prefs.getBoolean(FULLSCREEN_PREF, true) && prefs.getBoolean(IMMERSIVE_PREF, true))
    put("stretchToFit", prefs.getBoolean(STRETCH_TO_FIT_PREF, false))
    put("linearFiltering", prefs.getBoolean(LINEAR_FILTERING_PREF, false))
    put("enableSound", prefs.getBoolean(ENABLE_SOUND_PREF, true))
    put("volume", prefs.getInt(VOLUME_PREF, 100).coerceIn(0, 100))
    put("muteFastForward", prefs.getBoolean(MUTE_FAST_FORWARD_PREF, false))
    put("cartridgeSaveType", prefs.getString(CARTRIDGE_SAVE_TYPE_PREF, "Automatic") ?: "Automatic")
    put("useBios", prefs.getBoolean(USE_BIOS_PREF, false))
    put("bootBios", prefs.getBoolean(BOOT_BIOS_PREF, false))
    put("fastForwardButtonMode", prefs.getString(FAST_FORWARD_BUTTON_MODE_PREF, "Press to toggle") ?: "Press to toggle")
    put("fastForwardSpeed", EmulationSpeedPolicy.token(preferredEmulationSpeed))
    put("emulationSpeed", EmulationSpeedPolicy.token(preferredEmulationSpeed))
    put("colorStyle", colorStyleController.selectedId())
    put("glslShader", shaderController.selectedId())
    put("glslShaderOptions", shaderController.optionsJson())
    put("screenOrientation", prefs.getString(ORIENTATION_PREF, "Auto rotate") ?: "Auto rotate")
    put("buttonsOpacity", prefs.getInt(BUTTON_OPACITY_PREF, 70).coerceIn(25, 100))
    put("padPreset", prefs.getString(PadPrefs.PRESET, "classic")?.takeIf { it in PadPrefs.PRESETS } ?: "classic")
    put("padLook", prefs.getString(PadPrefs.LOOK, "glass")?.takeIf { it in PadPrefs.LOOKS } ?: "glass")
    put("padSize", prefs.getString(PadPrefs.SIZE, "medium")?.takeIf { it in PadPrefs.SIZES } ?: "medium")
    put("padFadeIdle", prefs.getBoolean(PadPrefs.FADE_IDLE, false))
    put("padEightWay", prefs.getBoolean(PadPrefs.EIGHT_WAY, true))
    put("padShowSpeed", prefs.getBoolean(PadPrefs.SHOW_SPEED, true))
    put("padShowQuickSave", prefs.getBoolean(PadPrefs.SHOW_QUICK_SAVE, false))
    put("padShowQuickLoad", prefs.getBoolean(PadPrefs.SHOW_QUICK_LOAD, false))
    put("padShowScreenshot", prefs.getBoolean(PadPrefs.SHOW_SCREENSHOT, false))
    put("screenMode", prefs.getString(PadPrefs.SCREEN_MODE, null)?.takeIf { it in PadPrefs.SCREEN_MODES }
        ?: if (prefs.getBoolean(STRETCH_TO_FIT_PREF, false)) "stretch" else "fit")
    put("biosFileLabel", prefs.getString(BIOS_LAST_LABEL_PREF, "No BIOS selected") ?: "No BIOS selected")
    putDsSettingsState(this)
}.toString()

internal fun MainActivity.storageSummaryJson(): String {
    val stat = StatFs(filesDir.absolutePath)
    fun decimalGb(bytes: Long): Long = kotlin.math.round(bytes / 1_000_000_000.0).toLong()
    return JSONObject()
        .put("availableGb", decimalGb(stat.availableBytes))
        .put("totalGb", decimalGb(stat.totalBytes))
        .toString()
}

internal fun MainActivity.notifyWebSettingsState() {
    if (!hasBinding()) return
    runOnUiThread {
        val json = settingsStateJson()
        binding.webView.evaluateJavascript(
            "window.retraNativeSettingsChanged && window.retraNativeSettingsChanged(${jsQuote(json)})",
            null
        )
    }
}

internal fun MainActivity.applyRuntimeSettingsToNative() {
    val frameSkip = RetiredSettings.FRAME_SKIP
    val sampleRate = RetiredSettings.SAMPLE_RATE
    val soundEnabled = prefs.getBoolean(ENABLE_SOUND_PREF, true)

    try { setCoreConfigOption("frameskip", frameSkip.toString()) } catch (_: Throwable) {}
    // Keep mGBA's mixer at full scale and apply the user's master volume once
    // at Android AudioTrack. Applying the same percentage in both places would
    // square the attenuation (50% would become ~25%) and make games too quiet.
    try { setCoreConfigOption("volume", "256") } catch (_: Throwable) {}
    try { setCoreConfigOption("mute", if (soundEnabled) "0" else "1") } catch (_: Throwable) {}
    try { setCoreConfigOption("sampleRate", sampleRate.toString()) } catch (_: Throwable) {}
    try { setCoreConfigOption("useBios", if (prefs.getBoolean(USE_BIOS_PREF, false)) "1" else "0") } catch (_: Throwable) {}
    try { setCoreConfigOption("skipBios", if (prefs.getBoolean(BOOT_BIOS_PREF, false)) "0" else "1") } catch (_: Throwable) {}
    prefs.getString(BIOS_GBA_PATH_PREF, null)?.takeIf { File(it).exists() }?.let {
        try { setCoreConfigOption("gba.bios", it) } catch (_: Throwable) {}
    }
    prefs.getString(BIOS_GB_PATH_PREF, null)?.takeIf { File(it).exists() }?.let {
        try { setCoreConfigOption("gb.bios", it) } catch (_: Throwable) {}
    }
    prefs.getString(BIOS_GBC_PATH_PREF, null)?.takeIf { File(it).exists() }?.let {
        try { setCoreConfigOption("gbc.bios", it) } catch (_: Throwable) {}
    }

    try { setCoreConfigOption("idleOptimization", RetiredSettings.IDLE_OPTIMIZATION) } catch (_: Throwable) {}
    // Retra-native settings that mGBA does not expose as generic config
    // keys are applied directly in native-lib.cpp.
    try { setCoreConfigOption("retra.cartridgeSaveType", prefs.getString(CARTRIDGE_SAVE_TYPE_PREF, "Automatic") ?: "Automatic") } catch (_: Throwable) {}
    try { setCoreConfigOption("retra.mosaicEffect", "1") } catch (_: Throwable) {}
    try { setCoreConfigOption("retra.syncCheckLevel", RetiredSettings.SYNC_CHECK_LEVEL.toString()) } catch (_: Throwable) {}
    applyDsCoreOptions()
    if (isDsSession() && syncDsLayout()) scheduleNativeEmulatorLayout(0L)
    applyGameplayVisualSettings()
}

internal fun MainActivity.applyGameplayVisualSettings() {
    if (!hasBinding()) return
    val stretch = prefs.getBoolean(STRETCH_TO_FIT_PREF, false)
    binding.gameScreen.scaleType = if (stretch) ImageView.ScaleType.FIT_XY else ImageView.ScaleType.FIT_CENTER
    val filter = prefs.getBoolean(LINEAR_FILTERING_PREF, false)
    (binding.gameScreen.drawable as? android.graphics.drawable.BitmapDrawable)?.isFilterBitmap = filter
    val hardware = true // Software rendering was a legacy fallback; every supported device composites on the GPU.
    // The Activity window is already hardware accelerated. A forced hardware
    // layer is counterproductive for a bitmap that changes every frame because
    // Android must rebuild/re-upload that cached layer continuously. NONE uses
    // the normal GPU-accelerated display list; SOFTWARE remains an explicit
    // compatibility fallback for problematic devices.
    binding.gameScreen.setLayerType(if (hardware) View.LAYER_TYPE_NONE else View.LAYER_TYPE_SOFTWARE, null)
    colorStyleController.apply()
    shaderController.configure(stretch = stretch, linearFiltering = filter)
}

internal fun MainActivity.updateSetting(key: String, value: String): Boolean {
    if (key == "cloudWifiOnly") {
        // Device-local (not a portable setting): each phone decides whether to use mobile data.
        cloudSync.setWifiOnly(value.toBoolean())
        return true
    }
    if (DsPrefs.store(prefs, key, value)) {
        syncCloudAsync(showResult = false)
        runOnUiThread { applyRuntimeSettingsToNative() }
        return true
    }
    val editor = prefs.edit()
    when (key) {
        "cloudSync" -> editor.putBoolean(CLOUD_SYNC_ENABLED_PREF, value.toBoolean())
        "automaticArtwork" -> editor.putBoolean(AUTO_ARTWORK_PREF, value.toBoolean())
        "artworkWifiOnly" -> editor.putBoolean(ARTWORK_WIFI_ONLY_PREF, value.toBoolean())
        "enableCheats" -> editor.putBoolean(ENABLE_CHEATS_PREF, value.toBoolean())
        "romPatching" -> editor.putBoolean(ROM_PATCHING_PREF, value.toBoolean())
        "autoSaveLoad" -> editor.putBoolean(AUTO_SAVE_LOAD_PREF, value.toBoolean())
        "confirmCloseReset" -> editor.putBoolean(CONFIRM_CLOSE_RESET_PREF, value.toBoolean())
        "controllerHaptics" -> editor.putBoolean(CONTROLLER_HAPTICS_PREF, value.toBoolean())
        "immersiveFullscreen" -> editor.putBoolean(FULLSCREEN_PREF, value.toBoolean()).putBoolean(IMMERSIVE_PREF, value.toBoolean())
        "stretchToFit" -> editor.putBoolean(STRETCH_TO_FIT_PREF, value.toBoolean())
        "linearFiltering" -> editor.putBoolean(LINEAR_FILTERING_PREF, value.toBoolean())
        "colorStyle" -> editor.putString(
            COLOR_STYLE_PREF,
            value.lowercase().takeIf { requested -> ColorStyleController.STYLES.any { it.id == requested } }
                ?: ColorStyleController.CLASSIC
        )
        "enableSound" -> editor.putBoolean(ENABLE_SOUND_PREF, value.toBoolean())
        "volume" -> editor.putInt(VOLUME_PREF, value.toIntOrNull()?.coerceIn(0, 100) ?: 100)
        "muteFastForward" -> editor.putBoolean(MUTE_FAST_FORWARD_PREF, value.toBoolean())
        "cartridgeSaveType" -> editor.putString(CARTRIDGE_SAVE_TYPE_PREF, value)
        "useBios" -> editor.putBoolean(USE_BIOS_PREF, value.toBoolean())
        "bootBios" -> editor.putBoolean(BOOT_BIOS_PREF, value.toBoolean())
        "fastForwardButtonMode" -> editor.putString(FAST_FORWARD_BUTTON_MODE_PREF, value)
        "padPreset" -> editor.putString(PadPrefs.PRESET, value.takeIf { it in PadPrefs.PRESETS } ?: "classic")
        "padLook" -> editor.putString(PadPrefs.LOOK, value.takeIf { it in PadPrefs.LOOKS } ?: "glass")
        "padSize" -> editor.putString(PadPrefs.SIZE, value.takeIf { it in PadPrefs.SIZES } ?: "medium")
        "padFadeIdle" -> editor.putBoolean(PadPrefs.FADE_IDLE, value.toBoolean())
        "padEightWay" -> editor.putBoolean(PadPrefs.EIGHT_WAY, value.toBoolean())
        "padShowSpeed" -> editor.putBoolean(PadPrefs.SHOW_SPEED, value.toBoolean())
        "padShowQuickSave" -> editor.putBoolean(PadPrefs.SHOW_QUICK_SAVE, value.toBoolean())
        "padShowQuickLoad" -> editor.putBoolean(PadPrefs.SHOW_QUICK_LOAD, value.toBoolean())
        "padShowScreenshot" -> editor.putBoolean(PadPrefs.SHOW_SCREENSHOT, value.toBoolean())
        "padResetLayout" -> PadPrefs.LAYOUT_KEYS.forEach { editor.remove(it) }
        "screenMode" -> {
            val mode = value.takeIf { it in PadPrefs.SCREEN_MODES } ?: "fit"
            // Stretch also tells the renderers (and DS touch mapping) to fill the frame.
            editor.putString(PadPrefs.SCREEN_MODE, mode).putBoolean(STRETCH_TO_FIT_PREF, mode == "stretch")
        }
        else -> return false
    }
    editor.apply()
    // The preference cache is updated synchronously by RetraPreferences.apply(),
    // so the portable settings snapshot can be queued immediately.
    syncCloudAsync(showResult = false)
    if (key == "automaticArtwork" || key == "artworkWifiOnly") {
        artworkRepository.resumeDeferred()
    }
    runOnUiThread {
        applyRuntimeSettingsToNative()
        if (key == "muteFastForward") audioController.refreshFastForwardMute()
        if (key == "enableSound") {
            audioController.configure(romLoaded)
            if (romLoaded && emulatorRunning) audioController.play()
        } else if (key == "volume") {
            val volume = prefs.getInt(VOLUME_PREF, 100).coerceIn(0, 100) / 100f
            audioController.setVolume(volume)
        }

        if (key == "enableCheats" && romLoaded && !localLinkActive) {
            val synchronized = applyStoredCheatsToCore()
            if (!synchronized) {
                RetraNotice.makeText(
                    this,
                    "Could not update cheats in the running game",
                    RetraNotice.LENGTH_SHORT
                ).show()
            }
        }
        if (key.startsWith("pad")) applyTouchPadConfig()
        if (key == "screenMode") scheduleNativeEmulatorLayout(0L)
        if (binding.emulatorOverlay.visibility == View.VISIBLE) enterEmulatorPresentation()
    }
    return true
}

/**
 * Fast path for settings changed continuously by range controls.
 *
 * The generic updateSetting() path intentionally reapplies the complete runtime
 * settings surface and refreshes portable metadata. That is correct for discrete
 * toggles, but wasteful for a slider that may emit dozens of events per second.
 * This path updates only the affected subsystem while a drag is active and does
 * one portable-metadata refresh when the UI reports the final value.
 */
internal fun MainActivity.updateRangeSetting(key: String, rawValue: Int, commit: Boolean): Boolean {
    val value = when (key) {
        "buttonsOpacity" -> rawValue.coerceIn(25, 100)
        "volume" -> rawValue.coerceIn(0, 100)
        "controllerHapticStrength" -> rawValue.coerceIn(
            ControllerFeedbackManager.HAPTIC_STRENGTH_MIN,
            ControllerFeedbackManager.HAPTIC_STRENGTH_MAX
        )
        else -> return false
    }

    // Preview events are intentionally transient. Persisting DataStore/portable
    // preference state for every pointer move creates avoidable allocations and
    // storage work while the user drags a slider. The native subsystem still
    // receives the preview immediately; only the final committed value is saved.
    if (commit) {
        when (key) {
            "buttonsOpacity" -> prefs.edit().putInt(BUTTON_OPACITY_PREF, value).apply()
            "volume" -> prefs.edit().putInt(VOLUME_PREF, value).apply()
            "controllerHapticStrength" -> prefs.edit().putInt(CONTROLLER_HAPTIC_STRENGTH_PREF, value).apply()
        }
    }

    runOnUiThread {
        when (key) {
            "buttonsOpacity" -> {
                preferredButtonsOpacity = value / 100f
                applyTouchPadConfig()
            }
            "volume" -> audioController.setVolume(value / 100f)
            // A sample tick at the slider's value, so the strength can be felt while dragging.
            "controllerHapticStrength" -> controllerFeedback.previewHaptic(binding.webView, value)
        }
    }

    // Keep the expensive portable settings.json rewrite/export off the hot drag
    // path. The final change/pointer release always commits the latest value.
    if (commit) syncAppFolderAsync(showResult = false)
    if (commit) cloudSync.requestAutoSync(urgent = false)
    return true
}

internal fun MainActivity.resetAdvancedSettingsInternal() {
    prefs.edit()
        .putString(CARTRIDGE_SAVE_TYPE_PREF, "Automatic")
        .putBoolean(USE_BIOS_PREF, false)
        .putBoolean(BOOT_BIOS_PREF, false)
        .apply()
    applyRuntimeSettingsToNative()
    notifyWebSettingsState()
    syncCloudAsync(showResult = false)
}

internal fun MainActivity.openImportPicker() {
    importPicker.launch(arrayOf("*/*"))
}

internal fun MainActivity.requestCloudSyncAccount() {
    pendingCloudEnable = true
    pendingCloudRestore = false
    pendingCloudAccount = null
    cloudSync.launchAccountChooser({ cloudAccountPicker.launch(it) }) {
        prefs.edit().putBoolean(CLOUD_SYNC_ENABLED_PREF, false).apply()
        pendingCloudEnable = false
        pendingCloudRestore = false
        notifyWebSettingsState()
        RetraNotice.makeText(this, "Google account picker is unavailable on this device", RetraNotice.LENGTH_LONG).show()
    }
}

internal fun MainActivity.requestCloudRecoveryAccount() {
    pendingCloudEnable = false
    pendingCloudRestore = true
    pendingCloudAccount = null
    RetraNotice.makeText(
        this,
        "Choose the Google account that contains your Retra backup",
        RetraNotice.LENGTH_LONG
    ).show()
    cloudSync.launchAccountChooser({ cloudAccountPicker.launch(it) }) {
        pendingCloudRestore = false
        notifyWebSettingsState()
        RetraNotice.makeText(this, "Google account picker is unavailable on this device", RetraNotice.LENGTH_LONG).show()
    }
}

internal fun MainActivity.openAppFolderInternal() {
    // Keep the provider-backed Retra root current before handing it to Android Files.
    syncAppFolderAsync(showResult = false)

    val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    // Do not preflight these intents with PackageManager.resolveActivity().
    // On some Android/OEM builds package visibility can hide the handler from
    // resolveActivity() even though startActivity() can route it correctly.
    // Try both standardized DocumentsProvider deep-link forms instead.
    val browseIntents = listOf(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(RetraDocumentsProvider.rootUri(), DocumentsContract.Root.MIME_TYPE_ITEM)
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(grantFlags)
        },
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                RetraDocumentsProvider.rootDocumentUri(),
                DocumentsContract.Document.MIME_TYPE_DIR
            )
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(grantFlags)
        }
    )

    val opened = browseIntents.any { intent ->
        runCatching {
            startActivity(intent)
            true
        }.getOrDefault(false)
    }

    if (!opened) {
        // The Retra provider is still available in Android's document navigator,
        // but this device's file manager does not support direct folder deep links.
        RetraNotice.makeText(
            this,
            "Open Android Files and choose Retra from the storage locations",
            RetraNotice.LENGTH_LONG
        ).show()
    }
}

internal fun MainActivity.deleteCloudPathsAsync(paths: List<String>) { cloudSync.deletePaths(paths) }

internal fun MainActivity.syncCloudAsync(showResult: Boolean) {
    // Keep Retra's provider-backed local metadata current independently of cloud backup.
    syncAppFolderAsync(showResult = false)
    if (showResult) cloudSync.backupNow(showResult = true)
    else cloudSync.requestAutoSync(urgent = false)
}

internal fun MainActivity.flushCloudBackupAsync() {
    // Lifecycle exit is the last reliable point before Android may kill the
    // process. Queue metadata first, then place an urgent Drive pass behind it
    // on the same serialized I/O executor.
    syncAppFolderAsync(showResult = false)
    cloudSync.requestAutoSync(urgent = true)
}

internal fun MainActivity.syncAppFolderAsync(showResult: Boolean) {
    // The DocumentsProvider exposes the exact persistent_data directory Retra
    // already writes to, so saves never need to be copied to a selected tree.
    // Keep only the coalesced metadata refresh so settings.json stays current
    // without making slider changes or rapid save-state writes expensive.
    appFolderSyncDirty.set(true)
    if (!appFolderSyncQueued.compareAndSet(false, true)) return

    runCatching {
        ioExecutor.execute {
            try {
                do {
                    appFolderSyncDirty.set(false)
                    runCatching { writePortableMetadataFiles() }
                    RetraDocumentsProvider.notifyDataChanged(this)
                } while (appFolderSyncDirty.get())
            } finally {
                appFolderSyncQueued.set(false)
                if (appFolderSyncDirty.get()) syncAppFolderAsync(showResult = false)
            }
            if (showResult) runOnUiThread {
                RetraNotice.makeText(
                    this,
                    "Retra app folder is always active • no folder permission needed",
                    RetraNotice.LENGTH_LONG
                ).show()
            }
        }
    }.onFailure {
        appFolderSyncQueued.set(false)
    }
}

internal fun MainActivity.exportSaveDataToTreeAsync(uri: Uri, showResult: Boolean) {
    // Kept for explicit one-off export callers; the built-in Retra app folder
    // itself no longer depends on a user-selected SAF tree.
    ioExecutor.execute {
        val exported = runCatching { saveTransfer.export(uri) }.getOrDefault(0)
        if (showResult) runOnUiThread {
            RetraNotice.makeText(this, "$exported Retra data file${if (exported == 1) "" else "s"} exported", RetraNotice.LENGTH_LONG).show()
        }
    }
}

/**
 * Options from the original My Boy-style settings that are no longer shown. Each is pinned to the value
 * modern devices should always use, so a value saved by an older Retra version (or restored from an old
 * backup) can no longer leave a game choppy, quiet or inaccurate.
 */
internal object RetiredSettings {
    /** Frameskip: every frame is rendered; current phones run GBA at full speed. */
    const val FRAME_SKIP = 0
    /** Sound frequency: 44.1 kHz; AudioController resamples to the device's output rate. */
    const val SAMPLE_RATE = 44100
    /** CPU profile: the automatic emulation-thread priority and frame pacing. */
    const val CPU_PROFILE = "Automatic"
    /** Speed optimization: mGBA idle-loop detection stays on (accurate and saves battery). */
    const val IDLE_OPTIMIZATION = "detect"
    /** Remote Link state-integrity check interval (the former "Link sync check" default). */
    const val SYNC_CHECK_LEVEL = 4
}
