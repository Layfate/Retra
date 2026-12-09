package com.retra.emulator

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Nintendo DS controller look and default placement, modelled on DraStic:
 * a grey cross D-pad, grey round X/Y/A/B in a diamond (X top, Y left, A right,
 * B bottom), small rectangular Start/Select and a round menu button.
 *
 * GB/GBC/GBA games keep the regular Retra controller; switching systems swaps
 * the skin back. The diamond is built from the two existing face groups:
 * xyContainer holds Y (lower left) and X (upper right), abContainer holds
 * B (lower left) and A (upper right), and the X/Y group sits one
 * [DS_DIAMOND_STEP_DP] up and to the left of A/B.
 */
internal const val DS_FACE_BUTTON_DP = 54f
/** Centre-to-centre step between neighbouring diamond buttons, on each axis. */
internal const val DS_DIAMOND_STEP_DP = 50f
/** Each DS face group is a square: one button plus one diamond step. */
internal const val DS_FACE_GROUP_DP = DS_FACE_BUTTON_DP + DS_DIAMOND_STEP_DP
private const val REGULAR_AB_GROUP_WIDTH_DP = 150f
private const val REGULAR_AB_GROUP_HEIGHT_DP = 94f
/**
 * One-time reset of the shared DS controller layout to the current default
 * (v2: 100% D-pad and diamond, menu in the middle above, Start/Select in the
 * middle below). Bump the suffix whenever the default changes.
 */
internal const val DS_DRASTIC_LAYOUT_MIGRATION_PREF = "ds_controller_layout_v2"

private val REGULAR_GLYPH = Color.rgb(0x76, 0x7D, 0x85)
private val REGULAR_EMBOSS = Color.argb(0xCC, 0xFF, 0xFF, 0xFF)
private val DS_GLYPH = Color.rgb(0x33, 0x35, 0x38)
private val DS_EMBOSS = Color.argb(0x66, 0xFF, 0xFF, 0xFF)

/** Puts the DS (DraStic-style) or the regular Retra skin on the base controls. */
internal fun MainActivity.applyControllerSkin(ds: Boolean) {
    if (!hasBinding()) return
    // The skin in use is kept on the views, so a recreated activity starts clean.
    if (binding.dpadContainer.getTag(R.id.dpadContainer) == ds) return
    binding.dpadContainer.setTag(R.id.dpadContainer, ds)

    val glyph = if (ds) DS_GLYPH else REGULAR_GLYPH
    val emboss = if (ds) DS_EMBOSS else REGULAR_EMBOSS
    fun TextView.skin(background: Int) {
        setBackgroundResource(background)
        setTextColor(glyph)
        setShadowLayer(0.01f, 0f, dp(1f), emboss)
    }

    binding.dpadContainer.background =
        if (ds) getDrawable(R.drawable.bg_ds_dpad) else null
    listOf(
        binding.buttonUp to R.drawable.bg_controller_dpad_up,
        binding.buttonLeft to R.drawable.bg_controller_dpad_left,
        binding.buttonRight to R.drawable.bg_controller_dpad_right,
        binding.buttonDown to R.drawable.bg_controller_dpad_down
    ).forEach { (arm, regular) ->
        arm.setBackgroundResource(if (ds) R.drawable.bg_ds_dpad_arm else regular)
        arm.setImageResource(if (ds) R.drawable.ic_ds_dpad_groove else R.drawable.ic_controller_dpad_up)
        arm.imageTintList = if (ds) null else ColorStateList.valueOf(REGULAR_GLYPH)
    }

    listOf(binding.buttonA, binding.buttonB, binding.buttonX, binding.buttonY).forEach {
        it.skin(if (ds) R.drawable.bg_ds_button_circle else R.drawable.bg_controller_circle)
    }
    binding.buttonL.skin(if (ds) R.drawable.bg_ds_shoulder else R.drawable.bg_controller_shoulder_left)
    binding.buttonR.skin(if (ds) R.drawable.bg_ds_shoulder else R.drawable.bg_controller_shoulder_right)
    listOf(binding.buttonStart, binding.buttonSelect).forEach {
        it.skin(if (ds) R.drawable.bg_ds_pill else R.drawable.bg_controller_pill)
    }
    binding.menuButton.apply {
        setBackgroundResource(if (ds) R.drawable.bg_ds_button_circle else R.drawable.bg_controller_round_rect)
        imageTintList = ColorStateList.valueOf(glyph)
    }
}

