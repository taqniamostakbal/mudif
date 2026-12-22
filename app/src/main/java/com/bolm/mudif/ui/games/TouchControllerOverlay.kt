package com.bolm.mudif.ui.games

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.bolm.mudif.R
import com.bolm.mudif.engine.ControlProfiles
import com.bolm.mudif.engine.XKeyInjector
import kotlin.math.hypot
import kotlin.math.min

/**
 * Mudif touch gamepad, layout from the owner's reference image
 * (LT/LB + windows circle top-left, menu + RB/RT top-right, big
 * L stick bottom-left, separate D-pad circles, R stick bottom
 * right, ABXY diamond, dot + ellipsis bottom-center, edit bar
 * Drag to move / Reset / Cancel / Save), identity fully Mudif:
 * purple #593BFE, Cairo, dark transparent glass, soft shadow.
 *
 * Feel: press shrinks and fills purple with a haptic pulse,
 * sticks move with smooth physics and spring back with overshoot,
 * LT/RT fill progressively while held, D-pad tilts toward the
 * pressed direction, ABXY pulse on press, open/close fade+scale.
 * Real multitouch: every control tracks its own pointer.
 *
 * Input truth: held keys + mouse through XKeyInjector XTEST.
 * Keyboard+mouse emulation, not a virtual /dev/uinput gamepad
 * (no root); mapping is the driving-style keyboard layout.
 */
