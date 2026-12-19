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
import android.widget.LinearLayout
import android.widget.TextView
import com.bolm.mudif.engine.GuestSession
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mudif desktop shell (owner order 2026-12-19): our own overlay
 * replacing pcmanfm desktop icons and the LXQt panel, drawn to
 * the approved sample exactly: one right icon column with small
 * Arabic labels, bottom taskbar with centred start/pinned/search,
 * clock+date right, language left, and a Windows-classic start
 * panel (search, pinned grid, recommended, user/power). Guest
 * apps launch through the live session; terminal is qterminal.
 */
class DesktopShell(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var column: View? = null
    private var taskbar: View? = null
    private var startPanel: View? = null
    private var clockView: TextView? = null
    private var runningDot: View? = null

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

    private fun launch(cmd: String) {
        try {
            GuestSession.sendCommand(
                "DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 " +
                    "nohup $cmd >/tmp/mudif-shell.log 2>&1 &")
        } catch (_: Exception) { }
        runningDot?.visibility = View.VISIBLE
    }

    private data class Item(val glyph: String, val label: String,
                            val color: Int, val cmd: String)

    private val desktopItems = listOf(
        Item("▦", "حاسبي", 0xFF3B82F6.toInt(), "pcmanfm-qt /root"),
        Item("▤", "المنزل", 0xFFF59E0B.toInt(), "pcmanfm-qt /root"),
        Item("▤", "المستندات", 0xFFF59E0B.toInt(), "pcmanfm-qt /root/Documents"),
        Item("▧", "الصور", 0xFF8B5CF6.toInt(), "pcmanfm-qt /root/Pictures"),
        Item("♪", "الموسيقى", 0xFFEC4899.toInt(), "pcmanfm-qt /root/Music"),
        Item("▤", "التنزيلات", 0xFFF59E0B.toInt(), "pcmanfm-qt /root/Downloads"),
        Item("◎", "Firefox", 0xFFF97316.toInt(), "firefox-esr"),
        Item("♻", "سلة المهملات", 0xFF64748B.toInt(), "pcmanfm-qt trash:///"),
        Item("▭", "قرص محلي", 0xFF94A3B8.toInt(), "pcmanfm-qt /")
    )

    private val pinned = listOf(
        Item(">_", "الطرفية", 0xFF1F2937.toInt(), "qterminal"),
        Item("▤", "ملفات", 0xFFF59E0B.toInt(), "pcmanfm-qt /root"),
        Item("◎", "Firefox", 0xFFF97316.toInt(), "firefox-esr"),
        Item("▦", "المتجر", 0xFF593BFE.toInt(), "mudif-store"),
        Item("⚙", "الإعدادات", 0xFF64748B.toInt(), "lxqt-config"),
        Item("▭", "Writer", 0xFF2563EB.toInt(), "libreoffice --writer"),
        Item("▦", "Calc", 0xFF16A34A.toInt(), "libreoffice --calc"),
        Item("▧", "الصور", 0xFF8B5CF6.toInt(), "pcmanfm-qt /root/Pictures"),
        Item("♪", "الموسيقى", 0xFFEC4899.toInt(), "pcmanfm-qt /root/Music"),
        Item("▶", "الفيديو", 0xFFEF4444.toInt(), "vlc"),
        Item("▤", "المستندات", 0xFFF59E0B.toInt(), "pcmanfm-qt /root/Documents"),
        Item("▤", "التنزيلات", 0xFFF59E0B.toInt(), "pcmanfm-qt /root/Downloads"),
        Item("✚", "حاسبة", 0xFF0EA5E9.toInt(), "galculator"),
        Item("◐", "GIMP", 0xFF475569.toInt(), "gimp"),
        Item("▭", "المنزل", 0xFFF59E0B.toInt(), "pcmanfm-qt /root"),
        Item("♻", "المهملات", 0xFF64748B.toInt(), "pcmanfm-qt trash:///"),
        Item("⚙", "النظام", 0xFF593BFE.toInt(), "lxqt-config"),
        Item(">_", "Shell", 0xFF111827.toInt(), "qterminal")
    )

    private fun iconCell(item: Item, iconDp: Int, labelSp: Float): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(3), dp(2), dp(3))
            addView(TextView(context).apply {
                text = item.glyph; gravity = Gravity.CENTER
                setTextColor(Color.WHITE); textSize = iconDp * 0.42f
                background = rounded(item.color, 8)
                layoutParams = LinearLayout.LayoutParams(dp(iconDp), dp(iconDp))
            })
            addView(TextView(context).apply {
                text = item.label; gravity = Gravity.CENTER; maxLines = 2
                setTextColor(Color.WHITE); textSize = labelSp; typeface = android.graphics.Typeface.DEFAULT_BOLD
                background = rounded(0x66000000, 6); setPadding(dp(4), 0, dp(4), 0)
                setShadowLayer(4f, 0f, 1f, 0xFF000000.toInt())
            })
            setOnClickListener { launch(item.cmd); hideStart() }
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
        // Right icon column, sample order, small labels.
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            desktopItems.forEach { addView(iconCell(it, 30, 9.5f)) }
        }
        try {
            wm.addView(col, overlayParams(dp(76), WindowManager.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.RIGHT, dp(6), dp(4)))
            column = col
        } catch (_: Exception) { }
        // Bottom taskbar: language left, centred start/pinned/search,
        // tray + clock/date right. Running app = purple underline.
        val bar = LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xF2FFFFFF.toInt(), 0, 0xFFE2E0F5.toInt())
            setPadding(dp(10), dp(2), dp(10), dp(2))
            addView(TextView(context).apply {
                text = "عربي"; textSize = 11f; setTextColor(0xFF1E1B3A.toInt())
            })
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(TextView(context).apply {
                text = "⊞"; gravity = Gravity.CENTER; textSize = 20f
                setTextColor(0xFF593BFE.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(36))
                setOnClickListener { toggleStart() }
            })
            pinned.take(5).forEach { item ->
                val cell = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    addView(TextView(context).apply {
                        text = item.glyph; gravity = Gravity.CENTER; textSize = 13f
                        setTextColor(Color.WHITE)
                        background = rounded(item.color, 7)
                        layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                    })
                    val dot = View(context).apply {
                        background = rounded(0xFF593BFE.toInt(), 2)
                        layoutParams = LinearLayout.LayoutParams(dp(16), dp(3))
                            .apply { topMargin = dp(2) }
                        visibility = View.INVISIBLE
                    }
                    if (item.label == "الطرفية") runningDot = dot
                    addView(dot)
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    setOnClickListener { launch(item.cmd) }
                }
                addView(cell)
            }
            addView(TextView(context).apply {
                text = "⌕  ابحث هنا"; gravity = Gravity.CENTER; textSize = 11f
                setTextColor(0xFF475569.toInt())
                background = rounded(0xFFF1F0FA.toInt(), 14, 0xFFE2E0F5.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(110), dp(30))
                    .apply { leftMargin = dp(6) }
                setOnClickListener { launch("lxqt-runner") }
            })
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(TextView(context).apply {
                text = "⌃  ♪  ▭"; textSize = 12f; setTextColor(0xFF475569.toInt())
            })
            clockView = TextView(context).apply {
                gravity = Gravity.CENTER; textSize = 11f
                setTextColor(0xFF1E1B3A.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(92), dp(40))
            }
            addView(clockView)
        }
        try {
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
        val panel = LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.VERTICAL
            background = rounded(0xF7FFFFFF.toInt(), 16, 0xFFE2E0F5.toInt())
            setPadding(dp(18), dp(14), dp(18), dp(12))
            addView(TextView(context).apply {
                text = "⌕   ابحث في التطبيقات والملفات والإعدادات"
                gravity = Gravity.CENTER; textSize = 12f
                setTextColor(0xFF475569.toInt())
                background = rounded(0xFFF1F0FA.toInt(), 16, 0xFFE2E0F5.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(36))
                setOnClickListener { launch("lxqt-runner"); hideStart() }
            })
            addView(TextView(context).apply {
                text = "مثبتة"; textSize = 13f
                setTextColor(0xFF1E1B3A.toInt())
                setPadding(0, dp(12), 0, dp(4))
            })
            addView(GridLayout(context).apply {
                columnCount = 6
                pinned.forEach { val c = iconCell(it, 36, 9.5f); c.layoutParams = GridLayout.LayoutParams().apply { width = (minOf(dp(560), screenW() - dp(32)) - dp(36)) / 6 }; addView(c) }
            })
            addView(TextView(context).apply {
                text = "موصى به"; textSize = 13f
                setTextColor(0xFF1E1B3A.toInt())
                setPadding(0, dp(10), 0, dp(4))
            })
            addView(TextView(context).apply {
                text = "المستندات          التنزيلات          الصور          الموسيقى"
                textSize = 11f; setTextColor(0xFF475569.toInt())
                setOnClickListener { launch("pcmanfm-qt /root/Documents"); hideStart() }
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(14), 0, 0)
                addView(TextView(context).apply {
                    text = "⚙   ⏻"; textSize = 16f; setTextColor(0xFF593BFE.toInt())
                    setOnClickListener { launch("lxqt-config"); hideStart() }
                })
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                addView(TextView(context).apply {
                    text = "مستخدم مضيف"; textSize = 12f
                    setTextColor(0xFF1E1B3A.toInt())
                })
            })
        }
        val w = minOf(dp(560), screenW() - dp(32))
        // dp vs px: cap height in dp (taskbar 46 + pill 40 + gaps)
        val hDp = minOf(430, (screenH() / context.resources.displayMetrics.density).toInt() - 160)
        val h = dp(hDp.coerceAtLeast(240))
        try {
            wm.addView(panel, overlayParams(w, h,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(102)) // above pill bar)
            startPanel = panel
        } catch (_: Exception) { }
    }

    fun hide() {
        hideStart()
        try { column?.let { wm.removeView(it) } } catch (_: Exception) { }
        try { taskbar?.let { wm.removeView(it) } } catch (_: Exception) { }
        column = null; taskbar = null; clockView = null; runningDot = null
    }
}