/** Sizes the A/B (and X/Y) groups: DS diamond squares, or the regular A/B row. */
internal fun MainActivity.applyFaceGroupGeometry(ds: Boolean) {
    fun size(view: View, widthDp: Float, heightDp: Float) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        val w = dp(widthDp).roundToInt()
        val h = dp(heightDp).roundToInt()
        if (lp.width == w && lp.height == h) return
        lp.width = w
        lp.height = h
        view.layoutParams = lp
    }
    if (ds) {
        size(binding.abContainer, DS_FACE_GROUP_DP, DS_FACE_GROUP_DP)
        size(binding.xyContainer, DS_FACE_GROUP_DP, DS_FACE_GROUP_DP)
    } else {
        size(binding.abContainer, REGULAR_AB_GROUP_WIDTH_DP, REGULAR_AB_GROUP_HEIGHT_DP)
    }
}

/**
 * Gravity of a grouped face button. DS: the first button of a pair (A, X) is
 * the upper right one and the second (B, Y) the lower left one. Otherwise
 * both sit on the group's vertical centre line.
 */
internal fun MainActivity.faceButtonGravity(upperRight: Boolean): Int =
    if (isDsSession()) {
        if (upperRight) Gravity.TOP or Gravity.END else Gravity.BOTTOM or Gravity.START
    } else {
        Gravity.CENTER_VERTICAL or if (upperRight) Gravity.END else Gravity.START
    }

/**
 * Default positions for a DS game. Every control is at 100%: the D-pad and
 * the A/B/X/Y diamond keep their full size (only a phone too narrow to fit
 * both side by side shrinks them). The menu button is in the middle above
 * the controls and Start/Select in the middle below them.
 *
 * Portrait: screens on top, then L / menu / R in a row, the D-pad and the
 * diamond on one centre line, and Start/Select at the bottom centre. When a
 * short phone has too little room, the row moves up over the screens' lower
 * edge (like DraStic) instead of shrinking the buttons.
 * Landscape: L/R in the top corners, the menu at the top centre, Start/Select
 * at the bottom centre, D-pad and diamond centred in the side zones.
 */
