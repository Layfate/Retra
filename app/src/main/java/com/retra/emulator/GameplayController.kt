package com.retra.emulator

import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import com.retra.emulator.MainActivity.Companion.CONFIRM_CLOSE_RESET_PREF
import com.retra.emulator.MainActivity.Companion.ENABLE_CHEATS_PREF

/** Gameplay menu and in-game settings orchestration. */
internal fun MainActivity.showGameplayMenu() {
    if (!romLoaded || gameplayMenuDialog?.isShowing == true) return

    stopEmulation()
    releaseAllKeys()

    val dialog = Dialog(this)
    gameplayMenuDialog = dialog
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    dialog.window?.let { dialogWindow ->
        val attrs = dialogWindow.attributes
        attrs.dimAmount = 0.48f
        dialogWindow.attributes = attrs
    }
    // Outside taps close the menu and resume gameplay.
    dialog.setCancelable(true)
    dialog.setCanceledOnTouchOutside(true)
    dialog.setOnDismissListener {
        gameplayMenuDialog = null
        gameplayMenuSubscreen = false
        gameplayMenuBackHandler = null
        if (!inGameSettingsActive && !gameplayModalPauseActive && romLoaded && binding.emulatorOverlay.visibility == View.VISIBLE) {
            startEmulation()
        }
    }
    dialog.setOnKeyListener { _, keyCode, event ->
        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (gameplayMenuSubscreen) {
                gameplayMenuBackHandler?.invoke() ?: renderGameplayMainMenu(dialog)
            } else {
                dialog.dismiss()
            }
            true
        } else {
            false
        }
    }

    renderGameplayMainMenu(dialog)
    showDialogKeepingGameplayFullscreen(dialog)
    sizeGameplayDialog(dialog)
}

internal fun MainActivity.sizeGameplayDialog(dialog: Dialog) {
    val portrait = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    val metrics = resources.displayMetrics
    val width = if (portrait) (metrics.widthPixels * 0.92f).roundToInt()
    else (metrics.widthPixels * 0.64f).roundToInt()
    val maxHeight = (metrics.heightPixels * 0.90f).roundToInt()
    dialog.window?.setLayout(width, maxHeight)
    dialog.window?.setGravity(Gravity.CENTER)
}

internal const val MENU_ACCENT = 0xFFD97757.toInt()
private val MENU_SURFACE = Color.rgb(42, 41, 38)
private val MENU_INK = Color.rgb(243, 241, 236)
private val MENU_INK_2 = Color.argb(166, 243, 241, 236)

internal fun MainActivity.menuPanelBackground(radiusDp: Float = 28f): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp)
        setColor(Color.argb(250, 29, 28, 26))
        setStroke(dp(1f).roundToInt().coerceAtLeast(1), Color.argb(30, 255, 255, 255))
    }
}

internal fun MainActivity.menuRowBackground(radiusDp: Float = 18f, color: Int = MENU_SURFACE): android.graphics.drawable.Drawable {
    val shape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp)
        setColor(color)
    }
    val mask = GradientDrawable().apply { cornerRadius = dp(radiusDp); setColor(Color.WHITE) }
    return android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(Color.argb(36, 255, 255, 255)), shape, mask
    )
}