class TouchControllerOverlay(
    private val context: Context,
    initialMapping: ControlProfiles.Mapping =
        ControlProfiles.defaults(ControlProfiles.ProfileId.GENERIC),
    private val onMappingChanged: (ControlProfiles.Mapping) -> Unit = {}
) {
    private var mapping: ControlProfiles.Mapping = initialMapping
    private val tracker = ControlProfiles.InputTracker(initialMapping)

    private fun send(events: List<ControlProfiles.InputTracker.Event>) {
        for (event in events) when (event) {
            is ControlProfiles.InputTracker.Event.KeyDown ->
                XKeyInjector.keyDown(event.name)
            is ControlProfiles.InputTracker.Event.KeyUp ->
                XKeyInjector.keyUp(event.name)
            is ControlProfiles.InputTracker.Event.MouseDown ->
                XKeyInjector.mouseDown(event.button)
            is ControlProfiles.InputTracker.Event.MouseUp ->
                XKeyInjector.mouseUp(event.button)
        }
    }

    private fun applyMapping(next: ControlProfiles.Mapping, persist: Boolean) {
        send(tracker.setMapping(next))
        mapping = next
        if (persist) onMappingChanged(next)
    }
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("mudif-touch-pad", Context.MODE_PRIVATE)
    private var root: FrameLayout? = null
    private var padLayer: FrameLayout? = null
    private var keyboardLayer: LinearLayout? = null
    private var settingsPanel: LinearLayout? = null
    private var editBar: LinearLayout? = null
    private var keyboardMode = false
    private var editMode = false
    private var preEditPositions: Map<String, Pair<Float, Float>> = emptyMap()

    private val cairo: Typeface? by lazy {
        try { ResourcesCompat.getFont(context, R.font.cairo) } catch (_: Exception) { null }
    }

    private val opacity: Float get() = prefs.getInt("opacity", 88) / 100f
    private val scale: Float get() = prefs.getInt("scale", 100) / 100f

    /** One placed control: center as screen fraction (reference
     *  image 1280x720), size in dp, view rebuilt on show. */
    private class Placed(
        val id: String,
        var cx: Float,
        var cy: Float,
        val wDp: Int,
        val hDp: Int,
        val view: View
    )

    private val placed = LinkedHashMap<String, Placed>()

    private fun defaultPositions(): Map<String, Pair<Float, Float>> = mapOf(
        "lt" to (0.121f to 0.100f), "lb" to (0.219f to 0.100f),
        "windows" to (0.323f to 0.100f),
        "menu" to (0.677f to 0.100f),
        "rb" to (0.781f to 0.100f), "rt" to (0.879f to 0.100f),
        "lstick" to (0.170f to 0.607f),
        "dpad-up" to (0.303f to 0.642f), "dpad-left" to (0.241f to 0.772f),
        "dpad-right" to (0.368f to 0.772f), "dpad-down" to (0.303f to 0.901f),
        "rstick" to (0.689f to 0.775f),
        "btn-y" to (0.832f to 0.500f), "btn-x" to (0.773f to 0.607f),
        "btn-b" to (0.892f to 0.607f), "btn-a" to (0.832f to 0.714f),
        "dot" to (0.466f to 0.896f), "ellipsis" to (0.535f to 0.896f),
        "l3" to (0.170f to 0.815f), "r3" to (0.689f to 0.583f)
    )

    private fun loadPositions(): MutableMap<String, Pair<Float, Float>> {
        val out = defaultPositions().toMutableMap()
        for (id in out.keys) {
            val raw = prefs.getString("pos-$id", null) ?: continue
            val parts = raw.split(',')
            val x = parts.getOrNull(0)?.toFloatOrNull()
            val y = parts.getOrNull(1)?.toFloatOrNull()
            if (x != null && y != null) out[id] = x.coerceIn(0.02f, 0.98f) to y.coerceIn(0.03f, 0.97f)
        }
        return out
    }

    private fun savePositions() {
        val editor = prefs.edit()
        for ((id, p) in placed) {
            editor.putString("pos-$id", "${p.cx},${p.cy}")
        }
        editor.apply()
    }

    fun canDraw(): Boolean =
        Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(context)

    fun show() {
        if (root != null || !canDraw()) return
        val view = buildRoot()
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try {
            wm.addView(view, params)
            root = view
            // Open: fade + scale from 0.96, decelerate.
            padLayer?.apply {
                alpha = 0f
                scaleX = 0.96f; scaleY = 0.96f
                animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220).setInterpolator(DecelerateInterpolator()).start()
            }
        } catch (_: Exception) {
            root = null
        }
    }

    fun hide() {
        releaseAll()
        val view = root ?: return
        root = null
        padLayer?.animate()?.alpha(0f)?.scaleX(0.96f)?.scaleY(0.96f)
            ?.setDuration(160)?.withEndAction {
                try { wm.removeView(view) } catch (_: Exception) { }
            }?.start() ?: try { wm.removeView(view) } catch (_: Exception) { }
        padLayer = null
        keyboardLayer = null
        settingsPanel = null
        editBar = null
        placed.clear()
        editMode = false
    }

    val isShown: Boolean get() = root != null

    // ---------- identity ----------

    private val purple = Color.parseColor("#593BFE")
    private val purpleLight = Color.parseColor("#B9A8FF")
    private val glassFill = Color.argb(92, 16, 12, 38)
    private val glassFillPressed = Color.argb(235, 89, 59, 254)

    private fun glassBg(pressed: Boolean, pill: Boolean, fillFraction: Float = -1f): GradientDrawable {
        // LT/RT progressive fill: a clipped purple layer grows
        // from the bottom while held (fillFraction 0..1).
        if (fillFraction >= 0f) {
            return GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb((90 + fillFraction * 150).toInt(), 89, 59, 254))
                setStroke(dp(1) + 1, purpleLight)
            }
        }
        return GradientDrawable().apply {
            if (pill) cornerRadius = dp(16).toFloat() else shape = GradientDrawable.OVAL
            setColor(if (pressed) glassFillPressed else glassFill)
            setStroke(dp(1) + 1, if (pressed) Color.WHITE else purpleLight)
        }
    }

    private fun haptic() {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                    as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator?.vibrate(VibrationEffect.createOneShot(16, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION") vibrator?.vibrate(16)
            }
        } catch (_: Exception) { }
    }

    // ---------- controls ----------

    private fun labelView(label: String, pill: Boolean, textSp: Float): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E9E4FF"))
            textSize = textSp
            typeface = cairo
            background = glassBg(false, pill)
            alpha = opacity
            elevation = dp(6).toFloat()
            contentDescription = label
        }

    /**
     * Held control with Mudif press feel. In edit mode the same
     * touch drags the control instead of firing it.
     */
    private fun holdButton(
        id: String, label: String, pill: Boolean = false, textSp: Float = 17f,
        progressive: Boolean = false, tilt: Pair<Float, Float>? = null,
        pulse: Boolean = false,
        onDown: () -> Unit, onUp: () -> Unit
    ): TextView {
        val view = labelView(label, pill, textSp)
        val pointers = HashSet<Int>()
        var fillAnimator: ValueAnimator? = null
        view.setOnTouchListener { v, event ->
            if (editMode) return@setOnTouchListener dragInEdit(id, v, event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val pid = event.getPointerId(event.actionIndex)
                    if (pointers.add(pid) && pointers.size == 1) {
                        haptic()
                        if (progressive) {
                            fillAnimator?.cancel()
                            fillAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                                duration = 260
                                interpolator = DecelerateInterpolator()
                                addUpdateListener {
                                    v.background = glassBg(false, pill, it.animatedValue as Float)
                                }
                                start()
                            }
                        } else {
                            v.background = glassBg(true, pill)
                        }
                        val shrink = if (pulse) 0.88f else 0.92f
                        v.animate().scaleX(shrink).scaleY(shrink).setDuration(70).start()
                        if (tilt != null) {
                            v.animate().rotationX(tilt.second).rotationY(tilt.first)
                                .setDuration(90).start()
                        }
                        if (pulse) {
                            v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(70)
                                .withEndAction {
                                    if (pointers.isNotEmpty()) {
                                        v.animate().scaleX(0.94f).scaleY(0.94f)
                                            .setDuration(110)
                                            .setInterpolator(OvershootInterpolator(2f)).start()
                                    }
                                }.start()
                        }
                        onDown()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP,
                MotionEvent.ACTION_CANCEL -> {
                    val pid = if (event.actionMasked == MotionEvent.ACTION_CANCEL) -1
                    else event.getPointerId(event.actionIndex)
                    if (pid == -1) pointers.clear() else pointers.remove(pid)
                    if (pointers.isEmpty()) {
                        fillAnimator?.cancel()
                        v.background = glassBg(false, pill)
                        v.animate().scaleX(1f).scaleY(1f).rotationX(0f).rotationY(0f)
                            .setDuration(140).setInterpolator(OvershootInterpolator(1.6f)).start()
                        onUp()
                    }
                    true
                }
                else -> true
            }
        }
        return view
    }

    /** Pad button bound through the per-game mapping + tracker:
     *  press/release emit exactly one XTEST down/up pair. */
    private fun controlButton(
        id: String, label: String, control: ControlProfiles.Control,
        pill: Boolean = false, textSp: Float = 17f,
        progressive: Boolean = false,
        tilt: Pair<Float, Float>? = null, pulse: Boolean = false
    ) = holdButton(id, label, pill, textSp, progressive = progressive,
        tilt = tilt, pulse = pulse,
        onDown = { send(tracker.press(control)) },
        onUp = { send(tracker.release(control)) })

    private val heldKeyboardKeys = HashSet<String>()
    private fun keyButton(
        id: String, label: String, key: String, pill: Boolean = false,
        textSp: Float = 17f, tilt: Pair<Float, Float>? = null, pulse: Boolean = false
    ) = holdButton(id, label, pill, textSp, tilt = tilt, pulse = pulse,
        onDown = {
            if (heldKeyboardKeys.add(key)) XKeyInjector.keyDown(key)
        },
        onUp = {
            if (heldKeyboardKeys.remove(key)) XKeyInjector.keyUp(key)
        })

    private fun tapButton(
        id: String, label: String, textSp: Float = 17f, onTap: () -> Unit
    ): TextView {
        val view = labelView(label, pill = false, textSp = textSp)
        view.setOnTouchListener { v, event ->
            if (editMode) return@setOnTouchListener dragInEdit(id, v, event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    haptic()
                    v.background = glassBg(true, false)
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(70).start()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.background = glassBg(false, false)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140)
                        .setInterpolator(OvershootInterpolator(1.8f)).start()
                    onTap()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.background = glassBg(false, false)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    true
                }
                else -> true
            }
        }
        return view
    }

    /** Drag in edit mode: moves the placed control, fraction
     *  positions update live; Save persists, Cancel restores. */
    private fun dragInEdit(id: String, view: View, event: MotionEvent): Boolean {
        val parent = padLayer ?: return true
        val item = placed[id] ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                haptic()
                view.animate().scaleX(1.08f).scaleY(1.08f).setDuration(90).start()
                view.elevation = dp(14).toFloat()
            }
            MotionEvent.ACTION_MOVE -> {
                val rawX = event.rawX
                val rawY = event.rawY
                if (parent.width > 0 && parent.height > 0) {
                    item.cx = (rawX / parent.width).coerceIn(0.02f, 0.98f)
                    item.cy = (rawY / parent.height).coerceIn(0.03f, 0.97f)
                    positionView(item)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_CANCEL -> {
                view.animate().scaleX(1f).scaleY(1f).setDuration(140)
                    .setInterpolator(OvershootInterpolator(1.8f)).start()
                view.elevation = dp(6).toFloat()
            }
        }
        return true
    }

    /** Analog stick with spring physics: knob follows with
     *  smoothing, returns with overshoot. Label L/R in knob. */
    private inner class StickView(
        private val id: String,
        private val label: String,
        private val isCamera: Boolean,
        private val onKeys: (Set<String>) -> Unit
    ) : View(context) {
        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = glassFill
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purpleLight
            style = Paint.Style.STROKE
            strokeWidth = dp(1).toFloat() + 1f
        }
        private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 89, 59, 254)
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E9E4FF")
            textAlign = Paint.Align.CENTER
            textSize = dp(17).toFloat()
            typeface = cairo
        }
        private var knobX = 0f
        private var knobY = 0f
        private var targetX = 0f
        private var targetY = 0f
        private var activePointer = -1
        private var lastKeys: Set<String> = emptySet()
        private var cameraTicker: Runnable? = null
        private var spring: ValueAnimator? = null
        private var smoothing: Runnable? = null

        init {
            alpha = opacity
            elevation = dp(6).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f - dp(3)
            canvas.drawCircle(cx, cy, r, basePaint)
            canvas.drawCircle(cx, cy, r, ringPaint)
            val knobR = r * 0.43f
            canvas.drawCircle(cx + knobX, cy + knobY, knobR, knobPaint)
            canvas.drawCircle(cx + knobX, cy + knobY, knobR, ringPaint)
            val textY = cy + knobY - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(label, cx + knobX, textY, textPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (editMode) return dragInEdit(id, this, event)
            val cx = width / 2f
            val cy = height / 2f
            val maxR = min(width, height) / 2f - dp(3)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (activePointer != -1) return true
                    activePointer = event.getPointerId(event.actionIndex)
                    spring?.cancel()
                    haptic()
                    setTarget(event.getX(event.actionIndex) - cx,
                        event.getY(event.actionIndex) - cy, maxR)
                    startSmoothing(maxR)
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = event.findPointerIndex(activePointer)
                    if (idx >= 0) setTarget(event.getX(idx) - cx, event.getY(idx) - cy, maxR)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP,
                MotionEvent.ACTION_CANCEL -> {
                    val pid = if (event.actionMasked == MotionEvent.ACTION_CANCEL) activePointer
                    else event.getPointerId(event.actionIndex)
                    if (pid == activePointer) reset()
                }
            }
            return true
        }

        private fun setTarget(dx: Float, dy: Float, maxR: Float) {
            val dist = hypot(dx, dy)
            val clamped = if (dist > maxR * 0.62f) (maxR * 0.62f) / dist else 1f
            targetX = dx * clamped
            targetY = dy * clamped
        }

        /** Smooth follow: knob eases toward the finger each frame. */
        private fun startSmoothing(maxR: Float) {
            smoothing?.let { removeCallbacks(it) }
            val tick = object : Runnable {
                override fun run() {
                    if (activePointer == -1) return
                    knobX += (targetX - knobX) * 0.45f
                    knobY += (targetY - knobY) * 0.45f
                    invalidate()
                    emit(maxR)
                    postDelayed(this, 16)
                }
            }
            smoothing = tick
            post(tick)
        }

        private fun emit(maxR: Float) {
            val nx = knobX / (maxR * 0.62f)
            val ny = knobY / (maxR * 0.62f)
            if (isCamera) {
                startCamera(nx, ny)
            } else {
                // Profile stick keys: up/left/down/right.
                val stick = mapping.leftStickKeys
                val keys = HashSet<String>()
                if (ny < -0.38f) keys += stick[0]
                if (ny > 0.38f) keys += stick[2]
                if (nx < -0.38f) keys += stick[1]
                if (nx > 0.38f) keys += stick[3]
                if (keys != lastKeys) {
                    lastKeys = keys
                    onKeys(keys)
                }
            }
        }

        private fun startCamera(nx: Float, ny: Float) {
            cameraTicker?.let { removeCallbacks(it) }
            if (hypot(nx, ny) < 0.18f) return
            val ticker = object : Runnable {
                override fun run() {
                    XKeyInjector.mouseMoveBy((nx * 26).toInt(), (ny * 26).toInt())
                    postDelayed(this, 33)
                }
            }
            cameraTicker = ticker
            post(ticker)
        }

        fun reset() {
            activePointer = -1
            smoothing?.let { removeCallbacks(it) }
            smoothing = null
            cameraTicker?.let { removeCallbacks(it) }
            cameraTicker = null
            if (lastKeys.isNotEmpty()) {
                lastKeys = emptySet()
                onKeys(emptySet())
            }
            // Spring back with overshoot, like a real stick.
            val startX = knobX
            val startY = knobY
            spring?.cancel()
            spring = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 320
                interpolator = OvershootInterpolator(2.2f)
                addUpdateListener {
                    val f = it.animatedValue as Float
                    knobX = startX * f
                    knobY = startY * f
                    invalidate()
                }
                start()
            }
        }
    }

    private fun setStickKeys(keys: Set<String>) {
        send(tracker.setStickKeys(keys))
    }

    /** Hide/stop/edit/keyboard-switch: tracker drains every held
     *  pad input, keyboard layer keys drain too. Nothing stuck. */
    private fun releaseAll() {
        send(tracker.releaseAll())
        for (k in heldKeyboardKeys.toList()) XKeyInjector.keyUp(k)
        heldKeyboardKeys.clear()
    }

    // ---------- layout (reference fractions) ----------

    private fun scaled(v: Int): Int = (v * scale).toInt().coerceAtLeast(28)

    private fun positionView(item: Placed) {
        val parent = padLayer ?: return
        if (parent.width == 0 || parent.height == 0) return
        val lp = item.view.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(dp(scaled(item.wDp)), dp(scaled(item.hDp)))
        lp.width = dp(scaled(item.wDp))
        lp.height = dp(scaled(item.hDp))
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = (item.cx * parent.width - lp.width / 2).toInt()
        lp.topMargin = (item.cy * parent.height - lp.height / 2).toInt()
        item.view.layoutParams = lp
    }

    private fun addPlaced(
        positions: Map<String, Pair<Float, Float>>,
        id: String, wDp: Int, hDp: Int, view: View
    ) {
        val (cx, cy) = positions[id] ?: (0.5f to 0.5f)
        val item = Placed(id, cx, cy, wDp, hDp, view)
        placed[id] = item
        padLayer?.addView(view)
    }

    private fun buildRoot(): FrameLayout {
        val rootView = FrameLayout(context)
        val pad = FrameLayout(context)
        padLayer = pad
        rootView.addView(pad, FrameLayout.LayoutParams(-1, -1))
        placed.clear()
        val pos = loadPositions()

        // Top row, reference: LT LB windows | menu RB RT.
        addPlaced(pos, "lt", 92, 50, controlButton("lt", "LT", ControlProfiles.Control.LT, pill = true, progressive = true))
        addPlaced(pos, "lb", 92, 50, controlButton("lb", "LB", ControlProfiles.Control.LB, pill = true))
        addPlaced(pos, "windows", 56, 56, tapButton("windows", "⧉", 20f) {
            toggleKeyboardMode()
        })
        addPlaced(pos, "menu", 56, 56, tapButton("menu", "☰", 20f) {
            settingsPanel?.visibility =
                if (settingsPanel?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        addPlaced(pos, "rb", 92, 50, controlButton("rb", "RB", ControlProfiles.Control.RB, pill = true))
        addPlaced(pos, "rt", 92, 50, controlButton("rt", "RT", ControlProfiles.Control.RT, pill = true, progressive = true))

        // Sticks + L3/R3 click buttons beside them.
        addPlaced(pos, "lstick", 150, 150,
            StickView("lstick", "L", isCamera = false) { setStickKeys(it) })
        addPlaced(pos, "rstick", 150, 150,
            StickView("rstick", "R", isCamera = true) { })
        addPlaced(pos, "l3", 44, 44, controlButton("l3", "L3", ControlProfiles.Control.L3, textSp = 13f))
        addPlaced(pos, "r3", 44, 44, controlButton("r3", "R3", ControlProfiles.Control.R3, textSp = 13f))

        // D-pad: four separate circles, tilt toward direction.
        addPlaced(pos, "dpad-up", 72, 72,
            controlButton("dpad-up", "▲", ControlProfiles.Control.DPAD_UP, tilt = 0f to -14f))
        addPlaced(pos, "dpad-left", 72, 72,
            controlButton("dpad-left", "◀", ControlProfiles.Control.DPAD_LEFT, tilt = -14f to 0f))
        addPlaced(pos, "dpad-right", 72, 72,
            controlButton("dpad-right", "▶", ControlProfiles.Control.DPAD_RIGHT, tilt = 14f to 0f))
        addPlaced(pos, "dpad-down", 72, 72,
            controlButton("dpad-down", "▼", ControlProfiles.Control.DPAD_DOWN, tilt = 0f to 14f))

        // ABXY diamond with press pulse.
        addPlaced(pos, "btn-y", 72, 72, controlButton("btn-y", "Y", ControlProfiles.Control.BTN_Y, pulse = true))
        addPlaced(pos, "btn-x", 72, 72, controlButton("btn-x", "X", ControlProfiles.Control.BTN_X, pulse = true))
        addPlaced(pos, "btn-b", 72, 72, controlButton("btn-b", "B", ControlProfiles.Control.BTN_B, pulse = true))
        addPlaced(pos, "btn-a", 72, 72, controlButton("btn-a", "A", ControlProfiles.Control.BTN_A, pulse = true))

        // Bottom center: dot = Start (Esc), ellipsis = Back (Tab)
        // + long-press opens settings. No dead buttons.
        addPlaced(pos, "dot", 56, 56, controlButton("dot", "●", ControlProfiles.Control.START, textSp = 13f))
        addPlaced(pos, "ellipsis", 56, 56, controlButton("ellipsis", "•••", ControlProfiles.Control.BACK, textSp = 14f))

        pad.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            for (item in placed.values) positionView(item)
        }

        val kb = buildKeyboardLayer()
        keyboardLayer = kb
        kb.visibility = View.GONE
        rootView.addView(kb)

        val settings = buildSettings(rootView)
        settingsPanel = settings
        settings.visibility = View.GONE
        rootView.addView(settings)

        val bar = buildEditBar()
        editBar = bar
        bar.visibility = View.GONE
        rootView.addView(bar)
        return rootView
    }

    private fun toggleKeyboardMode() {
        keyboardMode = !keyboardMode
        releaseAll()
        padLayer?.visibility = if (keyboardMode) View.GONE else View.VISIBLE
        keyboardLayer?.visibility = if (keyboardMode) View.VISIBLE else View.GONE
    }

    // ---------- edit mode ----------

    private fun enterEditMode() {
        preEditPositions = placed.mapValues { it.value.cx to it.value.cy }
        editMode = true
        releaseAll()
        settingsPanel?.visibility = View.GONE
        editBar?.apply {
            visibility = View.VISIBLE
            alpha = 0f
            translationY = dp(16).toFloat()
            animate().alpha(1f).translationY(0f).setDuration(200)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun exitEditMode(save: Boolean) {
        if (!save) {
            for ((id, p) in preEditPositions) {
                placed[id]?.let { it.cx = p.first; it.cy = p.second; positionView(it) }
            }
        } else {
            savePositions()
        }
        editMode = false
        editBar?.animate()?.alpha(0f)?.translationY(dp(16).toFloat())
            ?.setDuration(160)?.withEndAction { editBar?.visibility = View.GONE }?.start()
    }

    private fun buildEditBar(): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.argb(215, 16, 12, 38))
                setStroke(dp(1), purple)
            }
            elevation = dp(10).toFloat()
        }
        bar.addView(TextView(context).apply {
            text = "Drag to move"
            setTextColor(Color.parseColor("#CFC6FF"))
            textSize = 14f
            typeface = cairo
            setPadding(0, 0, dp(14), 0)
        })
        fun barButton(label: String, primary: Boolean, onTap: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = cairo
                setPadding(dp(18), dp(10), dp(18), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(if (primary) purple else Color.argb(160, 40, 34, 74))
                }
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(dp(4), 0, dp(4), 0)
                }
                setOnClickListener {
                    haptic()
                    animate().scaleX(0.94f).scaleY(0.94f).setDuration(70)
                        .withEndAction {
                            animate().scaleX(1f).scaleY(1f).setDuration(120)
                                .setInterpolator(OvershootInterpolator(1.8f)).start()
                        }.start()
                    onTap()
                }
            }
        bar.addView(barButton("Reset", false) {
            val defaults = defaultPositions()
            for ((id, p) in defaults) {
                placed[id]?.let { it.cx = p.first; it.cy = p.second; positionView(it) }
            }
        })
        bar.addView(barButton("Cancel", false) { exitEditMode(save = false) })
        bar.addView(barButton("Save", true) { exitEditMode(save = true) })
        val lp = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
        bar.layoutParams = lp
        return bar
    }

    // ---------- keyboard mode + settings ----------

    private fun buildKeyboardLayer(): LinearLayout {
        val layer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setPadding(dp(10), dp(10), dp(10), dp(64))
            alpha = opacity
        }
        val rows = listOf(
            listOf("Esc" to "Escape", "Tab" to "Tab", "Q" to "q", "W" to "w",
                "E" to "e", "R" to "r", "F" to "f"),
            listOf("Shift" to "Shift", "A" to "a", "S" to "s", "D" to "d",
                "Ctrl" to "Ctrl", "Space" to "space", "Enter" to "Return"),
            listOf("◀" to "Left", "▲" to "Up", "▼" to "Down", "▶" to "Right")
        )
        for (row in rows) {
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            for ((label, key) in row) {
                val btn = keyButton("kb-$label", label, key, pill = true, textSp = 14f)
                btn.layoutParams = LinearLayout.LayoutParams(
                    dp(scaled(if (label.length > 2) 78 else 56)), dp(scaled(48))
                ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
                line.addView(btn)
            }
            layer.addView(line)
        }
        // Back to pad.
        val back = tapButton("kb-back", "PAD", 13f) { toggleKeyboardMode() }
        back.layoutParams = LinearLayout.LayoutParams(dp(72), dp(44)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setMargins(0, dp(8), 0, 0)
        }
        layer.addView(back)
        layer.layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        return layer
    }

    private fun buildSettings(rootView: FrameLayout): LinearLayout {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(228, 16, 12, 38))
                setStroke(dp(1), purple)
            }
            elevation = dp(10).toFloat()
        }
        fun label(text: String) = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = cairo
        }
        panel.addView(label("يد تحكم مضيف: الشفافية والحجم والمواضع"))
        val opacityBar = SeekBar(context).apply {
            max = 60
            progress = prefs.getInt("opacity", 88) - 40
        }
        opacityBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                if (fromUser) prefs.edit().putInt("opacity", value + 40).apply()
            }
            override fun onStartTrackingTouch(bar: SeekBar?) { }
            override fun onStopTrackingTouch(bar: SeekBar?) { rebuild() }
        })
        panel.addView(opacityBar)
        panel.addView(label("الحجم"))
        val sizeBar = SeekBar(context).apply {
            max = 60
            progress = prefs.getInt("scale", 100) - 70
        }
        sizeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                if (fromUser) prefs.edit().putInt("scale", value + 70).apply()
            }
            override fun onStartTrackingTouch(bar: SeekBar?) { }
            override fun onStopTrackingTouch(bar: SeekBar?) { rebuild() }
        })
        panel.addView(sizeBar)
        fun panelButton(text: String, primary: Boolean, onTap: () -> Unit): TextView =
            TextView(context).apply {
                this.text = text
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = cairo
                setPadding(dp(10), dp(11), dp(10), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(if (primary) purple else Color.argb(160, 40, 34, 74))
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, dp(6), 0, 0)
                }
                setOnClickListener { haptic(); onTap() }
            }
        // Per-game control profile: switch, remap one button at a
        // time (cycle control, cycle action, applies + persists),
        // reset to profile defaults. Mapping shown honestly.
        val profileLabel = label(
            "ملف التحكم: ${mapping.profile.labelAr}" +
                if (mapping.customized) " (معدّل)" else ""
        )
        panel.addView(profileLabel)
        var remapControl = ControlProfiles.Control.BTN_A
        fun remapText(): String =
            "تعديل زر: ${remapControl.name} = " +
                ControlProfiles.actionLabel(mapping.action(remapControl))
        val remapLabel = label(remapText())
        panel.addView(remapLabel)
        panel.addView(panelButton("تبديل ملف التحكم", false) {
            val ids = ControlProfiles.ProfileId.values()
            val next = ids[(mapping.profile.ordinal + 1) % ids.size]
            applyMapping(ControlProfiles.defaults(next), persist = true)
            profileLabel.text = "ملف التحكم: ${next.labelAr}"
            remapLabel.text = remapText()
        })
        panel.addView(panelButton("اختيار الزر الموالي", false) {
            val controls = ControlProfiles.Control.values()
            remapControl = controls[(remapControl.ordinal + 1) % controls.size]
            remapLabel.text = remapText()
        })
        panel.addView(panelButton("تغيير فعل الزر", false) {
            val candidates = ControlProfiles.remapCandidates
            val current = mapping.action(remapControl)
            val idx = candidates.indexOf(current)
            val next = candidates[(idx + 1).mod(candidates.size)]
            applyMapping(mapping.withOverride(remapControl, next), persist = true)
            profileLabel.text = "ملف التحكم: ${mapping.profile.labelAr} (معدّل)"
            remapLabel.text = remapText()
        })
        panel.addView(panelButton("إعادة تعيين التحكم", false) {
            applyMapping(
                ControlProfiles.defaults(mapping.profile), persist = true
            )
            profileLabel.text = "ملف التحكم: ${mapping.profile.labelAr}"
            remapLabel.text = remapText()
        })
        panel.addView(panelButton("تعديل مواضع الأزرار", true) { enterEditMode() })
        panel.addView(panelButton("تبديل: يد تحكم / كيبورد", false) {
            settingsPanel?.visibility = View.GONE
            toggleKeyboardMode()
        })
        panel.addView(panelButton("إخفاء يد اللمس", false) { hide() })
        val lp = FrameLayout.LayoutParams(dp(310), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        lp.topMargin = dp(76)
        panel.layoutParams = lp
        return panel
    }

    private fun rebuild() {
        val wasKeyboard = keyboardMode
        hide()
        keyboardMode = wasKeyboard
        show()
        if (keyboardMode) {
            padLayer?.visibility = View.GONE
            keyboardLayer?.visibility = View.VISIBLE
        }
        settingsPanel?.visibility = View.VISIBLE
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
