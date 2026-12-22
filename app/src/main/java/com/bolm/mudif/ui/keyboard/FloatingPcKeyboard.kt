package com.bolm.mudif.ui.keyboard

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.bolm.mudif.engine.XKeyInjector
import com.bolm.mudif.ui.keyboard.KeyboardLayout.Action
import com.bolm.mudif.ui.keyboard.KeyboardLayout.Key
import com.bolm.mudif.ui.keyboard.KeyboardLayout.Language
import com.bolm.mudif.ui.keyboard.KeyboardLayout.ShiftState

/** Floating real-PC keyboard over the viewer. Not an IME: it never
 * opens the phone keyboard. Drag header to move, drag corner to
 * resize, collapse to header. Keys are injected straight into
 * the X server via XTEST (XKeyInjector): no xdotool, no apt,
 * no guest shell in the path. */
class FloatingPcKeyboard(private val context: Context) : MudifKeyboardView.Listener {
    companion object {
        const val REASON_GUEST_MENU = "guest-menu"
        const val REASON_OVERLAY_PANEL = "overlay-panel"
        private const val REASON_INACTIVITY = "inactivity"
        private const val INACTIVITY_COLLAPSE_MS = 30_000L
    }
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("floating_pc_keyboard", Context.MODE_PRIVATE)
    private var root: LinearLayout? = null
    private var body: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var language = Language.LATIN
    private var shift = ShiftState.OFF
    private var fn = false
    private var symbols = false
    private val ctrl get() = XKeyInjector.stickyCtrl
    private val alt get() = XKeyInjector.stickyAlt
    private lateinit var keys: MudifKeyboardView
    val shown get() = root != null

    // Auto-collapse (menus must not stay covered by the keys):
    // reasons are tracked as a set so overlapping causes (guest
    // menu + overlay panel) restore only when ALL of them end,
    // and only if WE collapsed it -- a manual collapse by the
    // user is never auto-expanded. A manual header tap clears
    // every pending reason: the user wins over the heuristic.
    private val autoCollapseReasons = mutableSetOf<String>()
    private var autoCollapsed = false

    // Fallback when no guest menu signal arrives: Android cannot
    // see taps inside the guest desktop (they go to the viewer
    // window below this overlay), so a guest Start/explorer menu
    // opening is invisible from here. If no key is pressed for
    // INACTIVITY_COLLAPSE_MS the keyboard shrinks to its header
    // strip, uncovering whatever menu opened underneath; one
    // header tap brings the keys back. Heuristic, not detection.
    private val inactivityHandler = Handler(Looper.getMainLooper())
    private val inactivityCollapse = Runnable { autoCollapse(REASON_INACTIVITY) }

    private fun armInactivityCollapse() {
        inactivityHandler.removeCallbacks(inactivityCollapse)
        if (shown && body?.visibility == View.VISIBLE) {
            inactivityHandler.postDelayed(inactivityCollapse, INACTIVITY_COLLAPSE_MS)
        }
    }

    /** Collapse to the header strip because [reason] needs the
     *  screen (guest menu open, overlay panel open, inactivity).
     *  No-op when hidden or already collapsed by the user. */
    fun autoCollapse(reason: String) {
        if (!shown) return
        autoCollapseReasons.add(reason)
        if (body?.visibility == View.VISIBLE) {
            autoCollapsed = true
            setCollapsed(true)
        }
    }

    /** [reason] ended; re-expand only when no reason remains and
     *  the collapse was ours, never the user's manual one. */
    fun endAutoCollapse(reason: String) {
        autoCollapseReasons.remove(reason)
        if (autoCollapseReasons.isEmpty() && autoCollapsed) {
            autoCollapsed = false
            if (shown && body?.visibility == View.GONE) setCollapsed(false)
        }
    }