private fun MainActivity.menuIcon(resId: Int, sizeDp: Int, tint: Int): ImageView = ImageView(this).apply {
    setImageResource(resId)
    imageTintList = android.content.res.ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.FIT_CENTER
    layoutParams = LinearLayout.LayoutParams(dpInt(sizeDp), dpInt(sizeDp))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** A round icon button for menu headers (Back, Resume). */
private fun MainActivity.menuHeaderButton(resId: Int, description: String, mirrored: Boolean = false, onClick: () -> Unit): View {
    return LinearLayout(this).apply {
        gravity = Gravity.CENTER
        background = menuRowBackground(22f)
        contentDescription = uiText(description)
        isClickable = true
        isFocusable = true
        addView(menuIcon(resId, 22, MENU_INK).apply { if (mirrored) scaleX = -1f })
        setOnClickListener { onClick() }
    }
}

internal fun MainActivity.buildMenuShell(
    title: String,
    showBack: Boolean,
    trailingText: String? = null,
    eyebrow: String? = null,
    onResume: (() -> Unit)? = null
): Pair<LinearLayout, LinearLayout> {
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = menuPanelBackground()
        setPadding(dpInt(18), dpInt(16), dpInt(18), dpInt(18))
    }

    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dpInt(4), 0, 0, dpInt(14))
    }

    if (showBack) {
        val back = menuHeaderButton(R.drawable.ic_menu_chevron_right, "Back", mirrored = true) {
            gameplayMenuBackHandler?.invoke() ?: gameplayMenuDialog?.let(::renderGameplayMainMenu)
        }
        header.addView(back, LinearLayout.LayoutParams(dpInt(44), dpInt(44)).apply { rightMargin = dpInt(12) })
    }

    val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    if (!eyebrow.isNullOrBlank()) {
        titles.addView(TextView(this).apply {
            text = uiText(eyebrow).uppercase(Locale.getDefault())
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(MENU_INK_2)
        })
    }
    titles.addView(TextView(this).apply {
        text = uiText(title)
        textSize = if (eyebrow.isNullOrBlank()) 21f else 19f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(MENU_INK)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    })
    header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    if (!trailingText.isNullOrBlank()) {
        val trailing = TextView(this).apply {
            text = trailingText
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(MENU_ACCENT)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dpInt(12), dpInt(6), dpInt(12), dpInt(6))
            background = GradientDrawable().apply { cornerRadius = dp(16f); setColor(Color.argb(46, 217, 119, 87)) }
        }
        header.addView(trailing, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    if (onResume != null) {
        val resume = menuHeaderButton(R.drawable.ic_menu_x, "Resume", onClick = onResume)
        header.addView(resume, LinearLayout.LayoutParams(dpInt(44), dpInt(44)).apply { leftMargin = dpInt(12) })
    }

    panel.addView(header)

    val scroll = ScrollView(this).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
    }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    return panel to content
}

/** One row of the in-game menu: an icon, a title, an optional subtitle and a chevron. */
internal fun MainActivity.addMenuAction(
    parent: LinearLayout,
    title: String,
    subtitle: String? = null,
    icon: Int = 0,
    onClick: () -> Unit
) {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        background = menuRowBackground()
        minimumHeight = dpInt(56)
        setPadding(dpInt(16), dpInt(10), dpInt(12), dpInt(10))
        setOnClickListener { onClick() }
    }

    if (icon != 0) {
        row.addView(menuIcon(icon, 20, MENU_INK_2).apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = dpInt(14)
        })
    }

    val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    copy.addView(TextView(this).apply {
        text = uiText(title)
        textSize = 16f
        setTextColor(MENU_INK)
    })
    if (!subtitle.isNullOrBlank()) {
        copy.addView(TextView(this).apply {
            text = uiText(subtitle)
            textSize = 12.5f
            setTextColor(MENU_INK_2)
            setPadding(0, dpInt(2), 0, 0)
        })
    }
    row.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(menuIcon(R.drawable.ic_menu_chevron_right, 18, Color.argb(90, 243, 241, 236)).apply {
        (layoutParams as LinearLayout.LayoutParams).leftMargin = dpInt(8)
    })

    parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dpInt(6)
    })
}

/** A square quick action for the top of the in-game menu. */
internal class MenuTile(
    val title: String,
    val icon: Int,
    val enabled: Boolean = true,
    val active: Boolean = false,
    val onClick: () -> Unit
)

/** Tiles three to a row, all the same size. */
internal fun MainActivity.addMenuTiles(parent: LinearLayout, tiles: List<MenuTile>) {
    val columns = 3
    tiles.chunked(columns).forEach { chunk ->
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0 until columns) {
            val tile = chunk.getOrNull(i)
            val view: View = if (tile == null) View(this) else LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = uiText(tile.title)
                background = menuRowBackground(
                    20f,
                    if (tile.active) Color.argb(56, 217, 119, 87) else MENU_SURFACE
                )
                alpha = if (tile.enabled) 1f else 0.45f
                setPadding(dpInt(6), dpInt(12), dpInt(6), dpInt(10))
                addView(menuIcon(tile.icon, 24, if (tile.active) MENU_ACCENT else MENU_INK))
                addView(TextView(this@addMenuTiles).apply {
                    text = uiText(tile.title)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(if (tile.active) MENU_ACCENT else MENU_INK)
                    setPadding(0, dpInt(8), 0, 0)
                })
                setOnClickListener { tile.onClick() }
            }
            line.addView(view, LinearLayout.LayoutParams(0, dpInt(84), 1f).apply {
                if (i > 0) leftMargin = dpInt(6)
            })
        }
        parent.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dpInt(6)
        })
    }
}

/** A small caption above a group of rows. */
internal fun MainActivity.addMenuSection(parent: LinearLayout, title: String) {
    parent.addView(TextView(this).apply {
        text = uiText(title)
        textSize = 12.5f
        letterSpacing = 0.04f
        setTextColor(MENU_INK_2)
        setPadding(dpInt(6), dpInt(14), 0, dpInt(8))
    })
}

