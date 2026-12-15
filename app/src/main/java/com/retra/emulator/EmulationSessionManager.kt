package com.retra.emulator

import android.graphics.Color
import android.os.Process
import java.io.File
import java.util.Locale
import com.retra.emulator.MainActivity.Companion.AUTO_SAVE_LOAD_PREF
import com.retra.emulator.MainActivity.Companion.ENABLE_CHEATS_PREF
import com.retra.emulator.MainActivity.Companion.FRAME_TIME_NS
import com.retra.emulator.MainActivity.Companion.PLATFORM_GB
import com.retra.emulator.MainActivity.Companion.PLATFORM_GBA

/**
 * ROM-session lifecycle, auto-resume, frame loop and clean shutdown.
 * Working JNI calls remain on MainActivity; this module only orchestrates them.
 * Successful ROM-load banners are intentionally suppressed for an unobtrusive UI.
 */
internal fun MainActivity.normalizedSaveBase(value: String): String = value.substringBeforeLast('.', value)
    .lowercase(Locale.US)
    .replace(Regex("[^a-z0-9]+"), "")

internal fun MainActivity.saveAutoState(force: Boolean = false): Boolean {
    if (!romLoaded || (!force && !prefs.getBoolean(AUTO_SAVE_LOAD_PREF, true))) return false
    val file = saveStates.autoFile(currentRomId)
    file.parentFile?.mkdirs()
    val tempState = File(file.parentFile, ".${file.name}.${System.nanoTime()}.tmp")
    val nativeSaved = try { quickSaveState(tempState.absolutePath) } catch (_: Throwable) { false }
    val ok = nativeSaved && tempState.exists() && tempState.length() > 0L &&
        runCatching { fileOps.atomicCopyVerified(tempState, file); true }.getOrDefault(false)
    tempState.delete()
    if (ok && file.exists() && file.length() > 0L) {
        file.setLastModified(System.currentTimeMillis())
        saveStates.writeAutoMetadata(currentRomId)
        syncCloudAsync(showResult = false)
        return true
    }
    return false
}

internal fun MainActivity.saveAutoStateIfEnabled(): Boolean = saveAutoState(force = false)

internal fun MainActivity.loadAutoState(force: Boolean = false): Boolean {
    if (!romLoaded || (!force && !prefs.getBoolean(AUTO_SAVE_LOAD_PREF, true))) return false
    val file = saveStates.autoFile(currentRomId)
    if (!file.exists() || file.length() <= 0L || !saveStates.isAutoCompatible(currentRomId)) return false
    val ok = try { quickLoadState(file.absolutePath) } catch (_: Throwable) { false }
    requestDsResyncIfNeeded(ok)
    return ok
}

internal fun MainActivity.loadAutoStateIfEnabled(): Boolean = loadAutoState(force = false)

