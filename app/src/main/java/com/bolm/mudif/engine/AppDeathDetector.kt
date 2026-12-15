package com.bolm.mudif.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import android.util.Log
import com.bolm.mudif.ui.store.StoreIconLoader
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/**
 * p74: the spontaneous app deaths, and the memory pressure behind
 * them.
 *
 * The pattern (p44-p53 rig rounds, 11 deaths): the process dies
 * with no Java FATAL, no native Fatal signal, no tombstone line,
 * and restarts cleanly with chat history intact. That is a SIGKILL
 * from outside the process, not an exception inside it. The deaths
 * cluster in rounds where the device is under memory pressure
 * (p53: turns 65-87 s where p52 answered the same turns in 2.7 s;
 * p47: a 1.4 GB model download in progress; p44: Ollama holding
 * a ~4 GB model resident on an 8 GB box, death while idle on the
 * agent tab), and the rig logcat is flooded by lowmemorykiller
 * spam. The hypothesis is H1: Android's lowmemorykiller kills the
 * app under device-wide memory pressure. The app had no response
 * to memory pressure at all: no Application class, no
 * onTrimMemory anywhere, no cache shedding, so when the system
 * warned, the app kept its full footprint and stayed a prime
 * kill candidate.
 *
 * This object does two things, and nothing else:
 *
 * 1. Shed on pressure. [onMemoryPressure] is called from
 *    MudifApplication.onTrimMemory / onLowMemory. It evicts the
 *    store icon bitmap cache (12 MB) and records the trim level
 *    with a timestamp, so the next death record shows whether
 *    the system warned us first. The cache rebuilds on demand
 *    (icons re-decode), so shedding can never break a screen.
 *    (The Lottie cache class lives at
 *    com.airbnb.lottie.model.LottieCompositionCache in 6.7.1,
 *    not in com.airbnb.lottie; the shed deliberately skips
 *    it: its 5 compositions are tiny JSONs re-parsed on
 *    demand, so clearing it would save almost nothing.)
 *
 * 2. Prove the next death's cause. A heartbeat state file
 *    (filesDir/tmp/mudif-state.json) records the last known tab,
 *    action, foreground/background state, and memory numbers
 *    (device avail/total/threshold/lowMemory plus the app's own
 *    PSS) at most every 5 s, and on every turn send, stream
 *    update, and reply. On the next process start, [recordStart]
 *    reads the previous state: if it was never marked a clean
 *    exit, the previous process died, and the last state is
 *    appended to filesDir/tmp/mudif-deaths.jsonl. Both files live
 *    in filesDir/tmp, which the guest reads as /tmp (same
 *    bind-mount as the usage log), so the rig round reads them
 *    from the guest with no run-as. A death whose last heartbeat
 *    shows ample free memory with lowMemory=false falsifies H1
 *    and moves the suspect to a native crash or a system kill;
 *    a death whose last heartbeat shows availMem near the
 *    threshold with lowMemory=true confirms it.
 *
 * A death recorded with foreground=false is a routine background
 * reclaim (Android kills backgrounded apps for memory all the
 * time); only foreground=true deaths are the defect. The state
 * file is written atomically (temp file + rename) so a death
 * mid-write cannot corrupt it. All file IO runs on one daemon
 * thread and never throws: detection can never break the app.
 *
 * p79, FALSE POSITIVES (rig-proven, p78 round: 19 entries for 1
 * real death): MudifApplication.onCreate runs in EVERY process of
 * the app, including the fork's :xserver service process (its
 * manifest declares android:process=":xserver"). Every desktop
 * entry starts that process, its recordStart read the main
 * process's state file (clean=false during normal use) and
 * appended a "death" for a main process that was alive and still
 * heartbeating afterwards (same session/pid, heartbeat continued).
 * Two guards now: (1) the detector runs in the MAIN process only
 * (process name == package name); (2) before appending, the
 * previous session's pid must not still be our main process
 * (cmdline exactly the package name, so pid reuse cannot fake
 * it). A pause/resume cycle now adds no entry; a real unclean
 * death still adds exactly one.
 */
