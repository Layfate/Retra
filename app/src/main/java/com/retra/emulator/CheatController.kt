package com.retra.emulator

import android.app.AlertDialog
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.util.UUID
import kotlin.math.roundToInt

/**
 * In-game Cheats screens: the list (toggle, touch and hold to rename or delete),
 * the editor and the cheat-type picker. Works the same for GB/GBC/GBA (mGBA
 * cheat formats) and Nintendo DS (Action Replay DS on melonDS).
 */
internal fun MainActivity.renderCheatsScreen(dialog: Dialog) {
    gameplayMenuSubscreen = true
    gameplayMenuBackHandler = { renderGameplayMainMenu(dialog) }
    val (panel, content) = buildMenuShell("Cheats", showBack = true)
    content.setPadding(0, dpInt(2), 0, dpInt(82))
    val cheats = loadCheats()

    if (cheats.isEmpty()) {
        val empty = TextView(this).apply {
            text = "No cheats yet\n\nTap + to add one"
            gravity = Gravity.CENTER
            textSize = 17f
            setTextColor(Color.argb(190, 255, 255, 255))
            setPadding(dpInt(12), dpInt(60), dpInt(12), dpInt(60))
        }
        content.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    } else {
        cheats.forEach { cheat ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpInt(12), dpInt(12), dpInt(8), dpInt(12))
                isClickable = true
                isFocusable = true
            }
            val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            copy.addView(TextView(this).apply {
                text = cheat.name.ifBlank { "Unnamed cheat" }
                textSize = 18f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            })
            copy.addView(TextView(this).apply {
                text = cheatTypeLabel(cheat.type)
                textSize = 13f
                setTextColor(Color.argb(175, 255, 255, 255))
                setPadding(0, dpInt(3), 0, 0)
            })
            row.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            var internalSwitchUpdate = false
            val enabledSwitch = Switch(this).apply {
                isChecked = cheat.enabled
                contentDescription = "Enable ${cheat.name}"
                setOnCheckedChangeListener { _, checked ->
                    if (internalSwitchUpdate) return@setOnCheckedChangeListener

                    val previous = cheat.enabled
                    cheat.enabled = checked
                    saveCheats(cheats)
                    val applied = applyStoredCheatsToCore()
                    if (!applied) {
                        // Never leave the UI claiming a cheat is disabled/enabled when
                        // the native mGBA cheat device could not be synchronized.
                        cheat.enabled = previous
                        saveCheats(cheats)
                        internalSwitchUpdate = true
                        isChecked = previous
                        internalSwitchUpdate = false
                        applyStoredCheatsToCore()
                        RetraNotice.makeText(
                            this@renderCheatsScreen,
                            if (checked) "Cheat code was not recognized" else "Could not disable cheat. Try again.",
                            RetraNotice.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            row.addView(enabledSwitch)
            row.setOnClickListener { tapped ->
                renderCheatEditor(dialog, cheat)
            }
            // Touch and hold: rename, edit or delete without opening the editor.
            row.setOnLongClickListener {
                it.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                showCheatActions(dialog, cheat)
                true
            }
            content.addView(row)
            content.addView(View(this).apply { setBackgroundColor(Color.argb(30, 255, 255, 255)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpInt(1)))
        }
    }

    if (cheats.isNotEmpty()) {
        content.addView(TextView(this).apply {
            text = "Touch and hold a cheat to rename or delete it"
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(Color.argb(150, 255, 255, 255))
            setPadding(dpInt(12), dpInt(14), dpInt(12), dpInt(4))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    val shell = FrameLayout(this).apply {
        addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    val addButton = TextView(this).apply {
        text = "+"
        textSize = 30f
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(15, 20, 20))
        contentDescription = "Add cheat"
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.rgb(132, 213, 207))
        }
        elevation = dp(8f)
        setOnClickListener { tapped ->
            renderCheatEditor(dialog, null)
        }
    }
    shell.addView(addButton, FrameLayout.LayoutParams(dpInt(58), dpInt(58), Gravity.END or Gravity.BOTTOM).apply {
        rightMargin = dpInt(18)
        bottomMargin = dpInt(18)
    })

    dialog.setContentView(shell)
    if (dialog.isShowing) sizeGameplayDialog(dialog)
}

/** Long-press actions for a cheat row (GB/GBC/GBA and DS alike). */
internal fun MainActivity.showCheatActions(dialog: Dialog, cheat: CheatEntry) {
    val title = cheat.name.ifBlank { "Unnamed cheat" }
    showGameplayChoiceDialog(title, listOf("Rename", "Edit code", "Delete")) { which ->
        when (which) {
            0 -> showTextEntryDialog("Rename cheat", cheat.name, multiline = false) { value ->
                val name = value.trim()
                if (name.isBlank()) {
                    RetraNotice.makeText(this, "Enter a cheat name", RetraNotice.LENGTH_SHORT).show()
                    return@showTextEntryDialog
                }
                val cheats = loadCheats()
                cheats.firstOrNull { it.id == cheat.id }?.name = name
                saveCheats(cheats)
                // The native cheat set carries names too; keep it in step.
                applyStoredCheatsToCore()
                RetraNotice.makeText(this, "Cheat renamed", RetraNotice.LENGTH_SHORT).show()
                renderCheatsScreen(dialog)
            }
            1 -> renderCheatEditor(dialog, cheat)
            else -> confirmDeleteCheat(dialog, cheat)
        }
    }
}

internal fun MainActivity.confirmDeleteCheat(dialog: Dialog, cheat: CheatEntry) {
    AlertDialog.Builder(this)
        .setTitle("Delete cheat?")
        .setMessage(cheat.name.ifBlank { "This cheat" })
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Delete") { _, _ ->
            saveCheats(loadCheats().filterNot { it.id == cheat.id })
            applyStoredCheatsToCore()
            RetraNotice.makeText(this, "Cheat deleted", RetraNotice.LENGTH_SHORT).show()
            renderCheatsScreen(dialog)
        }
        .show()
}

/** Dark option list matching the gameplay menu (see showCheatTypeDialog). */
internal fun MainActivity.showGameplayChoiceDialog(title: String, options: List<String>, onSelected: (Int) -> Unit) {
    val choice = Dialog(this)
    choice.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    choice.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    choice.window?.let { window ->
        val attrs = window.attributes
        attrs.dimAmount = 0.58f
        window.attributes = attrs
    }
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dpInt(10), dpInt(16), dpInt(10), dpInt(10))
        background = menuPanelBackground(24f)
    }
    panel.addView(TextView(this).apply {
        text = title
        textSize = 20f
        maxLines = 2
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        setPadding(dpInt(12), 0, dpInt(12), dpInt(10))
    })
    options.forEachIndexed { index, label ->
        val destructive = label.startsWith("Delete")
        panel.addView(TextView(this).apply {
            text = uiText(label)
            textSize = 16f
            setTextColor(if (destructive) Color.rgb(255, 138, 128) else Color.rgb(238, 244, 244))
            setPadding(dpInt(12), dpInt(14), dpInt(12), dpInt(14))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12f)
                setColor(Color.TRANSPARENT)
            }
            setOnClickListener {
                choice.dismiss()
                onSelected(index)
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    choice.setContentView(panel)
    choice.setOnShowListener {
        val portrait = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val width = if (portrait) (resources.displayMetrics.widthPixels * 0.82f).roundToInt()
        else (resources.displayMetrics.widthPixels * 0.42f).roundToInt()
        choice.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        choice.window?.setGravity(Gravity.CENTER)
    }
    choice.show()
}

internal fun MainActivity.renderCheatEditor(dialog: Dialog, existing: CheatEntry?) {
    gameplayMenuSubscreen = true
    gameplayMenuBackHandler = { renderCheatsScreen(dialog) }
    val draft = existing?.copy() ?: CheatEntry(UUID.randomUUID().toString(), "", 0, "", true)
    val (panel, content) = buildMenuShell(if (existing == null) "New cheat" else "Edit cheat", showBack = true, trailingText = "⋮")

    val header = panel.getChildAt(0) as? LinearLayout
    val overflow = header?.getChildAt(header.childCount - 1) as? TextView
    overflow?.setOnClickListener { tapped ->
        val choices = if (existing == null) arrayOf("Discard") else arrayOf("Delete cheat")
        AlertDialog.Builder(this)
            .setItems(choices) { _, which ->
                if (existing == null) {
                    renderCheatsScreen(dialog)
                } else if (which == 0) {
                    confirmDeleteCheat(dialog, existing)
                }
            }
            .show()
    }

    fun addField(title: String, value: () -> String, onClick: () -> Unit): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpInt(12), dpInt(16), dpInt(12), dpInt(16))
            isClickable = true
            isFocusable = true
            setOnClickListener { tapped ->
                onClick()
            }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        val sub = TextView(this).apply {
            text = value().ifBlank { "Not set" }
            textSize = 14f
            setTextColor(Color.rgb(214, 226, 226))
            setPadding(0, dpInt(4), 0, 0)
            maxLines = 2
        }
        row.addView(sub)
        content.addView(row)
        content.addView(View(this).apply { setBackgroundColor(Color.argb(30, 255, 255, 255)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpInt(1)))
        return sub
    }

    lateinit var nameValue: TextView
    lateinit var typeValue: TextView
    lateinit var codeValue: TextView

    nameValue = addField("Cheat name", { draft.name }) {
        showTextEntryDialog("Cheat name", draft.name, multiline = false) { value ->
            draft.name = value.trim()
            nameValue.text = draft.name.ifBlank { "Not set" }
        }
    }

    typeValue = addField("Cheat type", { cheatTypeLabel(draft.type) }) {
        if (isDsSession()) {
            RetraNotice.makeText(this, "DS cheats use Action Replay DS codes: pairs of 8-digit hex values, like 94000130 FCFF0000", RetraNotice.LENGTH_LONG).show()
            return@addField
        }
        showCheatTypeDialog(draft.type) { type ->
            draft.type = type
            typeValue.text = cheatTypeLabel(type)
        }
    }

    codeValue = addField("Cheat code", { draft.code }) {
        showTextEntryDialog("Cheat code", draft.code, multiline = true) { value ->
            draft.code = normalizeCheatCode(value)
            codeValue.text = if (draft.code.isBlank()) "Not set" else draft.code.lineSequence().firstOrNull().orEmpty().let {
                if (draft.code.lines().size > 1) "$it …" else it
            }
        }
    }

    val saveButton = Button(this).apply {
        text = "Save cheat"
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.BLACK)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18f)
            setColor(Color.rgb(132, 213, 207))
        }
        setOnClickListener { tapped ->
            if (draft.name.isBlank()) {
                RetraNotice.makeText(this@renderCheatEditor, "Enter a cheat name", RetraNotice.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (draft.code.isBlank()) {
                RetraNotice.makeText(this@renderCheatEditor, "Enter a cheat code", RetraNotice.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            draft.code = normalizeCheatCode(draft.code)
            val cheats = loadCheats().toMutableList()
            val index = cheats.indexOfFirst { it.id == draft.id }
            if (index >= 0) cheats[index] = draft else cheats.add(draft)
            saveCheats(cheats)
            val applied = applyStoredCheatsToCore()
            if (!applied && draft.enabled) {
                draft.enabled = false
                val retryIndex = cheats.indexOfFirst { it.id == draft.id }
                if (retryIndex >= 0) cheats[retryIndex] = draft
                saveCheats(cheats)
                applyStoredCheatsToCore()
                RetraNotice.makeText(this@renderCheatEditor, "Saved, but disabled because the code was not recognized", RetraNotice.LENGTH_LONG).show()
            } else {
                RetraNotice.makeText(this@renderCheatEditor, "Cheat saved", RetraNotice.LENGTH_SHORT).show()
            }
            renderCheatsScreen(dialog)
        }
    }
    content.addView(saveButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpInt(52)).apply {
        topMargin = dpInt(20)
        bottomMargin = dpInt(8)
    })

    dialog.setContentView(panel)
    if (dialog.isShowing) sizeGameplayDialog(dialog)
}

internal fun MainActivity.showCheatTypeDialog(current: Int, onSelected: (Int) -> Unit) {
    // Fully custom rows keep cheat types readable in both Retra light and dark
    // appearance modes instead of inheriting an incompatible platform dialog.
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
        setPadding(dpInt(10), dpInt(16), dpInt(10), dpInt(10))
        background = menuPanelBackground(24f)
    }
    panel.addView(TextView(this).apply {
        text = "Cheat type"
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        setPadding(dpInt(12), 0, dpInt(12), dpInt(12))
    })

    val labels = cheatTypeLabels()
    labels.forEachIndexed { index, label ->
        val selected = index == current.coerceIn(labels.indices)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(12), dpInt(13), dpInt(12), dpInt(13))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12f)
                setColor(if (selected) Color.rgb(42, 64, 64) else Color.TRANSPARENT)
            }
            setOnClickListener { tapped ->
                dialog.dismiss()
                onSelected(index)
            }
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.rgb(238, 244, 244))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = if (selected) "✓" else ""
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(132, 213, 207))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dpInt(34), ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (index > 0) topMargin = dpInt(3)
        })
    }

    dialog.setContentView(panel)
    dialog.setOnShowListener {
        val portrait = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val width = if (portrait) (resources.displayMetrics.widthPixels * 0.88f).roundToInt()
        else (resources.displayMetrics.widthPixels * 0.48f).roundToInt()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setGravity(Gravity.CENTER)
    }
    dialog.show()
}

internal fun MainActivity.cheatTypeLabels(): Array<String> = arrayOf(
    "Auto detect",
    "GameShark v1/v2",
    "GameShark v3 (Action Replay)",
    "Code Breaker",
    "Raw code"
)
