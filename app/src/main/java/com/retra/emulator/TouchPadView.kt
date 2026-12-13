package com.retra.emulator

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The whole on-screen controller in one view: drawn on a canvas, one touch
 * owner for every finger, an in-place layout editor.
 *
 * The approach follows PokeDaisy's touch controls (GPL-3, see
 * THIRD_PARTY_NOTICES.md): a single surface does the hit testing, so Android
 * never splits pointers between sibling views, a finger can slide from one
 * face button to the next, and a touch that misses every control falls
 * through to the game screen (the DS touch screen).
 *
 * The view only reports input. [Host] turns it into emulator keys, haptics,
 * menu actions and DS touches, and stores layouts.
 */
internal class TouchPadView(context: Context) : View(context) {

    interface Host {
        /** A key goes down or up (one call per finger; the host counts holds). */
        fun padKey(key: Int, held: Boolean)
        /** The D-pad changed direction (for the haptic tick). */
        fun padDpadChanged(previousMask: Int, nextMask: Int)
        /** An extra button: [down] true on press, false on release; [inside] whether the release was on it. */
        fun padAction(control: Control, down: Boolean, inside: Boolean)
        /** A touch that missed every control, in this view's coordinates. True if the game took it. */
        fun padScreenTouch(x: Float, y: Float, down: Boolean): Boolean
        /** The editor finished: the layout for this orientation, as JSON (empty = the preset as it is). */
        fun padLayoutEdited(portrait: Boolean, json: String)
    }

    enum class Control(val id: String, val key: Int, val label: String, val wDp: Float, val hDp: Float, val round: Boolean) {
        DPAD("dpad", -1, "", 150f, 150f, false),
        A("a", MainActivity.KEY_A, "A", 66f, 66f, true),
        B("b", MainActivity.KEY_B, "B", 66f, 66f, true),
        X("x", KEY_X, "X", 58f, 58f, true),
        Y("y", KEY_Y, "Y", 58f, 58f, true),
        L("l", MainActivity.KEY_L, "L", 92f, 42f, false),
        R("r", MainActivity.KEY_R, "R", 92f, 42f, false),
        SELECT("select", MainActivity.KEY_SELECT, "SELECT", 70f, 30f, false),
        START("start", MainActivity.KEY_START, "START", 70f, 30f, false),
        MENU("menu", -1, "Menu", 44f, 44f, true),
        SPEED("speed", -1, "Speed", 44f, 44f, true),
        QUICK_SAVE("quickSave", -1, "Save", 44f, 44f, true),
        QUICK_LOAD("quickLoad", -1, "Load", 44f, 44f, true),
        SCREENSHOT("screenshot", -1, "Shot", 44f, 44f, true);

        val face get() = this == A || this == B || this == X || this == Y
        val extra get() = key < 0 && this != DPAD
    }

    /** Everything the view needs to know to lay itself out; equal configs skip the work. */
    data class Config(
        val preset: String = "classic",
        val look: String = "glass",
        val size: String = "medium",
        val opacity: Float = 0.7f,
        val fadeIdle: Boolean = false,
        val eightWay: Boolean = true,
        val ds: Boolean = false,
        val shoulders: Boolean = true,
        val showSpeed: Boolean = true,
        val showQuickSave: Boolean = false,
        val showQuickLoad: Boolean = false,
        val showScreenshot: Boolean = false,
        val speedActive: Boolean = false,
        val customPortrait: String = "",
        val customLandscape: String = "",
    )

    var host: Host? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private var config = Config()
    private val screen = RectF()
    private var bottomInset = 0f

    // Laid-out controls: centre + scale (scale includes the Size setting).
    private class Slot(val control: Control) {
        var cx = 0f; var cy = 0f; var scale = 1f
        var visible = true
        var hidden = false
        val rect = RectF()
    }
    private val slots = Control.values().associateWith { Slot(it) }
    private val drawOrder = Control.values().toList()

    // ------------------------------------------------------------ input state
    private enum class Owner { NONE, DPAD, BUTTON, EXTRA, SCREEN }
    private class Finger {
        var owner = Owner.NONE
        var control: Control? = null   // BUTTON / EXTRA: the control held now (null = slid off)
        var origin: Control? = null    // the control the finger first pressed
        var generation = -1L
    }
    private val fingers = HashMap<Int, Finger>(10)
    private var dpadPointer = MotionEvent.INVALID_POINTER_ID
    private var dpadMask = 0
    private var screenPointer = MotionEvent.INVALID_POINTER_ID
    private val pressCount = IntArray(Control.values().size)
    private var inputGeneration = 0L

    // ------------------------------------------------------------- fade idle
    private var fade = 1f
    private var fadeAnimator: ValueAnimator? = null
    private val fadeRunnable = Runnable { animateFade(IDLE_ALPHA) }