/** A wide pill button for the bottom of the in-game menu. */
private fun MainActivity.menuFooterButton(title: String, icon: Int, primary: Boolean, onClick: () -> Unit): View {
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        background = menuRowBackground(26f, if (primary) Color.rgb(201, 100, 66) else MENU_SURFACE)
        addView(menuIcon(icon, 20, MENU_INK))
        addView(TextView(this@menuFooterButton).apply {
            text = uiText(title)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(MENU_INK)
            setPadding(dpInt(10), 0, 0, 0)
        })
        setOnClickListener { onClick() }
    }
}

internal fun MainActivity.renderGameplayMainMenu(dialog: Dialog) {
    gameplayMenuSubscreen = false
    gameplayMenuBackHandler = null
    val (panel, content) = buildMenuShell(
        currentRomTitle.ifBlank { "Menu" },
        showBack = false,
        eyebrow = "Paused",
        onResume = { dialog.dismiss() }
    )
    // Reconcile the Activity mirror with native link state before rendering.
    val speedRestrictedByLink = isLocalLinkSpeedRestricted()
    val normalSpeed = EmulationSpeedPolicy.isNormal(activeEmulationSpeed)

    addMenuTiles(content, listOf(
        MenuTile("Save", R.drawable.ic_menu_save, enabled = !localLinkActive) {
            if (localLinkActive) showLocalLinkStateRestriction()
            else renderStateScreen(dialog, saveMode = true)
        },
        MenuTile("Load", R.drawable.ic_menu_folder_open, enabled = !localLinkActive) {
            if (localLinkActive) showLocalLinkStateRestriction()
            else renderStateScreen(dialog, saveMode = false)
        },
        rewindMenuTile(dialog),
        MenuTile(
            if (normalSpeed) "Speed" else EmulationSpeedPolicy.format(activeEmulationSpeed),
            R.drawable.ic_menu_fast_forward,
            enabled = !speedRestrictedByLink,
            active = !normalSpeed
        ) {
            if (speedRestrictedByLink) {
                RetraNotice.makeText(this, "Disabled while linked", RetraNotice.LENGTH_SHORT).show()
            } else {
                toggleFastForward()
                if (!isLocalLinkSpeedRestricted()) dialog.dismiss()
            }
        },
        MenuTile("Screenshot", R.drawable.ic_menu_camera) {
            val saved = saveGameplayScreenshot()
            RetraNotice.makeText(this, if (saved) "Screenshot saved" else "Could not save screenshot", RetraNotice.LENGTH_SHORT).show()
            if (saved) dialog.dismiss()
        },
        MenuTile("Cheats", R.drawable.ic_menu_wand_sparkles, enabled = !localLinkActive) {
            if (localLinkActive) {
                RetraNotice.makeText(this, "Cheats are disabled during Local Link", RetraNotice.LENGTH_SHORT).show()
            } else {
                renderCheatsScreen(dialog)
            }
        },
    ))
    if (!normalSpeed || speedRestrictedByLink) {
        val speedNote = if (speedRestrictedByLink) "Disabled while linked" else speedModeSummary()
        content.addView(TextView(this).apply {
            text = uiText(speedNote)
            textSize = 12.5f
            setTextColor(MENU_INK_2)
            setPadding(dpInt(6), dpInt(2), dpInt(6), dpInt(2))
        })
    }

    if (isDsSession()) {
        addMenuSection(content, "Nintendo DS")
        addDsGameplayActions(content, dialog)
    }

    addMenuSection(content, "Game")
    addLayoutAndImportGameplayActions(content, dialog)
    addMenuAction(content, "Settings", "Controls, display and sound for this game", R.drawable.ic_menu_settings) {
        openInGameSettings(dialog)
    }

    if (remoteTransport.isActive) {
        addMenuSection(content, "Link")
        val roleName = if (remoteTransport.role == 0) "Host" else "Client"
        val health = remoteTransport.healthSnapshot()
        addMenuAction(
            content,
            "Remote link connected",
            "${health.transport} • $roleName • P${remoteTransport.role + 1} • ${health.quality} • ${health.rttMs}ms RTT • ${health.jitterMs}ms jitter • ${health.inputDelayFrames}f delay",
            R.drawable.ic_menu_wifi
        ) {
            RetraNotice.makeText(
                this,
                "Remote Link ${health.quality.lowercase()} • ${health.successfulResyncs} recovered desync${if (health.successfulResyncs == 1) "" else "s"}",
                RetraNotice.LENGTH_SHORT
            ).show()
        }
        addMenuAction(content, "Disconnect remote link", "End the phone-to-phone session", R.drawable.ic_menu_unlink) {
            dialog.dismiss()
            disconnectRemoteLinkAndRestore()
        }
    } else if (localLinkActive) {
        addMenuSection(content, "Link")
        val activeTitle = if (localLinkPlayer == 0) localLinkPlayer1Title else localLinkPlayer2Title
        addMenuAction(
            content,
            "Switch player",
            "Player ${localLinkPlayer + 1} • $activeTitle",
            R.drawable.ic_menu_users
        ) {
            switchLocalLinkPlayer()
            dialog.dismiss()
        }
        addMenuAction(content, if (localLinkSinglePakActive) "Disconnect Single-Pak" else "Disconnect local link", "Return to Player 1", R.drawable.ic_menu_unlink) {
            disconnectLocalLinkAndRestore(dialog)
        }
    } else if (!isDsSession()) {
        // Link cable emulation (remote and local) is GB/GBC/GBA only; a DS
        // game never shows the Link rows.
        addMenuSection(content, "Link")
        addMenuAction(content, "Link remote", "Play with a friend over the internet", R.drawable.ic_menu_wifi) { renderLinkRemoteScreen(dialog) }
        addMenuAction(content, "Link local", "Two games on this phone", R.drawable.ic_menu_link) { renderLinkLocalScreen(dialog) }
    }

    // Reset lives in the scrolling list, away from the footer, so it is not
    // tapped by accident next to Save game / Close game.
    addMenuSection(content, "System")
    addMenuAction(content, "Reset game", "Restart the game from the beginning", R.drawable.ic_menu_rotate_ccw) {
        showResetConfirmation(dialog)
    }

    // Save and Close stay at the bottom, outside the scrolling list.
    val footer = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dpInt(12), 0, 0)
    }
    // Save game writes the Quick slot right away; the menu stays open so the
    // player can close the game next.
    footer.addView(menuFooterButton("Save game", R.drawable.ic_menu_save, primary = false) {
        if (localLinkActive || remoteTransport.isActive) showLocalLinkStateRestriction()
        else saveStateToSlot(0, successMessage = "Game saved to Quick slot", failureMessage = "Could not save game")
    }, LinearLayout.LayoutParams(0, dpInt(52), 1f))
    // Closing from the gameplay menu must use the same durable exit path as
    // Android Back: write the dedicated auto-resume state, stop mGBA, commit
    // battery/RTC working saves atomically, then return to the warm WebView.
    footer.addView(menuFooterButton("Close game", R.drawable.ic_menu_power, primary = true) { closeEmulator() },
        LinearLayout.LayoutParams(0, dpInt(52), 1f).apply { leftMargin = dpInt(8) })
    panel.addView(footer)

    dialog.setContentView(panel)
    if (dialog.isShowing) sizeGameplayDialog(dialog)
}

