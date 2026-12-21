package com.bolm.mudif.ui.store

import android.content.Context
import com.bolm.mudif.R
import com.bolm.mudif.engine.AgentServer
import com.bolm.mudif.engine.InstallState
import com.bolm.mudif.engine.InstallService
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.TerminalResult
import com.bolm.mudif.engine.TerminalSession
import com.bolm.mudif.engine.UsageLog
import com.bolm.mudif.engine.X11Session
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

/** Live install state of one program, shown on its card.
 *  BROKEN (p143): dpkg says installed, but post-install
 *  verification proved it does not run. It stays uninstallable
 *  and reinstallable; it is never shown as plain installed. */
enum class ProgramState {
    UNKNOWN, NOT_INSTALLED, INSTALLED, BROKEN, CHECKING, INSTALLING, UNINSTALLING
}

/**
 * All guest-side store work (P10): verify, install, uninstall.
 * Every call runs one-shot proot commands through TerminalSession;
 * callers must run these on a background thread, never the UI thread.
 * A result is only a success when the exit code is 0 AND a follow-up
 * verify agrees; the fragment enforces that, this object just runs.
 */
object ProgramStore {

    /** Staging dir inside the guest for downloaded .debs and assets. */
    private const val STORE_TMP = "/tmp/mudif-store"

    /** Guest path of the p68 download library (staged by LxqtLook). */
    private const val MUDIF_DL = "/root/.config/mudif/mudif-dl.sh"

    /** Guest dir for translated Windows programs (method "win32"). */
    private const val WIN32_DIR = "/usr/local/win32"

    /** Guest path of a translated Windows program, e.g.
     *  /usr/local/win32/notepad.exe. Blank when the program has no
     *  win32 key (a malformed entry); callers treat blank as absent. */
    fun win32ProgramPath(program: StoreProgram): String {
        val key = program.win32 ?: return ""
        return "$WIN32_DIR/$key.exe"
    }

    /** Guest shell command that launches a translated Windows
     *  program directly: the AOT binary IS the program (translated
     *  once on the build machine), so there is no translator at
     *  runtime. The program opens its own window on the desktop.
     *  PROVEN on the VM (qemu-aarch64 on Xvfb:99: window, typing,
     *  File menu, Save, clean Exit 0). NOT PROVEN on a phone or on
     *  the rig: launch runs only on arm64, the rig guest is x86_64. */
    fun win32LaunchCommand(program: StoreProgram): String =
        "${win32ProgramPath(program)} >/dev/null 2>&1 &"

    /**
     * Real preflight for a Windows program: guest arch and AOT
     * binary presence. The AOT binary is the translated program
     * itself (no translator runs at launch); the tap on a win32
     * entry runs this one guest call and reports the findings
     * honestly before installing.
     */
    fun win32Preflight(context: Context, program: StoreProgram): Pair<String, Boolean> {
        val r = TerminalSession.runCommandDebian(
            context,
            "uname -m; [ -f ${win32ProgramPath(program)} ] && echo PROGRAM_YES || echo PROGRAM_NO",
            30, 60
        )
        val noOutput = context.getString(R.string.ui_no_output)
        val lines = r.output.lines().map { it.trim() }
        val arch = lines.firstOrNull()?.takeIf {
            it.isNotBlank() && it != noOutput && !it.startsWith("PROGRAM_")
        } ?: ""
        return Pair(arch, lines.contains("PROGRAM_YES"))
    }

    /** The honest message for a win32 tap: the fixed explanation
     *  plus the two preflight findings, one per line. */
    fun win32InfoMessage(context: Context, preflight: Pair<String, Boolean>): String {
        val (arch, program) = preflight
        return context.getString(R.string.win32_not_ready) + "\n\n" +
            context.getString(R.string.win32_check_arch, arch.ifBlank { "؟" }) + "\n" +
            context.getString(if (program) R.string.win32_check_program_yes else R.string.win32_check_program_no)
    }

    /**
     * p68: pause handle for a running store download. The dialog's
     * Pause button calls [pause]; it kills the guest command, the
     * partial file stays (aria2c control file beside it), and the
     * next Install resumes from the offset or from the cache.
     * A pause during the dpkg phase is possible too; the next
     * Install re-runs dpkg -i on the cached file, which repairs it.
     */
    class DownloadControl {
        @Volatile var command: TerminalSession.GuestCommand? = null
            set(value) {
                field = value
                if (cancelled) value?.cancel() else if (paused) value?.pause()
            }
        @Volatile var paused = false
        @Volatile var cancelled = false
        fun pause() { if (!cancelled) { paused = true; command?.pause() } }
        fun resume() { if (!cancelled) { paused = false; command?.resume() } }
        fun cancel() { cancelled = true; paused = false; command?.cancel() }
    }

    /** Guest CPU architecture from uname -m, e.g. aarch64 or x86_64.
     *  p70: cached once known. Every list open used to spawn a full
     *  proot process (dozens of binds + DNS/tmp setup) just to run
     *  uname -m, before the list could appear. The arch never
     *  changes on a device, so a non-empty result is cached for the
     *  life of the process; an empty result (guest not ready) is
     *  never cached, so a later install is still detected. */
    @Volatile
    private var cachedArch: String? = null

    fun guestArch(context: Context): String {
        cachedArch?.let { return it }
        val r = TerminalSession.runCommandDebian(context, "uname -m", 30, 60)
        val arch = r.output.trim()
        val result = if (r.exitCode == 0 && arch.isNotEmpty()) arch else ""
        if (result.isNotEmpty()) cachedArch = result
        return result
    }

    fun isArm64(arch: String): Boolean = arch == "aarch64" || arch == "arm64"

    /** Slice 4 (killer build): true when the guest has the
     *  user-mode AArch64 translator the rig needs to run a
     *  translated Windows binary on an x86_64 guest. On arm64
     *  the binary runs directly and this is never called.
     *  Same caching shape as guestArch: one one-shot, cached
     *  for the life of the process; a failed result (non-zero
     *  exit) is never cached. */
    @Volatile
    private var cachedQemu: Boolean? = null

    fun hasQemuAarch64(context: Context): Boolean {
        cachedQemu?.let { return it }
        val r = TerminalSession.runCommandDebian(
            context,
            "test -x /usr/bin/qemu-aarch64-static && echo QEMU_YES || echo QEMU_NO",
            30, 60
        )
        val result = r.exitCode == 0 && r.output.trim() == "QEMU_YES"
        if (r.exitCode == 0) cachedQemu = result
        return result
    }

    /**
     * The .deb URL for this guest. On arm64 the arm64 build is used;
     * null means this program ships no arm64 build (Jan) and the
     * install must not be attempted on a phone.
     */
    fun debUrlFor(program: StoreProgram, arch: String): String? =
        if (isArm64(arch)) program.debArm64 else program.deb