    // ---------------------------------------------------------------- editor
    var editing = false
        private set
    private var editPortrait = true
    private var selected: Control? = null
    private var dragPointer = MotionEvent.INVALID_POINTER_ID
    private var dragMode = 0 // 0 none, 1 move, 2 resize
    private var dragDx = 0f
    private var dragDy = 0f
    private var pinchStart = 0f
    private var pinchScale = 1f
    private val edits = HashMap<Control, FloatArray>() // x, y (fractions), scale, hidden
    private val toolbar = RectF()
    private val toolReset = RectF()
    private val toolHide = RectF()
    private val toolDone = RectF()

    // ----------------------------------------------------------------- paint
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dash = DashPathEffect(floatArrayOf(dp(5f), dp(4f)), 0f)
    private val path = Path()        // the D-pad cross
    private val vertPath = Path()
    private val triPath = Path()
    private val iconPath = Path()
    private val dpadPathKey = floatArrayOf(Float.NaN, Float.NaN, Float.NaN)
    private val tmp = RectF()

    init {
        isClickable = true
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    // ================================================================ public

    fun setConfig(next: Config) {
        if (next == config) return
        val layoutChanged = next.copy(look = config.look, opacity = config.opacity, fadeIdle = config.fadeIdle,
            eightWay = config.eightWay, speedActive = config.speedActive) != config
        config = next
        if (!next.fadeIdle) { removeCallbacks(fadeRunnable); fadeAnimator?.cancel(); fade = 1f } else scheduleFade()
        if (layoutChanged) relayout()
        invalidate()
    }

    /** The game picture's rectangle in this view's coordinates (presets keep clear of it where they can). */
    fun setScreenRect(left: Float, top: Float, right: Float, bottom: Float, bottomInsetPx: Float) {
        if (screen.left == left && screen.top == top && screen.right == right && screen.bottom == bottom && bottomInset == bottomInsetPx) return
        screen.set(left, top, right, bottom)
        bottomInset = bottomInsetPx
        relayout()
        invalidate()
    }

    /**
     * Forget every finger without sending releases: the host has already
     * released all keys (menu, pause, lifecycle).
     */
    fun dropAllInput() {
        inputGeneration++
        fingers.clear()
        dpadPointer = MotionEvent.INVALID_POINTER_ID
        dpadMask = 0
        if (screenPointer != MotionEvent.INVALID_POINTER_ID) {
            screenPointer = MotionEvent.INVALID_POINTER_ID
            host?.padScreenTouch(0f, 0f, false)
        }
        pressCount.fill(0)
        invalidate()
    }

    fun startEditing() {
        dropAllInput()
        editing = true
        editPortrait = height >= width
        selected = null
        edits.clear()
        slots.values.forEach { s ->
            if (s.visible) edits[s.control] = floatArrayOf(s.cx / max(width, 1), s.cy / max(height, 1), s.scale / sizeScale(), if (s.hidden) 1f else 0f)
        }
        fade = 1f
        removeCallbacks(fadeRunnable)
        relayout()
        invalidate()
    }

    fun finishEditing(save: Boolean) {
        if (!editing) return
        editing = false
        if (save) {
            val json = JSONObject()
            edits.forEach { (control, v) ->
                json.put(control.id, JSONObject().put("x", v[0].toDouble()).put("y", v[1].toDouble())
                    .put("s", v[2].toDouble()).put("h", v[3] > 0.5f))
            }
            val text = if (edits.isEmpty()) "" else json.toString()
            config = if (editPortrait) config.copy(customPortrait = text) else config.copy(customLandscape = text)
            host?.padLayoutEdited(editPortrait, text)
        }
        edits.clear()
        selected = null
        relayout()
        scheduleFade()
        invalidate()
    }

    // ================================================================ layout

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        relayout()
    }

    private fun sizeScale() = when (config.size) { "small" -> 0.86f; "large" -> 1.14f; else -> 1f }

    private fun relayout() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val portrait = h >= w
        val s = sizeScale()

        slots.values.forEach { it.visible = false; it.hidden = false; it.scale = s }
        fun put(c: Control, x: Float, y: Float, scale: Float = s) {
            slots.getValue(c).apply { cx = x; cy = y; this.scale = scale; visible = true }
        }

        val preset = config.preset
        val m = dp(if (preset == "compact") 10f else 16f)
        val bottom = h - bottomInset - dp(if (preset == "compact") 8f else 14f)
        var k = if (preset == "compact") s * 0.86f else s

        val sideRoom = min(screen.left, w - screen.right)
        val sides = !portrait && (preset == "sides" || preset == "mirrored") && sideRoom >= dp(128f)
        if (sides) k = min(k, (sideRoom - dp(14f)) / dp(150f))
        val rd = dp(75f) * k            // D-pad radius
        val faceR = if (config.ds) dp(62f) * k else dp(56f) * k // face group half-size