internal fun MainActivity.applyDsDefaultControllerLayout(parentWidth: Int, parentHeight: Int, portrait: Boolean) {
    val width = parentWidth.toFloat()
    val height = parentHeight.toFloat()
    val frame = binding.gameScreenFrame.layoutParams as? FrameLayout.LayoutParams
    val frameLeft = frame?.leftMargin?.toFloat() ?: 0f
    val frameTop = frame?.topMargin?.toFloat() ?: 0f
    val frameWidth = (frame?.width ?: parentWidth).toFloat()
    val frameHeight = (frame?.height ?: parentHeight).toFloat()

    val dpadSize = dp(150f)
    val diamond = dp(DS_FACE_GROUP_DP + DS_DIAMOND_STEP_DP)
    val step = dp(DS_DIAMOND_STEP_DP)
    val menuSize = dp(44f)
    val startSelectWidth = dp(116f)
    val startSelectHeight = dp(38f)
    val shoulderWidth = dp(72f)
    val shoulderHeight = dp(30f)

    fun placeDiamond(left: Float, top: Float, scale: Float) {
        // abContainer is the lower right square, xyContainer the upper left one.
        placeNativeControl(binding.abContainer, left + step * scale, top + step * scale, scale)
        placeNativeControl(binding.xyContainer, left, top, scale)
    }

    if (portrait) {
        val side = maxOf(dp(12f), width * 0.035f)
        val bottomInset = maxOf(dp(14f), height * 0.02f)
        // 100%, unless the phone is too narrow for the D-pad and diamond side by side.
        val scale = ((width - side * 2f - dp(8f)) / (dpadSize + diamond)).coerceIn(0.75f, 1f)
        val clusterHeight = maxOf(dpadSize, diamond) * scale
        val screenBottom = (frameTop + frameHeight).coerceAtMost(height * 0.8f)

        // Start/Select: bottom centre, clear of the system gesture area.
        val startSelectY = height - startSelectHeight - bottomInset
        placeNativeControl(binding.startSelectContainer, (width - startSelectWidth) / 2f, startSelectY)

        // D-pad and diamond above Start/Select; L / menu / R above them.
        val clusterBottom = startSelectY - dp(8f)
        val naturalRowY = screenBottom + dp(8f)
        val naturalClusterTop = naturalRowY + menuSize + dp(10f)
        val centreY: Float
        val rowY: Float
        if (clusterBottom - clusterHeight >= naturalClusterTop) {
            centreY = (naturalClusterTop + clusterBottom) / 2f
            rowY = naturalRowY
        } else {
            centreY = clusterBottom - clusterHeight / 2f
            rowY = (centreY - clusterHeight / 2f - dp(10f) - menuSize).coerceAtLeast(0f)
        }
        placeNativeControl(binding.dpadContainer, side, centreY - dpadSize * scale / 2f, scale)
        placeDiamond(width - side - diamond * scale, centreY - diamond * scale / 2f, scale)

        placeNativeControl(binding.utilityBar, (width - menuSize) / 2f, rowY)
        val shoulderY = rowY + (menuSize - shoulderHeight) / 2f
        placeNativeControl(binding.buttonL, side, shoulderY)
        placeNativeControl(binding.buttonR, width - shoulderWidth - side, shoulderY)
        return
    }

    // Landscape: the screens' composed image is aspect-fitted inside the frame.
    val aspect = if (videoWidth > 0 && videoHeight > 0) videoWidth.toFloat() / videoHeight else 1.5f
    var imageWidth = frameWidth
    var imageHeight = frameWidth / aspect
    if (imageHeight > frameHeight) {
        imageHeight = frameHeight
        imageWidth = frameHeight * aspect
    }
    val imageLeft = frameLeft + (frameWidth - imageWidth) / 2f

    val margin = maxOf(dp(10f), height * 0.03f)
    val leftZone = imageLeft.coerceAtLeast(0f)
    val rightZone = (width - imageLeft - imageWidth).coerceAtLeast(0f)
    val scale = 1f

    placeNativeControl(binding.buttonL, margin, margin)
    placeNativeControl(binding.buttonR, width - shoulderWidth - margin, margin)

    val centreY = (height * 0.6f).coerceAtMost(height - margin - diamond * scale / 2f)
    val dpadX = ((leftZone - dpadSize * scale) / 2f).coerceAtLeast(margin * 0.5f)
    placeNativeControl(binding.dpadContainer, dpadX, centreY - dpadSize * scale / 2f, scale)
    val diamondX = (width - rightZone + (rightZone - diamond * scale) / 2f)
        .coerceAtMost(width - diamond * scale - margin * 0.5f)
    placeDiamond(diamondX, centreY - diamond * scale / 2f, scale)

    placeNativeControl(binding.utilityBar, (width - menuSize) / 2f, maxOf(dp(6f), height * 0.014f))
    placeNativeControl(
        binding.startSelectContainer,
        (width - startSelectWidth) / 2f,
        height - startSelectHeight - maxOf(dp(6f), height * 0.015f)
    )
}

/**
 * Once per default change: drops the shared DS controller layout saved for an
 * older default so DS games show the current one. The DS screen size and
 * per-game layouts are kept.
 */
internal fun MainActivity.migrateDsControllerLayoutToDrastic() {
    if (prefs.getBoolean(DS_DRASTIC_LAYOUT_MIGRATION_PREF, false)) return
    listOf(true, false).forEach { portrait ->
        runCatching {
            val file = gameplayLayouts.layoutFile(GameplayLayoutRepository.DS_LAYOUT_ID, portrait)
            if (!file.exists()) return@runCatching
            val bundle = JSONObject(file.readText())
            if (bundle.remove("controller") == null) return@runCatching
            if (bundle.optJSONObject("screen") == null) file.delete()
            else fileOps.atomicWriteText(file, bundle.toString(2))
        }
    }
    prefs.edit().putBoolean(DS_DRASTIC_LAYOUT_MIGRATION_PREF, true).apply()
}