object AppDeathDetector {

    private const val TAG = "AppDeaths"
    private const val STATE_FILE = "mudif-state.json"
    private const val DEATHS_FILE = "mudif-deaths.jsonl"
    private const val MAX_DEATHS = 100
    private const val MIN_HEARTBEAT_MS = 5_000L

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mudif-death-detector").apply { isDaemon = true }
    }
    private val lock = Any()

    @Volatile private var sessionId: String? = null
    @Volatile private var startedTs = 0L
    @Volatile private var lastHeartbeatMs = 0L
    @Volatile private var lastTab = "start"
    @Volatile private var lastAction = "start"
    @Volatile private var lastForeground = true
    @Volatile private var lastTrimLevel: String? = null
    @Volatile private var lastTrimTs = 0L

    // p79: cached per process (each process has its own statics,
    // so caching is correct). Null until the first check.
    @Volatile private var mainProcess: Boolean? = null

    /**
     * p79: true only in the MAIN process (process name exactly the
     * package name). Application.getProcessName needs API 28, the
     * minSdk is 28. The :xserver service process (and any future
     * secondary process) gets false and the detector stays silent
     * there: its recordStart would otherwise read the main
     * process's state file and count a live process as dead.
     */
    private fun isMainProcess(appCtx: Context): Boolean {
        var v = mainProcess
        if (v == null) {
            v = try {
                android.app.Application.getProcessName() == appCtx.packageName
            } catch (_: Exception) {
                false
            }
            mainProcess = v
        }
        return v
    }

    /**
     * p79: true when a process with this pid is alive AND is our
     * main process (its /proc/<pid>/cmdline is exactly the package
     * name). A missing pid (dead process) reads as false. Pid
     * reuse is safe: a reused pid belongs to another app (or to
     * our :xserver process, whose cmdline carries the ":xserver"
     * suffix), never to the main process under this exact name.
     */
    private fun isMainProcessAlive(appCtx: Context, pid: Int): Boolean {
        return try {
            val raw = File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8)
            raw.trim('\u0000').trim() == appCtx.packageName
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Call once per process start, from Application.onCreate,
     * before any activity exists. If the previous state file was
     * never marked a clean exit, the previous process died: its
     * last state is appended to the deaths log. A fresh state
     * file is then written for this session. Submissions run in
     * order on the single IO thread, so no heartbeat can
     * overwrite the previous state before it is read.
     */
    fun recordStart(context: Context) {
        val appCtx = context.applicationContext
        // p79: main process only. A secondary process start (the
        // :xserver service on every desktop entry) is not a death.
        if (!isMainProcess(appCtx)) return
        sessionId = UUID.randomUUID().toString()
        startedTs = System.currentTimeMillis()
        lastTab = "start"
        lastAction = "start"
        lastForeground = true
        lastTrimLevel = null
        lastTrimTs = 0L
        io.execute {
            try {
                val dir = stateDir(appCtx)
                val stateFile = File(dir, STATE_FILE)
                if (stateFile.exists()) {
                    val raw = try { stateFile.readText() } catch (_: Exception) { "" }
                    val prev = try { JSONObject(raw) } catch (_: Exception) { null }
                    val wasClean = prev?.optBoolean("clean", false) ?: false
                    val prevSession = prev?.optString("session", "")
                    val prevPid = prev?.optInt("pid", -1) ?: -1
                    // p79: heartbeat-continuation check. When the
                    // previous session's pid is still our main
                    // process, it did not die: a second process
                    // start (or a stale state file) must not count
                    // as a death.
                    val prevAlive = prevPid > 0 && isMainProcessAlive(appCtx, prevPid)
                    if (!wasClean && prevSession != sessionId && !prevAlive) {
                        appendDeathLocked(appCtx, prev, prevPid)
                    }
                }
                writeStateLocked(appCtx, force = true)
            } catch (e: Exception) {
                Log.w(TAG, "recordStart failed (best-effort)", e)
            }
        }
    }

    /**
     * Record where the app is and how much memory the device has.
     * Throttled to one write per 5 s unless [force] is true (turn
     * send / reply always force, so a death mid-turn leaves a
     * snapshot no older than the turn itself). Cheap: one small
     * JSON write on a background thread.
     */
    fun heartbeat(
        context: Context,
        tab: String,
        action: String,
        force: Boolean = false,
        foreground: Boolean = true
    ) {
        // p79: main process only (see recordStart).
        if (!isMainProcess(context.applicationContext)) return
        val now = System.currentTimeMillis()
        if (!force && now - lastHeartbeatMs < MIN_HEARTBEAT_MS) return
        lastHeartbeatMs = now
        lastTab = tab
        lastAction = action
        lastForeground = foreground
        val appCtx = context.applicationContext
        io.execute {
            try {
                writeStateLocked(appCtx, force = true)
            } catch (e: Exception) {
                Log.w(TAG, "heartbeat failed (best-effort)", e)
            }
        }
    }

    /** Mark this session as exited cleanly (user BACK out of the
     *  last activity). A later start then does NOT count a death.
     *  Only call when the activity is really finishing: a process
     *  kill never runs onDestroy, so an unmarked state always
     *  means the process died. */
    fun markCleanExit(context: Context) {
        val appCtx = context.applicationContext
        // p79: main process only (see recordStart).
        if (!isMainProcess(appCtx)) return
        io.execute {
            try {
                val dir = stateDir(appCtx)
                val stateFile = File(dir, STATE_FILE)
                if (!stateFile.exists()) return@execute
                val prev = try { JSONObject(stateFile.readText()) } catch (_: Exception) { return@execute }
                if (prev.optString("session", "") != sessionId) return@execute
                prev.put("clean", true)
                prev.put("ts", System.currentTimeMillis())
                writeAtomically(stateFile, prev.toString())
            } catch (e: Exception) {
                Log.w(TAG, "markCleanExit failed (best-effort)", e)
            }
        }
    }

    /**
     * The system says memory is tight. Shed every rebuildable
     * cache now (icon bitmaps re-decode), record the level and
     * time in the state file, and heartbeat so the record is
     * fresh. Called on the main thread from
     * Application.onTrimMemory / onLowMemory; the eviction is
     * a hash-map clear, a few milliseconds at most.
     */
    fun onMemoryPressure(context: Context, level: Int) {
        // p79: main process only. The icon cache lives in the main
        // process; shedding from :xserver would evict nothing.
        if (!isMainProcess(context.applicationContext)) return
        lastTrimLevel = levelName(level)
        lastTrimTs = System.currentTimeMillis()
        try {
            StoreIconLoader.evictAll()
        } catch (e: Exception) {
            Log.w(TAG, "icon cache evict failed", e)
        }
        heartbeat(context, tab = lastTab, action = "trim_${levelName(level)}", force = true, foreground = lastForeground)
    }

    private fun levelName(level: Int): String = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
        else -> "LEVEL_$level"
    }

    private fun stateDir(appCtx: Context): File =
        File(appCtx.filesDir, "tmp").apply { mkdirs() }

    private fun memorySnapshot(appCtx: Context): JSONObject {
        val out = JSONObject()
        try {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            out.put("availMemKb", info.availMem / 1024)
            out.put("totalMemKb", info.totalMem / 1024)
            out.put("thresholdKb", info.threshold / 1024)
            out.put("lowMemory", info.lowMemory)
        } catch (_: Exception) {
        }
        try {
            val memInfo = Debug.MemoryInfo()
            Debug.getMemoryInfo(memInfo)
            out.put("appPssKb", memInfo.totalPss)
            out.put("appJavaPssKb", memInfo.dalvikPss)
            out.put("appNativePssKb", memInfo.nativePss)
        } catch (_: Exception) {
        }
        return out
    }

    private fun buildState(appCtx: Context): JSONObject {
        return JSONObject().apply {
            put("session", sessionId)
            put("pid", Process.myPid())
            put("startedTs", startedTs)
            put("ts", System.currentTimeMillis())
            put("tab", lastTab)
            put("action", lastAction)
            put("foreground", lastForeground)
            put("clean", false)
            put("memory", memorySnapshot(appCtx))
            put("lastTrimLevel", lastTrimLevel)
            put("lastTrimTs", lastTrimTs)
        }
    }

    private fun writeStateLocked(appCtx: Context, force: Boolean) {
        val dir = stateDir(appCtx)
        val stateFile = File(dir, STATE_FILE)
        writeAtomically(stateFile, buildState(appCtx).toString())
    }

    /**
     * p130: the system's own verdict on why the previous process
     * exited (API 30+; his phone is API 30, the rig API 34).
     * Hypothesis under test: the silent deaths are a native crash
     * in the main process (H4). Falsifier: a death record whose
     * exitInfo.reason is REASON_CRASH_NATIVE proves H4; a record
     * with REASON_SIGNALED / REASON_LOW_MEMORY / REASON_OTHER and
     * no crash trace kills H4 for that death and names the real
     * killer class. Rig deaths already correlate 6/6 with
     * Redroid SYSTEM_RESTART (H6, rig-only); this capture is what
     * decides the question on a real phone, where no death has
     * ever been recorded. Trace capped at 8 KB (tombstone head).
     */
    private fun exitInfoFor(appCtx: Context, prevPid: Int): JSONObject {
        val out = JSONObject()
        if (Build.VERSION.SDK_INT < 30) {
            out.put("unavailable", "api<30")
            return out
        }
        try {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val reasons = am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 10)
            val match = reasons.firstOrNull { it.pid == prevPid }
                ?: reasons.firstOrNull { it.processName == appCtx.packageName }
            if (match == null) {
                out.put("unavailable", "no-exit-record")
                return out
            }
            out.put("pid", match.pid)
            out.put("reason", match.reason)
            out.put("reasonName", reasonName(match.reason))
            out.put("status", match.status)
            out.put("importance", match.importance)
            out.put("timestamp", match.timestamp)
            out.put("description", match.description ?: JSONObject.NULL)
            try {
                match.traceInputStream?.use { stream ->
                    val buf = ByteArray(8192)
                    val n = stream.read(buf)
                    if (n > 0) out.put("traceHead", String(buf, 0, n, Charsets.UTF_8))
                }
            } catch (_: Exception) {
            }
        } catch (e: Exception) {
            out.put("unavailable", e.javaClass.simpleName)
        }
        return out
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        else -> "REASON_$reason"
    }

    private fun appendDeathLocked(appCtx: Context, lastState: JSONObject?, prevPid: Int) {
        try {
            val dir = stateDir(appCtx)
            val file = File(dir, DEATHS_FILE)
            val line = JSONObject().apply {
                put("detectedTs", System.currentTimeMillis())
                put("lastState", lastState ?: JSONObject().put("raw", "unparseable"))
                put("exitInfo", exitInfoFor(appCtx, prevPid))
            }.toString()
            synchronized(lock) {
                file.appendText(line + "\n")
                val lines = try { file.readLines() } catch (_: Exception) { return }
                if (lines.size > MAX_DEATHS) {
                    file.writeText(lines.takeLast(MAX_DEATHS).joinToString("\n") + "\n")
                }
            }
            MudifLog.i(TAG, "previous process died, last state recorded: ${lastState?.toString()}")
        } catch (e: Exception) {
            Log.w(TAG, "appendDeath failed (best-effort)", e)
        }
    }

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
        }
    }
}