        // D-pad and face-group centres.
        var dpadX: Float
        var faceX: Float
        val padY: Float
        if (sides) {
            dpadX = screen.left / 2f
            faceX = w - (w - screen.right) / 2f
            padY = min(bottom - rd - dp(46f) * k, h * 0.60f)
        } else {
            dpadX = m + rd + dp(if (portrait) 4f else 18f)
            faceX = w - m - faceR - dp(if (portrait) 4f else 18f)
            padY = when {
                preset == "thumbs" && !portrait -> h * 0.60f
                portrait -> bottom - rd - dp(54f) * k
                else -> bottom - rd - dp(8f)
            }
        }
        if (preset == "mirrored") { val t = dpadX; dpadX = faceX; faceX = t }
        put(Control.DPAD, dpadX, padY, k)

        // Face buttons: A/B on a diagonal (Game Boy), a diamond on the DS.
        if (config.ds) {
            val o = dp(54f) * k
            put(Control.X, faceX, padY - o, k)
            put(Control.A, faceX + o, padY, k)
            put(Control.B, faceX, padY + o, k)
            put(Control.Y, faceX - o, padY, k)
        } else {
            put(Control.A, faceX + dp(30f) * k, padY - dp(24f) * k, k)
            put(Control.B, faceX - dp(36f) * k, padY + dp(24f) * k, k)
        }

        // Shoulders.
        if (config.shoulders) {
            val lw = dp(46f) * k
            val ly = when {
                sides -> dp(30f) + m
                portrait || (preset == "thumbs") -> padY - rd - dp(48f) * k
                else -> m + dp(24f) * k
            }
            if (sides) {
                put(Control.L, screen.left / 2f, ly, k)
                put(Control.R, w - (w - screen.right) / 2f, ly, k)
            } else {
                put(Control.L, m + lw + dp(6f), ly, k)
                put(Control.R, w - m - lw - dp(6f), ly, k)
            }
        }

        // Start / Select.
        val ssY = bottom - dp(16f) * k
        when {
            sides -> {
                put(Control.SELECT, screen.left / 2f, ssY, k)
                put(Control.START, w - (w - screen.right) / 2f, ssY, k)
            }
            preset == "compact" -> {
                put(Control.SELECT, dpadX + rd + dp(26f) * k, ssY, k)
                put(Control.START, faceX - faceR - dp(26f) * k, ssY, k)
            }
            else -> {
                put(Control.SELECT, w / 2f - dp(44f) * k, ssY, k)
                put(Control.START, w / 2f + dp(44f) * k, ssY, k)
            }
        }

        // Menu and the extras: a centred row (portrait: between the shoulders;
        // landscape: along the top edge). Beside the game they stack in the margins.
        val extras = buildList {
            if (config.showQuickLoad) add(Control.QUICK_LOAD)
            add(Control.MENU)
            if (config.showSpeed) add(Control.SPEED)
            if (config.showQuickSave) add(Control.QUICK_SAVE)
            if (config.showScreenshot) add(Control.SCREENSHOT)
        }
        val gap = dp(52f) * k
        if (sides) {
            var leftY = dp(30f) + m + dp(54f) * k
            var rightY = leftY
            extras.forEachIndexed { i, c ->
                if (i % 2 == 0) { put(c, screen.left / 2f, leftY, k); leftY += gap }
                else { put(c, w - (w - screen.right) / 2f, rightY, k); rightY += gap }
            }
        } else {
            val rowY = if (portrait) {
                val lrY = if (config.shoulders) padY - rd - dp(48f) * k else padY - rd - dp(30f) * k
                val shoulderSpan = if (config.shoulders) (dp(46f) * k + dp(6f) + m) * 2 + dp(12f) else m * 2
                if (extras.size * gap <= w - shoulderSpan) lrY else lrY - dp(52f) * k
            } else m + dp(22f) * k
            val startX = w / 2f - (extras.size - 1) * gap / 2f
            extras.forEachIndexed { i, c -> put(c, startX + i * gap, rowY, k) }
        }