internal fun MainActivity.renderStateScreen(dialog: Dialog, saveMode: Boolean) {
    gameplayMenuSubscreen = true
    gameplayMenuBackHandler = { renderGameplayMainMenu(dialog) }
    val (panel, content) = buildMenuShell(if (saveMode) "Save state" else "Load state", showBack = true)

    for (slot in 0..10) {
        val state = saveStates.stateFile(slot, currentRomId)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(10), dpInt(10), dpInt(14), dpInt(10))
            isClickable = true
            isFocusable = true
            background = menuRowBackground()
        }

        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = dp(12f); setColor(Color.rgb(18, 18, 17)) }
            clipToOutline = true
            val imageFile = saveStates.thumbnailFile(slot, currentRomId)
            if (imageFile.exists()) {
                BitmapFactory.decodeFile(imageFile.absolutePath)?.let(::setImageBitmap)
            }
        }
        row.addView(thumb, LinearLayout.LayoutParams(dpInt(112), dpInt(72)).apply { rightMargin = dpInt(14) })

        val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = TextView(this).apply {
            text = saveStates.displayLabel(slot, currentRomId)
            textSize = 16f
            setTextColor(MENU_INK)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        copy.addView(name)

        val meta = TextView(this).apply {
            text = if (state.exists()) formatStateTimestamp(state.lastModified()) else "<empty>"
            textSize = 13f
            setTextColor(MENU_INK_2)
            setPadding(0, dpInt(3), 0, 0)
        }
        copy.addView(meta)
        row.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.setOnClickListener { tapped ->
            if (saveMode) {
                if (state.exists()) {
                    AlertDialog.Builder(this)
                        .setTitle("Overwrite ${saveStates.displayLabel(slot, currentRomId)}?")
                        .setMessage("The existing save state in this slot will be replaced.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Overwrite") { _, _ ->
                            saveStateToSlot(slot)
                            renderStateScreen(dialog, true)
                        }
                        .show()
                } else {
                    saveStateToSlot(slot)
                    renderStateScreen(dialog, true)
                }
            } else {
                if (!state.exists()) {
                    RetraNotice.makeText(this, "${saveStates.displayLabel(slot, currentRomId)} is empty", RetraNotice.LENGTH_SHORT).show()
                } else if (loadStateFromSlot(slot)) {
                    dialog.dismiss()
                }
            }
        }

        row.isHapticFeedbackEnabled = false
        row.setOnLongClickListener {
            if (!state.exists()) {
                RetraNotice.makeText(this, "${saveStates.displayLabel(slot, currentRomId)} is empty", RetraNotice.LENGTH_SHORT).show()
                return@setOnLongClickListener true
            }

            AlertDialog.Builder(this)
                .setTitle("Delete ${saveStates.displayLabel(slot, currentRomId)}?")
                .setMessage("This save state will be permanently deleted.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    if (deleteRomSaveStateInternal(currentRomId, slot)) {
                        RetraNotice.makeText(this, "${saveStates.displayLabel(slot, currentRomId)} deleted", RetraNotice.LENGTH_SHORT).show()
                        renderStateScreen(dialog, saveMode)
                    } else {
                        RetraNotice.makeText(this, "Could not delete ${saveStates.displayLabel(slot, currentRomId)}", RetraNotice.LENGTH_SHORT).show()
                    }
                }
                .show()
            true
        }

        content.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dpInt(6)
        })
    }

    dialog.setContentView(panel)
    if (dialog.isShowing) sizeGameplayDialog(dialog)
}

