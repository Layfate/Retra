package com.retra.emulator

import android.app.Dialog
import android.widget.LinearLayout

/** Gameplay-menu features that are intentionally kept out of the core menu module. */
/** The Rewind tile of the in-game menu (5, 10 or 15 seconds on the next screen). */
internal fun MainActivity.rewindMenuTile(dialog: Dialog): MenuTile {
    val linked = localLinkActive || remoteTransport.isActive
    return MenuTile("Rewind", R.drawable.ic_menu_rewind, enabled = !linked) {
        if (linked) {
            RetraNotice.makeText(this, "Rewind is disabled while linked", RetraNotice.LENGTH_SHORT).show()
        } else {
            renderRewindScreen(dialog)
        }
    }
}

internal fun MainActivity.addLayoutAndImportGameplayActions(parent: LinearLayout, dialog: Dialog) {
    addMenuAction(parent, "Edit layout", "Move and resize the buttons on the game screen", R.drawable.ic_menu_move) {
        openPadLayoutEditor(dialog)
    }
    addMenuAction(
        parent,
        "Import save",
        if (localLinkActive || remoteTransport.isActive) "Unavailable while linked" else ".sav / .srm for $currentRomTitle",
        R.drawable.ic_menu_file_down
    ) {
        beginGameplaySaveImport(dialog)
    }
}

internal fun MainActivity.renderRewindScreen(dialog: Dialog) {
    gameplayMenuSubscreen = true
    gameplayMenuBackHandler = { renderGameplayMainMenu(dialog) }
    val available = runCatching { getRewindAvailableSeconds() }.getOrDefault(0)
    val (panel, content) = buildMenuShell("Rewind", showBack = true, trailingText = if (available > 0) "${available.coerceAtMost(15)}s" else null)

    listOf(5, 10, 15).forEach { seconds ->
        addMenuAction(
            content,
            "$seconds seconds",
            if (available >= seconds) "Rewind gameplay by $seconds seconds" else "Not enough history yet",
            R.drawable.ic_menu_rewind
        ) {
            if (localLinkActive || remoteTransport.isActive) {
                RetraNotice.makeText(this, "Rewind is disabled while linked", RetraNotice.LENGTH_SHORT).show()
                return@addMenuAction
            }
            val rewound = runCatching { rewindSeconds(seconds) }.getOrDefault(false)
            if (rewound) {
                audioController.pauseAndFlush()
                requestDsResyncIfNeeded(true)
                RetraNotice.makeText(this, "Rewound $seconds seconds", RetraNotice.LENGTH_SHORT).show()
                dialog.dismiss()
            } else {
                RetraNotice.makeText(this, "Not enough rewind history yet", RetraNotice.LENGTH_SHORT).show()
                renderRewindScreen(dialog)
            }
        }
    }

    dialog.setContentView(panel)
    if (dialog.isShowing) sizeGameplayDialog(dialog)
}
