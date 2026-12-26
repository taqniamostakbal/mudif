package com.bolm.mudif.ui.terminal

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.bolm.mudif.R
import com.bolm.mudif.databinding.FragmentTerminalBinding
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.EngineCheck
import com.bolm.mudif.engine.GuestSession
import com.bolm.mudif.engine.RootfsManager
import com.google.android.material.snackbar.Snackbar
import com.offsec.nhterm.backend.TerminalSession
import com.offsec.nhterm.frontend.session.terminal.BasicViewClient
import com.offsec.nhterm.frontend.session.view.TerminalView
import java.io.File
import java.util.Locale

/** Mudif external terminal, sample B: light shell, dark terminal card,
 * real PTY tabs/split/search/copy/keys and real device stats. */
class TerminalFragment : Fragment() {
    private var _binding: FragmentTerminalBinding? = null
    private val binding get() = _binding!!
    private data class Tab(val name: String, val session: TerminalSession, val main: Boolean)
    private val tabs = mutableListOf<Tab>()
    private var active = 0
    private var splitIndex: Int? = null
    private var ctrl = false
    private var alt = false
    private var searchHits: List<Int> = emptyList()
    private var searchPos = -1
    private var lastCpuTotal = 0L
    private var lastCpuIdle = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val statsTick = object : Runnable {
        override fun run() { updateStats(); handler.postDelayed(this, 2000) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentTerminalBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupKeys(); setupActions(); handler.post(statsTick)
        val system = GuestSession.currentSystem
        val ready = if (system == GuestSession.GuestSystem.DEBIAN)
            DebianSystem.isReady(requireContext()) else RootfsManager.isReady(requireContext())
        if (!ready) {
            binding.termStatus.text = getString(R.string.ui_term_system_not_installed)
            Snackbar.make(binding.root, R.string.ui_term_system_not_installed, Snackbar.LENGTH_LONG).show()
            return
        }
        val app = requireContext().applicationContext
        Thread {
            val ok = GuestSession.bootContainer(app, system)
            activity?.runOnUiThread {
                if (_binding == null) return@runOnUiThread
                val s = GuestSession.session
                if (!ok || s == null) {
                    binding.termStatus.text = getString(R.string.ui_term_container_failed, GuestSession.lastError ?: "")
                    return@runOnUiThread
                }
                if (tabs.isEmpty()) tabs.add(Tab("الرئيسية", s, true))
                else tabs[0] = Tab("الرئيسية", s, true)
                active = 0; renderTabs(); attachAll(); updateStatus()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        val s = GuestSession.session
        if (_binding != null && s != null && tabs.isNotEmpty() && tabs[0].session !== s) {
            tabs[0] = Tab("الرئيسية", s, true); renderTabs(); attachAll()
        }
    }

    private fun updateStatus() {
        val arch = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
        val name = if (GuestSession.currentSystem == GuestSession.GuestSystem.DEBIAN) "Debian" else "Alpine"
        binding.termStatus.text = "$name · $arch · متصلة"
    }

    private fun setupActions() {
        binding.btnSearch.setOnClickListener {
            binding.searchBar.visibility = if (binding.searchBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (binding.searchBar.visibility == View.VISIBLE) binding.searchInput.requestFocus()
        }
        binding.btnCopy.setOnClickListener { copyTranscript() }
        binding.btnSplit.setOnClickListener { toggleSplit() }
        binding.btnSend.setOnClickListener { sendInput() }
        binding.commandInput.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) { sendInput(); true } else false
        }
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { runSearch(s?.toString().orEmpty()) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        binding.searchPrev.setOnClickListener { stepSearch(-1) }
        binding.searchNext.setOnClickListener { stepSearch(1) }
    }

    private fun activeSession(): TerminalSession? = tabs.getOrNull(active)?.session

    private fun write(bytes: ByteArray) {
        val s = activeSession() ?: return
        try { s.write(bytes, 0, bytes.size) } catch (e: Exception) {
            Snackbar.make(binding.root, e.message ?: "write failed", Snackbar.LENGTH_SHORT).show()
        }
    }
    private fun writeText(text: String) = write(text.toByteArray(Charsets.UTF_8))

    private fun sendInput() {
        val raw = binding.commandInput.text.toString()
        if (raw.isEmpty()) { writeText("\n"); return }
        var out = raw
        if (ctrl && raw.length == 1) {
            val c = raw[0].uppercaseChar()
            if (c in '@'..'_') out = (c.code - 64).toChar().toString()
            setCtrl(false)
        } else if (alt) { out = "\u001B$raw"; setAlt(false) }
        writeText(out + "\n")
        binding.commandInput.text.clear()
    }

    private fun setupKeys() {
        val keys = listOf("ESC", "TAB", "CTRL", "ALT", "↑", "↓", "DEL")
        keys.forEachIndexed { i, label ->
            val tv = TextView(requireContext()).apply {
                text = label; gravity = Gravity.CENTER; textSize = 12.5f
                typeface = Typeface.MONOSPACE; setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#3D3570"))
                background = ContextCompat.getDrawable(requireContext(), R.drawable.term_card_white)
                setPadding(0, dp(9), 0, dp(9)); isClickable = true
                tag = label
                setOnClickListener {
                    when (label) {
                        "ESC" -> writeText("\u001B")
                        "TAB" -> writeText("\t")
                        "CTRL" -> setCtrl(!ctrl)
                        "ALT" -> setAlt(!alt)
                        "↑" -> writeText("\u001B[A")
                        "↓" -> writeText("\u001B[B")
                        "DEL" -> write(byteArrayOf(127))
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (i > 0) lp.marginStart = dp(7)
            binding.keysRow.addView(tv, lp)
        }
    }
    private fun keyView(label: String): TextView? {
        for (i in 0 until binding.keysRow.childCount) {
            val v = binding.keysRow.getChildAt(i)
            if (v.tag == label) return v as TextView
        }; return null
    }
    private fun paintKey(label: String, on: Boolean) {
        keyView(label)?.apply {
            background = ContextCompat.getDrawable(requireContext(),
                if (on) R.drawable.term_tab_active else R.drawable.term_card_white)
            setTextColor(if (on) Color.WHITE else Color.parseColor("#3D3570"))
        }
    }
    private fun setCtrl(v: Boolean) { ctrl = v; paintKey("CTRL", v) }
    private fun setAlt(v: Boolean) { alt = v; paintKey("ALT", v) }

    private fun renderTabs() {
        binding.tabsRow.removeAllViews()
        tabs.forEachIndexed { index, tab ->
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(requireContext(),
                    if (index == active) R.drawable.term_tab_active else R.drawable.term_tab_idle)
                setPadding(dp(13), dp(8), dp(10), dp(8)); isClickable = true
                setOnClickListener { active = index; renderTabs(); attachAll() }
            }
            val dot = View(requireContext()).apply {
                background = ContextCompat.getDrawable(requireContext(), R.drawable.dot_online)
            }
            row.addView(dot, LinearLayout.LayoutParams(dp(7), dp(7)))
            val label = TextView(requireContext()).apply {
                text = tab.name; textSize = 13f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (index == active) Color.WHITE else Color.parseColor("#5B5485"))
            }
            val llp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            llp.marginStart = dp(7); row.addView(label, llp)
            val x = TextView(requireContext()).apply {
                text = "×"; textSize = 15f
                setTextColor(if (index == active) Color.WHITE else Color.parseColor("#8A84AD"))
                setPadding(dp(7), 0, dp(2), 0); isClickable = true
                setOnClickListener { closeTab(index) }
            }
            row.addView(x)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            if (index > 0) lp.marginStart = dp(8)
            binding.tabsRow.addView(row, lp)
        }
        val plus = TextView(requireContext()).apply {
            text = "+"; gravity = Gravity.CENTER; textSize = 20f
            setTextColor(Color.parseColor("#593BFE"))
            background = ContextCompat.getDrawable(requireContext(), R.drawable.term_tab_idle)
            isClickable = true; setOnClickListener { newTab() }
        }
        val lp = LinearLayout.LayoutParams(dp(34), dp(34)); lp.marginStart = dp(8)
        binding.tabsRow.addView(plus, lp)
    }

    private fun closeTab(index: Int) {
        val tab = tabs.getOrNull(index) ?: return
        if (tab.main) {
            // Restart the main guest session for real.
            val app = requireContext().applicationContext
            Thread {
                GuestSession.stop()
                val ok = GuestSession.bootContainer(app, GuestSession.currentSystem)
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    val s = GuestSession.session
                    if (ok && s != null) { tabs[0] = Tab("الرئيسية", s, true); active = 0; renderTabs(); attachAll() }
                    else Snackbar.make(binding.root, GuestSession.lastError ?: "restart failed", Snackbar.LENGTH_LONG).show()
                }
            }.start(); return
        }
        try { tab.session.finishIfRunning() } catch (_: Exception) {}
        tabs.removeAt(index)
        if (splitIndex == index) splitIndex = null
        else if ((splitIndex ?: -1) > index) splitIndex = splitIndex!! - 1
        active = active.coerceIn(0, tabs.lastIndex)
        renderTabs(); attachAll()
    }

    private fun newTab(select: Boolean = true): Int {
        val s = createGuestSession() ?: run {
            Snackbar.make(binding.root, "تعذر إنشاء جلسة جديدة", Snackbar.LENGTH_LONG).show(); return -1
        }
        tabs.add(Tab("جلسة ${tabs.size + 1}", s, false))
        if (select) active = tabs.lastIndex
        renderTabs(); attachAll()
        return tabs.lastIndex
    }

    private fun createGuestSession(): TerminalSession? {
        return try {
            val app = requireContext().applicationContext
            val callback = object : TerminalSession.SessionChangedCallback {
                override fun onTextChanged(changedSession: TerminalSession?) { refreshViews() }
                override fun onColorsChanged(session: TerminalSession?) { refreshViews() }
                override fun onTitleChanged(changedSession: TerminalSession?) {}
                override fun onSessionFinished(finishedSession: TerminalSession?) { refreshViews() }
                override fun onClipboardText(session: TerminalSession?, text: String?) {}
                override fun onBell(session: TerminalSession?) {}
            }
            val s = TerminalSession("/system/bin/sh", app.dataDir.absolutePath, null, null, callback)
            s.updateSize(80, 24)
            val filesDir = app.filesDir.absolutePath
            File(app.filesDir, "tmp").mkdirs(); File(app.filesDir, "run").mkdirs(); File(app.filesDir, "proot_tmp").mkdirs()
            val loader = File(app.applicationInfo.nativeLibraryDir, "libtiny_loader.so")
            val binDir = EngineCheck.binDir(app).absolutePath
            val env = "export BIN_DIR=$filesDir/bin\n" +
                "export CACHE_DIR=$filesDir\n" +
                "export PATH=\$BIN_DIR:\$PATH\n" +
                "export LD_LIBRARY_PATH=$binDir:\$LD_LIBRARY_PATH\n" +
                "export PROOT_LOADER=${loader.absolutePath}\n" +
                "export PROOT_TMP_DIR=$filesDir/proot_tmp\n" +
                "export PROOT_NO_SECCOMP=1\n"
            val script = if (GuestSession.currentSystem == GuestSession.GuestSystem.DEBIAN)
                DebianSystem.writeBootScript(app) else RootfsManager.writeBootScript(app)
            if (script == null) { s.finishIfRunning(); return null }
            val bytes = (env + "source ${script.absolutePath}\n").toByteArray(Charsets.UTF_8)
            s.write(bytes, 0, bytes.size)
            s
        } catch (e: Exception) { null }
    }

    private fun toggleSplit() {
        if (splitIndex != null) {
            splitIndex = null
        } else {
            var idx = tabs.indices.firstOrNull { it != active }
            if (idx == null) idx = newTab(select = false)
            if (idx < 0) return
            splitIndex = idx
        }
        attachAll()
    }

    private fun attach(view: TerminalView, session: TerminalSession?) {
        if (session == null) return
        view.setTextSize(34)
        view.attachSession(session)
        view.setTerminalViewClient(BasicViewClient(view))
        view.setBackgroundColor(0xFF17122E.toInt())
        view.onScreenUpdated()
    }
    private fun attachAll() {
        if (_binding == null) return
        attach(binding.terminalView, activeSession())
        val split = splitIndex
        binding.terminalView2.visibility = if (split != null) View.VISIBLE else View.GONE
        binding.splitDivider.visibility = binding.terminalView2.visibility
        if (split != null) attach(binding.terminalView2, tabs.getOrNull(split)?.session)
        GuestSession.onScreenUpdate = { activity?.runOnUiThread { refreshViews() } }
        binding.terminalView.requestFocus()
    }
    private fun refreshViews() {
        activity?.runOnUiThread {
            if (_binding == null) return@runOnUiThread
            binding.terminalView.onScreenUpdated()
            if (binding.terminalView2.visibility == View.VISIBLE) binding.terminalView2.onScreenUpdated()
        }
    }

    /** Real transcript via the emulator screen, reflection across
     * nhterm versions; empty string when unavailable. */
    private fun transcript(): String {
        val s = activeSession() ?: return ""
        fun call(obj: Any?, name: String): Any? = try {
            obj?.javaClass?.methods?.firstOrNull { it.name == name && it.parameterCount == 0 }
                ?.apply { isAccessible = true }?.invoke(obj)
        } catch (_: Exception) { null }
        fun field(obj: Any?, vararg names: String): Any? {
            var c: Class<*>? = obj?.javaClass
            while (c != null) {
                for (n in names) try {
                    val f = c.getDeclaredField(n); f.isAccessible = true; return f.get(obj)
                } catch (_: Exception) {}
                c = c.superclass
            }; return null
        }
        val emulator = call(s, "getEmulator") ?: field(s, "mEmulator", "emulator")
        val screen = call(emulator, "getScreen") ?: field(emulator, "mScreen", "screen")
        val text = call(screen, "getTranscriptText") ?: call(emulator, "getTranscriptText")
            ?: call(screen, "getTranscriptTextWithFullLinesJoined")
        return (text as? String)?.trim().orEmpty()
    }

    private fun copyTranscript() {
        val text = transcript()
        if (text.isEmpty()) {
            Snackbar.make(binding.root, "ما كاين حتى إخراج للنسخ دابا", Snackbar.LENGTH_SHORT).show(); return
        }
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Mudif terminal", text))
        Snackbar.make(binding.root, "تنسخ إخراج الطرفية (${text.length} حرف)", Snackbar.LENGTH_SHORT).show()
    }

    private fun runSearch(query: String) {
        val text = transcript()
        searchHits = if (query.isEmpty() || text.isEmpty()) emptyList() else {
            val hits = mutableListOf<Int>(); var i = text.indexOf(query, 0, ignoreCase = true)
            while (i >= 0) { hits.add(i); i = text.indexOf(query, i + query.length, ignoreCase = true) }
            hits
        }
        searchPos = if (searchHits.isEmpty()) -1 else 0
        binding.searchCount.text = "${searchHits.size} نتائج"
        if (searchHits.isNotEmpty()) showHit()
    }
    private fun stepSearch(delta: Int) {
        if (searchHits.isEmpty()) return
        searchPos = (searchPos + delta).mod(searchHits.size)
        showHit()
    }
    private fun showHit() {
        val text = transcript(); val at = searchHits.getOrNull(searchPos) ?: return
        val start = (at - 40).coerceAtLeast(0)
        val end = (at + binding.searchInput.text.length + 40).coerceAtMost(text.length)
        val snippet = text.substring(start, end).replace("\n", " ")
        binding.searchCount.text = "${searchPos + 1}/${searchHits.size}"
        Snackbar.make(binding.root, snippet, Snackbar.LENGTH_LONG).show()
    }

    private fun updateStats() {
        if (_binding == null) return
        val ctx = requireContext()
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        val usedGb = (mi.totalMem - mi.availMem) / 1073741824.0
        val ramPct = if (mi.totalMem > 0) ((mi.totalMem - mi.availMem) * 100 / mi.totalMem).toInt() else 0
        binding.statRam.text = String.format(Locale.US, "%.1f GB", usedGb)
        binding.barRam.progress = ramPct
        // CPU from /proc/stat delta.
        try {
            val line = File("/proc/stat").bufferedReader().readLine().orEmpty()
            val p = line.split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (p.size >= 5) {
                val idle = p[3] + p[4]; val total = p.sum()
                if (lastCpuTotal > 0 && total > lastCpuTotal) {
                    val pct = (100 - (idle - lastCpuIdle) * 100 / (total - lastCpuTotal)).toInt().coerceIn(0, 100)
                    binding.statCpu.text = "$pct%"; binding.barCpu.progress = pct
                }
                lastCpuTotal = total; lastCpuIdle = idle
            }
        } catch (_: Exception) { binding.statCpu.text = "، " }
        val battery = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        binding.statBattery.text = if (pct >= 0) "$pct%" else "، "
        binding.barBattery.progress = pct.coerceAtLeast(0)
        val tempTenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        if (tempTenths != Int.MIN_VALUE) {
            val c = tempTenths / 10.0
            binding.statTemp.text = String.format(Locale.US, "%.0f°C", c)
            binding.barTemp.progress = (c * 100 / 60).toInt().coerceIn(0, 100)
        } else binding.statTemp.text = "، "
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        handler.removeCallbacks(statsTick)
        GuestSession.onScreenUpdate = null
        tabs.filter { !it.main }.forEach { try { it.session.finishIfRunning() } catch (_: Exception) {} }
        tabs.clear(); splitIndex = null
        _binding = null
        super.onDestroyView()
    }
}