internal fun MainActivity.notifySaveStatesChanged(romId: String = currentRomId) {
    if (romId.isBlank() || !hasBinding()) return
    runOnUiThread {
        binding.webView.evaluateJavascript(
            "window.retraNativeSaveStatesChanged && window.retraNativeSaveStatesChanged(${jsQuote(romId)})",
            null
        )
    }
}

internal fun MainActivity.deleteRomSaveStateInternal(romId: String, slot: Int): Boolean {
    val deleted = saveStates.delete(romId, slot)
    if (deleted) notifySaveStatesChanged(romId)
    return deleted
}

internal fun MainActivity.formatStateTimestamp(time: Long): String {
    val date = Date(time)
    val dateText = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(date)
    val timeText = SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
    return "$dateText\n$timeText"
}

internal fun MainActivity.saveStateToSlot(
    slot: Int,
    successMessage: String? = null,
    failureMessage: String? = null,
    showNotice: Boolean = true
): Boolean {
    if (!romLoaded) return false
    if (localLinkActive) {
        showLocalLinkStateRestriction()
        return false
    }
    val state = saveStates.stateFile(slot, currentRomId)
    state.parentFile?.mkdirs()
    val tempState = File(state.parentFile, ".${state.name}.${System.nanoTime()}.tmp")
    val nativeSaved = try { quickSaveState(tempState.absolutePath) } catch (_: Throwable) { false }
    val ok = nativeSaved && tempState.exists() && tempState.length() > 0L &&
        runCatching { fileOps.atomicCopyVerified(tempState, state); true }.getOrDefault(false)
    tempState.delete()
    if (ok) {
        state.setLastModified(System.currentTimeMillis())
        saveStateThumbnail(slot)
        saveStates.writeMetadata(slot, currentRomId)
        notifySaveStatesChanged(currentRomId)
        syncCloudAsync(showResult = false)
    } else {
        if (state.exists() && state.length() == 0L) state.delete()
    }
    if (showNotice) {
        RetraNotice.makeText(
            this,
            if (ok) (successMessage ?: "${saveStates.displayLabel(slot, currentRomId)} saved")
            else (failureMessage ?: "Could not save ${saveStates.displayLabel(slot, currentRomId)}"),
            RetraNotice.LENGTH_SHORT
        ).show()
    }
    return ok
}