        // The player's own placements win, control by control.
        val custom = if (editing) null else (if (portrait) config.customPortrait else config.customLandscape)
        if (editing) {
            edits.forEach { (c, v) -> applyPlacement(slots.getValue(c), v[0], v[1], v[2], v[3] > 0.5f, w, h, s) }
        } else if (!custom.isNullOrBlank()) {
            runCatching {
                val json = JSONObject(custom)
                slots.values.forEach { slot ->
                    if (!slot.visible) return@forEach
                    val o = json.optJSONObject(slot.control.id) ?: return@forEach
                    applyPlacement(slot, o.optDouble("x", -1.0).toFloat(), o.optDouble("y", -1.0).toFloat(),
                        o.optDouble("s", 1.0).toFloat(), o.optBoolean("h", false), w, h, s)
                }
            }
        }
        slots.values.forEach { updateRect(it) }
    }

    private fun applyPlacement(slot: Slot, fx: Float, fy: Float, scale: Float, hidden: Boolean, w: Float, h: Float, size: Float) {
        if (!slot.visible) return
        if (fx in 0f..1f && fy in 0f..1f) { slot.cx = fx * w; slot.cy = fy * h }
        slot.scale = (scale.coerceIn(MIN_SCALE, MAX_SCALE)) * size
        slot.hidden = hidden
    }

    private fun updateRect(slot: Slot) {
        val hw = dp(slot.control.wDp) * slot.scale / 2f
        val hh = dp(slot.control.hDp) * slot.scale / 2f
        // Keep every control fully on screen.
        slot.cx = slot.cx.coerceIn(hw, max(hw, width - hw))
        slot.cy = slot.cy.coerceIn(hh, max(hh, height - hh))
        slot.rect.set(slot.cx - hw, slot.cy - hh, slot.cx + hw, slot.cy + hh)
    }

    // ================================================================= touch

    private fun hit(x: Float, y: Float, filter: (Control) -> Boolean = { true }): Control? {
        var best: Control? = null
        var bestDist = Float.MAX_VALUE
        val slop = dp(10f)
        for (slot in slots.values) {
            if (!slot.visible || slot.hidden || !filter(slot.control)) continue
            val r = slot.rect
            if (x < r.left - slop || x > r.right + slop || y < r.top - slop || y > r.bottom + slop) continue
            if (slot.control.round || slot.control == Control.DPAD) {
                val radius = r.width() / 2f + slop
                if (hypot(x - slot.cx, y - slot.cy) > radius) continue
            }
            val d = hypot(x - slot.cx, y - slot.cy) / max(r.width(), 1f)
            if (d < bestDist) { bestDist = d; best = slot.control }
        }
        return best
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(event)
        if (editing) return onEditTouch(event)
        wake()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                fingerDown(event.getPointerId(i), event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) fingerMove(event.getPointerId(i), event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val i = event.actionIndex
                fingerUp(event.getPointerId(i), event.getX(i), event.getY(i), cancelled = false)
            }
            MotionEvent.ACTION_UP -> {
                val i = event.actionIndex
                fingerUp(event.getPointerId(i), event.getX(i), event.getY(i), cancelled = false)
                // A gesture ends with every finger up: nothing may stay held.
                fingers.keys.toList().forEach { fingerUp(it, -1f, -1f, cancelled = true) }
            }
            MotionEvent.ACTION_CANCEL -> fingers.keys.toList().forEach { fingerUp(it, -1f, -1f, cancelled = true) }
        }
        return true
    }

    private fun fingerDown(id: Int, x: Float, y: Float) {
        fingers[id]?.let { fingerUp(id, x, y, cancelled = true) }
        val f = Finger().also { it.generation = inputGeneration }
        fingers[id] = f
        val c = hit(x, y)
        when {
            c == Control.DPAD && dpadPointer == MotionEvent.INVALID_POINTER_ID -> {
                f.owner = Owner.DPAD
                dpadPointer = id
                updateDpad(x, y)
            }
            c != null && c != Control.DPAD && c.extra -> {
                f.owner = Owner.EXTRA; f.control = c; f.origin = c
                press(c, true)
                host?.padAction(c, true, true)
            }
            c != null && c != Control.DPAD -> {
                f.owner = Owner.BUTTON; f.control = c; f.origin = c
                press(c, true)
                host?.padKey(c.key, true)
            }
            c == null && screenPointer == MotionEvent.INVALID_POINTER_ID && host?.padScreenTouch(x, y, true) == true -> {
                f.owner = Owner.SCREEN
                screenPointer = id
            }
        }
    }

    private fun fingerMove(id: Int, x: Float, y: Float) {
        val f = fingers[id] ?: return
        if (f.generation != inputGeneration) return
        when (f.owner) {
            Owner.DPAD -> updateDpad(x, y)
            Owner.SCREEN -> host?.padScreenTouch(x, y, true)
            Owner.BUTTON -> {
                // A finger may roll from one face button onto another (A -> B),
                // or off a button and back; shoulders and Start/Select stay put.
                val current = f.control
                val origin = f.origin ?: return
                val next = if (origin.face) hit(x, y) { it.face } ?: current?.takeIf { near(it, x, y) }
                           else origin.takeIf { near(it, x, y) }
                if (next != current) {
                    current?.let { press(it, false); host?.padKey(it.key, false) }
                    next?.let { press(it, true); host?.padKey(it.key, true) }
                    f.control = next
                }
            }
            else -> Unit
        }
    }

    private fun fingerUp(id: Int, x: Float, y: Float, cancelled: Boolean) {
        val f = fingers.remove(id) ?: return
        if (f.generation != inputGeneration) return
        when (f.owner) {
            Owner.DPAD -> { dpadPointer = MotionEvent.INVALID_POINTER_ID; setDpadMask(0) }
            Owner.SCREEN -> { screenPointer = MotionEvent.INVALID_POINTER_ID; host?.padScreenTouch(x, y, false) }
            Owner.BUTTON -> f.control?.let { press(it, false); host?.padKey(it.key, false) }
            Owner.EXTRA -> f.control?.let {
                press(it, false)
                host?.padAction(it, false, !cancelled && near(it, x, y))
            }
            Owner.NONE -> Unit
        }
    }

    private fun near(c: Control, x: Float, y: Float): Boolean {
        val r = slots.getValue(c).rect
        val slop = dp(18f)
        return x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop
    }

    private fun press(c: Control, down: Boolean) {
        val i = c.ordinal
        pressCount[i] = (pressCount[i] + if (down) 1 else -1).coerceAtLeast(0)
        invalidate()
    }

    private fun updateDpad(x: Float, y: Float) {
        val slot = slots.getValue(Control.DPAD)
        val radius = (slot.rect.width() / 2f).coerceAtLeast(1f)
        val nx = (x - slot.cx) / radius
        val ny = (y - slot.cy) / radius
        val ax = abs(nx)
        val ay = abs(ny)
        // Dead zone with hysteresis: 15% to enter, 10% to let go.
        val dead = if (dpadMask == 0) 0.15f else 0.10f
        if (hypot(nx, ny) < dead) { setDpadMask(0); return }
        var next = 0
        if (config.eightWay) {
            // Diagonal hysteresis: enter at 0.44, stay down to 0.35.
            val wasDiagonal = dpadMask != 0 && (dpadMask and (dpadMask - 1)) != 0
            val diagonal = min(ax, ay) / max(max(ax, ay), 0.0001f) >= if (wasDiagonal) 0.35f else 0.44f
            if (diagonal || ax > ay) next = next or (1 shl if (nx < 0) MainActivity.KEY_LEFT else MainActivity.KEY_RIGHT)
            if (diagonal || ay >= ax) next = next or (1 shl if (ny < 0) MainActivity.KEY_UP else MainActivity.KEY_DOWN)
        } else {
            next = if (ax > ay) 1 shl (if (nx < 0) MainActivity.KEY_LEFT else MainActivity.KEY_RIGHT)
                   else 1 shl (if (ny < 0) MainActivity.KEY_UP else MainActivity.KEY_DOWN)
        }
        setDpadMask(next)
    }

    private fun setDpadMask(next: Int) {
        if (next == dpadMask) return
        val previous = dpadMask
        host?.padDpadChanged(previous, next)
        for (key in intArrayOf(MainActivity.KEY_UP, MainActivity.KEY_DOWN, MainActivity.KEY_LEFT, MainActivity.KEY_RIGHT)) {
            val bit = 1 shl key
            if ((previous and bit) != (next and bit)) host?.padKey(key, next and bit != 0)
        }
        dpadMask = next
        invalidate()
    }

    // ============================================================ fade idle

    private fun wake() {
        if (!config.fadeIdle) return
        fadeAnimator?.cancel()
        if (fade != 1f) { fade = 1f; invalidate() }
        scheduleFade()
    }

    private fun scheduleFade() {
        removeCallbacks(fadeRunnable)
        if (config.fadeIdle && !editing) postDelayed(fadeRunnable, FADE_AFTER_MS)
    }

    private fun animateFade(target: Float) {
        fadeAnimator?.cancel()
        fadeAnimator = ValueAnimator.ofFloat(fade, target).apply {
            duration = 450
            interpolator = DecelerateInterpolator()
            addUpdateListener { fade = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); scheduleFade() }
    override fun onDetachedFromWindow() {
        removeCallbacks(fadeRunnable)
        fadeAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    // =============================================================== editor

    private fun onEditTouch(event: MotionEvent): Boolean {
        val i = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.getX(i); val y = event.getY(i)
                when {
                    toolDone.contains(x, y) -> { finishEditing(save = true); return true }
                    toolReset.contains(x, y) -> { edits.clear(); selected = null; resetEditsToPreset(); return true }
                    toolHide.contains(x, y) -> {
                        selected?.let { c -> edits[c]?.let { it[3] = if (it[3] > 0.5f) 0f else 1f } }
                        relayout(); invalidate(); return true
                    }
                }
                val sel = selected?.let { slots.getValue(it) }
                if (sel != null && hypot(x - sel.rect.right, y - sel.rect.bottom) < dp(26f)) {
                    dragMode = 2
                } else {
                    val c = hitAny(x, y)
                    selected = c
                    dragMode = if (c != null) 1 else 0
                    c?.let { val s = slots.getValue(it); dragDx = s.cx - x; dragDy = s.cy - y }
                }
                dragPointer = event.getPointerId(i)
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (selected != null && event.pointerCount == 2) {
                    pinchStart = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1)).coerceAtLeast(1f)
                    pinchScale = edits[selected!!]?.get(2) ?: 1f
                    dragMode = 3
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val c = selected ?: return true
                val v = edits[c] ?: return true
                val slot = slots.getValue(c)
                when (dragMode) {
                    1 -> {
                        val p = event.findPointerIndex(dragPointer).takeIf { it >= 0 } ?: return true
                        v[0] = ((event.getX(p) + dragDx) / width).coerceIn(0f, 1f)
                        v[1] = ((event.getY(p) + dragDy) / height).coerceIn(0f, 1f)
                    }
                    2 -> {
                        val p = event.findPointerIndex(dragPointer).takeIf { it >= 0 } ?: return true
                        val base = hypot(dp(c.wDp) / 2f, dp(c.hDp) / 2f) * sizeScale()
                        val now = hypot(event.getX(p) - slot.cx, event.getY(p) - slot.cy)
                        v[2] = (now / base).coerceIn(MIN_SCALE, MAX_SCALE)
                    }
                    3 -> if (event.pointerCount >= 2) {
                        val d = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                        v[2] = (pinchScale * d / pinchStart).coerceIn(MIN_SCALE, MAX_SCALE)
                    }
                }
                relayout()
                // Write the clamped position back so the saved layout matches what is drawn.
                v[0] = slot.cx / width; v[1] = slot.cy / height
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragMode = 0; dragPointer = MotionEvent.INVALID_POINTER_ID }
            MotionEvent.ACTION_POINTER_UP -> if (dragMode == 3) dragMode = 0
        }
        return true
    }

    private fun hitAny(x: Float, y: Float): Control? {
        var best: Control? = null
        var bestDist = Float.MAX_VALUE
        for (slot in slots.values) {
            if (!slot.visible) continue
            val r = slot.rect
            if (x < r.left - dp(8f) || x > r.right + dp(8f) || y < r.top - dp(8f) || y > r.bottom + dp(8f)) continue
            val d = hypot(x - slot.cx, y - slot.cy)
            if (d < bestDist) { bestDist = d; best = slot.control }
        }
        return best
    }

    private fun resetEditsToPreset() {
        val wasEditing = editing
        editing = false
        val savedPortrait = config.customPortrait
        val savedLandscape = config.customLandscape
        config = if (editPortrait) config.copy(customPortrait = "") else config.copy(customLandscape = "")
        relayout()
        slots.values.forEach { s ->
            if (s.visible) edits[s.control] = floatArrayOf(s.cx / width, s.cy / height, s.scale / sizeScale(), 0f)
        }
        config = config.copy(customPortrait = savedPortrait, customLandscape = savedLandscape)
        editing = wasEditing
        relayout()
        invalidate()
    }

    // ================================================================== draw

    override fun onDraw(canvas: Canvas) {
        val alpha = if (editing) 1f else config.opacity.coerceIn(0.25f, 1f) * fade
        if (editing) drawEditorBackdrop(canvas)
        for (c in drawOrder) {
            val slot = slots.getValue(c)
            if (!slot.visible) continue
            if (slot.hidden && !editing) continue
            val a = if (slot.hidden) 0.35f else alpha
            if (c == Control.DPAD) drawDpad(canvas, slot, a) else drawButton(canvas, slot, a)
            if (editing) drawEditFrame(canvas, slot)
        }
        if (editing) drawToolbar(canvas)
    }

    private fun lookColors(pressed: Boolean, accent: Boolean): IntArray {
        // fill, edge, ink
        return when (config.look) {
            "solid" -> intArrayOf(
                if (pressed) 0xFFD97757.toInt() else 0xF02A2926.toInt(),
                if (pressed) 0xFFD97757.toInt() else 0xFF4A4843.toInt(),
                0xFFF3F1EC.toInt())
            "outline" -> intArrayOf(
                if (pressed) 0x66FFFFFF else 0x00000000,
                0xE6FFFFFF.toInt(),
                0xF2FFFFFF.toInt())
            else -> intArrayOf( // glass
                if (pressed) 0x73FFFFFF else if (accent) 0x33FFFFFF else 0x26FFFFFF,
                0x8CFFFFFF.toInt(),
                0xF2FFFFFF.toInt())
        }
    }

    private fun withAlpha(color: Int, a: Float): Int =
        Color.argb((Color.alpha(color) * a).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun drawButton(canvas: Canvas, slot: Slot, a: Float) {
        val c = slot.control
        val pressed = pressCount[c.ordinal] > 0 || (c == Control.SPEED && config.speedActive)
        val colors = lookColors(pressed, c.face)
        val r = slot.rect
        val radius = if (c.round) r.width() / 2f else r.height() / 2f
        fill.color = withAlpha(colors[0], a)
        stroke.color = withAlpha(colors[1], a)
        stroke.strokeWidth = dp(1.4f)
        val shadowed = config.look != "outline"
        if (shadowed) {
            fill.setShadowLayer(dp(6f), 0f, dp(2f), withAlpha(0x40000000, a))
        }
        canvas.drawRoundRect(r, radius, radius, fill)
        fill.clearShadowLayer()
        canvas.drawRoundRect(r, radius, radius, stroke)

        val ink = withAlpha(colors[2], a)
        if (c.extra) {
            drawIcon(canvas, c, slot.cx, slot.cy, r.width() * 0.42f, ink)
        } else {
            text.color = ink
            text.textSize = when {
                c.face -> r.height() * 0.40f
                c == Control.L || c == Control.R -> r.height() * 0.46f
                else -> r.height() * 0.40f
            }
            text.letterSpacing = if (c == Control.START || c == Control.SELECT) 0.08f else 0f
            canvas.drawText(c.label, slot.cx, slot.cy - (text.descent() + text.ascent()) / 2f, text)
        }
    }

    private fun drawDpad(canvas: Canvas, slot: Slot, a: Float) {
        val r = slot.rect
        val cx = slot.cx; val cy = slot.cy
        val arm = r.width() / 2f
        val t = arm * 0.66f
        val corner = t * 0.55f
        val colors = lookColors(false, false)
        val pressedColors = lookColors(true, false)

        // The cross, as one path so a see-through look has no overlap seam.
        // Rebuilt only when the D-pad moves or resizes.
        val h = t * 0.7f // half thickness of each arm
        if (dpadPathKey[0] != cx || dpadPathKey[1] != cy || dpadPathKey[2] != arm) {
            dpadPathKey[0] = cx; dpadPathKey[1] = cy; dpadPathKey[2] = arm
            path.reset()
            tmp.set(cx - arm, cy - h, cx + arm, cy + h)
            path.addRoundRect(tmp, corner, corner, Path.Direction.CW)
            vertPath.reset()
            tmp.set(cx - h, cy - arm, cx + h, cy + arm)
            vertPath.addRoundRect(tmp, corner, corner, Path.Direction.CW)
            path.op(vertPath, Path.Op.UNION)
        }

        fill.color = withAlpha(colors[0], a)
        if (config.look != "outline") fill.setShadowLayer(dp(6f), 0f, dp(2f), withAlpha(0x40000000, a))
        canvas.drawPath(path, fill)
        fill.clearShadowLayer()

        // Pressed arms.
        fill.color = withAlpha(pressedColors[0], a)
        fun arm(key: Int, l: Float, tp: Float, rt: Float, b: Float) {
            if (dpadMask and (1 shl key) == 0) return
            canvas.save()
            canvas.clipRect(l, tp, rt, b)
            canvas.drawPath(path, fill)
            canvas.restore()
        }
        arm(MainActivity.KEY_UP, cx - h, cy - arm, cx + h, cy - h * 0.3f)
        arm(MainActivity.KEY_DOWN, cx - h, cy + h * 0.3f, cx + h, cy + arm)
        arm(MainActivity.KEY_LEFT, cx - arm, cy - h, cx - h * 0.3f, cy + h)
        arm(MainActivity.KEY_RIGHT, cx + h * 0.3f, cy - h, cx + arm, cy + h)

        stroke.color = withAlpha(colors[1], a)
        stroke.strokeWidth = dp(1.4f)
        canvas.drawPath(path, stroke)

        // Arrow heads.
        fill.color = withAlpha(colors[2], a * 0.9f)
        val tip = arm * 0.80f
        val back = arm * 0.56f
        val wing = h * 0.42f
        fun tri(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            triPath.reset(); triPath.moveTo(x1, y1); triPath.lineTo(x2, y2); triPath.lineTo(x3, y3); triPath.close()
            canvas.drawPath(triPath, fill)
        }
        tri(cx, cy - tip, cx - wing, cy - back, cx + wing, cy - back)
        tri(cx, cy + tip, cx - wing, cy + back, cx + wing, cy + back)
        tri(cx - tip, cy, cx - back, cy - wing, cx - back, cy + wing)
        tri(cx + tip, cy, cx + back, cy - wing, cx + back, cy + wing)
    }

    /** Small line icons in the Lucide manner (stroke, round caps). */
    private fun drawIcon(canvas: Canvas, c: Control, cx: Float, cy: Float, size: Float, ink: Int) {
        icon.color = ink
        icon.strokeWidth = max(dp(1.8f), size * 0.11f)
        val u = size / 2f
        iconPath.reset()
        when (c) {
            Control.MENU -> {
                for (dy in floatArrayOf(-0.55f, 0f, 0.55f)) canvas.drawLine(cx - u * 0.8f, cy + dy * u, cx + u * 0.8f, cy + dy * u, icon)
            }
            Control.SPEED -> {
                iconPath.moveTo(cx - u * 0.9f, cy - u * 0.6f); iconPath.lineTo(cx - u * 0.05f, cy); iconPath.lineTo(cx - u * 0.9f, cy + u * 0.6f); iconPath.close()
                iconPath.moveTo(cx + u * 0.05f, cy - u * 0.6f); iconPath.lineTo(cx + u * 0.9f, cy); iconPath.lineTo(cx + u * 0.05f, cy + u * 0.6f); iconPath.close()
                canvas.drawPath(iconPath, icon)
            }
            Control.QUICK_SAVE, Control.QUICK_LOAD -> {
                // A tray with an arrow into it (save) or out of it (load).
                iconPath.moveTo(cx - u * 0.85f, cy + u * 0.15f); iconPath.lineTo(cx - u * 0.85f, cy + u * 0.8f)
                iconPath.lineTo(cx + u * 0.85f, cy + u * 0.8f); iconPath.lineTo(cx + u * 0.85f, cy + u * 0.15f)
                canvas.drawPath(iconPath, icon)
                canvas.drawLine(cx, cy - u * 0.85f, cx, cy + u * 0.35f, icon)
                val (y0, y1) = if (c == Control.QUICK_SAVE) cy + u * 0.35f to cy - u * 0.05f else cy - u * 0.85f to cy - u * 0.45f
                canvas.drawLine(cx, y0, cx - u * 0.4f, y1, icon)
                canvas.drawLine(cx, y0, cx + u * 0.4f, y1, icon)
            }
            Control.SCREENSHOT -> {
                tmp.set(cx - u * 0.9f, cy - u * 0.55f, cx + u * 0.9f, cy + u * 0.75f)
                canvas.drawRoundRect(tmp, u * 0.2f, u * 0.2f, icon)
                canvas.drawCircle(cx, cy + u * 0.1f, u * 0.32f, icon)
                canvas.drawLine(cx - u * 0.3f, cy - u * 0.75f, cx + u * 0.3f, cy - u * 0.75f, icon)
            }
            else -> Unit
        }
    }

    private fun drawEditorBackdrop(canvas: Canvas) {
        fill.color = 0x59000000
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        // A faint grid so controls can be lined up.
        stroke.color = 0x14FFFFFF
        stroke.strokeWidth = 1f
        val step = dp(24f)
        var x = step
        while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), stroke); x += step }
        var y = step
        while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, stroke); y += step }
    }

    private fun drawEditFrame(canvas: Canvas, slot: Slot) {
        val sel = slot.control == selected
        stroke.color = if (sel) 0xFFD97757.toInt() else 0x80FFFFFF.toInt()
        stroke.strokeWidth = dp(if (sel) 2f else 1f)
        stroke.pathEffect = if (sel) null else dash
        tmp.set(slot.rect); tmp.inset(-dp(5f), -dp(5f))
        canvas.drawRoundRect(tmp, dp(12f), dp(12f), stroke)
        stroke.pathEffect = null
        if (slot.hidden) {
            stroke.color = 0xB3FFFFFF.toInt()
            canvas.drawLine(tmp.left, tmp.bottom, tmp.right, tmp.top, stroke)
        }
        if (sel) {
            fill.color = 0xFFD97757.toInt()
            canvas.drawCircle(tmp.right, tmp.bottom, dp(10f), fill)
            fill.color = Color.WHITE
            canvas.drawCircle(tmp.right, tmp.bottom, dp(3.5f), fill)
        }
    }

    private fun drawToolbar(canvas: Canvas) {
        val bh = dp(48f)
        val pad = dp(6f)
        val labels = arrayOf("Reset", if (selected?.let { edits[it]?.get(3) ?: 0f }?.let { it > 0.5f } == true) "Show" else "Hide", "Done")
        text.textSize = dp(15f)
        text.letterSpacing = 0f
        val widths = labels.map { text.measureText(it) + dp(32f) }
        val total = widths.sum() + pad * 2 + dp(4f) * (labels.size - 1)
        val top = dp(14f)
        toolbar.set(width / 2f - total / 2f, top, width / 2f + total / 2f, top + bh + pad * 2)
        fill.color = 0xF2262522.toInt()
        fill.setShadowLayer(dp(12f), 0f, dp(4f), 0x55000000)
        canvas.drawRoundRect(toolbar, toolbar.height() / 2f, toolbar.height() / 2f, fill)
        fill.clearShadowLayer()
        var x = toolbar.left + pad
        val rects = arrayOf(toolReset, toolHide, toolDone)
        labels.forEachIndexed { i, label ->
            rects[i].set(x, top + pad, x + widths[i], top + pad + bh)
            val enabled = i != 1 || selected != null
            if (i == 2) {
                fill.color = 0xFFD97757.toInt()
                canvas.drawRoundRect(rects[i], bh / 2f, bh / 2f, fill)
            }
            text.color = if (enabled) 0xFFF3F1EC.toInt() else 0x66F3F1EC
            canvas.drawText(label, rects[i].centerX(), rects[i].centerY() - (text.descent() + text.ascent()) / 2f, text)
            x += widths[i] + dp(4f)
        }
        if (selected == null) toolHide.setEmpty()
        // Hint under the toolbar.
        text.textSize = dp(13f)
        text.color = 0xCCFFFFFF.toInt()
        val hint = if (selected == null) "Tap a button to move it" else "Drag to move · drag the dot or pinch to resize"
        canvas.drawText(hint, width / 2f, toolbar.bottom + dp(22f), text)
    }

    companion object {
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 2f
        const val IDLE_ALPHA = 0.18f
        const val FADE_AFTER_MS = 4000L
    }
}
