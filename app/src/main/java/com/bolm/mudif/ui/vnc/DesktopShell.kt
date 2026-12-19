package com.bolm.mudif.ui.vnc

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.bolm.mudif.R
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.GuestSession
import com.bolm.mudif.ui.store.ProgramStore
import com.bolm.mudif.ui.store.StoreCatalog
import com.bolm.mudif.ui.store.StoreIconLoader
import com.bolm.mudif.ui.store.StoreProgram
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mudif desktop shell (owner order 2026-12-19): our own overlay
 * replacing pcmanfm desktop icons and the LXQt panel.
 *
 * Real installed programs only: the column, taskbar pinned row
 * and start grid are built from the store catalog filtered by
 * ProgramStore.batchStatus (dpkg truth), with each program's
 * real store-icons PNG. No generic glyphs, no invented pinned
 * apps: when nothing is installed (or the check fails) those
 * surfaces stay empty instead of showing fake programs.
 */
class DesktopShell(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var column: View? = null
    private var taskbar: View? = null
    private var startPanel: View? = null
    private var clockView: TextView? = null
    private var installed: List<StoreProgram> = emptyList()
    private val runningDots = HashMap<String, View>()

    private val cairo by lazy { ResourcesCompat.getFont(context, R.font.cairo) }
    private fun applyCairo(v: View) {
        if (v is TextView) v.typeface = cairo
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) applyCairo(v.getChildAt(i))
    }
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()
    private fun screenW() = if (Build.VERSION.SDK_INT >= 30) {
        try { wm.currentWindowMetrics.bounds.width() }
        catch (_: Exception) { context.resources.displayMetrics.widthPixels }
    } else context.resources.displayMetrics.widthPixels
    private fun screenH() = if (Build.VERSION.SDK_INT >= 30) {
        try { wm.currentWindowMetrics.bounds.height() }
        catch (_: Exception) { context.resources.displayMetrics.heightPixels }
    } else context.resources.displayMetrics.heightPixels

    private fun rounded(bg: Int, radius: Int, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(bg); cornerRadius = dp(radius).toFloat()
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun launchProgram(p: StoreProgram) {
        val cmd = when {
            p.method == "win32" -> ProgramStore.win32LaunchCommand(p)
            p.binary.isNullOrBlank() -> return
            else -> {
                val flags = p.flags?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
                val run = p.runAs?.takeIf { it.isNotBlank() }
                    ?.let { "runuser -u $it -- " } ?: ""
                "$run${p.binary}$flags"
            }
        }
        try {
            GuestSession.sendCommand(
                "DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 " +
                    "nohup $cmd >/tmp/mudif-shell.log 2>&1 &")
        } catch (_: Exception) { }
        runningDots[p.id]?.visibility = View.VISIBLE
    }

    private fun launchGuest(cmd: String) {
        try {
            GuestSession.sendCommand(
                "DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 " +
                    "nohup $cmd >/tmp/mudif-shell.log 2>&1 &")
        } catch (_: Exception) { }
    }

    /** Real icon cell: the program's own store-icons PNG only.
     *  A missing PNG hides the cell, never a generic substitute. */
    private fun iconCell(p: StoreProgram, iconDp: Int, labelSp: Float,
                         darkLabel: Boolean = false, labelHeightDp: Int = 26,
                         labelMaxLines: Int = 2): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(3), dp(2), dp(3))
            val img = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(iconDp), dp(iconDp))
            }
            addView(img)
            StoreIconLoader.load(context, p.icon, iconDp, img) { bmp ->
                if (bmp != null) img.setImageBitmap(bmp)
                else visibility = View.GONE
            }
            addView(TextView(context).apply {
                text = p.displayName(context); gravity = Gravity.CENTER; maxLines = labelMaxLines
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(labelHeightDp))
                textSize = labelSp
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                if (darkLabel) {
                    setTextColor(0xFF1E1B3A.toInt())
                } else {
                    setTextColor(Color.WHITE)
                    setShadowLayer(4f, 0f, 1f, 0xFF000000.toInt())
                }
            })
            setOnClickListener { launchProgram(p); hideStart() }
        }

    private fun overlayParams(w: Int, h: Int, gravity: Int, x: Int, y: Int) =
        WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { this.gravity = gravity; this.x = x; this.y = y }

    fun show() {
        if (column != null) return
        buildSurfaces()
        // Real installed state in background (dpkg truth), then
        // rebuild column/taskbar with only installed programs.
        val appCtx = context.applicationContext
        Thread {
            val found = try {
                if (!DebianSystem.isReady(appCtx)) emptyList()
                else {
                    val catalog = StoreCatalog.load(appCtx)
                        .filter { !it.binary.isNullOrBlank() || it.method == "win32" }
                    val states = ProgramStore.batchStatus(appCtx, catalog)
                    if (states == null) emptyList()
                    else catalog.filter { states[it.id] == true }
                }
            } catch (_: Exception) { emptyList() }
            handler.post {
                if (column == null) return@post
                installed = found
                hideSurfaces()
                buildSurfaces()
            }
        }.start()
    }

    private fun hideSurfaces() {
        hideStart()
        try { column?.let { wm.removeView(it) } } catch (_: Exception) { }
        try { taskbar?.let { wm.removeView(it) } } catch (_: Exception) { }
        column = null; taskbar = null; clockView = null
        runningDots.clear()
    }

    private fun buildSurfaces() {
        // Right icon column: installed programs only, capped so
        // the column never runs under the pill/taskbar.
        val hDp = (screenH() / context.resources.displayMetrics.density).toInt()
        val maxItems = ((hDp - 120) / 56).coerceAtLeast(0)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            installed.take(maxItems).forEach { addView(iconCell(it, 30, 9.5f)) }
        }
        try {
            applyCairo(col)
            wm.addView(col, overlayParams(dp(76), WindowManager.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.RIGHT, dp(6), dp(4)))
            column = col
        } catch (_: Exception) { }
        // Bottom taskbar: language left, centred start/pinned/search
        // (pinned = first installed programs, real icons),
        // tray + clock/date right. Running = purple underline.
        val screenDpW = (screenW() / context.resources.displayMetrics.density).toInt()
        val pinnedCount = when {
            screenDpW >= 600 -> 5
            screenDpW >= 480 -> 4
            else -> 3
        }
        val searchW = when {
            screenDpW >= 600 -> 96
            screenDpW >= 480 -> 80
            else -> 64
        }
        val bar = LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xF2FFFFFF.toInt(), 0, 0xFFE2E0F5.toInt())
            setPadding(dp(8), dp(2), dp(8), dp(2))
            // Equal-weight sides: centre group stays centred
            // whatever language/tray/clock widths are.
            val leftBox = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = "عربي"; textSize = 11f; setTextColor(0xFF1E1B3A.toInt())
                })
            }
            addView(leftBox, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            val centerGroup = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(ImageView(context).apply {
                    setImageResource(R.mipmap.ic_launcher)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                    contentDescription = "مضيف"
                    setOnClickListener { toggleStart() }
                })
                installed.take(pinnedCount).forEach { p ->
                    val cell = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                        val img = ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                        }
                        addView(img)
                        StoreIconLoader.load(context, p.icon, 26, img) { bmp ->
                            if (bmp != null) img.setImageBitmap(bmp)
                            else visibility = View.GONE
                        }
                        val dot = View(context).apply {
                            background = rounded(0xFF593BFE.toInt(), 2)
                            layoutParams = LinearLayout.LayoutParams(dp(16), dp(3))
                                .apply { topMargin = dp(2) }
                            visibility = View.INVISIBLE
                        }
                        runningDots[p.id] = dot
                        addView(dot)
                        layoutParams = LinearLayout.LayoutParams(dp(36), dp(40))
                        setOnClickListener { launchProgram(p) }
                    }
                    addView(cell)
                }
                addView(TextView(context).apply {
                    text = "⌕  ابحث هنا"; gravity = Gravity.CENTER; textSize = 11f
                    setTextColor(0xFF475569.toInt())
                    background = rounded(0xFFF1F0FA.toInt(), 14, 0xFFE2E0F5.toInt())
                    layoutParams = LinearLayout.LayoutParams(dp(searchW), dp(30))
                        .apply { leftMargin = dp(6) }
                    setOnClickListener { launchGuest("lxqt-runner") }
                })
            }
            addView(centerGroup, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT))
            val rightBox = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                listOf(
                    android.R.drawable.stat_sys_data_bluetooth,
                    android.R.drawable.ic_lock_silent_mode_off,
                    android.R.drawable.ic_lock_idle_low_battery
                ).forEach { res ->
                    addView(ImageView(context).apply {
                        setImageResource(res)
                        setColorFilter(0xFF475569.toInt())
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                            .apply { leftMargin = dp(3) }
                    })
                }
                val clock = TextView(context).apply {
                    gravity = Gravity.CENTER; textSize = 11f
                    setTextColor(0xFF1E1B3A.toInt())
                    layoutParams = LinearLayout.LayoutParams(dp(78), dp(40))
                }
                clockView = clock
                addView(clock)
            }
            addView(rightBox, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        try {
            applyCairo(bar)
            wm.addView(bar, overlayParams(screenW(), dp(46),
                Gravity.BOTTOM or Gravity.LEFT, 0, 0))
            taskbar = bar
        } catch (_: Exception) { }
        tickClock()
    }

    private fun tickClock() {
        val fmt = SimpleDateFormat("HH:mm\nEEE d MMM", Locale("ar"))
        clockView?.text = fmt.format(Date())
        handler.postDelayed({ if (taskbar != null) tickClock() }, 20000)
    }

    private fun toggleStart() {
        if (startPanel != null) hideStart() else showStart()
    }

    private fun hideStart() {
        try { startPanel?.let { wm.removeView(it) } } catch (_: Exception) { }
        startPanel = null
    }

    private fun showStart() {
        val panelW = minOf(dp(500), maxOf(dp(340), screenW() * 62 / 100),
            screenW() - dp(24))
        val panel = LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.VERTICAL
            background = rounded(0xF7FFFFFF.toInt(), 16, 0xFFE2E0F5.toInt())
            setPadding(dp(16), dp(10), dp(16), dp(8))
            addView(TextView(context).apply {
                text = "⌕   ابحث في التطبيقات والملفات والإعدادات"
                gravity = Gravity.CENTER; textSize = 12f
                setTextColor(0xFF475569.toInt())
                background = rounded(0xFFF1F0FA.toInt(), 16, 0xFFE2E0F5.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(32))
                setOnClickListener { launchGuest("lxqt-runner"); hideStart() }
            })
            val scroll = ScrollView(context).apply {
                isFillViewport = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            body.addView(TextView(context).apply {
                text = "مثبتة"; textSize = 12f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(0xFF1E1B3A.toInt())
                setPadding(0, dp(6), 0, dp(2))
            })
            if (installed.isEmpty()) {
                body.addView(TextView(context).apply {
                    text = "لا برامج مثبتة بعد"; textSize = 11f
                    setTextColor(0xFF475569.toInt())
                })
            } else {
                body.addView(GridLayout(context).apply {
                    columnCount = 6
                    installed.take(12).forEach {
                        val c = iconCell(it, 28, 9f, darkLabel = true,
                                labelHeightDp = 16, labelMaxLines = 1)
                        c.layoutParams = GridLayout.LayoutParams().apply {
                            width = (panelW - dp(32)) / 6
                            height = dp(52)
                        }
                        addView(c)
                    }
                })
                val recommended = installed.drop(12).take(4)
                    .ifEmpty { installed.drop(6).take(4) }
                    .ifEmpty { installed.take(4) }
                body.addView(TextView(context).apply {
                    text = "موصى به"; textSize = 12f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(0xFF1E1B3A.toInt())
                    setPadding(0, dp(6), 0, dp(2))
                })
                body.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    recommended.forEach { p ->
                        addView(LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                            val img = ImageView(context).apply {
                                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                            }
                            addView(img)
                            StoreIconLoader.load(context, p.icon, 22, img) { bmp ->
                                if (bmp != null) img.setImageBitmap(bmp)
                                else visibility = View.GONE
                            }
                            addView(TextView(context).apply {
                                text = p.displayName(context)
                                textSize = 9f; maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                gravity = Gravity.CENTER
                                includeFontPadding = false
                                setTextColor(0xFF1E1B3A.toInt())
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT, dp(14))
                            })
                            setOnClickListener { launchProgram(p); hideStart() }
                        })
                    }
                })
            }
            scroll.addView(body)
            addView(scroll)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(0xFFF1F0FA.toInt(), 12)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(40)).apply {
                    topMargin = dp(6)
                }
                addView(TextView(context).apply {
                    text = "⏻  طاقة"; textSize = 13f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(0xFF593BFE.toInt())
                    setOnClickListener { hideStart() }
                })
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                addView(TextView(context).apply {
                    text = "مستخدم مضيف  ●"; textSize = 12f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(0xFF1E1B3A.toInt())
                })
            })
        }
        val w = panelW
        val screenDp = (screenH() / context.resources.displayMetrics.density).toInt()
        // Above the taskbar like Windows (covers the pill while
        // open); sized so pinned rows + recommended fit without
        // scrolling in landscape, ScrollView is only a fallback.
        val hDp = minOf(460, screenDp - 64)
        val h = dp(hDp.coerceAtLeast(260))
        try {
            applyCairo(panel)
            wm.addView(panel, overlayParams(w, h,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(54)))
            startPanel = panel
        } catch (_: Exception) { }
    }

    fun hide() {
        hideSurfaces()
    }
}