internal fun MainActivity.loadStateFromSlot(
    slot: Int,
    successMessage: String? = null,
    failureMessage: String? = null,
    showNotice: Boolean = true,
    switchDsCore: Boolean = true
): Boolean {
    if (!romLoaded) return false
    if (localLinkActive) {
        showLocalLinkStateRestriction()
        return false
    }
    val state = saveStates.stateFile(slot, currentRomId)
    if (!state.exists()) return false
    if (!saveStates.isCompatible(slot, currentRomId)) {
        RetraNotice.makeText(this, "This save state belongs to a different ROM revision", RetraNotice.LENGTH_LONG).show()
        return false
    }
    // A DS state made by the other core: the game restarts on that core and
    // loads the state there (the launch loads it, so not again here).
    if (switchDsCore && reloadDsForStateSlot(slot, state)) return true
    val ok = try { quickLoadState(state.absolutePath) } catch (_: Throwable) { false }
    requestDsResyncIfNeeded(ok)
    if (showNotice) {
        RetraNotice.makeText(
            this,
            if (ok) (successMessage ?: "${saveStates.displayLabel(slot, currentRomId)} loaded")
            else (failureMessage ?: "Could not load ${saveStates.displayLabel(slot, currentRomId)}"),
            RetraNotice.LENGTH_SHORT
        ).show()
    }
    return ok
}

internal fun MainActivity.snapshotCurrentFrame(): Bitmap? {
    if (!romLoaded || videoWidth <= 0 || videoHeight <= 0) return null
    val frame = gameplayFrameMailbox.copyPresentedOrLatest()?.withDsPixels() ?: return null
    return try {
        Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
    } catch (_: Throwable) {
        null
    }
}

internal fun MainActivity.saveStateThumbnail(slot: Int) {
    val source = snapshotCurrentFrame() ?: return
    val targetWidth = 320
    val targetHeight = (targetWidth * source.height.toFloat() / source.width.toFloat()).roundToInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    try {
        saveStates.thumbnailFile(slot, currentRomId).parentFile?.mkdirs()
        FileOutputStream(saveStates.thumbnailFile(slot, currentRomId)).use { out -> scaled.compress(Bitmap.CompressFormat.PNG, 100, out) }
    } catch (_: Exception) {
    } finally {
        if (scaled !== source) scaled.recycle()
        source.recycle()
    }
}

/**
 * Persist the current single-player session into the real Quick slot before the
 * app leaves the foreground. This is intentionally silent: Home/Recents/device
 * lifecycle events must not create a toast while Retra is disappearing.
 *
 * The existing Auto save & load toggle owns this automatic behavior. A manual
 * Quick Save remains available regardless of that preference. Local/Remote Link
 * sessions are excluded because a single-core state is not a valid paired state.
 */
internal fun MainActivity.saveLifecycleQuickStateIfEnabled(): Boolean {
    if (!romLoaded || lifecycleQuickSaveCompletedForForeground) return lifecycleQuickSaveCompletedForForeground
    if (!prefs.getBoolean(MainActivity.AUTO_SAVE_LOAD_PREF, true)) return false
    if (localLinkActive || remoteTransport.isActive) return false

    val saved = saveStateToSlot(0, showNotice = false)
    if (saved) lifecycleQuickSaveCompletedForForeground = true
    return saved
}

internal fun MainActivity.quickSave() {
    saveStateToSlot(0, successMessage = "Saved", failureMessage = "Could not save")
}

internal fun MainActivity.quickLoad() {
    if (!saveStates.stateFile(0, currentRomId).exists()) {
        RetraNotice.makeText(this, "No quick save yet", RetraNotice.LENGTH_SHORT).show()
        return
    }
    loadStateFromSlot(0, successMessage = "Loaded", failureMessage = "Could not load")
}

internal fun MainActivity.isLocalLinkSpeedRestricted(): Boolean {
    // The native core is authoritative for whether a two-core link session is
    // actually alive. Keep the Kotlin mirror synchronized so a stale flag can
    // never leave fast-forward disabled in ordinary single-player gameplay.
    val nativeActive = if (romLoaded) {
        runCatching { isNativeLocalLinkActive() }.getOrNull()
    } else {
        false
    }

    if (nativeActive != null) {
        // Remote Link also runs through the native two-core link session, so
        // either signal keeps timing changes locked for synchronization safety.
        localLinkActive = nativeActive || remoteTransport.isActive
    }
    return localLinkActive
}

internal fun MainActivity.toggleFastForward() {
    if (isLocalLinkSpeedRestricted()) {
        RetraNotice.makeText(this, "Speed changes are disabled during Local Link", RetraNotice.LENGTH_SHORT).show()
        return
    }
    activeEmulationSpeed = if (EmulationSpeedPolicy.isNormal(activeEmulationSpeed)) preferredEmulationSpeed else 1.0
    updateFastForwardUi()
}

internal fun MainActivity.updateFastForwardUi() {
    // The Speed button lights up while the game runs faster than normal.
    if (hasBinding()) applyTouchPadConfig()
}

