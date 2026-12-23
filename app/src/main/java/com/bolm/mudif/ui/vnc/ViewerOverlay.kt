package com.bolm.mudif.ui.vnc

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.bolm.mudif.R
import com.bolm.mudif.engine.ExternalDisplay
import com.bolm.mudif.engine.GuestSession
import com.bolm.mudif.engine.HudStats
import com.bolm.mudif.engine.PulseAudio
import com.bolm.mudif.engine.ScreenRecorder
import com.bolm.mudif.engine.XKeyInjector
import com.bolm.mudif.engine.X11Session
import java.io.File
import com.bolm.mudif.ui.MudifDialog
import com.bolm.mudif.ui.control.BluetoothActivity
import com.bolm.mudif.ui.control.ControlCenterActivity
import com.bolm.mudif.ui.remote.RemoteControlActivity
import com.bolm.mudif.ui.keyboard.FloatingPcKeyboard
import com.bolm.mudif.ui.settings.ViewerPrefs

/**
 * Phase 1d: floating icon controls over the viewer. The VncActivity
 * status screen auto-opens the viewer in 2-4 s, so its text buttons
 * (record / TV / audio) are effectively unreachable. This overlay is
 * the reachable replacement: a tiny collapsible tab pinned to
 * the left edge (option A, owner choice 2026-12-19) holding the
 * menu button and the round extra-keys toggle; the menu opens
 * the icon panel (record, TV, audio, control center, HUD,
 * remote). No foreground service: the overlay is
 * added through the application WindowManager and removed when the
 * VncActivity is destroyed, so it lives exactly as long as the
 * desktop session. Requires SYSTEM_ALERT_WINDOW; when it is not
 * granted the overlay is simply not shown (never a crash).
 */
class ViewerOverlay(private val context: Context) {