internal fun MainActivity.loadRomFile(file: File, requestedTitle: String, patchFile: File? = null, romId: String? = null) {
    val isDsRom = file.extension.lowercase(Locale.US) in DS_EXTENSIONS
    if (isDsRom && !runCatching { DsNative.isDsCoreAvailable() }.getOrDefault(false)) {
        RetraNotice.makeText(this, "Nintendo DS games need a 64-bit (arm64) device", RetraNotice.LENGTH_LONG).show()
        return
    }
    if (isDsRom && patchFile != null) {
        RetraNotice.makeText(this, "ROM patches are not supported for DS games yet", RetraNotice.LENGTH_LONG).show()
        return
    }
    stopEmulation()
    // Persist the previous session before mGBA replaces its native core.
    // This also makes switching directly from one ROM to another safe.
    if (romLoaded) commitActiveWorkingSaves()
    applyRuntimeSettingsToNative()

    val resolvedRomId = romId?.ifBlank { fileOps.sanitizeFileName(requestedTitle) }
        ?: fileOps.sanitizeFileName(requestedTitle.ifBlank { file.nameWithoutExtension })
    clearActiveLinkSaveTracking()
    val saveFile = try {
        saveData.prepareWorkingSave(resolvedRomId, 0, file)
    } catch (e: Exception) {
        RetraNotice.makeText(this, "Could not prepare save data: ${e.message ?: "storage error"}", RetraNotice.LENGTH_LONG).show()
        return
    }

    // A Reset that moves the game onto the chosen DS core starts it from the
    // battery save alone (restartDsOnChosenCore).
    val dsFreshStart = isDsRom && dsState.freshStartRomId == resolvedRomId
    dsState.freshStartRomId = null
    if (isDsRom) {
        prepareDsVideoForLaunch(resolvedRomId)
        // The state this launch loads decides the core: a state only loads on
        // the core that made it (prepareDsCoreForLaunch).
        val launchSlot = pendingStateLoadSlot
        val launchState = when {
            dsFreshStart -> null
            launchSlot != null && pendingStateLoadRomId == resolvedRomId -> saveStates.stateFile(launchSlot, resolvedRomId)
            pendingForceAutoResumeRomId == resolvedRomId || prefs.getBoolean(AUTO_SAVE_LOAD_PREF, true) ->
                saveStates.autoFile(resolvedRomId).takeIf { saveStates.isAutoCompatible(resolvedRomId) }
            else -> null
        }
        prepareDsCoreForLaunch(launchState)
    }
    val loaded = try {
        if (patchFile != null) {
            loadRomWithPatch(file.absolutePath, patchFile.absolutePath, saveFile.absolutePath)
        } else {
            loadRom(file.absolutePath, saveFile.absolutePath)
        }
    } catch (_: Throwable) {
        false
    }
    if (isDsRom) restoreDsCoreChoice()

    if (!loaded) {
        romLoaded = false
        pendingStateLoadRomId = null
        pendingStateLoadSlot = null
        RetraNotice.makeText(
            this,
            when {
                isDsRom -> "Could not load this DS ROM"
                patchFile != null -> "mGBA could not load this ROM + patch"
                else -> "mGBA could not load this ROM"
            },
            RetraNotice.LENGTH_LONG
        ).show()
        return
    }

    configureVideoSurfaceFromNative()
    applyGameplayVisualSettings()

    localLinkActive = false
    localLinkSinglePakActive = false
    localLinkPlayer = 0
    currentRomPath = file.absolutePath
    currentPatchPath = patchFile?.absolutePath
    currentRomExtension = file.extension.lowercase(Locale.US)
    currentRomId = resolvedRomId
    currentRomTitle = requestedTitle.ifBlank { file.nameWithoutExtension }
    romLoaded = true
    audioController.jitterTolerant = isDsRom
    audioController.configure(romLoaded)
    if (prefs.getBoolean(ENABLE_CHEATS_PREF, true)) {
        applyStoredCheatsToCore()
    } else {
        try { clearNativeCheats() } catch (_: Throwable) {}
    }

    val requestedStateSlot = pendingStateLoadSlot
    val shouldLoadPendingState =
        requestedStateSlot != null && pendingStateLoadRomId == currentRomId
    val shouldForceAutoResume = pendingForceAutoResumeRomId == currentRomId
    pendingStateLoadRomId = null
    pendingStateLoadSlot = null
    pendingForceAutoResumeRomId = null
    val stateLoaded = if (dsFreshStart) {
        false
    } else if (shouldLoadPendingState) {
        loadStateFromSlot(requestedStateSlot!!, switchDsCore = false)
    } else if (shouldForceAutoResume) {
        // Resume is an explicit user action, so restore the last close/back
        // state even when the general Auto save/load preference is off.
        loadAutoState(force = true)
    } else {
        loadAutoStateIfEnabled()
    }
    if (isDsRom) noticeDsCoreAfterLaunch(stateLoaded)

    activeEmulationSpeed = 1.0
    updateFastForwardUi()

    val platform = getPlatform()
    currentPlatform = platform
    dsState.lidClosed = false
    val system = when (platform) {
        PLATFORM_DS -> "Nintendo DS"
        PLATFORM_GBA -> "Game Boy Advance"
        PLATFORM_GB -> when (currentRomExtension) {
            "gbc" -> "Game Boy Color"
            "gb" -> "Game Boy"
            else -> "Game Boy / Color"
        }
        else -> "mGBA"
    }

    binding.gameTitle.text = currentRomTitle
    binding.systemLabel.text = if (patchFile != null) "$system • Patched" else system

    val gbaShoulders = platform == PLATFORM_GBA || platform == PLATFORM_DS
    applyTouchPadConfig()

    showEmulatorUiKeepingWebWarm()
    // Built-in shaders are selected in Settings but compiled only after the
    // native game overlay has a real Surface/EGL context. This avoids false
    // compile failures on OEMs that tear down hidden GLSurfaceViews.
    shaderController.applySelection(showToast = false)
    enterEmulatorPresentation()
    scheduleNativeEmulatorLayout(120L)

    binding.webView.evaluateJavascript(
        "window.retraNativeRomStarted && window.retraNativeRomStarted(${jsQuote(currentRomTitle)}, ${jsQuote(system)})",
        null
    )
    startEmulation()
}