internal fun MainActivity.showTextEntryDialog(title: String, initial: String, multiline: Boolean, onConfirm: (String) -> Unit) {
    // Use a Retra-owned dialog instead of the platform AlertDialog input. The
    // platform dialog can be light even while the gameplay menu is dark,
    // which previously rendered our white EditText text on a white surface.
    val dialog = Dialog(this)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    dialog.window?.let { window ->
        val attrs = window.attributes
        attrs.dimAmount = 0.58f
        window.attributes = attrs
    }

    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dpInt(20), dpInt(18), dpInt(20), dpInt(16))
        background = menuPanelBackground(24f)
    }
    panel.addView(TextView(this).apply {
        text = title
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        setPadding(dpInt(2), 0, dpInt(2), dpInt(14))
    })

    val input = EditText(this).apply {
        setText(initial)
        setTextColor(Color.rgb(243, 241, 236))
        setHintTextColor(Color.rgb(169, 166, 158))
        textSize = if (multiline) 16f else 17f
        setPadding(dpInt(14), dpInt(12), dpInt(14), dpInt(12))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f)
            setColor(Color.rgb(40, 39, 37))
            setStroke(dpInt(1), Color.rgb(74, 72, 67))
        }
        inputType = if (multiline) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        if (multiline) {
            minLines = 6
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            setHorizontallyScrolling(false)
        } else {
            setSingleLine(true)
        }
        setSelection(text.length)
        highlightColor = Color.argb(110, 217, 119, 87)
    }
    panel.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val actions = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(0, dpInt(14), 0, 0)
    }
    fun actionButton(label: String, primary: Boolean, action: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(if (primary) Color.rgb(29, 28, 26) else Color.rgb(243, 241, 236))
        setPadding(dpInt(16), dpInt(10), dpInt(16), dpInt(10))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f)
            setColor(if (primary) Color.rgb(217, 119, 87) else Color.rgb(59, 58, 54))
        }
        setOnClickListener { tapped ->
            action()
        }
    }
    actions.addView(actionButton("Cancel", false) { dialog.dismiss() })
    actions.addView(actionButton("OK", true) {
        val value = input.text?.toString().orEmpty()
        dialog.dismiss()
        onConfirm(value)
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        marginStart = dpInt(10)
    })
    panel.addView(actions)

    dialog.setContentView(panel)
    dialog.setOnShowListener {
        val portrait = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val width = if (portrait) (resources.displayMetrics.widthPixels * 0.88f).roundToInt()
        else (resources.displayMetrics.widthPixels * 0.52f).roundToInt()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setGravity(Gravity.CENTER)
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }
    dialog.show()
}

/** DS cheats are always Action Replay DS codes (melonDS); the GB/GBA formats do not apply. */
internal fun MainActivity.cheatTypeLabel(type: Int): String =
    if (isDsSession()) "Action Replay DS" else cheatTypeLabels().getOrElse(type) { "Auto detect" }

internal fun MainActivity.cheatFile(romId: String = currentRomId): File = cheatRepository.cheatFile(romId)

internal fun MainActivity.loadCheats(): MutableList<CheatEntry> = cheatRepository.load(currentRomId)

internal fun MainActivity.saveCheats(cheats: List<CheatEntry>) = cheatRepository.save(currentRomId, cheats)

/** Keep pasted cheat text parser-friendly without changing the actual code bytes. */
internal fun normalizeCheatCode(raw: String): String = raw
    .replace("\r\n", "\n")
    .replace('\r', '\n')
    .lineSequence()
    .map { it.trim() }
    .filter { it.isNotBlank() }
    .joinToString("\n")

internal fun MainActivity.applyStoredCheatsToCore(): Boolean {
    if (!romLoaded) return true
    if (localLinkActive) return false
    return try {
        // Do not report success if the old native cheat set could not actually
        // be removed. Otherwise the UI may show OFF while mGBA still runs it.
        if (!clearNativeCheats()) return false

        // The global setting is authoritative. Editing/saving cheats while it
        // is off is allowed, but nothing is injected into the running core.
        if (!prefs.getBoolean(ENABLE_CHEATS_PREF, true)) return true

        var allValid = true
        loadCheats().forEach { cheat ->
            if (cheat.enabled && cheat.code.isNotBlank()) {
                val ok = addNativeCheat(
                    cheat.name.ifBlank { "Cheat" },
                    normalizeCheatCode(cheat.code),
                    cheat.type,
                    true
                )
                if (!ok) allValid = false
            }
        }
        allValid
    } catch (_: Throwable) {
        false
    }
}

private fun MainActivity.resetNotice(ok: Boolean, switchedCore: Boolean): String = when {
    !ok -> "Could not reset game"
    switchedCore -> "Game reset on ${dsCoreName(dsChosenCore())}"
    else -> "Game reset"
}