    companion object {
        // Last overlay windows added by any instance, so a
        // recreated activity never stacks duplicate round icons:
        // the old instance's FAB/panel/keyboard button are removed
        // before the new ones are added. (p169 only tracked the
        // keyboard button, so stale 56dp FABs kept stacking.)
        private const val TAB_COLLAPSED_W = 22
        private const val TAB_COLLAPSED_H = 88
        private const val TAB_EXPANDED_W = 58
        private const val TAB_EXPANDED_H = 172
        private var stalePillBar: View? = null
        private var staleFab: View? = null
        private var stalePanel: View? = null
    }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var fabView: View? = null
    private var panelView: View? = null
    private var fabParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var shown = false
    private var expanded = false
    // Option A (owner choice 2026-12-19): tiny left-edge tab,
    // collapsible, holding the menu button and the round
    // extra-keys toggle. Replaces the two big floating buttons
    // (56dp menu square + 56dp round keyboard circle) that
    // obstructed the desktop. Collapsed it is a 22dp sliver on
    // the left edge; a tap expands the strip, the chevron (or a
    // second tap on the handle) collapses it back.
    private var tabExpanded = false
    private var tabCollapsedView: View? = null
    private var tabExpandedView: View? = null
    private val pcKeyboard = FloatingPcKeyboard(context)
    private val desktopShell = DesktopShell(context)
    private var pillBar: View? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var waitingView: View? = null
    private var pillVisible = true
    // Guest Start/calendar/search panel open (menu-open request):
    // the pill bar sits at the bottom over the panel's last rows
    // (p286 screenshots: recommended/power rows and calendar
    // week 28-31 covered). The floating keyboard collapsing was
    // not enough -- the pill itself must hide while a guest menu
    // is open and return on menu-close, unless the user hid it
    // by hand (pillVisible stays the manual choice).
    private var guestMenuOpen = false
    private var ctrlCell: TextView? = null
    private var altCell: TextView? = null
    init {
        // CTRL/ALT paint follows the shared sticky truth even
        // when the PC keyboard consumes it (rig p209 stale purple).
        XKeyInjector.onStickyChanged = {
            Handler(Looper.getMainLooper()).post { paintSticky() }
        }
    }
    // Rotation race: the bottom-left button width was captured once
    // in show() from displayMetrics. After rotation the extra-keys
    // cells resized but the button did not, exposing a strip of
    // the cell beside it. Re-size on every configuration change
    // from the real current window bounds.
    private val configCallbacks = object : android.content.ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
            // Portrait/landscape realtime: every overlay re-clamps
            // to the new bounds in the same frame.
            resizePillBar()
            clampTabToScreen()
            repositionPanel()
            hudView?.let { v ->
                hudParams?.let { p ->
                    p.x = dp(16); p.y = dp(16)
                    try { wm.updateViewLayout(v, p) } catch (_: Exception) { }
                }
            }
        }
        override fun onLowMemory() {}
    }

    // Overlays belong to the viewer ONLY. The old any-activity
    // tracking resumed pill/edge/HUD over MainActivity and other
    // Mudif screens after leaving the desktop (owner: banners
    // remain after exit). Count only the Termux:X11 viewer
    // activity: when it stops, everything suspends immediately,
    // even though VncActivity/MainActivity are started; when it
    // starts again, overlays return.
    //
    // Owner defect 2026-12-21: launching a certain program made
    // the PC keyboard and the side bubble vanish and never come
    // back. Root cause family: a single Boolean cannot represent
    // viewer instances. The viewer is standard-launchMode and is
    // opened with NEW_TASK/REORDER_TO_FRONT (and MULTIPLE_TASK on
    // an external display), and its own onWindowFocusChanged can
    // recreate() it; a program that changes focus/fullscreen/
    // resolution can therefore produce a NEW viewer instance
    // whose onActivityStarted fires BEFORE the OLD instance's
    // onActivityStopped. The old stop then suspended the
    // overlays with no later start event to resume them, because
    // the new instance was already started. Track the set of
    // started viewer instances instead: suspend only when the
    // last one stops, and self-heal on resume/show.
    private val startedViewers =
        java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<android.app.Activity, Boolean>())
    private var suspended = false
    private val lifecycleCallbacks =
        object : android.app.Application.ActivityLifecycleCallbacks {
            private fun isViewer(activity: android.app.Activity): Boolean =
                activity.javaClass.name == "com.termux.x11.MainActivity"
            override fun onActivityStarted(activity: android.app.Activity) {
                if (!isViewer(activity)) return
                startedViewers.add(activity)
                if (suspended) resumeOverlays()
            }
            override fun onActivityResumed(activity: android.app.Activity) {
                if (!isViewer(activity)) return
                // A resumed viewer is in front: if its start was
                // missed (registration race, recreate overlap),
                // the overlays must not stay suspended over it.
                startedViewers.add(activity)
                if (suspended) resumeOverlays()
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                if (!isViewer(activity)) return
                startedViewers.remove(activity)
                if (shown && startedViewers.isEmpty()) suspendOverlays()
            }
            override fun onActivityCreated(a: android.app.Activity,
                b: android.os.Bundle?) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity,
                b: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {
                if (!isViewer(activity)) return
                startedViewers.remove(activity)
                if (shown && startedViewers.isEmpty()) suspendOverlays()
            }
        }

    // Guest tray bridge: mudif-shell.py writes mudif-<name>.request
    // files into the shared /tmp bind (bluetooth, wifi, airplane,
    // hotspot, battery; menu-open/menu-close for the PC keyboard
    // auto-collapse below). Poll while shown, consume each request
    // once (delete BEFORE acting, so a crash or a slow settings
    // screen can never replay it), then open the real native
    // screen. Android gives a normal app no way to toggle Wi-Fi
    // (setWifiEnabled is dead since API 29), airplane mode
    // (WRITE_SECURE_SETTINGS is signature-only) or the system
    // hotspot directly, so the honest route is the system panel /
    // settings page where the user flips the real switch.
    private val requestHandler = Handler(Looper.getMainLooper())
    private val requestPoll = object : Runnable {
        override fun run() {
            if (!shown) return
            for (name in listOf("bluetooth", "wifi", "airplane", "hotspot", "battery",
                    "menu-open", "menu-close")) {
                try {
                    val request = File(context.filesDir, "tmp/mudif-$name.request")
                    if (request.exists()) {
                        request.delete()
                        Log.i("MudifOverlay", "$name request consumed")
                        onGuestRequest(name)
                    }
                } catch (e: Exception) {
                    // Rig 2026-12-21: tray tap showed nothing and the
                    // silent catch hid why (activity missing in the
                    // installed APK vs request never arriving).
                    Log.e("MudifOverlay", "$name open failed", e)
                }
            }
            requestHandler.postDelayed(this, 500)
        }
    }

    private fun onGuestRequest(name: String) {
        when (name) {
            // PC keyboard vs guest menus (Start / explorer / tray):
            // the guest shell writes mudif-menu-open.request when a
            // guest menu opens and mudif-menu-close.request when it
            // closes; the keyboard shrinks to its header strip so
            // the menu is never covered, then re-expands on close
            // (only if the user did not collapse/expand it by hand
            // meanwhile). HONEST LIMIT: this Android side only
            // CONSUMES the signal -- until the guest shell writes
            // those two files, this branch never fires and the
            // fallbacks carry the fix: overlay-panel auto-collapse
            // (showPanel) plus the keyboard's own 30 s inactivity
            // auto-collapse. Android alone cannot see guest taps.
            "menu-open" -> {
                guestMenuOpen = true
                applyOverlayVisibility()
                pcKeyboard.autoCollapse(
                    FloatingPcKeyboard.REASON_GUEST_MENU)
            }
            "menu-close" -> {
                guestMenuOpen = false
                applyOverlayVisibility()
                pcKeyboard.endAutoCollapse(
                    FloatingPcKeyboard.REASON_GUEST_MENU)
            }
            "bluetooth" -> context.startActivity(
                Intent(context, BluetoothActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            // Settings.Panel (API 29+) is the in-context Wi-Fi
            // picker with the real toggle; older Android and any
            // OEM that rejects the panel fall back to full settings.
            "wifi" -> openSettings(
                if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI
                else Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_WIFI_SETTINGS)
            "airplane" -> openSettings(
                Settings.ACTION_AIRPLANE_MODE_SETTINGS,
                Settings.ACTION_WIRELESS_SETTINGS)
            // No public constant for the tethering page; the
            // action string is what AOSP Settings registers.
            "hotspot" -> openSettings(
                "android.settings.TETHER_SETTINGS",
                Settings.ACTION_WIRELESS_SETTINGS)
            "battery" -> {
                showBatteryToast()
                openSettings(
                    Intent.ACTION_POWER_USAGE_SUMMARY,
                    Settings.ACTION_BATTERY_SAVER_SETTINGS)
            }
        }
    }

    /** Open a system settings action, falling back once. Throws
     *  only when both fail, so the poll logs the real cause. */
    private fun openSettings(action: String, fallbackAction: String) {
        try {
            context.startActivity(Intent(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w("MudifOverlay", "settings $action failed, trying $fallbackAction", e)
            context.startActivity(Intent(fallbackAction)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Real phone battery % from the sticky broadcast (no
     *  permission needed); the guest cannot read it itself. */
    private fun showBatteryToast() {
        val battery = context.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val text = if (level >= 0 && scale > 0) {
            val pct = level * 100 / scale
            context.getString(
                if (charging) com.bolm.mudif.R.string.ui_battery_charging
                else com.bolm.mudif.R.string.ui_battery_pct, pct)
        } else {
            context.getString(com.bolm.mudif.R.string.ui_battery_unknown)
        }
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    // p255 deterministic visibility, one source of truth:
    // edge tab visible iff shown && a viewer instance is
    // started; pill visible iff that && pillVisible (the
    // user's edge-tab choice); keyboard/HUD follow the same
    // viewer gate. Every lifecycle/show/toggle transition
    // funnels through applyOverlayVisibility, so no event
    // order can leave a stale visible or invisible state.
    private fun applyOverlayVisibility() {
        val viewerOn = shown && startedViewers.isNotEmpty()
        suspended = !viewerOn
        if (!viewerOn) collapsePanel()
        panelView?.visibility =
            if (viewerOn && expanded) View.VISIBLE else View.GONE
        fabView?.visibility = if (viewerOn) View.VISIBLE else View.GONE
        pillBar?.let { bar ->
            bar.animate().cancel()
            bar.alpha = 1f; bar.translationY = 0f
            bar.visibility =
                if (viewerOn && pillVisible && !guestMenuOpen)
                    View.VISIBLE else View.GONE
        }
        hudView?.visibility =
            if (viewerOn && hudShown) View.VISIBLE else View.GONE
        pcKeyboard.setSuspended(!viewerOn)
        if (viewerOn) { resizePillBar(); clampTabToScreen() }
    }

    private fun suspendOverlays() = applyOverlayVisibility()

    private fun resumeOverlays() {
        if (!shown) return
        applyOverlayVisibility()
    }

    private fun seedViewer() {
        try {
            com.termux.x11.MainActivity.getInstance()?.let { v ->
                if (v.lifecycle.currentState.isAtLeast(
                        androidx.lifecycle.Lifecycle.State.STARTED))
                    startedViewers.add(v)
            }
        } catch (_: Exception) { }
    }

    private fun currentScreenWidth(): Int =
        if (Build.VERSION.SDK_INT >= 30) {
            try { wm.currentWindowMetrics.bounds.width() }
            catch (_: Exception) { context.resources.displayMetrics.widthPixels }
        } else context.resources.displayMetrics.widthPixels

    // Option B (owner choice 2026-12-19): own slim floating pill
    // bar, 40dp max height (owner: not thick/high), replacing the
    // dark viewer extra-keys bar entirely.
    // Centred pill (owner order): capped so its right edge
    // clears the right icon column, x centred on screen.
    private fun pillWidth(): Int =
        minOf(dp(640), currentScreenWidth() - dp(176)).coerceAtLeast(dp(200))
    private fun pillX(): Int = ((currentScreenWidth() - pillWidth()) / 2).coerceAtLeast(0)

    private fun resizePillBar() {
        val bar = pillBar ?: return
        val p = pillParams ?: return
        p.width = pillWidth(); p.height = dp(40); p.x = pillX(); p.y = dp(54)
        try { wm.updateViewLayout(bar, p) } catch (_: Exception) { }
    }

    private fun pillCell(label: String, weight: Float, purple: Boolean = false,
                         repeat: Boolean = false,
                         onClick: (TextView) -> Unit): TextView =
        TextView(context).apply {
            text = label; maxLines = 1; gravity = Gravity.CENTER
            ellipsize = null; includeFontPadding = false
            setPadding(dp(2), 0, dp(2), 0)
            textSize = 12f
            if (purple && Build.VERSION.SDK_INT >= 26) {
                // Full "PC Keyboard" label must never clip: shrink
                // the glyphs on narrow screens instead of ellipsizing.
                setAutoSizeTextTypeUniformWithConfiguration(
                    9, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
            typeface = ResourcesCompat.getFont(context, R.font.cairo)
            setTextColor(if (purple) 0xFFFFFFFF.toInt() else 0xFF23233A.toInt())
            if (purple) background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat(); setColor(0xFF593BFE.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight)
            // Arrow sequence: hold repeats (400ms delay, 80ms
            // rate) like a real keyboard; a tap fires once on DOWN.
            val repeatHandler = Handler(Looper.getMainLooper())
            var repeatTask: Runnable? = null
            fun stopRepeat() { repeatTask?.let { repeatHandler.removeCallbacks(it) }; repeatTask = null }
            setOnTouchListener { v, e ->
                // Every pill button flashes purple while pressed
                // (owner order), then restores: purple cell stays
                // purple, sticky ALT/CTRL repaint via paintSticky.
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        hidePhoneIme(); pressAnim(v, true); paintSticky()
                        background = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                            cornerRadius = dp(20).toFloat(); setColor(0xFF593BFE.toInt())
                        }
                        setTextColor(0xFFFFFFFF.toInt())
                        if (repeat) {
                            onClick(this@apply)
                            val task = object : Runnable {
                                override fun run() {
                                    onClick(this@apply)
                                    repeatHandler.postDelayed(this, 80)
                                }
                            }
                            repeatTask = task
                            repeatHandler.postDelayed(task, 400)
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        stopRepeat()
                        pressAnim(v, false)
                        if (!purple) { background = null; setTextColor(0xFF23233A.toInt()) }
                        if (!repeat) v.performClick()
                        paintSticky()
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        stopRepeat()
                        pressAnim(v, false)
                        if (!purple) { background = null; setTextColor(0xFF23233A.toInt()) }
                        paintSticky()
                    }
                }
                true
            }
            setOnClickListener { hidePhoneIme(); onClick(this); hidePhoneIme() }
        }

    private fun pressAnim(v: View, down: Boolean) {
        v.animate().scaleX(if (down) 0.92f else 1f)
            .scaleY(if (down) 0.92f else 1f).setDuration(90).start()
    }

    private fun paintSticky() {
        listOf(ctrlCell to XKeyInjector.stickyCtrl, altCell to XKeyInjector.stickyAlt).forEach { (cell, on) ->
            cell?.background = if (on) android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat(); setColor(0xFF593BFE.toInt())
            } else null
            cell?.setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFF23233A.toInt())
        }
    }

    private fun sendBarKey(name: String) {
        val (c, a) = XKeyInjector.consumeSticky()
        XKeyInjector.pressNamed(name, c, a, false)
        paintSticky()
        // Never silent: surface an injector failure (owner phone:
        // pill pressable but no function, no message at all).
        Handler(Looper.getMainLooper()).postDelayed({
            val err = XKeyInjector.lastError
            if (err != null) {
                Toast.makeText(context,
                    "المفاتيح ما وصلاتش للنظام: $err",
                    Toast.LENGTH_SHORT).show()
            }
        }, 600)
    }

    private fun buildPillBar(): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(4), dp(2), dp(4), dp(2))
            elevation = 0f // no black shadow (owner order)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat(); setColor(0xFFFFFFFF.toInt())
                setStroke(dp(1), 0xFFD8DAE3.toInt())
            }
        }
        bar.addView(pillCell("⌨ PC Keyboard", 2.6f, purple = true) { pcKeyboard.toggle() })
        bar.addView(pillCell("ESC", 1f) { sendBarKey("Escape") })
        bar.addView(pillCell("TAB", 1f) { sendBarKey("Tab") })
        altCell = pillCell("ALT", 1f) { XKeyInjector.stickyAlt = !XKeyInjector.stickyAlt; paintSticky() }
        bar.addView(altCell)
        ctrlCell = pillCell("CTRL", 1f) { XKeyInjector.stickyCtrl = !XKeyInjector.stickyCtrl; paintSticky() }
        bar.addView(ctrlCell)
        bar.addView(pillCell("◀", 0.8f, repeat = true) { sendBarKey("Left") })
        bar.addView(pillCell("▲", 0.8f, repeat = true) { sendBarKey("Up") })
        bar.addView(pillCell("▼", 0.8f, repeat = true) { sendBarKey("Down") })
        bar.addView(pillCell("▶", 0.8f, repeat = true) { sendBarKey("Right") })
        bar.addView(pillCell("DEL ⌫", 1.1f, repeat = true) { sendBarKey("BackSpace") })
        return bar
    }

    private fun currentScreenHeight(): Int =
        if (Build.VERSION.SDK_INT >= 30) {
            try { wm.currentWindowMetrics.bounds.height() }
            catch (_: Exception) { context.resources.displayMetrics.heightPixels }
        } else context.resources.displayMetrics.heightPixels

    private fun tabBackground(color: Int): android.graphics.drawable.GradientDrawable {
        val r = dp(12).toFloat()
        return android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            // Rounded on the right side only: the tab is flush
            // with the left screen edge.
            cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
            setColor(color)
        }
    }

    /** Vertical drag along the left edge + tap + long-press hide,
     *  shared by the collapsed sliver and the expanded strip. */
    private fun attachTabTouch(view: View, onTap: () -> Unit) {
        var downY = 0f
        var downTime = 0L
        var startY = 0
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    downTime = System.currentTimeMillis()
                    startY = fabParams?.y ?: 0
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dy) > dp(6)) moved = true
                    if (moved) {
                        fabParams?.let { p ->
                            p.x = 0
                            p.y = (startY + dy).coerceIn(
                                0, (currentScreenHeight() - p.height).coerceAtLeast(0)
                            )
                            try { wm.updateViewLayout(fabView, p) } catch (_: Exception) { }
                        }
                        repositionPanel()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && System.currentTimeMillis() - downTime > 600) {
                        hide()
                    } else if (!moved) {
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun buildEdgeTab(): View {
        // Collapsed sliver: mini menu + keyboard glyphs + chevron.
        val collapsed = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = tabBackground(0xFFF7F7FC.toInt())
            elevation = 0f // no black shadow (owner order)
            contentDescription = "Mudif controls"
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_controls)
                setColorFilter(0xFF593BFE.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
            })
            addView(TextView(context).apply {
                text = "›"; setTextColor(0xFF593BFE.toInt()); textSize = 16f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(28)
                )
            })
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_keyboard)
                setColorFilter(0xFF593BFE.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
            })
        }
        attachTabTouch(collapsed) { setTabExpanded(true) }
        // Expanded strip: chevron, menu button, round extra-keys
        // toggle (the circle that used to float over the desktop).
        val expandedStrip = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = tabBackground(0xFFF1F2F6.toInt())
            setPadding(dp(6), dp(4), dp(6), dp(6))
            visibility = View.GONE
            addView(TextView(context).apply {
                text = "‹"; setTextColor(0xFF593BFE.toInt()); textSize = 20f
                gravity = Gravity.CENTER
                contentDescription = "Collapse controls"
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(34)
                )
                setOnClickListener { setTabExpanded(false) }
            })
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_controls)
                setColorFilter(0xFF593BFE.toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dp(10).toFloat()
                    setColor(0xFFFFFFFF.toInt())
                    setStroke(dp(1), 0xFFD8DAE3.toInt())
                }
                setPadding(dp(11), dp(11), dp(11), dp(11))
                contentDescription = context.getString(R.string.control_center)
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                    topMargin = dp(4)
                }
                setOnClickListener { togglePanel() }
            })
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_keyboard)
                setColorFilter(0xFF593BFE.toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(0xFFFFFFFF.toInt())
                    setStroke(dp(1), 0xFFD8DAE3.toInt())
                }
                setPadding(dp(11), dp(11), dp(11), dp(11))
                contentDescription = "Toggle extra keys bar"
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                    topMargin = dp(10)
                }
                setOnClickListener { toggleExtraKeysBar() }
            })
        }
        // No parent touch listener on the expanded strip: it ate
        // the menu/circle clicks on rig (buttons visible, dead).
        // Drag stays on the collapsed sliver; buttons are explicit.
        for (i in 0 until expandedStrip.childCount) {
            expandedStrip.getChildAt(i).isClickable = true
            expandedStrip.getChildAt(i).isFocusable = true
        }
        tabCollapsedView = collapsed
        tabExpandedView = expandedStrip
        return android.widget.FrameLayout(context).apply {
            addView(collapsed, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))
            addView(expandedStrip, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
    }

    private fun setTabExpanded(expandedTab: Boolean) {
        tabExpanded = expandedTab
        tabCollapsedView?.visibility = if (expandedTab) View.GONE else View.VISIBLE
        tabExpandedView?.visibility = if (expandedTab) View.VISIBLE else View.GONE
        val p = fabParams ?: return
        val fromW = p.width; val fromH = p.height
        val toW = dp(if (expandedTab) TAB_EXPANDED_W else TAB_COLLAPSED_W)
        val toH = dp(if (expandedTab) TAB_EXPANDED_H else TAB_COLLAPSED_H)
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                p.width = (fromW + (toW - fromW) * f).toInt()
                p.height = (fromH + (toH - fromH) * f).toInt()
                p.x = 0
                p.y = p.y.coerceIn(0, (currentScreenHeight() - p.height).coerceAtLeast(0))
                try { wm.updateViewLayout(fabView, p) } catch (_: Exception) { }
                repositionPanel()
            }
            start()
        }
    }

    private fun clampTabToScreen() {
        val p = fabParams ?: return
        p.x = 0
        p.y = p.y.coerceIn(0, (currentScreenHeight() - p.height).coerceAtLeast(0))
        try { wm.updateViewLayout(fabView, p) } catch (_: Exception) { }
        repositionPanel()
    }

    /** Edge-tab circle toggles OUR pill bar (option B). The dark
     *  viewer extra-keys bar stays forced hidden. */
    private fun toggleExtraKeysBar() {
        pillVisible = !pillVisible
        // While suspended the choice is recorded only; the
        // pill must never appear over a non-viewer screen.
        if (suspended) { applyOverlayVisibility(); return }
        val bar = pillBar ?: return
        // Cancel any in-flight toggle animation first: a stale
        // hide end-action firing after a quick re-show used to
        // set GONE while pillVisible was true, so the bar stayed
        // invisible with no state left to restore it.
        bar.animate().cancel()
        if (pillVisible) {
            bar.visibility = View.VISIBLE
            bar.alpha = 0f; bar.translationY = dp(24).toFloat()
            bar.animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        } else {
            bar.animate().alpha(0f).translationY(dp(24).toFloat())
                .setDuration(160)
                .withEndAction { if (!pillVisible || guestMenuOpen) bar.visibility = View.GONE }.start()
        }
    }

    private fun hidePhoneIme() {
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as android.view.inputmethod.InputMethodManager
            val token = (context as? android.app.Activity)?.window?.decorView?.windowToken
            imm.hideSoftInputFromWindow(token, 0)
            // The viewer activity is a different window; a delayed
            // second hide catches an IME that was still animating in.
            Handler(Looper.getMainLooper()).postDelayed({
                try { imm.hideSoftInputFromWindow(token, 0) } catch (_: Exception) { }
            }, 250)
        } catch (_: Exception) { }
    }

    // F4: performance HUD state.
    private var hudView: TextView? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var hudShown = false
    private val hudHandler = Handler(Looper.getMainLooper())
    private var hudTickCount = 0
    private var lastFps: Float? = null
    private var lastFpsSeen = false
    private var logcatFailedLogged = false

    // F8 half A: external-display detection while the overlay lives.
    private var displayListener: android.hardware.display.DisplayManager.DisplayListener? = null

    fun isShown(): Boolean = shown

    /** True when the app may draw over other apps. */
    fun canDraw(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    /** Opens the system "Display over other apps" settings for this app. */
    fun requestPermission() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + context.packageName)
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, context.getString(R.string.ui_overlay_permission_hint), Toast.LENGTH_LONG).show()
        }
    }

    /** Full-screen Mudif waiting card. It covers the viewer from
     * the first frame until the guest shell writes its ready
     * marker, so LXQt panel/pcmanfm/wallpaper never flash first. */
    fun showWaiting() {
        if (waitingView != null || !canDraw()) return
        val card = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF17122E.toInt())
            addView(TextView(context).apply {
                text = "مضيف"
                textSize = 42f
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = context.getString(com.bolm.mudif.R.string.ui_preparing_desktop)
                textSize = 18f
                setTextColor(0xFFD9D2FF.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(24))
            })
            addView(android.widget.ProgressBar(context).apply {
                isIndeterminate = true
                indeterminateTintList =
                    android.content.res.ColorStateList.valueOf(0xFF593BFE.toInt())
            })
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }
        try {
            wm.addView(card, params)
            waitingView = card
        } catch (_: Exception) { }
    }

    fun hideWaiting() {
        try { waitingView?.let { wm.removeView(it) } } catch (_: Exception) { }
        waitingView = null
    }

    /** Show the floating FAB (and nothing else) over the viewer. */
    fun show() {
        if (shown) {
            // Self-heal: a re-entry (fast reattach, waiting card
            // lifted, program launch reopening the viewer) calls
            // show() while the overlays are suspended. If a viewer
            // instance is started, they belong on screen; the
            // old early return left them GONE forever when the
            // matching start event had already fired.
            seedViewer()
            applyOverlayVisibility()
            return
        }
        if (!canDraw()) return
        try {
            // Option A edge tab (owner choice 2026-12-19): the
            // two big floating buttons are gone. One tiny tab is
            // pinned to the left edge, vertically centred;
            // collapsed it is a 22dp sliver with mini menu and
            // keyboard glyphs, a tap expands a narrow strip with
            // the menu button and the round extra-keys toggle,
            // the chevron collapses it again. Vertical drag
            // slides it along the edge; long-press hides the
            // overlay entirely (returns on viewer re-entry).
            val tab = buildEdgeTab()
            val params = WindowManager.LayoutParams(
                dp(TAB_COLLAPSED_W), dp(TAB_COLLAPSED_H),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = 0
                y = (currentScreenHeight() - dp(TAB_COLLAPSED_H)) / 2
            }
            val fab = tab
            try { staleFab?.let { wm.removeView(it) } } catch (_: Exception) { }
            try { stalePanel?.let { wm.removeView(it) } } catch (_: Exception) { }
            stalePanel = null
            wm.addView(fab, params)
            staleFab = fab
            // Option B pill bar replaces the dark viewer bar:
            // force viewer extra-keys hidden, show our slim pill.
            try {
                ViewerPrefs.prefs(context).edit()
                    .putBoolean("additionalKbdVisible", false)
                    .putBoolean("PIP", false).apply()
                context.sendBroadcast(
                    Intent("com.termux.x11.ACTION_PREFERENCES_CHANGED")
                        .putExtra("key", "mudifPillBar")
                        .setPackage(context.packageName))
            } catch (_: Exception) { }
            try { stalePillBar?.let { wm.removeView(it) } } catch (_: Exception) { }
            // Owner 2026-12-20: control bar vanished. Every viewer
            // entry restores it; hiding is only via edge tab.
            pillVisible = true
            val bar = buildPillBar()
            bar.visibility = View.VISIBLE
            val barParams = WindowManager.LayoutParams(
                pillWidth(), dp(40),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.LEFT
                x = pillX(); y = dp(54)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            }
            try {
                wm.addView(bar, barParams)
                pillBar = bar; pillParams = barParams; stalePillBar = bar
                try { context.registerComponentCallbacks(configCallbacks) } catch (_: Exception) { }
                try {
                    seedViewer()
                    (context.applicationContext as? android.app.Application)
                        ?.registerActivityLifecycleCallbacks(lifecycleCallbacks)
                } catch (_: Exception) { }
                bar.post { resizePillBar() }
            } catch (_: Exception) {}
            fabView = fab
            fabParams = params
            // p201: shell lives INSIDE the guest now (mudif-shell.py);
            // the Android overlay column/taskbar sat above the X11
            // cursor and ate the mouse. Overlay keeps only edge
            // tab, pill bar and PC keyboard.
            shown = true
            // Deterministic: nothing shows until a viewer
            // instance is started (seeded above or via the
            // lifecycle callbacks), never over other screens
            // or the waiting card.
            applyOverlayVisibility()
            requestHandler.removeCallbacks(requestPoll)
            requestHandler.post(requestPoll)
            // F8 half A: notice a presentation display appearing or
            // disappearing while the viewer is open (plug / unplug,
            // Smart View connect / disconnect). Best-effort: a
            // failed registration only loses the toast.
            displayListener = ExternalDisplay.registerListener(
                context.applicationContext,
                onAdded = {
                    (context as? android.app.Activity)?.runOnUiThread {
                        Toast.makeText(context, context.getString(R.string.ui_display_found), Toast.LENGTH_LONG).show()
                    }
                },
                onRemoved = {
                    (context as? android.app.Activity)?.runOnUiThread {
                        Toast.makeText(context, context.getString(R.string.ui_display_lost), Toast.LENGTH_LONG).show()
                    }
                }
            )
        } catch (e: Exception) {
            // Overlay not available (permission revoked, etc.): skip silently.
            shown = false
        }
    }

    /** Hide the FAB and the panel. */
    fun hide() {
        try { context.unregisterComponentCallbacks(configCallbacks) } catch (_: Exception) { }
        try {
            (context.applicationContext as? android.app.Application)
                ?.unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
        } catch (_: Exception) { }
        suspended = false
        guestMenuOpen = false
        startedViewers.clear()
        hideWaiting()
        requestHandler.removeCallbacks(requestPoll)
        pillParams = null
        pcKeyboard.hide()
        hideHud()
        ExternalDisplay.unregisterListener(context.applicationContext, displayListener)
        displayListener = null
        try { panelView?.let { wm.removeView(it) } } catch (_: Exception) { }
        try { pillBar?.let { wm.removeView(it) } } catch (_: Exception) { }
        if (stalePillBar === pillBar) stalePillBar = null
        if (staleFab === fabView) staleFab = null
        if (stalePanel === panelView) stalePanel = null
        pillBar = null; ctrlCell = null; altCell = null
        try { fabView?.let { wm.removeView(it) } } catch (_: Exception) { }
        panelView = null
        fabView = null
        panelParams = null
        fabParams = null
        tabCollapsedView = null
        tabExpandedView = null
        tabExpanded = false
        shown = false
        expanded = false
    }

    /** Collapse the panel, keeping the FAB. Called when the viewer
     *  activity pauses (HOME / viewer opens): the wide panel must
     *  not sit over the home screen blocking icons. */
    fun collapsePanel() {
        if (expanded) hidePanel()
        if (tabExpanded) setTabExpanded(false)
    }

    /** Panel position next to the FAB: right of it when there is room,
     *  left of it near the right edge (so it never runs off-screen).
     *  The panel is ~344dp wide (6 x 48dp buttons + margins/padding). */
    private fun panelPosition(): Pair<Int, Int> {
        // Right of the edge tab, vertically aligned with it.
        val tabW = fabParams?.width ?: dp(TAB_COLLAPSED_W)
        val fy = (fabParams?.y ?: dp(120)).coerceIn(
            0, (currentScreenHeight() - dp(72)).coerceAtLeast(0)
        )
        return Pair(tabW + dp(8), fy)
    }

    /** Move the open panel to follow the FAB (drag / edge snap). */
    private fun repositionPanel() {
        val panel = panelView ?: return
        val params = panelParams ?: return
        val (x, y) = panelPosition()
        params.x = x
        params.y = y
        try { wm.updateViewLayout(panel, params) } catch (_: Exception) { }
    }

    private fun togglePanel() {
        if (expanded) hidePanel() else showPanel()
    }

    private fun showPanel() {
        if (panelView != null) return
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat(); setColor(0xF7FFFFFF.toInt())
                setStroke(dp(1), 0xFFD8DAE3.toInt())
            }
            elevation = 0f // no black shadow (owner order)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            alpha = 0f
            translationX = -dp(24).toFloat()
        }
        panel.addView(iconButton(R.drawable.ic_record, context.getString(R.string.ui_overlay_record)) { onRecord(panel) })
        panel.addView(iconButton(R.drawable.ic_tv, context.getString(R.string.ui_overlay_tv)) { onTv() })
        panel.addView(iconButton(R.drawable.ic_audio, context.getString(R.string.ui_overlay_audio)) { onAudio(panel) })
        panel.addView(iconButton(R.drawable.ic_controls, context.getString(R.string.control_center)) { onControlCenter() })
        panel.addView(iconButton(R.drawable.ic_hud, context.getString(R.string.ui_overlay_hud)) { onHud(panel) })
        // F8 half B: web remote control, the 6th panel button.
        panel.addView(iconButton(R.drawable.ic_remote, context.getString(R.string.ui_remote_title)) { onRemote() })
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val (px, py) = panelPosition()
            x = px
            y = py
        }
        try {
            wm.addView(panel, params)
            panelView = panel
            stalePanel = panel
            panelParams = params
            expanded = true
            // This menu must not fight the PC keyboard for the
            // screen: shrink the keys to the header strip while
            // the panel is open, restore on hidePanel.
            pcKeyboard.autoCollapse(FloatingPcKeyboard.REASON_OVERLAY_PANEL)
            panel.animate().alpha(1f).translationX(0f)
                .setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
            for (i in 0 until panel.childCount) {
                val child = panel.getChildAt(i)
                child.alpha = 0f; child.translationY = dp(10).toFloat()
                child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(30L * i).setDuration(200).start()
            }
        } catch (_: Exception) {
            expanded = false
        }
    }

    private fun hidePanel() {
        val panel = panelView
        panelView = null
        panelParams = null
        expanded = false
        pcKeyboard.endAutoCollapse(FloatingPcKeyboard.REASON_OVERLAY_PANEL)
        if (panel == null) return
        panel.animate().alpha(0f).translationX(-dp(24).toFloat())
            .setDuration(160)
            .withEndAction {
                try { wm.removeView(panel) } catch (_: Exception) { }
            }.start()
    }

    private fun iconButton(iconRes: Int, desc: String, onClick: () -> Unit): ImageButton {
        return ImageButton(context).apply {
            setImageResource(iconRes)
            contentDescription = desc
            setColorFilter(0xFF593BFE.toInt())
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed),
                    android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(0xFF593BFE.toInt())
                    })
                addState(intArrayOf(),
                    android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(0xFFF1F2F6.toInt())
                    })
            }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> pressAnim(v, true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pressAnim(v, false)
                }
                false
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
            val lp = LinearLayout.LayoutParams(dp(48), dp(48))
            lp.marginStart = dp(4)
            lp.marginEnd = dp(4)
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    /** Record toggle (same rule as VncActivity): start or stop, then refresh the icon. */
    private fun onRecord(panel: LinearLayout) {
        Thread {
            if (ScreenRecorder.isRecording(context)) {
                val out = ScreenRecorder.stop(context)
                ScreenRecorder.hideStopNotification(context)
                (context as? android.app.Activity)?.runOnUiThread {
                    Toast.makeText(
                        context,
                        if (out != null) context.getString(R.string.record_saved, out.absolutePath)
                        else context.getString(R.string.record_not_running),
                        Toast.LENGTH_LONG
                    ).show()
                }
                refreshRecordIcon(panel, recording = false)
            } else {
                if (!GuestSession.booted || !X11Session.isTcpDisplayOpen()) {
                    (context as? android.app.Activity)?.runOnUiThread {
                        Toast.makeText(context, context.getString(R.string.ui_vnc_desktop_not_ready), Toast.LENGTH_LONG).show()
                    }
                    return@Thread
                }
                val startedFile = ScreenRecorder.start(context)
                (context as? android.app.Activity)?.runOnUiThread {
                    if (startedFile != null) {
                        ScreenRecorder.showStopNotification(context)
                        Toast.makeText(context, context.getString(R.string.record_running), Toast.LENGTH_SHORT).show()
                    } else {
                        // The viewer is on top, so a dialog would not be
                        // seen: a Toast carries the failure instead.
                        Toast.makeText(context, context.getString(R.string.record_failed), Toast.LENGTH_LONG).show()
                    }
                }
                refreshRecordIcon(panel, recording = startedFile != null)
            }
        }.start()
    }

    private fun refreshRecordIcon(panel: LinearLayout, recording: Boolean) {
        (context as? android.app.Activity)?.runOnUiThread {
            val btn = panel.getChildAt(0) as? ImageButton ?: return@runOnUiThread
            btn.setImageResource(if (recording) R.drawable.ic_stop else R.drawable.ic_record)
        }
    }

    /**
     * F8 half A, TV: a system-connected display (Smart View / DeX /
     * HDMI) opens the viewer on it (unchanged). With more than one
     * presentation display, a branded picker asks which one; with
     * exactly one it opens directly. With no such display, p36
     * defect 3 routes through the SAME chooser as the status
     * screen (VncActivity.showTvChooser, Cast first): this activity
     * is brought forward with EXTRA_SHOW_TV_CHOOSER and the chooser
     * opens from its onNewIntent. Never a direct settings open from
     * here anymore: on this phone that landed on "Display and
     * brightness", which has no TV picker at all.
     */
    private fun onTv() {
        Thread {
            val displays = ExternalDisplay.presentationDisplays(context)
            if (displays.isEmpty()) {
                // No system display: hand the TV choice to
                // VncActivity, same dialog as its btnTv, so the user
                // can choose Cast first. The viewer is on top, so
                // the activity is brought forward first (singleTop:
                // onNewIntent opens the chooser, no desktop restart).
                try {
                    val intent = Intent(context, VncActivity::class.java).apply {
                        putExtra(VncActivity.EXTRA_SHOW_TV_CHOOSER, true)
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {
                    // Explicit in-app intent: unreachable in practice.
                    // Stay silent rather than promise a settings page
                    // that does not exist on this phone.
                }
                return@Thread
            }
            if (!GuestSession.booted || !X11Session.isTcpDisplayOpen()) {
                (context as? android.app.Activity)?.runOnUiThread {
                    Toast.makeText(context, context.getString(R.string.ui_vnc_desktop_not_ready), Toast.LENGTH_LONG).show()
                }
                return@Thread
            }
            if (displays.size == 1) {
                openOnDisplay(displays[0])
                return@Thread
            }
            // More than one external display: ask which one. The
            // dialog MUST be shown by the resumed VncActivity, not
            // from here: a dialog attached to this stopped activity
            // (the viewer is in front) exists as a window but never
            // gains input focus — rig-proven 22 Nov, DPAD and BACK
            // both go to the viewer instead. So route there, like
            // the no-display case, and VncActivity shows the picker
            // directly (EXTRA_SHOW_DISPLAY_PICKER).
            try {
                val intent = Intent(context, VncActivity::class.java).apply {
                    putExtra(VncActivity.EXTRA_SHOW_DISPLAY_PICKER, true)
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                // Explicit in-app intent: unreachable in practice.
                // Fall back to the first display, never strand the
                // user without a TV path.
                Thread { openOnDisplay(displays[0]) }.start()
            }
        }.start()
    }

    /** Open the viewer on one presentation display + report the result. */
    private fun openOnDisplay(display: android.view.Display) {
        val ok = ExternalDisplay.openViewerOn(context, display)
        (context as? android.app.Activity)?.runOnUiThread {
            Toast.makeText(
                context,
                if (ok) context.getString(R.string.tv_opened) else context.getString(R.string.tv_no_display),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Audio toggle (same rule as VncActivity). */
    private fun onAudio(panel: LinearLayout) {
        Thread {
            val nowEnabled = !PulseAudio.isEnabled(context)
            PulseAudio.setEnabled(context, nowEnabled)
            if (nowEnabled) {
                if (GuestSession.booted && X11Session.isTcpDisplayOpen()) {
                    val started = PulseAudio.start(context)
                    if (!started) {
                        (context as? android.app.Activity)?.runOnUiThread {
                            Toast.makeText(context, context.getString(R.string.audio_failed), Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    (context as? android.app.Activity)?.runOnUiThread {
                        Toast.makeText(context, context.getString(R.string.ui_vnc_audio_starts_later), Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                PulseAudio.stop(context)
            }
            (context as? android.app.Activity)?.runOnUiThread {
                Toast.makeText(
                    context,
                    if (nowEnabled) context.getString(R.string.audio_on) else context.getString(R.string.audio_off),
                    Toast.LENGTH_SHORT
                ).show()
                // Tint the audio icon when enabled (white = on, dim = off).
                val btn = panel.getChildAt(2) as? ImageButton
                btn?.imageTintList = android.content.res.ColorStateList.valueOf(
                    if (nowEnabled) 0xFF593BFE.toInt() else 0xFF9E9E9E.toInt()
                )
            }
        }.start()
    }

    /** p111: open the Control Center over the viewer. The context
     *  is the VncActivity, so no NEW_TASK flag is needed (same as
     *  the onTv activity start). Opening pauses the viewer, so the
     *  open panel collapses but the FAB stays. */
    private fun onControlCenter() {
        try {
            context.startActivity(Intent(context, ControlCenterActivity::class.java))
        } catch (_: Exception) {
            // Explicit in-app intent: unreachable in practice.
            // Stay silent rather than promise a panel that did
            // not open.
        }
    }

    /** F8 half B: web remote control, the 6th panel button. Opens
     *  the remote screen; the feature starts only there, never
     *  from this button alone. The panel collapses so it does not
     *  sit over the remote screen covering the address row. */
    private fun onRemote() {
        try {
            collapsePanel()
            context.startActivity(Intent(context, RemoteControlActivity::class.java))
        } catch (_: Exception) {
            // Explicit in-app intent: unreachable in practice.
        }
    }

    // F4: performance HUD ----------------------------------------------

    /** Guest sampler: writes /tmp/mudif-hud/status.txt every second
     *  (guest /tmp is the Android filesDir/tmp bind mount, so the app
     *  reads it as a plain file). Started on HUD toggle-on, killed
     *  on toggle-off / overlay hide. */
    private val samplerScript: String
        get() = """
            #!/bin/sh
            mkdir -p /tmp/mudif-hud
            while true; do
              set -- $(awk '/MemTotal/{t=$2} /MemAvailable/{a=$2} END{print t, a}' /proc/meminfo)
              echo "memTotalKb=$1 memAvailKb=$2 ts=$(date +%s)" > /tmp/mudif-hud/status.txt
              sleep 1
            done
            """.trimIndent()

    private fun startGuestSampler() {
        if (!GuestSession.booted) return
        try {
            val dir = File(context.filesDir, "tmp/mudif-hud")
            dir.mkdirs()
            File(dir, "sampler.sh").writeText(samplerScript)
            // Kill a stale sampler first (an earlier session may have
            // died without killing its loop), then start a fresh one.
            GuestSession.sendCommand(
                "kill \$(cat /tmp/mudif-hud/sampler.pid 2>/dev/null) 2>/dev/null; " +
                    "nohup sh /tmp/mudif-hud/sampler.sh >/tmp/mudif-hud/sampler.log 2>&1 & " +
                    "echo \$! > /tmp/mudif-hud/sampler.pid"
            )
        } catch (_: Exception) {
            // Sampler is best-effort: RAM shows "…" without it.
        }
    }

    private fun stopGuestSampler() {
        try {
            GuestSession.sendCommand(
                "kill \$(cat /tmp/mudif-hud/sampler.pid 2>/dev/null) 2>/dev/null; " +
                    "rm -f /tmp/mudif-hud/sampler.pid"
            )
        } catch (_: Exception) {
            // Best-effort; a stale loop only rewrites a tiny file.
        }
    }

    /** F4: toggle the HUD chip. 5th panel button; tint mirrors the
     *  audio button (white = on, dim = off). */
    private fun onHud(panel: LinearLayout) {
        if (hudShown) hideHud() else showHud()
        (context as? android.app.Activity)?.runOnUiThread {
            val btn = panel.getChildAt(4) as? ImageButton
            btn?.imageTintList = android.content.res.ColorStateList.valueOf(
                if (hudShown) 0xFF593BFE.toInt() else 0xFF9E9E9E.toInt()
            )
        }
    }

    private fun showHud() {
        if (hudView != null) return
        val tv = TextView(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat(); setColor(0xF7FFFFFF.toInt())
                setStroke(dp(1), 0xFFD8DAE3.toInt())
            }
            elevation = 0f // no black shadow (owner order)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            textSize = 12f
            setTextColor(0xFF23233A.toInt())
            typeface = ResourcesCompat.getFont(context, R.font.cairo)
            text = hudText()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(16)
        }
        try {
            wm.addView(tv, params)
            hudView = tv
            hudParams = params
            hudShown = true
            hudTickCount = 0
            startGuestSampler()
            hudHandler.post(hudTick)
        } catch (_: Exception) {
            hudShown = false
        }
    }

    private fun hideHud() {
        hudHandler.removeCallbacks(hudTick)
        stopGuestSampler()
        try { hudView?.let { wm.removeView(it) } } catch (_: Exception) { }
        hudView = null
        hudParams = null
        hudShown = false
    }

    /** 1 s ticker: battery + temperature + guest RAM every tick,
     *  FPS (logcat, 5 s granularity) every 5th tick. */
    private val hudTick = object : Runnable {
        override fun run() {
            if (!hudShown) return
            hudTickCount++
            updateHudText()
            if (hudTickCount % 5 == 0) refreshFpsAsync()
            hudHandler.postDelayed(this, 1000L)
        }
    }

    private fun updateHudText() {
        hudView?.text = hudText()
    }

    private fun hudText(): String {
        // p206 owner: "FPS 0" is not real (static desktop / logcat
        // of another UID unreadable). Show FPS only when a fresh
        // real LorieNative value exists; never invent 0.
        val fpsPart = if (lastFps != null && lastFps!! > 0)
            "FPS " + HudStats.formatFps(lastFps!!) else null
        val ramPart = readGuestRam()
        val (pct, tempTenths) = readBattery()
        val batteryPart = if (pct > 0) {
            context.getString(R.string.ui_hud_battery) + " " + pct + "%"
        } else {
            context.getString(R.string.ui_hud_battery) + " …"
        }
        val tempPart = if (tempTenths != Int.MIN_VALUE && tempTenths != 0) {
            // NOTE (F4): the degree sign renders detached at the line end
            // (bidi); LRI and RLI isolates were both tried and made the
            // layout worse, so the plain string stays. Cosmetic only.
            context.getString(R.string.ui_hud_temp) + " " + HudStats.formatTemp(tempTenths)
        } else {
            context.getString(R.string.ui_hud_temp) + " …"
        }
        val parts = listOfNotNull(fpsPart, ramPart.takeIf { !it.endsWith("…") },
            batteryPart.takeIf { !it.endsWith("…") },
            tempPart.takeIf { !it.endsWith("…") })
        return if (parts.isEmpty()) "الأداء …" else parts.joinToString("  ·  ")
    }

    /** Guest RAM from the sampler status file; "RAM …" when the
     *  sampler has not written yet or its data is older than 3 s. */
    private fun readGuestRam(): String {
        return try {
            val text = File(context.filesDir, "tmp/mudif-hud/status.txt").readText()
            val status = HudStats.parseGuestStatus(text) ?: return "RAM …"
            val ageSec = System.currentTimeMillis() / 1000 - status.tsSec
            if (ageSec < 0 || ageSec > 3) return "RAM …"
            "RAM " + HudStats.formatRam(status.memTotalKb, status.memAvailKb)
        } catch (_: Exception) {
            "RAM …"
        }
    }

    /** Battery level % + temperature tenths °C, same sticky-intent
     *  call as ControlCenterActivity. Returns (-1, MIN_VALUE) when
     *  unreadable. */
    private fun readBattery(): Pair<Int, Int> {
        return try {
            val battery = context.registerReceiver(
                null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            ) ?: return Pair(-1, Int.MIN_VALUE)
            val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
            val temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            Pair(pct, temp)
        } catch (_: Exception) {
            Pair(-1, Int.MIN_VALUE)
        }
    }

    /** FPS from the fork's LorieNative logcat line (own UID logs,
     *  no permission). Runs off the main thread; a failed read
     *  (no logd on this rig) leaves the last value alone. */
    private fun refreshFpsAsync() {
        Thread {
            val out = readLorieLogcat()
            if (out.isEmpty()) return@Thread
            val res = HudStats.parseFpsFromLogcat(out, System.currentTimeMillis())
            (context as? android.app.Activity)?.runOnUiThread {
                lastFps = res.fps
                lastFpsSeen = res.everSeen
                if (hudShown) updateHudText()
            }
        }.start()
    }

    private fun readLorieLogcat(): String {
        return try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("/system/bin/logcat", "-d", "-s", "LorieNative:*", "-t", "20", "-v", "time")
            )
            if (!proc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                proc.destroy()
            }
            proc.inputStream.bufferedReader().readText()
        } catch (e: Exception) {
            if (!logcatFailedLogged) {
                logcatFailedLogged = true
                Log.w("ViewerOverlay", "HUD logcat read failed: " + e.message)
            }
            ""
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics
        ).toInt()
}