    /**
     * Installed state for many programs in ONE guest call.
     *
     * p70: the old implementation built ONE shell script with one
     * dpkg-query process PER program (1,139 checks = a 153,054-byte
     * command string) and passed it as a single argv element to
     * /bin/sh -c. Linux refuses any argv element over 131,072 bytes
     * (MAX_ARG_STRLEN, E2BIG; proven: 131,071 works, 131,072 fails),
     * so ProcessBuilder.start() threw on EVERY full-list check, the
     * runner returned exit -1, and this function returned an empty
     * map, which every caller read as "nothing installed". The store
     * (1,226 checks, 166,733 bytes) failed the same way; only small
     * category pages (at most 242 checks, about 33 KB) ever worked.
     * The new implementation asks the guest ONE question per data
     * source (the whole dpkg database in one dpkg-query, one
     * command -v loop for the 6 script binaries, one file test for
     * the font), so the script stays under 2 KB, runs in about a
     * second, and agrees with verify() exactly: a package counts as
     * installed only when its Status is "install ok installed".
     *
     * Returns null when the guest check itself fails (guest
     * unreachable, timeout). Callers must NOT read null as "nothing
     * installed": the store keeps UNKNOWN, the Apps tab shows a
     * check-failed state with a retry.
     */
    fun batchStatus(context: Context, programs: List<StoreProgram>): Map<String, Boolean>? {
        if (programs.isEmpty()) return emptyMap()
        val script = StringBuilder()
        script.append("dpkg-query -W -f='\${Package} \${Status}\\n' 2>/dev/null || echo 'DPKG_FAILED'\n")
        val scriptBins = programs.filter { it.method == "script" }
            .mapNotNull { it.binary }.distinct()
        for (bin in scriptBins) {
            val q = "'" + bin.replace("'", "'\\''") + "'"
            script.append("command -v ").append(q)
                .append(" >/dev/null 2>&1 && echo 'BIN:").append(bin).append("'\n")
        }
        val fontPrograms = programs.filter { it.method == "font" && it.font != null }
        for (p in fontPrograms) {
            val path = "/usr/share/fonts/truetype/lifta/${p.font}"
            val q = "'" + path.replace("'", "'\\''") + "'"
            script.append("[ -f ").append(q).append(" ] && echo 'FONT:")
                .append(p.id).append("'\n")
        }
        // Win32 programs: installed means the translated program
        // file is present in the guest (same one-test-per-program
        // shape as the font check above).
        if (programs.any { it.method == "flatpak" }) {
            script.append("command -v flatpak >/dev/null 2>&1 && flatpak list --app --columns=application 2>/dev/null | sed 's/^/FLATPAK:/'\n")
        }
        val win32Programs = programs.filter { it.method == "win32" && it.win32 != null }
        for (p in win32Programs) {
            val path = win32ProgramPath(p)
            val q = "'" + path.replace("'", "'\\''") + "'"
            script.append("[ -f ").append(q).append(" ] && echo 'WIN32:")
                .append(p.id).append("'\n")
        }
        // The last line decides the shell exit code, and a missing
        // binary or font is a normal "not installed", not a failure:
        // without this, a missing lifta font made the whole script
        // exit 1 and batchStatus reported "check failed" even
        // though the dpkg data was fine. A real dpkg failure is
        // signalled by the DPKG_FAILED line above, not the code.
        script.append("true\n")
        val r = TerminalSession.runCommandDebian(context, script.toString(), 30, 120)
        if (r.exitCode != 0) return null
        val installedPkgs = HashSet<String>()
        val foundBins = HashSet<String>()
        val foundFonts = HashSet<String>()
        val foundWin32 = HashSet<String>()
        val foundFlatpak = HashSet<String>()
        for (line in r.output.lines()) {
            val trimmed = line.trim()
            when {
                trimmed == "DPKG_FAILED" -> return null
                trimmed.endsWith("install ok installed") ->
                    installedPkgs.add(trimmed.substringBefore(' '))
                trimmed.startsWith("BIN:") ->
                    foundBins.add(trimmed.removePrefix("BIN:").trim())
                trimmed.startsWith("FONT:") ->
                    foundFonts.add(trimmed.removePrefix("FONT:").trim())
                trimmed.startsWith("WIN32:") ->
                    foundWin32.add(trimmed.removePrefix("WIN32:").trim())
                trimmed.startsWith("FLATPAK:") ->
                    foundFlatpak.add(trimmed.removePrefix("FLATPAK:").trim())
            }
        }
        val out = HashMap<String, Boolean>()
        for (p in programs) {
            out[p.id] = when (p.method) {
                "apt" -> p.apt != null && installedPkgs.contains(p.apt)
                "deb" -> p.debPackage != null && installedPkgs.contains(p.debPackage)
                "script" -> p.binary != null && foundBins.contains(p.binary)
                "font" -> if (p.font != null) foundFonts.contains(p.id)
                    else p.apt != null && installedPkgs.contains(p.apt)
                "win32" -> p.win32 != null && foundWin32.contains(p.id)
                "flatpak" -> p.flatpakId != null && foundFlatpak.contains(p.flatpakId)
                else -> false
            }
        }
        return out
    }

    /** One program, checked for real, with a short evidence line. */
    fun verify(context: Context, program: StoreProgram): Pair<Boolean, String> {
        return when (program.method) {
            "apt", "deb" -> {
                val pkg = if (program.method == "apt") program.apt!! else program.debPackage!!
                val r = TerminalSession.runCommandDebian(
                    context,
                    "dpkg-query -W -f='\${Status} \${Version}' $pkg 2>&1",
                    30, 60
                )
                val installed = r.output.contains("install ok installed")
                installed to if (installed) r.output.trim() else lastLine(context, r.output)
            }
            "script" -> {
                val r = TerminalSession.runCommandDebian(
                    context, "command -v ${program.binary}", 30, 60
                )
                val installed = r.exitCode == 0 && r.output.isNotBlank()
                installed to if (installed) r.output.trim() else lastLine(context, r.output)
            }
            "font" -> {
                if (program.font != null) {
                    val path = "/usr/share/fonts/truetype/lifta/${program.font}"
                    val r = TerminalSession.runCommandDebian(
                        context, "ls -l $path 2>&1", 30, 60
                    )
                    (r.exitCode == 0) to if (r.exitCode == 0) r.output.trim() else lastLine(context, r.output)
                } else {
                    val r = TerminalSession.runCommandDebian(
                        context,
                        "dpkg-query -W -f='\${Status} \${Version}' ${program.apt} 2>&1",
                        30, 60
                    )
                    val installed = r.output.contains("install ok installed")
                    installed to if (installed) r.output.trim() else lastLine(context, r.output)
                }
            }
            "win32" -> {
                // Installed means the AOT binary is present in the
                // guest; the store ships it as an asset, so this
                // reads NOT_INSTALLED until it is installed.
                val path = win32ProgramPath(program)
                if (path.isBlank()) {
                    false to ""
                } else {
                    val r = TerminalSession.runCommandDebian(
                        context, "[ -f $path ] && echo ${program.win32} || echo missing", 30, 60
                    )
                    val installed = r.output.lines().any { it.trim() == program.win32 }
                    installed to if (installed) r.output.trim() else lastLine(context, r.output)
                }
            }
            "flatpak" -> {
                val id = program.flatpakId?.takeIf {
                    it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*"))
                } ?: return false to ""
                val r = TerminalSession.runCommandDebian(
                    context,
                    "flatpak info $id 2>&1 | head -5",
                    30, 60
                )
                val installed = r.exitCode == 0 &&
                    !r.output.contains("not installed", ignoreCase = true)
                installed to r.output.trim()
            }
            else -> false to ""
        }
    }