internal fun MainActivity.showResetConfirmation(dialog: Dialog) {
    if (!prefs.getBoolean(CONFIRM_CLOSE_RESET_PREF, true)) {
        gameplayModalPauseActive = true
        dialog.dismiss()
        val switchCore = dsResetSwitchesCore()
        val ok = try { if (switchCore) restartDsOnChosenCore() else resetCore() } catch (_: Throwable) { false }
        gameplayModalPauseActive = false
        RetraNotice.makeText(this, resetNotice(ok, switchCore), RetraNotice.LENGTH_SHORT).show()
        if (romLoaded && binding.emulatorOverlay.visibility == View.VISIBLE && !inGameSettingsActive) startEmulation()
        return
    }
    // Match the emulator-style reset flow: remove the menu panel first so the
    // confirmation sits directly over the paused game and controller layout.
    gameplayModalPauseActive = true
    dialog.dismiss()

    val alert = AlertDialog.Builder(this)
        .setTitle("⚠ Reset")
        .setMessage(
            if (dsResetSwitchesCore()) "The game restarts on ${dsCoreName(dsChosenCore())} from your in-game save. Progress you have not saved in the game is lost."
            else "Are you sure you want to reset the current game?"
        )
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Reset") { _, _ ->
            val switchCore = dsResetSwitchesCore()
            val ok = try { if (switchCore) restartDsOnChosenCore() else resetCore() } catch (_: Throwable) { false }
            RetraNotice.makeText(this, resetNotice(ok, switchCore), RetraNotice.LENGTH_SHORT).show()
        }
        .create()

    alert.setOnDismissListener {
        gameplayModalPauseActive = false
        if (romLoaded && binding.emulatorOverlay.visibility == View.VISIBLE && !inGameSettingsActive) {
            startEmulation()
        }
    }
    alert.show()
}

internal fun MainActivity.saveGameplayScreenshot(): Boolean {
    val frame = snapshotCurrentFrame() ?: return false
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val displayName = "Retra_${fileOps.sanitizeFileName(currentRomTitle)}_$stamp.png"

    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Retra")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            val wrote = contentResolver.openOutputStream(uri)?.use { out ->
                frame.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: false
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            wrote
        } else {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Retra")
            dir.mkdirs()
            FileOutputStream(File(dir, displayName)).use { out ->
                frame.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    } catch (_: Exception) {
        false
    } finally {
        frame.recycle()
    }
}

internal fun MainActivity.openInGameSettings(dialog: Dialog) {
    inGameSettingsActive = true
    dialog.dismiss()
    leaveEmulatorPresentation()
    showWebUiWithoutBlankFrame()
    binding.webView.evaluateJavascript(
        "window.retraOpenInGameSettings && window.retraOpenInGameSettings()",
        null
    )
}

internal fun MainActivity.closeInGameSettings() {
    if (!inGameSettingsActive || !romLoaded) return
    binding.webView.evaluateJavascript(
        "window.retraCloseInGameSettings && window.retraCloseInGameSettings()",
        null
    )
    showEmulatorUiKeepingWebWarm()
    inGameSettingsActive = false
    enterEmulatorPresentation()
    scheduleNativeEmulatorLayout(100L)
    startEmulation()
}

internal fun MainActivity.releaseAllKeys() {
    // Invalidate every in-flight touch stream / delayed turbo callback before
    // clearing effective state. Old-generation callbacks may still arrive, but
    // their listeners will abandon locally without touching new key holds.
    gameplayInputState.generation++

    // Only emit releases for keys that Android currently considers held. This
    // avoids up to ten unnecessary JNI calls / Remote Link packets on every
    // menu open, pause or lifecycle transition.
    val heldMask = gameplayInputState.activeGameplayKeyMask
    for (key in 0..11) {
        if (heldMask and (1 shl key) == 0) continue
        try { setGameplayKey(key, false) } catch (_: Throwable) {}
    }
    gameplayInputState.activeGameplayKeyMask = 0
    gameplayInputState.keyHoldCounts.fill(0)
    gameplayInputState.activeDpadMask = 0
    gameplayInputState.activeDpadPointerId = MotionEvent.INVALID_POINTER_ID
    // Fingers still on the pad are forgotten: their releases must not touch new holds.
    touchPad?.dropAllInput()

    // A sub-frame tap is latched natively so mGBA cannot miss it. When controls
    // are intentionally cancelled (menu/background/close), discard any latch
    // that has not yet reached an emulated frame to prevent a ghost tap later.
    try { clearKeyPressLatches() } catch (_: Throwable) {}

}

internal fun MainActivity.dpInt(value: Int): Int = dp(value.toFloat()).roundToInt()