internal fun MainActivity.startEmulation() {
    if (emulatorRunning || !romLoaded) return

    if (localLinkActive) {
        try { setLocalLinkPaused(false) } catch (_: Throwable) {}
    }
    statistics.begin(romLoaded)
    audioController.play()

    // Pick one cadence-compatible gameplay mode for the whole session. Speed-mode
    // changes never switch the physical panel mode; that avoids a compositor hitch
    // every time fast-forward is toggled.
    if (hasDisplayPerformanceManager()) {
        displayPerformanceManager.applyGameplayMode(extremeTurbo = false)
    }
    val gameplayPresentationHz = if (hasDisplayPerformanceManager()) {
        displayPerformanceManager.preferredGameplayRefreshRateHz(extremeTurbo = false)
            .coerceAtMost(120f)
    } else {
        60f
    }
    // Retra presents turbo at a stable 60 or 120 Hz cadence. 90 Hz is deliberately
    // treated as 60 here because ~59.73 FPS GBA timing does not map evenly to 90 Hz.
    val turboPresentationHz = if (gameplayPresentationHz >= 100f) 120.0 else 60.0
    binding.shaderGameScreen.setPresentationFrameRate(turboPresentationHz.toFloat())

    if (hasGameplayFramePresenter()) {
        gameplayFramePresenter.start()
        gameplayFramePresenter.setContinuousVsync(false)
    }
    val measureDs = currentPlatform == PLATFORM_DS && dsPerfOverlayEnabled()
    startDsPerfOverlay()
    emulatorRunning = true
    emulatorThread = Thread {
        // CPU profile and frameskip are no longer user settings (see RetiredSettings).
        val cpuProfile = RetiredSettings.CPU_PROFILE
        val userFrameSkip = RetiredSettings.FRAME_SKIP
        val framePacer = EmulationFramePacer()
        // DS frames vary a lot in cost; catch up on late frames instead of
        // dropping that time, so the game keeps pace with the audio clock.
        if (currentPlatform == PLATFORM_DS) framePacer.catchUpFrames = DS_CATCH_UP_FRAMES
        var behindSchedule = false
        var hiddenInARow = 0
        // DS runs at 59.83 Hz, GB/GBA at 59.73 Hz.
        val frameTimeNs = if (currentPlatform == PLATFORM_DS) DS_FRAME_TIME_NS else FRAME_TIME_NS
        val turboGovernor = TurboThroughputGovernor(frameTimeNs)
        val turboSlicePlanner = TurboSlicePlanner()
        // DS Speed Mode runs at the speed this phone can hold (see DsSpeedController);
        // GB/GBA always run at the selected multiplier.
        val dsSpeed = if (currentPlatform == PLATFORM_DS) DsSpeedController(frameTimeNs) else null
        // Real speed, frame cost, catch-up and lost time for the DS overlay.
        val dsPerf = if (measureDs) {
            DsNative.dsStartFrameTiming()
            DsPerfMonitor(frameTimeNs, dsState.perf, LongArray(6)).also { it.reset() }
        } else null
        // DS at 1x starts each frame on a display VSync (60/120 Hz panels), so
        // no frame is ever shown twice; other panels keep the game's own clock.
        val vsyncClock = if (currentPlatform == PLATFORM_DS) VsyncClock().also { it.start() } else null
        val vsyncPacer = vsyncClock?.let { VsyncFramePacer(frameTimeNs, it) }
        var vsyncLocked = false
        // DS: frames per display slot at every speed (see DsFrameSchedule), and
        // the speed the game really runs at, shown instead of the chosen one.
        val dsSchedule = if (currentPlatform == PLATFORM_DS) DsFrameSchedule() else null
        val dsSpeedMeter = if (currentPlatform == PLATFORM_DS) EmulationSpeedMeter(frameTimeNs) else null
        val dsSlotFit = DsSlotFit()
        var frameNotBeforeNs = 0L
        // DS overlay: the oldest input read by frames not shown yet (see DsInputProbe).
        var frameInputNs = 0L
        dsState.resyncRequested = false
        var pacedSpeed = 1.0
        // How many slices (drawn frames) a second Speed Mode aims for. Only a
        // slice's last frame is drawn, and on the DS drawing (HD 3D, compose)
        // is most of a frame's cost: slicing at the panel's 120 Hz drew about
        // three frames in four at 2-3x, which left the phone far short of the
        // selected speed. DS slices at 60 Hz, and at 30 Hz once the phone,
        // running flat out, is the limit, so nearly all its time goes to the game.
        fun turboSliceHz(selected: Double): Double = when {
            currentPlatform != PLATFORM_DS -> turboPresentationHz
            dsSpeed?.phoneLimited == true && pacedSpeed < selected - 0.001 -> DS_TURBO_LIMITED_SLICE_HZ
            else -> minOf(turboPresentationHz, DS_TURBO_SLICE_HZ)
        }
        val performanceHints = EmulationPerformanceHints(this)
        val framePublishResult = GameplayFrameMailbox.PublishResult()
        val normalPrecisionWindow = EmulationFramePacer.precisionWindowForProfile(cpuProfile)
        framePacer.reset()
        turboGovernor.reset()
        performanceHints.start(
            frameTimeNs,
            if (currentPlatform == PLATFORM_DS) runCatching { DsNative.dsWorkerThreadIds() }.getOrDefault(IntArray(0)) else IntArray(0)
        )

        // Automatic turbo renderer frameskip made the core advance correctly while
        // leaving an old framebuffer visible. That looked like dragging/low FPS.
        // Keep the user's configured value authoritative for the whole session.
        var activeCoreFrameSkip = -1
        var lastSpeed = -1.0

        while (emulatorRunning) {
            val speed = EmulationSpeedPolicy.sanitize(activeEmulationSpeed)
            val turbo = speed > 1.0

            if (dsState.resyncRequested) {
                // A DS state load or rewind replaced the machine while the loop
                // ran: start the frame clock from now (no catch-up burst for the
                // time the load took) and drop audio from before the jump.
                dsState.resyncRequested = false
                framePacer.reset()
                vsyncPacer?.reset()
                frameNotBeforeNs = 0L
                turboGovernor.reset()
                behindSchedule = false
                hiddenInARow = 0
                audioController.resync()
                dsPerf?.reset()
            }

            if (kotlin.math.abs(speed - lastSpeed) > 0.0001) {
                pacedSpeed = if (turbo && dsSpeed != null) dsSpeed.begin(speed) else speed
                dsState.reachedSpeed = 0.0
                dsSpeedMeter?.reset()
                dsSchedule?.reset(pacedSpeed)
                dsSlotFit.reset()
                framePacer.reset()
                vsyncPacer?.reset()
                // Resynchronize the display pacing at once: the first slot at the
                // new speed runs now, unlocked and never hidden, and the next one
                // starts on a VSync with the new schedule.
                vsyncLocked = false
                behindSchedule = false
                hiddenInARow = 0
                dsState.perf.lockedHz = 0.0
                frameNotBeforeNs = 0L
                turboGovernor.reset()
                turboSlicePlanner.reset(pacedSpeed, frameTimeNs, turboSliceHz(speed))
                audioController.onSpeedChanged(speed)
                if (hasGameplayFramePresenter()) {
                    // During Speed Mode, keep one Choreographer callback armed per
                    // display VSync. The callback samples the mailbox generation and
                    // draws only when a newer frame exists, decoupling presentation
                    // cadence from producer-thread wake-up jitter.
                    gameplayFramePresenter.setContinuousVsync(turbo)
                }

                if (activeCoreFrameSkip != userFrameSkip) {
                    runCatching { setCoreConfigOption("frameskip", userFrameSkip.toString()) }
                    activeCoreFrameSkip = userFrameSkip
                }

                // Leave Android's RenderThread above fast-forward work. The emulator
                // still runs flat-out when needed, but it no longer starves the GL
                // consumer that makes the game screen look smooth.
                val priority = when {
                    turbo -> Process.THREAD_PRIORITY_MORE_FAVORABLE
                    // A DS frame costs several ms of CPU, so a late wake-up
                    // costs a dropped frame and an audio gap. The thread sleeps
                    // between frames at 1x, so this never starves rendering.
                    currentPlatform == PLATFORM_DS -> Process.THREAD_PRIORITY_DISPLAY
                    cpuProfile.equals("Performance", ignoreCase = true) -> Process.THREAD_PRIORITY_DISPLAY
                    cpuProfile.equals("Compatibility", ignoreCase = true) -> Process.THREAD_PRIORITY_DEFAULT
                    else -> Process.THREAD_PRIORITY_MORE_FAVORABLE
                }
                runCatching { Process.setThreadPriority(priority) }
                lastSpeed = speed
            }

            val framesThisSlice = when {
                // DS on a display-locked slot: the integer schedule, at any speed
                // (1x is always 1; slow motion has slots that run nothing).
                dsSchedule != null && vsyncLocked -> dsSchedule.nextFrames()
                // Fractional batching removes the slow cadence beat caused by
                // rounding every 60/120 Hz slice to one fixed integer size. The
                // cumulative governor still owns the exact 2x/4x/8x/16x speed.
                turbo -> turboSlicePlanner.nextFrames()
                else -> 1
            }
            // A slow-motion slot that only waits: nothing runs, nothing is drawn.
            val idleSlot = framesThisSlice == 0
            val sliceCadenceNs = TurboFramePolicy.sliceCadenceNs(
                speed = pacedSpeed,
                frameTimeNs = frameTimeNs,
                framesPerSlice = framesThisSlice
            )

            // A DS frame that is behind schedule runs without being drawn (no HD
            // compose/readback, no copy to the screen), at most two in a row so
            // the picture keeps moving while the game catches up.
            val hiddenCatchUpFrame = !turbo && !idleSlot && behindSchedule && hiddenInARow < DS_MAX_HIDDEN_IN_A_ROW
            hiddenInARow = if (hiddenCatchUpFrame) hiddenInARow + 1 else 0
            behindSchedule = false

            if (measureDs) DsInputProbe.takeSampled().let { if (frameInputNs == 0L) frameInputNs = it }
            val workStartedNs = System.nanoTime()
            val successful = if (idleSlot) {
                true
            } else if (turbo) {
                // Hidden frames stay entirely native. Only the final state of this
                // display-sized slice crosses JNI, matching mature emulator designs.
                runTurboSlice(
                    framePixels,
                    framesThisSlice,
                    captureVideo = true,
                    discardAudio = false
                )
            } else if (hiddenCatchUpFrame) {
                runFrameNoVideo()
            } else {
                runFrame(framePixels)
            }
            val coreWorkNs = (System.nanoTime() - workStartedNs).coerceAtLeast(1L)
            var presentWaitNs = 0L

            if (successful) {
                // Producer -> latest-frame mailbox. Stale pending video is recycled;
                // the renderer never receives a queue of old fast-forward frames.
                // DS: where the frame went. HD frames on the GPU are already in the
                // game view's SurfaceTexture; a frame the core skipped is not shown.
                val dsFrame = if (currentPlatform == PLATFORM_DS) DsNative.dsLastFrame() else DsNative.FRAME_PIXELS
                if (!hiddenCatchUpFrame && !idleSlot && dsFrame != DsNative.FRAME_NONE) {
                    framePublishResult.external = dsFrame == DsNative.FRAME_SURFACE
                    gameplayFrameMailbox.publishLatest(framePixels, framePublishResult)
                    framePixels = framePublishResult.producerBuffer
                    if (frameInputNs != 0L) {
                        DsInputProbe.onPublished(framePublishResult.generation, frameInputNs)
                        frameInputNs = 0L
                    }
                    // Display-locked DS frames go straight to the GL thread once their
                    // VSync slot is reached (at once at 60 Hz), not via the UI thread's
                    // next VSync: about one refresh sooner on screen, same even rhythm.
                    val presentedDirect = if (frameNotBeforeNs != 0L && vsyncPacer != null) {
                        val waitStartedNs = System.nanoTime()
                        val ready = vsyncPacer.awaitPresentSlot()
                        presentWaitNs = System.nanoTime() - waitStartedNs
                        ready && shaderController.requestPresentLatest()
                    } else false
                    if (!presentedDirect && hasGameplayFramePresenter()) {
                        // Display-locked frames wait for their own VSync (0 = at once).
                        gameplayFramePresenter.requestPresent(framePublishResult.generation, frameNotBeforeNs)
                    }
                }

                // Audio is independent from presentation. Turbo time-compression is
                // performed natively so only playable wall-clock PCM crosses JNI;
                // AudioTrack writes remain isolated on the dedicated audio thread,
                // so audio cannot hold a completed video frame on the UI thread.
                // DS: compress the audio by the speed the game really ran at.
                audioController.pump(
                    speed = speed,
                    flushOutput = true,
                    turboAudioSpeed = if (turbo) dsSpeed?.audioSpeed else null,
                    // Display-locked DS runs a little fast (0.29% at 60 Hz); read its audio as fast.
                    clockRatio = if (vsyncLocked) vsyncPacer?.clockRatio ?: 1.0 else 1.0
                )
            } else {
                audioController.flushPendingOutput()
            }

            val totalWorkNs = (System.nanoTime() - workStartedNs - presentWaitNs).coerceAtLeast(coreWorkNs)
            // A display-locked DS slot must finish within one frame time at every
            // speed (slow motion too), so ask Android for that, not the cadence.
            if (!idleSlot) performanceHints.report(
                actualWorkNs = totalWorkNs,
                desiredTargetNs = if (vsyncLocked && dsSchedule != null) frameTimeNs else sliceCadenceNs
            )

            var nextVsyncWaitNs = 0L
            if (successful && !turbo && !hiddenCatchUpFrame && !idleSlot) dsSpeed?.onNormalFrame(totalWorkNs)
            if (successful) dsSpeedMeter?.let {
                it.onFrames(framesThisSlice)
                dsState.reachedSpeed = it.speed
            }
            if (turbo && successful && vsyncLocked) dsSlotFit.onSlot(totalWorkNs, 1e9 / vsyncPacer!!.lockedHz)
            // DS follows the display at every speed (DsFrameSchedule), so no
            // frame is ever shown twice by two clocks drifting apart. Speed Mode
            // leaves the display clock once the phone cannot hold the chosen
            // speed, or its slots no longer fit (DsSlotFit): then it runs on
            // the wall-clock governor.
            val lockNow = vsyncPacer != null && !(turbo && (dsSpeed?.phoneLimited == true || !dsSlotFit.fits)) && vsyncPacer.refreshLock()
            val vsyncResult = if (lockNow) {
                val waitStartedNs = if (measureDs) System.nanoTime() else 0L
                val result = vsyncPacer!!.waitForNext(DS_CATCH_UP_FRAMES)
                if (measureDs) nextVsyncWaitNs = System.nanoTime() - waitStartedNs
                result
            } else {
                VsyncFramePacer.STALLED
            }
            vsyncLocked = lockNow && vsyncResult != VsyncFramePacer.STALLED
            dsState.perf.lockedHz = if (vsyncLocked) vsyncPacer!!.lockedHz else 0.0
            if (vsyncLocked) {
                behindSchedule = vsyncResult == VsyncFramePacer.BEHIND
                frameNotBeforeNs = vsyncPacer!!.presentNotBeforeNs()
                // Keep the fallback clocks current so a switch back is seamless.
                framePacer.reset()
                turboGovernor.reset()
            } else if (turbo && successful) {
                frameNotBeforeNs = 0L
                // Exact cumulative wall-clock timing remains separate from rendering.
                // If a device cannot sustain the selected multiplier, waiting reaches
                // zero and the core runs flat-out; presentation still stays ordered.
                turboGovernor.onBatchComplete(pacedSpeed, framesThisSlice)
            } else {
                frameNotBeforeNs = 0L
                behindSchedule = framePacer.waitForNext(
                    sliceCadenceNs,
                    TurboFramePolicy.precisionWindowNs(speed, normalPrecisionWindow)
                )
            }
            if (turbo && successful && dsSpeed != null && dsSpeed.onSlice(speed, framesThisSlice, totalWorkNs)) {
                // Replan for the new DS speed so each slot (or slice) still fits
                // a display refresh and input stays responsive.
                pacedSpeed = dsSpeed.effectiveSpeed
                turboSlicePlanner.reset(pacedSpeed, frameTimeNs, turboSliceHz(speed))
                dsSchedule?.reset(pacedSpeed)
                turboGovernor.reset()
            }
            if (successful && !idleSlot) {
                dsPerf?.onSlice(
                    framesThisSlice, totalWorkNs, hiddenCatchUpFrame,
                    framePacer.reanchorCount + (vsyncPacer?.reanchorCount ?: 0L),
                    waitNs = presentWaitNs + nextVsyncWaitNs
                )
            }
        }

        performanceHints.close()
        vsyncClock?.stop()
        dsState.perf.lockedHz = 0.0
        if (hasGameplayFramePresenter()) gameplayFramePresenter.setContinuousVsync(false)
        if (hasDisplayPerformanceManager()) displayPerformanceManager.applyGameplayMode(extremeTurbo = false)
        if (activeCoreFrameSkip != userFrameSkip) {
            runCatching { setCoreConfigOption("frameskip", userFrameSkip.toString()) }
        }
    }.apply {
        name = "Retra-mGBA"
        priority = Thread.MAX_PRIORITY - 1
        start()
    }

}