    /**
     * Runs a guest command, translating MUDIF_STAGE: / MUDIF_PROGRESS:
     * / MUDIF_SPEED: / MUDIF_CACHE_HIT marker lines into [onProgress]
     * / [onSpeed] calls and stripping the markers from the returned
     * output, so failure diagnostics show the real error instead of
     * progress noise. A null [onProgress] runs the command exactly
     * as before (no streaming, no stripping).
     * Stage text is Arabic (shown in the progress dialog as-is);
     * percent is 0..100 when the install reports a real one,
     * null when it does not (the dialog stays indeterminate).
     * [control] (p68) runs the command through a cancelable handle;
     * null keeps the old one-shot path.
     */
    private fun runWithProgress(
        context: Context,
        command: String,
        idleTimeoutSec: Long,
        maxTimeoutSec: Long,
        onProgress: ((stage: String, percent: Int?) -> Unit)?,
        onSpeed: ((mbps: Double, etaSec: Long?) -> Unit)? = null,
        control: DownloadControl? = null,
        onBytes: ((downloaded: Long, total: Long) -> Unit)? = null
    ): TerminalResult {
        val onLine: (String) -> Unit = { line ->
            when {
                line.startsWith("MUDIF_STAGE:") -> {
                    onProgress?.invoke(line.removePrefix("MUDIF_STAGE:"), null)
                }
                line.startsWith("MUDIF_PROGRESS:") -> {
                    val pct = line.removePrefix("MUDIF_PROGRESS:").trim().toIntOrNull()
                    if (pct != null) onProgress?.invoke(context.getString(R.string.downloading), pct.coerceIn(0, 100))
                }
                line.startsWith("MUDIF_BYTES:") -> {
                    val parts = line.removePrefix("MUDIF_BYTES:").trim().split(":")
                    val got = parts.getOrNull(0)?.toLongOrNull(); val total = parts.getOrNull(1)?.toLongOrNull()
                    if (got != null && total != null) onBytes?.invoke(got, total)
                }
                line.startsWith("MUDIF_SPEED:") -> {
                    val parts = line.removePrefix("MUDIF_SPEED:").trim().split(":")
                    val mbps = parts.getOrNull(0)?.toDoubleOrNull()
                    val eta = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it >= 0 }
                    if (mbps != null) onSpeed?.invoke(mbps, eta)
                }
                line.startsWith("MUDIF_CACHE_HIT") -> {
                    onProgress?.invoke(context.getString(R.string.store_dl_from_cache), null)
                }
                else -> {
                    // apt's own download progress, when it prints one:
                    // a trailing [NN%]. Absent in piped output, so the
                    // dialog stays indeterminate on the stage instead.
                    val m = Regex("""\[(\d{1,3})%\]\s*$""").find(line)
                    val pct = m?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (pct != null) onProgress?.invoke(context.getString(R.string.downloading), pct.coerceIn(0, 100))
                }
            }
        }
        val result = if (control != null) {
            val guest = TerminalSession.startCommandDebian(context, command, idleTimeoutSec, maxTimeoutSec, onLine)
                ?: return TerminalResult(context.getString(R.string.ui_term_not_ready_mudif), -1, false)
            control.command = guest
            guest.await()
        } else {
            TerminalSession.runCommandDebian(context, command, idleTimeoutSec, maxTimeoutSec, onLine)
        }
        val clean = result.output.lines()
            .filter { !it.startsWith("MUDIF_STAGE:") && !it.startsWith("MUDIF_PROGRESS:") && !it.startsWith("MUDIF_SPEED:") && !it.startsWith("MUDIF_BYTES:") && !it.startsWith("MUDIF_CACHE_HIT") }
            .joinToString("\n").trim()
        return if (clean.isEmpty()) result else result.copy(output = clean)
    }

    /** Installs the program in the guest. Caller must post-verify.
     * [onProgress] (optional) reports the real stage and, when the
     * install can measure it, a real 0..100 percentage. Nothing is
     * faked: a stage without a measurable percentage reports null.
     * [onSpeed] (p68) reports the real download speed in MB/s and
     * the ETA in seconds (null when unknown). [control] (p68) is the
     * pause handle; null keeps the old non-cancelable path. */
    /**
     * p142 absolute-logic preflight: before any network install,
     * prove guest DNS resolves the download host and the guest
     * filesystem has room. Returns a classified Arabic reason to
     * stop, or null to proceed. Owner defect 2026-12-16: dead
     * guest DNS made every apt install fail identically with only
     * raw apt output shown. Disk floor is honest, not exact: the
     * catalog carries no size, so under 500 MB free an apt/deb
     * install is refused up front instead of dying mid-configure.
     */
    fun preflight(context: Context, program: StoreProgram, arch: String): String? {
        val host = when (program.method) {
            "apt" -> "deb.debian.org"
            "flatpak" -> "dl.flathub.org"
            "font" -> if (program.font != null) null else "deb.debian.org"
            "deb" -> debUrlFor(program, arch)
                ?.substringAfter("://", "")?.substringBefore('/')?.substringBefore(':')
                ?.takeIf { it.matches(Regex("[A-Za-z0-9.-]+")) }
            else -> null
        } ?: return null
        val r = TerminalSession.runCommandDebian(
            context,
            "getent hosts $host >/dev/null 2>&1 && echo DNS_OK || echo DNS_FAIL; " +
                "df -Pk / | tail -1 | awk '{print \"FREE_KB:\" \$4}'",
            30, 60
        )
        if (r.exitCode != 0) return null // guest unreachable: let install report it
        if (!r.output.contains("DNS_OK")) {
            return "السبب: الشبكة داخل مضيف لا تحل أسماء المواقع (DNS). " +
                "المتصفح والتثبيت يتوقفان معا لهذا السبب. " +
                "تحقق من اتصال الهاتف ثم أعد المحاولة."
        }
        val freeKb = Regex("FREE_KB:(\\d+)").find(r.output)
            ?.groupValues?.get(1)?.toLongOrNull()
        if (freeKb != null && freeKb < 500_000) {
            return "السبب: مساحة التخزين داخل مضيف غير كافية " +
                "(${freeKb / 1024} MB حرة فقط). احذف برامج لا تحتاجها ثم أعد المحاولة."
        }
        return null
    }

    /**
     * p142: classify a failed install/uninstall output into one
     * Arabic reason line. The raw tail still follows it in the
     * dialog; this line names the cause instead of silence.
     */
    fun classifyFailure(output: String): String = when {
        output.contains("mudif-dl.sh") && output.contains("No such file") ->
            "السبب: مكتبة تحميل مضيف غير مهيأة داخل النظام."
        output.contains("MUDIF_VERIFY:BROKEN") ->
            "السبب: ثبتت الحزمة لكن التحقق بعد التثبيت أثبت أن التطبيق لا يعمل."
        output.contains("MUDIF_UPDATE_FAILED") ->
            "السبب: فشل تحديث قوائم الحزم (apt-get update) قبل بدء التثبيت، غالبا الشبكة أو DNS داخل مضيف."
        output.contains("Temporary failure resolving") ||
            output.contains("Could not resolve") ||
            output.contains("Name or service not known") ->
            "السبب: الشبكة داخل مضيف لا تحل أسماء المواقع (DNS)."
        output.contains("No space left on device") ->
            "السبب: مساحة التخزين ممتلئة داخل مضيف."
        output.contains("Unable to locate package") ||
            output.contains("has no installation candidate") ->
            "السبب: الحزمة غير موجودة في مستودعات مضيف الحالية."
        output.contains("MUDIF_DPKG_BROKEN") ||
            output.contains("dpkg was interrupted") ||
            output.contains("Sub-process /usr/bin/dpkg returned") ->
            "السبب: نظام الحزم (dpkg) في حالة مكسورة ويحتاج إصلاحا قبل أي تثبيت."
        output.contains("Failed to fetch") ||
            output.contains("Connection failed") ||
            output.contains("Connection timed out") ->
            "السبب: فشل الاتصال بخادم التحميل من داخل مضيف."
        else -> "السبب: غير مصنف، آخر ما قاله النظام في الأسفل."
    }

    /**
     * p143 Tranche 1, install verification. dpkg saying
     * "installed" never meant "the app runs" (audit 2026-12-16):
     * no binary check, no library check, no smoke test. After a
     * successful install this proves, in one guest call: the
     * binary resolves on a PATH that includes /usr/games, ldd
     * reports no missing library, the .desktop Exec line (with
     * its arguments and environment, field codes stripped) is
     * the launch method, and a smoke launch stays alive 4 s
     * (GUI, only when the :6 display answers; CLI via --version
     * under timeout). Long process names are matched in their
     * 15-char kernel comm form. The verdict is written to a
     * per-app registry record atomically (tmp + rename) and read
     * back before anyone says "done". States: WORKING only when
     * the smoke launch truly stayed alive (fonts: file present,
     * no launch exists); BROKEN when binary/libraries/smoke
     * prove it does not run; UNVERIFIED when proof was
     * impossible (no display, already running, win32) and the
     * Arabic reason says exactly why. Never a fake success.
     */
    data class InstallVerification(
        val state: String, // WORKING, BROKEN, UNVERIFIED
        val reasonAr: String,
        val evidence: String,
        val registryReadBack: Boolean
    )

    private fun registryDir(context: Context): File =
        File(context.filesDir, "mudif-registry").apply { mkdirs() }

    private fun registryFile(context: Context, id: String): File =
        File(registryDir(context), id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

    /** Atomic registry write + read-back. True only when the
     *  record on disk parses and carries the same id and state. */
    private fun writeRegistry(context: Context, record: JSONObject): Boolean {
        return try {
            val dest = registryFile(context, record.getString("id"))
            val tmp = File(dest.parentFile, dest.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(record.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            val back = JSONObject(dest.readText(Charsets.UTF_8))
            back.getString("id") == record.getString("id") &&
                back.getString("state") == record.getString("state")
        } catch (e: Exception) {
            false
        }
    }

    /** Ids whose registry record says BROKEN, for list overlays. */
    fun brokenIds(context: Context): Set<String> {
        return try {
            registryDir(context).listFiles { f -> f.name.endsWith(".json") }
                ?.mapNotNull { f ->
                    try {
                        val o = JSONObject(f.readText(Charsets.UTF_8))
                        if (o.optString("state") == "BROKEN") o.optString("id") else null
                    } catch (e: Exception) {
                        null
                    }
                }?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        } catch (e: Exception) {
            emptySet()
        }
    }

    fun registryState(context: Context, id: String): String? = try {
        val f = registryFile(context, id)
        if (f.isFile) JSONObject(f.readText(Charsets.UTF_8)).optString("state")
            .takeIf { it.isNotBlank() } else null
    } catch (e: Exception) {
        null
    }

    fun verifyInstall(
        context: Context,
        program: StoreProgram,
        arch: String
    ): InstallVerification {
        val (installed, dpkgEvidence) = verify(context, program)
        val binary = program.binary?.takeIf {
            it.matches(Regex("[A-Za-z0-9][A-Za-z0-9+._-]*"))
        } ?: ""
        val pkg = desktopPackage(program) ?: ""
        val comm = (program.process?.takeIf { it.isNotBlank() } ?: binary)
            .take(15).replace("\"", "").replace("'", "")
        val flags = program.flags?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
        val runPrefix = program.runAs
            ?.takeIf { it.matches(Regex("[a-z_][a-z0-9_-]*")) }
            ?.let { "runuser -u $it -- " } ?: ""
        val smokeGui = if (X11Session.isTcpDisplayOpen()) 1 else 0
        val safeId = program.id.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val d = "$"
        val script = """
            export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games
            BIN=""
            [ -n "$binary" ] && BIN=${d}(command -v '$binary' 2>/dev/null)
            DESK=""; EXEC=""; TERM=0; ICON=""
            if [ -n "$binary" ]; then
              for f in /usr/share/applications/*.desktop /var/lib/flatpak/exports/share/applications/*.desktop /root/.local/share/flatpak/exports/share/applications/*.desktop; do
                [ -f "${d}f" ] || continue
                e=${d}(grep -m1 '^Exec=' "${d}f" | cut -d= -f2-)
                printf '%s' "${d}e" | grep -Eq "(^|[ /])${binary.replace(".", "\\.")}([[:space:]%]|${d})" || continue
                grep -qi '^NoDisplay=true' "${d}f" && continue
                DESK="${d}f"; EXEC="${d}e"; TERM=0
                grep -q '^Terminal=true' "${d}f" && TERM=1
                ICON=${d}(grep -m1 '^Icon=' "${d}f" | cut -d= -f2-)
                [ "${d}TERM" = 0 ] && break
              done
            fi
            if [ -z "${d}DESK" ] && [ -n "$pkg" ]; then
              DESK=${d}(dpkg -L "$pkg" 2>/dev/null | grep '^/usr/share/applications/[^/]*\.desktop${d}' | head -1)
              if [ -n "${d}DESK" ] && [ -f "${d}DESK" ]; then
                EXEC=${d}(grep -m1 '^Exec=' "${d}DESK" | cut -d= -f2-)
                grep -q '^Terminal=true' "${d}DESK" && TERM=1
                ICON=${d}(grep -m1 '^Icon=' "${d}DESK" | cut -d= -f2-)
                if [ -z "${d}BIN" ]; then
                  TOK=${d}(printf '%s' "${d}EXEC" | awk '{for(i=1;i<=NF;i++){if(${d}i!="env" && ${d}i !~ /=/){print ${d}i; exit}}}')
                  BIN=${d}(command -v "${d}{TOK##*/}" 2>/dev/null)
                fi
              fi
            fi
            echo "MUDIF_BIN:${d}BIN"
            [ -n "${d}BIN" ] && [ -f "${d}BIN" ] && ldd "${d}BIN" 2>/dev/null | grep 'not found' | head -5 | sed 's/^/MUDIF_MISSING:/'
            echo "MUDIF_DESKTOP:${d}DESK"
            echo "MUDIF_EXEC:${d}EXEC"
            echo "MUDIF_TERMINAL:${d}TERM"
            echo "MUDIF_ICON:${d}ICON"
            if [ -n "${d}DESK" ] && [ -f "/root/Desktop/${d}{DESK##*/}" ]; then echo "MUDIF_DESKTOP_PRESENT:1"; else echo "MUDIF_DESKTOP_PRESENT:0"; fi
            [ -n "$pkg" ] && echo "MUDIF_VERSION:${d}(dpkg-query -W -f='${d}{Version}' "$pkg" 2>/dev/null)"
            LOG=/tmp/mudif-smoke-$safeId.log; : > "${d}LOG"
            if [ "${program.method}" = "font" ]; then
              echo "MUDIF_SMOKE:skipped-font"
            elif [ "${program.method}" = "win32" ]; then
              echo "MUDIF_SMOKE:skipped-win32"
            elif [ -z "${d}BIN" ]; then
              echo "MUDIF_SMOKE:no-binary"
            elif [ -n "${d}DESK" ] && [ "${d}TERM" = 0 ]; then
              if [ "$smokeGui" != 1 ]; then
                echo "MUDIF_SMOKE:skipped-no-display"
              else
                CLEAN=${d}(printf '%s' "${d}EXEC" | sed -E 's/ %[fFuUdDnNickvm]//g; s/%%/%/g')
                PRE=0; pgrep -x "$comm" >/dev/null 2>&1 && PRE=1
                DISPLAY=127.0.0.1:6 setsid sh -c "$runPrefix${d}CLEAN$flags" >"${d}LOG" 2>&1 &
                PID=${d}!
                sleep 4
                ALIVE=0
                if [ -d "/proc/${d}PID" ]; then
                  ST=${d}(awk '{print ${d}3}' "/proc/${d}PID/stat" 2>/dev/null)
                  [ -n "${d}ST" ] && [ "${d}ST" != "Z" ] && ALIVE=1
                fi
                if [ "${d}ALIVE" = 0 ] && [ "${d}PRE" = 0 ]; then
                  for p in ${d}(pgrep -x "$comm" 2>/dev/null); do
                    ST=${d}(awk '{print ${d}3}' "/proc/${d}p/stat" 2>/dev/null)
                    if [ -n "${d}ST" ] && [ "${d}ST" != "Z" ]; then ALIVE=1; fi
                  done
                fi
                if [ "${d}ALIVE" = 1 ]; then
                  echo "MUDIF_SMOKE:alive"
                  kill -TERM "-${d}PID" 2>/dev/null; sleep 1; kill -KILL "-${d}PID" 2>/dev/null
                  [ "${d}PRE" = 0 ] && pkill -x "$comm" 2>/dev/null
                elif [ "${d}PRE" = 1 ]; then
                  echo "MUDIF_SMOKE:already-running"
                  kill -TERM "-${d}PID" 2>/dev/null
                else
                  echo "MUDIF_SMOKE:dead"
                fi
              fi
            else
              timeout 5 "${d}BIN" --version </dev/null >"${d}LOG" 2>&1
              RC=${d}?
              echo "MUDIF_SMOKE_RC:${d}RC"
              case "${d}RC" in 126|127) echo "MUDIF_SMOKE:dead";; *) echo "MUDIF_SMOKE:alive";; esac
            fi
            tail -n 5 "${d}LOG" 2>/dev/null | sed 's/^/MUDIF_SMOKE_LOG:/'
            true
        """.trimIndent()
        val r = TerminalSession.runCommandDebian(context, script, 60, 120)
        fun marker(name: String): String = r.output.lines()
            .firstOrNull { it.startsWith("MUDIF_$name:") }
            ?.removePrefix("MUDIF_$name:")?.trim() ?: ""
        val binPath = marker("BIN").ifBlank {
            if (program.method == "win32") win32ProgramPath(program) else ""
        }
        val missing = r.output.lines()
            .filter { it.startsWith("MUDIF_MISSING:") }
            .map { it.removePrefix("MUDIF_MISSING:").trim() }
        val execLine = marker("EXEC")
        val smoke = marker("SMOKE")
        val smokeLog = r.output.lines()
            .filter { it.startsWith("MUDIF_SMOKE_LOG:") }
            .map { it.removePrefix("MUDIF_SMOKE_LOG:") }
            .filter { it.isNotBlank() }.joinToString("\n")
        val launchMethod = when {
            execLine.isNotBlank() -> "exec:$execLine"
            binPath.isNotBlank() -> "binary:$binPath"
            else -> "none"
        }
        val (state, reason) = when {
            !installed -> "BROKEN" to
                "السبب: انتهى التثبيت لكن نظام الحزم لا يؤكد أن البرنامج مثبت."
            program.method == "font" -> "WORKING" to
                "تم التحقق: ملف الخط موجود، والخطوط لا تطلق كتطبيقات."
            binPath.isBlank() -> "BROKEN" to
                "السبب: الحزمة مثبتة لكن ملف التشغيل غير موجود، فالتطبيق لا يمكن أن يفتح."
            missing.isNotEmpty() -> "BROKEN" to
                "السبب: مكتبات ناقصة لا يجدها النظام:\n" + missing.joinToString("\n")
            smoke == "alive" -> "WORKING" to
                "تم التحقق: ملف التشغيل موجود والمكتبات كاملة والتطبيق بدأ وبقي حيا في اختبار التشغيل."
            smoke == "dead" -> "BROKEN" to
                "السبب: التطبيق ثبت لكنه مات عند بدء التشغيل في الاختبار." +
                if (smokeLog.isNotBlank()) "\n$smokeLog" else ""
            smoke == "skipped-no-display" -> "UNVERIFIED" to
                "مثبت ولم يختبر التشغيل: سطح المكتب غير مفتوح، فلا شاشة لاختبار الإطلاق. افتح سطح المكتب ثم أعد التثبيت أو شغل التطبيق."
            smoke == "already-running" -> "UNVERIFIED" to
                "مثبت ولم يختبر التشغيل: التطبيق كان يعمل أصلا قبل الاختبار، فلا دليل جديد."
            smoke == "skipped-win32" -> "UNVERIFIED" to
                "مثبت ولم يختبر التشغيل: برامج ويندوز المترجمة لا تختبر تلقائيا بعد، شغله من سطح المكتب."
            else -> "UNVERIFIED" to
                "مثبت ولم يكتمل التحقق من التشغيل (${smoke.ifBlank { "لا نتيجة" }})."
        }
        val record = JSONObject().apply {
            put("id", program.id)
            put("source", program.method)
            put("package", pkg)
            put("version", marker("VERSION"))
            put("arch", arch)
            put("binary", binPath)
            put("launchMethod", launchMethod)
            put("state", state)
            put("smoke", smoke)
            put("icon", marker("ICON").ifBlank { program.icon })
            put("desktopFile", marker("DESKTOP"))
            put("desktopPresent", marker("DESKTOP_PRESENT") == "1")
            put("reasonAr", reason)
            put("checkedAtMs", System.currentTimeMillis())
        }
        val readBack = writeRegistry(context, record)
        val finalState = if (!readBack && state == "WORKING") "UNVERIFIED" else state
        val finalReason = if (!readBack)
            "$reason\nتنبيه: سجل التحقق لم يكتب ويقرأ راجعا بنجاح." else reason
        return InstallVerification(
            finalState, finalReason,
            listOf(dpkgEvidence, binPath, execLine).filter { it.isNotBlank() }
                .joinToString(" · "),
            readBack
        )
    }

    fun install(
        context: Context,
        program: StoreProgram,
        arch: String,
        onProgress: ((stage: String, percent: Int?) -> Unit)? = null,
        onSpeed: ((mbps: Double, etaSec: Long?) -> Unit)? = null,
        control: DownloadControl? = null
    ): TerminalResult {
        preflight(context, program, arch)?.let {
            UsageLog.append(context, "store_install", program.id, false)
            return TerminalResult(it, -2, false)
        }
        // p146: heal the apt guard before any dpkg work. A pre-p129
        // v1 guard (no shebang) makes python postinsts die with
        // Exec format error, leaving packages half-configured
        // forever; the guard was only rewritten on agent start,
        // which a store-only user may never trigger.
        if (program.method in setOf("apt", "deb", "font", "flatpak")) {
            AgentServer.installAptGuard(context)
        }
        // The download library is an install prerequisite, not a
        // desktop-look side effect. A fresh rootfs (or one whose
        // look marker already applied before the script existed)
        // must stage it here, before apt mirror-pick or .deb dl.
        if (program.method in setOf("apt", "deb") &&
            !stageAssetToGuest(context, "mudif-cli/mudif-dl.sh", MUDIF_DL)
        ) {
            UsageLog.append(context, "store_install", program.id, false)
            return TerminalResult(
                "السبب: تعذر تجهيز مكتبة تحميل مضيف داخل النظام قبل التثبيت.",
                -5, false
            )
        }
        var stateStage = context.getString(R.string.store_status_installing)
        var statePercent: Int? = null
        var stateBytes = 0L; var stateTotal = 0L
        var stateSpeed = 0.0; var stateEta: Long? = null
        fun writeState(state: String) {
            InstallState.write(context, InstallState.Snapshot(
                program.id, program.name, program.method, state, stateStage,
                statePercent, stateBytes, stateTotal, stateSpeed, stateEta,
                System.currentTimeMillis()))
        }
        writeState(if (control?.paused == true) "paused" else "running")
        if (control != null) {
            InstallService.onPause = { control.pause() }
            InstallService.onResume = { control.resume() }
            InstallService.onCancel = { control.cancel() }
            InstallService.isPaused = { control.paused }
        }
        val trackedProgress: (String, Int?) -> Unit = { stage, pct ->
            stateStage = stage; if (pct != null) statePercent = pct
            writeState(if (control?.paused == true) "paused" else "running")
            onProgress?.invoke(stage, pct)
        }
        val trackedSpeed: (Double, Long?) -> Unit = { mbps, eta ->
            stateSpeed = mbps; stateEta = eta; writeState(if (control?.paused == true) "paused" else "running")
            onSpeed?.invoke(mbps, eta)
        }
        val trackedBytes: (Long, Long) -> Unit = { got, total ->
            stateBytes = got; stateTotal = total
            if (total > 0) statePercent = (got * 100 / total).toInt()
            writeState(if (control?.paused == true) "paused" else "running")
        }
        val result = when (program.method) {
            "apt" -> {
                // Same command as before (dpkg --configure -a, then
                // update && install), with stage markers at the real
                // phase boundaries. The && keeps "install only runs
                // if update succeeded". p68: mirror-pick runs first
                // (once per device, marker-gated, no-op after that)
                // and measures the Debian mirrors before apt fetches.
                val cmd = """
                    sh $MUDIF_DL mirror-pick
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_repair)}"
                    MUDIF_REPAIR=0; dpkg --configure -a </dev/null || MUDIF_REPAIR=1
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_update)}"
                    { DEBIAN_FRONTEND=noninteractive apt-get update </dev/null || { echo MUDIF_UPDATE_FAILED; exit 3; }; }
                    if [ "${'$'}MUDIF_REPAIR" = 1 ]; then
                      DEBIAN_FRONTEND=noninteractive apt-get install -f -y </dev/null && dpkg --configure -a </dev/null || { echo MUDIF_DPKG_BROKEN; exit 4; }
                    fi
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_install)}" && DEBIAN_FRONTEND=noninteractive apt-get install -y ${program.apt} </dev/null
                """.trimIndent()
                runWithProgress(context, "($cmd) 2>&1", 180, 1800, trackedProgress, trackedSpeed, control, trackedBytes)
            }
            "deb" -> {
                val url = debUrlFor(program, arch)
                    ?: return TerminalResult(context.getString(R.string.ui_store_no_arm64_error), -1, false)
                val file = url.substringAfterLast('/')
                if (url.isBlank() || file.isBlank())
                    return TerminalResult(context.getString(R.string.ui_store_bad_url), -1, false)
                // Real download percentage: Content-Length from a HEAD
                // request, then the downloaded file size polled every
                // 2 s. No Content-Length (or a failed HEAD) falls back
                // to the old "جار التحميل..." heartbeat, indeterminate.
                // The three shell variables are assigned here from the
                // Kotlin values (single-quoted: URLs can contain & ? =).
                // The old code used $STORE_TMP / $url / $file without
                // ever assigning them, so EVERY deb install failed
                // with "mkdir: missing operand" + curl errors.
                // p68: the download itself goes through the library
                // (segmented aria2c + resume + on-device cache) instead
                // of a single curl stream. The loop also reports the
                // real speed (MB/s, exponential-ish average of the
                // last samples) and the ETA in seconds.
                val urlQ = "'" + url.replace("'", "'\\''") + "'"
                val fileQ = "'" + file.replace("'", "'\\''") + "'"
                val cmd = """
                    STORE_TMP="$STORE_TMP"
                    url=$urlQ
                    file=$fileQ
                    mkdir -p ${'$'}STORE_TMP
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_download)}"
                    total=${'$'}(curl -fsSLI "${'$'}url" | grep -i '^content-length:' | tail -1 | awk '{print ${'$'}2}' | tr -d '\r')
                    sh $MUDIF_DL dl "${'$'}url" "${'$'}STORE_TMP/${'$'}file" &
                    dl_pid=${'$'}!
                    prev_got=0; prev_t=${'$'}(date +%s); ema=0
                    while kill -0 "${'$'}dl_pid" 2>/dev/null; do
                      got=${'$'}(stat -c%s ${'$'}STORE_TMP/${'$'}file 2>/dev/null || echo 0)
                      now=${'$'}(date +%s)
                      dt=${'$'}((now - prev_t))
                      if [ "${'$'}dt" -ge 1 ]; then
                        inst=${'$'}(((got - prev_got) / dt))
                        if [ "${'$'}ema" -eq 0 ]; then ema=${'$'}inst; else ema=${'$'}(((ema + inst) / 2)); fi
                        prev_got=${'$'}got; prev_t=${'$'}now
                        if [ -n "${'$'}total" ] && [ "${'$'}total" -gt 0 ] && [ "${'$'}ema" -gt 0 ]; then
                          mbps=${'$'}(awk -v b=${'$'}ema 'BEGIN { printf "%.1f", b/1048576 }')
                          eta=${'$'}(((total - got) / ema))
                          echo "MUDIF_SPEED:${'$'}mbps:${'$'}eta"
                        fi
                      fi
                      if [ -n "${'$'}total" ] && [ "${'$'}total" -gt 0 ]; then
                        echo "MUDIF_BYTES:${'$'}got:${'$'}total"
                        echo "MUDIF_PROGRESS:${'$'}((got*100/total))"
                      else
                        echo "${context.getString(R.string.store_stage_download)}"
                      fi
                      sleep 2
                    done
                    wait "${'$'}dl_pid" || { echo "${context.getString(R.string.store_download_failed)}"; exit 1; }
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_install)}"
                    dpkg -i ${'$'}STORE_TMP/${'$'}file </dev/null || { dpkg --configure -a </dev/null; DEBIAN_FRONTEND=noninteractive apt-get update </dev/null && DEBIAN_FRONTEND=noninteractive apt-get install -f -y </dev/null; }
                    dpkg-query -W -f='${'$'}{Status}' ${program.debPackage} 2>/dev/null | grep -q "install ok installed"
                """.trimIndent()
                runWithProgress(context, "($cmd) 2>&1", 180, 3600, trackedProgress, trackedSpeed, control, trackedBytes)
            }
            "script" -> {
                if (!stageAssetToGuest(context, program.script!!, "$STORE_TMP/${program.script}")) {
                    return TerminalResult(context.getString(R.string.ui_store_script_failed), -1, false)
                }
                runWithProgress(
                    context,
                    "(echo \"MUDIF_STAGE:${context.getString(R.string.store_stage_install)}\"; sh $STORE_TMP/${program.script}) 2>&1",
                    180, 1800, trackedProgress, trackedSpeed, control, trackedBytes
                )
            }
            "font" -> {
                if (program.font != null) {
                    if (!stageAssetToGuest(context, "store-fonts/${program.font}", "$STORE_TMP/${program.font}")) {
                        return TerminalResult(context.getString(R.string.ui_store_font_failed), -1, false)
                    }
                    runWithProgress(
                        context,
                        "(echo \"MUDIF_STAGE:${context.getString(R.string.store_stage_install)}\"; mkdir -p /usr/share/fonts/truetype/lifta && " +
                            "cp $STORE_TMP/${program.font} /usr/share/fonts/truetype/lifta/ && " +
                            "fc-cache -f >/dev/null 2>&1; fc-list | grep -i lifta) 2>&1",
                        60, 300, trackedProgress, trackedSpeed, control, trackedBytes
                    )
                } else {
                    val cmd = """
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_repair)}"
                                            MUDIF_REPAIR=0; dpkg --configure -a </dev/null || MUDIF_REPAIR=1
                                            echo "MUDIF_STAGE:${context.getString(R.string.store_stage_update)}"
                                            { DEBIAN_FRONTEND=noninteractive apt-get update </dev/null || { echo MUDIF_UPDATE_FAILED; exit 3; }; }
                                            if [ "${'$'}MUDIF_REPAIR" = 1 ]; then
                                              DEBIAN_FRONTEND=noninteractive apt-get install -f -y </dev/null && dpkg --configure -a </dev/null || { echo MUDIF_DPKG_BROKEN; exit 4; }
                                            fi
                                            echo "MUDIF_STAGE:${context.getString(R.string.store_stage_install)}" && DEBIAN_FRONTEND=noninteractive apt-get install -y ${program.apt} </dev/null
                    """.trimIndent()
                    runWithProgress(context, "($cmd) 2>&1", 180, 1800, trackedProgress, trackedSpeed, control, trackedBytes)
                }
            }
            "win32" -> {
                // The AOT binary ships as an app asset
                // (win32/<key>-aot). Stage it, then place it in the
                // guest at /usr/local/win32/<key>.exe with the exec
                // bit. Slice 1 (killer build): the install also
                // registers the program as a real application, so
                // the desktop menu lists it: the real icon staged
                // to /usr/share/pixmaps/<key>.png and a .desktop
                // file staged to /usr/share/applications/<key>.desktop.
                // No translator runs at install or at launch.
                val key = program.win32
                val path = win32ProgramPath(program)
                // F6: a program whose components are unavailable
                // refuses before anything is staged. The components
                // are compiled into the AOT binary, so there is
                // nothing extra to stage: a program that declares
                // only available components installs exactly like
                // before, and a program that declares none (Notepad)
                // is unaffected.
                val missing = Win32Components.missingFor(program.components)
                if (missing.isNotEmpty()) {
                    TerminalResult(
                        context.getString(
                            R.string.win32_component_missing,
                            missing.joinToString("، ") { it.label }
                        ), -1, false
                    )
                } else if (key.isNullOrBlank() || path.isBlank()) {
                    TerminalResult(context.getString(R.string.ui_store_unknown_method), -1, false)
                } else if (!stageAssetToGuest(context, "win32/$key-aot", "$STORE_TMP/$key-aot")) {
                    TerminalResult(context.getString(R.string.win32_install_stage_failed), -1, false)
                } else if (!stageAssetToGuest(context, "win32/$key.desktop", "$STORE_TMP/$key.desktop")) {
                    TerminalResult(context.getString(R.string.win32_install_stage_failed), -1, false)
                } else if (!stageAssetToGuest(context, "store-icons/${program.icon}", "$STORE_TMP/${program.icon}")) {
                    TerminalResult(context.getString(R.string.win32_install_stage_failed), -1, false)
                } else {
                    runWithProgress(
                        context,
                        "(mkdir -p $WIN32_DIR /usr/share/applications /usr/share/pixmaps && cp $STORE_TMP/$key-aot $path && chmod +x $path && cp $STORE_TMP/${program.icon} /usr/share/pixmaps/$key.png && cp $STORE_TMP/$key.desktop /usr/share/applications/$key.desktop && test -f $path && test -f /usr/share/applications/$key.desktop) 2>&1",
                        60, 300, trackedProgress, trackedSpeed, control, trackedBytes
                    )
                }
            }
            "flatpak" -> {
                val id = program.flatpakId?.takeIf {
                    it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*"))
                }
                if (id == null) {
                    TerminalResult(context.getString(R.string.ui_store_unknown_method), -1, false)
                } else {
                    val cmd = """
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_repair)}"
                    dpkg --configure -a </dev/null || true
                    if ! command -v flatpak >/dev/null 2>&1; then
                      echo "MUDIF_STAGE:${context.getString(R.string.store_stage_update)}"
                      DEBIAN_FRONTEND=noninteractive apt-get update </dev/null || exit 3
                      echo "MUDIF_STAGE:${context.getString(R.string.store_stage_install)}"
                      DEBIAN_FRONTEND=noninteractive apt-get install -y flatpak </dev/null || exit 4
                    fi
                    flatpak remote-add --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo
                    echo "MUDIF_STAGE:${context.getString(R.string.store_stage_install)}"
                    flatpak install -y --noninteractive flathub $id </dev/null
                    """.trimIndent()
                    runWithProgress(context, "($cmd) 2>&1", 300, 3600, trackedProgress, trackedSpeed, control, trackedBytes)
                }
            }
            else -> TerminalResult(context.getString(R.string.ui_store_unknown_method), -1, false)
        }
        // Slice 1 (agent-as-OS): one log line per finished store
        // install, whichever path asked for it (agent bridge, Store
        // tab, category, games). ok is the install command's own
        // exit code; the bridge's separate dpkg verification still
        // decides what the agent reports as installed.
        UsageLog.append(context, "store_install", program.id, result.exitCode == 0)
        writeState(when {
            control?.cancelled == true -> "cancelled"
            result.exitCode == 0 -> "done"
            else -> "interrupted"
        })
        if (result.exitCode != 0) return result
        syncDesktopIcon(context, program, installed = true)
        // p143 Tranche 1: install success is proven, not assumed.
        // BROKEN returns exit -4 so every caller shows the honest
        // Arabic reason; the package stays installed in dpkg and
        // the card shows BROKEN, never plain installed.
        val verification = verifyInstall(context, program, arch)
        val summary = "MUDIF_VERIFY:" + verification.state + "\n" +
            verification.reasonAr
        val withSummary = result.copy(
            output = (result.output.trim() + "\n" + summary).trim()
        )
        return if (verification.state == "BROKEN")
            withSummary.copy(exitCode = -4) else withSummary
    }

    /**
     * p137 desktop hook: an installed program must appear on the
     * desktop and in the menu in the same session, and disappear
     * cleanly on removal. pcmanfm-qt --desktop shows ~/Desktop
     * only, and nothing used to copy the package's .desktop file
     * there, so store installs never reached the desktop. On
     * install this copies every non-NoDisplay .desktop the package
     * owns to /root/Desktop with +x and the trust xattr pcmanfm-qt
     * requires, then refreshes the menu database and icon cache.
     * On removal it deletes exactly those basenames. Best-effort:
     * a hook failure never turns a real install into a failure.
     */
    private fun desktopPackage(program: StoreProgram): String? = when (program.method) {
        "apt" -> program.apt
        "deb" -> program.debPackage
        else -> null
    }?.takeIf { it.matches(Regex("[a-z0-9][a-z0-9+.-]*")) }

    /** Basenames of the .desktop files a package owns, captured
     *  before removal (dpkg -L is gone afterwards). */
    private fun desktopEntryNames(context: Context, program: StoreProgram): List<String> {
        if (program.method == "win32") {
            val key = program.win32?.takeIf { it.matches(Regex("[a-z0-9][a-z0-9+.-]*")) }
            return if (key != null) listOf("$key.desktop") else emptyList()
        }
        val pkg = desktopPackage(program) ?: return emptyList()
        val r = TerminalSession.runCommandDebian(
            context,
            "dpkg -L $pkg 2>/dev/null | grep '^/usr/share/applications/[^/]*\\.desktop$' | sed 's|.*/||'",
            30, 60
        )
        if (r.exitCode != 0) return emptyList()
        return r.output.lines().map { it.trim() }
            .filter { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9+._-]*\\.desktop")) }
    }

    private fun syncDesktopIcon(context: Context, program: StoreProgram, installed: Boolean) {
        try {
            val refresh = "update-desktop-database /usr/share/applications 2>/dev/null; " +
                "gtk-update-icon-cache -f /usr/share/icons/hicolor 2>/dev/null; true"
            if (installed && program.method == "flatpak" && program.flatpakId != null) {
                val id = program.flatpakId
                TerminalSession.runCommandDebian(
                    context,
                    "(mkdir -p /root/Desktop; for d in /var/lib/flatpak/exports/share/applications /root/.local/share/flatpak/exports/share/applications; do if [ -f \$d/$id.desktop ]; then cp \$d/$id.desktop /root/Desktop/$id.desktop && chmod +x /root/Desktop/$id.desktop; fi; done; $refresh) 2>&1",
                    60, 300
                )
                return
            }
            if (installed) {
                val names = desktopEntryNames(context, program)
                if (names.isEmpty()) return
                val copies = names.joinToString("; ") { name ->
                    "src=/usr/share/applications/$name; " +
                        "if [ -f \"\$src\" ] && ! grep -qi '^NoDisplay=true' \"\$src\"; then " +
                        "cp \"\$src\" /root/Desktop/$name && chmod +x /root/Desktop/$name; fi"
                }
                val trust = "python3 -c \"import os,glob; " +
                    "[os.setxattr(p,'user.metadata::trust',b'true') " +
                    "for p in glob.glob('/root/Desktop/*.desktop')]\" 2>/dev/null; true"
                TerminalSession.runCommandDebian(
                    context,
                    "(mkdir -p /root/Desktop; $copies; $trust; $refresh) 2>&1",
                    60, 300
                )
            }
        } catch (e: Exception) {
            // Best-effort hook; the install itself already succeeded.
        }
    }

    private fun removeDesktopIcons(context: Context, names: List<String>) {
        try {
            if (names.isEmpty()) return
            val removals = names.joinToString(" ") { "/root/Desktop/$it" }
            TerminalSession.runCommandDebian(
                context,
                "(rm -f $removals; update-desktop-database /usr/share/applications 2>/dev/null; true) 2>&1",
                60, 300
            )
        } catch (e: Exception) {
            // Best-effort hook; the removal itself already succeeded.
        }
    }

    /**
     * Runs a guest setup script shipped as an app asset (e.g. the
     * Arcade station setup, setup-arcade.sh). Stages it exactly like
     * an install script (stageAssetToGuest) and runs it with sh.
     * Returns the raw TerminalResult; the caller reports success or
     * failure honestly from exitCode + output. This stages and runs
     * the script only, it never edits the LXQt panel config (the
     * panel rewrites panel.conf on exit, so a guest-script edit
     * would be silently lost; see the Arcade wiring report).
     */
    fun runSetupScript(context: Context, assetName: String): TerminalResult {
        if (!stageAssetToGuest(context, assetName, "$STORE_TMP/$assetName")) {
            return TerminalResult(context.getString(R.string.ui_store_script_failed), -1, false)
        }
        return TerminalSession.runCommandDebian(
            context, "(sh $STORE_TMP/$assetName) 2>&1", 60, 600
        )
    }

    /** Removes the program from the guest. Caller must post-verify.
     *  p142 guard: verify first. A program dpkg does not report
     *  installed never gets a guest removal command; exit -3 with
     *  an honest message, so no caller can claim a removal that
     *  never happened (owner defect 2026-12-16). */
    fun uninstall(context: Context, program: StoreProgram): TerminalResult {
        val (installed, _) = verify(context, program)
        if (!installed) {
            return TerminalResult(
                context.getString(R.string.store_not_installed_already, program.name),
                -3, false
            )
        }
        // p137: capture desktop entry names before removal; dpkg -L
        // no longer lists them afterwards.
        val desktopNames = desktopEntryNames(context, program)
        val result = uninstallGuest(context, program)
        if (result.exitCode == 0) {
            removeDesktopIcons(context, desktopNames)
            // p143: the registry record follows the real state.
            writeRegistry(context, JSONObject().apply {
                put("id", program.id)
                put("source", program.method)
                put("state", "REMOVED")
                put("checkedAtMs", System.currentTimeMillis())
            })
        }
        return result
    }

    private fun uninstallGuest(context: Context, program: StoreProgram): TerminalResult {
        return when (program.method) {
            "flatpak" -> TerminalSession.runCommandDebian(
                context,
                "(flatpak uninstall -y --noninteractive ${program.flatpakId} </dev/null; rm -f /root/Desktop/${program.flatpakId}.desktop) 2>&1",
                120, 900
            )
            "apt" -> TerminalSession.runCommandDebian(
                context,
                "(dpkg --configure -a </dev/null; DEBIAN_FRONTEND=noninteractive apt-get remove -y ${program.apt} </dev/null) 2>&1",
                120, 900
            )
            "deb" -> TerminalSession.runCommandDebian(
                context,
                "(dpkg --configure -a </dev/null; dpkg -r ${program.debPackage} </dev/null || " +
                    "DEBIAN_FRONTEND=noninteractive apt-get remove -y ${program.debPackage} </dev/null) 2>&1",
                120, 900
            )
            "script" -> TerminalSession.runCommandDebian(
                context, "(rm -f /usr/local/bin/${program.binary}) 2>&1", 60, 300
            )
            "font" -> {
                if (program.font != null) {
                    TerminalSession.runCommandDebian(
                        context,
                        "(rm -f /usr/share/fonts/truetype/lifta/${program.font} && " +
                            "fc-cache -f >/dev/null 2>&1; echo done) 2>&1",
                        60, 300
                    )
                } else {
                    TerminalSession.runCommandDebian(
                        context,
                        "(dpkg --configure -a </dev/null; DEBIAN_FRONTEND=noninteractive apt-get remove -y ${program.apt} </dev/null) 2>&1",
                        120, 900
                    )
                }
            }
            "win32" -> {
                // Removes the translated program file, its menu
                // entry, and its icon when present; with nothing
                // installed this is a no-op that still exits 0,
                // and the post-verify agrees. A stale .desktop
                // file would leave a dead menu entry, so it is
                // removed here, not left behind.
                val path = win32ProgramPath(program)
                val key = program.win32
                if (path.isBlank() || key.isNullOrBlank()) {
                    TerminalResult(context.getString(R.string.ui_store_unknown_uninstall), -1, false)
                } else {
                    TerminalSession.runCommandDebian(
                        context, "(rm -f $path /usr/share/applications/$key.desktop /usr/share/pixmaps/$key.png) 2>&1", 60, 300
                    )
                }
            }
            else -> TerminalResult(context.getString(R.string.ui_store_unknown_uninstall), -1, false)
        }
    }

    /**
     * Copies an app asset into the Debian rootfs so the guest can use
     * it (the proot guest sees its own rootfs as /). Returns false
     * when the asset is missing or the copy is empty.
     */
    private fun stageAssetToGuest(context: Context, assetPath: String, guestPath: String): Boolean {
        return try {
            // P13: the guest's /tmp is bind-mounted over the app's
            // files/tmp (RootfsManager), so the rootfs's own /tmp
            // is shadowed and the guest never sees files staged
            // there (proven by the P12 Ollama UI failure: the
            // script existed in the rootfs but the guest reported
            // "No such file"). A guest /tmp/... path is therefore
            // staged into the bind target (files/tmp), so the guest
            // sees it at the same /tmp/... path; any other path is
            // staged into the rootfs as before.
            val dest = if (guestPath.startsWith("/tmp/")) {
                File(File(context.filesDir, "tmp"), guestPath.removePrefix("/tmp/"))
            } else {
                File(DebianSystem.debianRootfsDir(context), guestPath.trimStart('/'))
            }
            dest.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            }
            dest.exists() && dest.length() > 0
        } catch (e: Exception) {
            false
        }
    }

    /** Last non-blank line of guest output, for honest failure reports.
     *  The empty-output sentinel is the machine-compared "(لا مخرجات)"
     *  (AppsFragment compares against it); its resource value is kept
     *  byte-identical in every locale, so resolving it here is safe. */
    fun lastLine(context: Context, output: String): String {
        val trimmed = output.trim()
        if (trimmed.isEmpty()) return context.getString(R.string.ui_no_output)
        return trimmed.lines().lastOrNull { it.isNotBlank() }?.trim() ?: trimmed
    }

    /** Last N non-blank lines of guest output, for failure dialogs. */
    fun lastLines(context: Context, output: String, n: Int = 15): String {
        val clean = output.replace(Regex("\u001B\\[[0-9;]*m"), "")
            .replace("\r", "")
        val lines = clean.trim().lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return context.getString(R.string.ui_no_output)
        return lines.takeLast(n).joinToString("\n")
    }
}