    // The overlay window survives rotation with its old params:
    // a landscape width retained into portrait clips the right
    // keys. Re-clamp on every configuration change while shown.
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) { clampToScreen() }
        override fun onLowMemory() {}
    }

    /** Force width/position inside the CURRENT screen. Runs after
     *  the saved size is applied (post-addView) and on rotation,
     *  so a retained oversized width can never clip keys. */
    /** Real current screen px from WindowManager, never the
     *  activity metrics: the viewer activity handles orientation
     *  itself and its metrics can stay landscape (1280) while
     *  the screen is portrait (720), which kept an ~855px
     *  window clipped on the rig despite the clamp. */
    private fun screenW(): Int =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.width()
        else context.resources.displayMetrics.widthPixels
    private fun screenH(): Int =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.height()
        else context.resources.displayMetrics.heightPixels

    private fun clampToScreen() {
        val p = params ?: return
        val sw = screenW(); val sh = screenH()
        val portrait = sh > sw
        val maxW = (sw * 0.96f).toInt()
        p.width = p.width.coerceIn(minOf(dp(280), maxW), maxW)
        p.x = p.x.coerceIn(0, (sw - p.width).coerceAtLeast(0))
        keys.keyHeightDp = if (portrait) 34 else 42
        // Exact height, never WRAP_CONTENT: wrap measured against
        // the viewer activity frame (letterboxed desktop surface
        // 720x405 portrait) and clipped lower rows at y405 in
        // both orientations on p167 rig screenshots.
        p.height = if (body?.visibility == View.GONE) dp(36) else exactHeightDp().let { dp(it) }
        p.y = p.y.coerceIn(0, (sh - p.height).coerceAtLeast(0))
        try { wm.updateViewLayout(root, p) } catch (_: Exception) {}
    }

    private fun exactHeightDp() = 36 + 30 + 16 + 5 * keys.keyHeightDp + 4 * 6

    fun toggle() { if (shown) hide() else show() }
    /** App backgrounded: hide without losing state/position. */
    fun setSuspended(suspended: Boolean) {
        root?.visibility = if (suspended) View.GONE else View.VISIBLE
        if (!suspended) root?.post { clampToScreen() }
    }
    fun canDraw() = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)

    fun show() {
        try { val imm=context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager; imm.hideSoftInputFromWindow((context as? android.app.Activity)?.window?.decorView?.windowToken,0) } catch(_:Exception){}
        if (shown || !canDraw()) return
        language = Language.LATIN; symbols = false; fn = false
        keys = MudifKeyboardView(context).apply { listener = this@FloatingPcKeyboard }
        // Separate − (collapse) and × (close/hide) buttons: one
        // header click only collapsed, leaving the header strip
        // on screen after the close tap (p203 rig).
        val headerTitle = TextView(context).apply {
            text = "PC Keyboard  ·  Physical layout • EN   ⠿"
            setTextColor(Color.parseColor("#171923")); textSize = 13f
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            setPadding(dp(12), dp(8), dp(4), dp(8))
        }
        drag(headerTitle)
        fun headerBtn(label: String, action: () -> Unit) = TextView(context).apply {
            text = label; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#171923"))
            setOnClickListener { action() }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(Color.WHITE)
            addView(headerTitle, LinearLayout.LayoutParams(0, dp(36), 1f))
            addView(headerBtn("−") { collapseToggle() },
                LinearLayout.LayoutParams(dp(44), dp(36)))
            addView(headerBtn("×") { hide() },
                LinearLayout.LayoutParams(dp(44), dp(36)))
        }
        val resize = TextView(context).apply {
            text = "↘ Resize"; setTextColor(Color.parseColor("#5B21B6")); gravity = Gravity.CENTER; textSize = 12f
            setBackgroundColor(Color.parseColor("#F1F2F6"))
        }
        resizeTouch(resize)
        body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(keys, LinearLayout.LayoutParams(-1, -2))
            addView(resize, LinearLayout.LayoutParams(-1, dp(30)))
        }
        root = LinearLayout(context).apply { layoutDirection=View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat(); setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#D8DAE3"))
            }
            addView(header, LinearLayout.LayoutParams(-1, dp(36)))
            // MATCH_PARENT, never wrap: a wrap body measures the
            // keys at intrinsic width, wider than the clamped
            // window, and the right keys clip in portrait.
            addView(body, LinearLayout.LayoutParams(-1, -2))
        }
        val sw = screenW(); val sh = screenH()
        val portrait = sh > sw
        keys.keyHeightDp = if (portrait) 34 else 42
        val defW = if (portrait) (sw * 0.94f).toInt() else minOf(dp(680), (sw * 0.72f).toInt())
        val maxW = (sw * 0.96f).toInt()
        val w = prefs.getInt(if (portrait) "wp4" else "wl4", defW).coerceIn(minOf(dp(280), maxW), maxW)
        val estH = dp(exactHeightDp())
        params = WindowManager.LayoutParams(w, estH, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = prefs.getInt(if (portrait) "xp4" else "xl4", (sw - w - dp(16)).coerceAtLeast(0))
                .coerceIn(0, (sw - w).coerceAtLeast(0))
            y = prefs.getInt(if (portrait) "yp4" else "yl4", (sh - estH - dp(56)).coerceAtLeast(0))
                .coerceIn(0, (sh - estH).coerceAtLeast(0))
        }
        applyState()
        try { wm.addView(root, params) } catch (_: Exception) { root = null; return }
        try { context.registerComponentCallbacks(configCallbacks) } catch (_: Exception) {}
        // Clamp AFTER the saved size is applied and laid out:
        // saved/retained size must never exceed this screen.
        root?.post { clampToScreen() }
        armInactivityCollapse()
        // Rotation while shown: the activity handles orientation
        // itself, so also clamp from layout whenever the window
        // is wider than the current screen allows.
        root?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val p = params
            if (p != null && p.width > (screenW() * 0.96f).toInt()) clampToScreen()
        }
    }

    fun hide() {
        inactivityHandler.removeCallbacks(inactivityCollapse)
        autoCollapseReasons.clear()
        autoCollapsed = false
        save()
        try { context.unregisterComponentCallbacks(configCallbacks) } catch (_: Exception) {}
        try { root?.let { wm.removeView(it) } } catch (_: Exception) {}
        root = null; body = null; params = null
    }

    private fun setCollapsed(collapsed: Boolean) {
        val b = body ?: return
        b.visibility = if (collapsed) View.GONE else View.VISIBLE
        params?.let { it.height = if (collapsed) dp(36) else dp(exactHeightDp()); try { wm.updateViewLayout(root, it) } catch (_: Exception) {} }
        if (collapsed) inactivityHandler.removeCallbacks(inactivityCollapse)
        else armInactivityCollapse()
    }

    private fun collapseToggle() {
        val b = body ?: return
        // Manual tap wins: drop every auto-collapse reason so a
        // later menu-close/panel-close cannot fight the user.
        autoCollapseReasons.clear()
        autoCollapsed = false
        setCollapsed(b.visibility == View.VISIBLE)
    }

    private fun drag(v: View) {
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = params?.x ?: 0; sy = params?.y ?: 0; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val mx = (e.rawX - dx).toInt(); val my = (e.rawY - dy).toInt()
                    if (kotlin.math.abs(mx) > dp(5) || kotlin.math.abs(my) > dp(5)) moved = true
                    params?.let { p ->
                        p.x = (sx + mx).coerceIn(0, (screenW() - p.width).coerceAtLeast(0))
                        p.y = (sy + my).coerceIn(0, (screenH() - (root?.height?.takeIf { it > 0 } ?: dp(320))).coerceAtLeast(0))
                        try { wm.updateViewLayout(root, p) } catch (_: Exception) {}
                    }; true
                }
                MotionEvent.ACTION_UP -> { if (!moved) view.performClick() else save(); true }
                else -> true
            }
        }
    }

    private fun resizeTouch(v: View) {
        var dx = 0f; var sw = 0
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; sw = params?.width ?: dp(360); true }
                MotionEvent.ACTION_MOVE -> {
                    params?.let { p ->
                        p.width = (sw + (e.rawX - dx).toInt()).coerceIn(minOf(dp(280), screenW()), (screenW() - p.x).coerceAtLeast(minOf(dp(280), screenW())))
                        // Height follows width: scale rows proportionally.
                        keys.keyHeightDp = (42f * p.width / minOf(dp(680), screenW())).toInt().coerceIn(30, 56)
                        p.height = dp(exactHeightDp())
                        p.x = p.x.coerceIn(0, (screenW() - p.width).coerceAtLeast(0)); p.y = p.y.coerceIn(0, (screenH() - (root?.height?.takeIf { it > 0 } ?: dp(320))).coerceAtLeast(0))
                        try { wm.updateViewLayout(root, p) } catch (_: Exception) {}
                    }; true
                }
                MotionEvent.ACTION_UP -> { save(); true }
                else -> true
            }
        }
    }

    private fun save() { params?.let { val portrait = screenH() > screenW(); val maxW = (screenW() * 0.96f).toInt(); prefs.edit().putInt(if (portrait) "xp4" else "xl4", it.x.coerceIn(0, (screenW() - it.width).coerceAtLeast(0))).putInt(if (portrait) "yp4" else "yl4", it.y).putInt(if (portrait) "wp4" else "wl4", it.width.coerceAtMost(maxW)).apply() } }
    private fun applyState() = keys.setLayoutState(language, shift, shift == ShiftState.LOCKED, fn, symbols, ctrl, alt, MudifKeyboardView.PALETTE_LIGHT)
    private fun highlights() = keys.setHighlights(shift, shift == ShiftState.LOCKED, ctrl, alt, fn)

    override fun onKeyPressed(key: Key) {
        armInactivityCollapse()
        when (key.action) {
            Action.SHIFT -> { shift = if (shift == ShiftState.OFF) ShiftState.ONCE else if (shift == ShiftState.ONCE) ShiftState.LOCKED else ShiftState.OFF; applyState(); return }
            Action.CAPS -> { shift = if (shift == ShiftState.LOCKED) ShiftState.OFF else ShiftState.LOCKED; applyState(); return }
            Action.CTRL -> { XKeyInjector.stickyCtrl = !XKeyInjector.stickyCtrl; highlights(); return }
            Action.ALT -> { XKeyInjector.stickyAlt = !XKeyInjector.stickyAlt; highlights(); return }
            Action.FN -> { fn = !fn; applyState(); return }
            Action.LANG -> { language = if (language == Language.LATIN) Language.ARABIC else Language.LATIN; applyState(); return }
            Action.SYMBOLS -> { symbols = !symbols; applyState(); return }
            else -> Unit
        }
        val useShift = shift != ShiftState.OFF
        when (key.action) {
            Action.TEXT -> {
                val text = KeyboardLayout.commitTextFor(key, shift)
                for (ch in text) XKeyInjector.typeChar(ch, ctrl, alt, useShift)
            }
            Action.SPACE -> XKeyInjector.pressNamed("space", ctrl, alt, useShift)
            Action.BACKSPACE -> XKeyInjector.pressNamed("BackSpace", ctrl, alt, useShift)
            Action.ENTER -> XKeyInjector.pressNamed("Return", ctrl, alt, useShift)
            Action.TAB -> XKeyInjector.pressNamed("Tab", ctrl, alt, useShift)
            Action.ESC -> XKeyInjector.pressNamed("Escape", ctrl, alt, useShift)
            Action.ARROW -> XKeyInjector.pressNamed(
                when (key.label) { "←" -> "Left"; "→" -> "Right"; "↑" -> "Up"; else -> "Down" },
                ctrl, alt, useShift
            )
            Action.FUNCTION -> XKeyInjector.pressNamed(key.label, ctrl, alt, useShift)
            else -> return
        }
        if (shift == ShiftState.ONCE) shift = ShiftState.OFF
        XKeyInjector.consumeSticky()
        // Visible press feedback: the pressed key face/glow lives
        // on the row views, and applyState() rebuilds them. An
        // immediate rebuild destroyed the pressed view in the same
        // frame, so keys looked dead even when they fired. Delay
        // the rebuild so the press is seen; highlights (modifier
        // release) still update at once.
        highlights()
        root?.postDelayed({ if (shown) applyState() }, 160)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()
}