internal fun MainActivity.stopEmulation() {
    if (hasGameplayFramePresenter()) gameplayFramePresenter.stop()
    stopDsPerfOverlay()
    statistics.commit(romLoaded, currentRomId)
    if (localLinkActive) {
        try { setLocalLinkPaused(true) } catch (_: Throwable) {}
    }
    emulatorRunning = false
    emulatorThread?.let {
        try {
            it.join(700)
        } catch (_: InterruptedException) {
        }
    }
    emulatorThread = null
    audioController.pauseAndFlush()
}

internal fun MainActivity.closeEmulator() {
    val closingRomId = currentRomId
    gameplayMenuDialog?.setOnDismissListener(null)
    gameplayMenuDialog?.dismiss()
    gameplayMenuDialog = null
    gameplayMenuBackHandler = null
    gameplayMenuSubscreen = false
    gameplayModalPauseActive = false
    inGameSettingsActive = false
    // Explicitly backing out of a game always creates a dedicated resume
    // state. Manual Quick Save (slot 0) stays untouched.
    if (romLoaded) saveAutoState(force = true)
    stopEmulation()

    releaseAllKeys()

    val closingRemote = remoteTransport.isActive
    val closingRemoteRole = remoteTransport.role
    val closingRemotePath = currentRomPath
    if (closingRemote) {
        remoteTransport.close(sendDisconnect = true)
    }

    if (romLoaded) {
        shutdownCore()
        commitActiveWorkingSaves()
        clearActiveLinkSaveTracking()
        if (closingRemote && !closingRemotePath.isNullOrBlank()) {
            finalizeRemoteRoleSave(closingRemotePath, closingRemoteRole)
        }
        // Battery-backed working saves are committed atomically after mGBA
        // closes, then synchronized to the user-selected Retra folder/cloud.
        syncCloudAsync(showResult = false)
    }

    audioController.release()
    localLinkActive = false
    localLinkSinglePakActive = false
    localLinkPlayer = 0
    currentRomPath = null
    currentPatchPath = null
    romLoaded = false
    leaveEmulatorPresentation()
    showWebUiWithoutBlankFrame()

    if (closingRomId.isNotBlank()) {
        binding.webView.evaluateJavascript(
            "window.retraNativeGameClosed && window.retraNativeGameClosed(${jsQuote(closingRomId)})",
            null
        )
    }
    artworkRepository.resumeDeferred()
}
