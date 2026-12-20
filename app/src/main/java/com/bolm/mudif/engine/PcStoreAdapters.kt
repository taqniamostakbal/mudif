package com.bolm.mudif.engine

import java.io.File

/**
 * Clean-room store adapters + guest capability probes (p242).
 *
 * Research verdicts this file encodes, checked 2026-12-20:
 * - Proton ARM64 exists upstream as source (ValveSoftware/Proton
 *   proton_11.0: ARM64EC Wine + FEX, `--target-arch=arm64`, ARM64
 *   SDK containers), but Valve publishes no redistributable ARM64
 *   artifact for arbitrary devices, and the ARM64 Steam client is
 *   for Valve's own ARM hardware: Valve states Steam for Linux is
 *   not supported on ARM hardware generally. So Mudif never ships
 *   or extracts a Steam/Proton depot; it only detects a client or
 *   Proton tree the user lawfully put in the guest themselves.
 * - Steam library sync has one official route: the Steam Web API
 *   IPlayerService/GetOwnedGames with the user's own API key
 *   (steamcommunity.com/dev/apikey) and a visible profile. Mudif
 *   parses that response and local appmanifest files; it never
 *   asks for, stores, or sends a password or API key itself.
 * - Epic and GOG publish no official third-party store-library
 *   OAuth/API. Legendary, heroic-gogdl and Heroic are GPL-3.0 and
 *   speak the launchers' unofficial protocols with hard-coded
 *   client ids, so they are NOT bundled into MIT Mudif. If the
 *   user installed one in the guest themselves, Mudif detects the
 *   real binary and reads its local installed registry only; the
 *   login itself stays between the user and that tool in the
 *   terminal. No fake synced library is ever shown.
 * - gamescope (BSD-2-Clause) and MangoHud (MIT) are usable only
 *   when a real ARM64 binary is present in the guest (Debian
 *   guest package or user build). Fossilize (MIT, Valve) needs
 *   its Vulkan layer or fossilize-replay binary actually present.
 * - Sync: upstream Wine 11 dropped esync/fsync; its fast path is
 *   kernel ntsync (/dev/ntsync, mainline 6.14). esync/fsync are
 *   Proton-side backends (fsync needs futex_waitv, kernel 5.16+).
 *   Setting WINEESYNC on vanilla Wine is a no-op claim, so the
 *   env is emitted only when the installed wineserver binary
 *   actually carries the backend marker and the kernel feature
 *   is probed present.
 *
 * Everything here is pure JVM over real files: probes read the
 * guest rootfs from the host side, parsers read registries the
 * official/user tools already wrote. Nothing logs in, nothing
 * downloads, no localhost, no credential handling.
 */
object PcStoreAdapters {

    // ---------- guest binary / kernel probes ----------

    data class Probes(
        /** Guest path of a real ARM64 gamescope, or null. */
        val gamescope: String? = null,
        val mangohud: String? = null,
        val fossilizeReplay: String? = null,
        /** Guest path of the Fossilize implicit Vulkan layer json. */
        val fossilizeLayer: String? = null,
        val legendary: String? = null,
        val gogdl: String? = null,
        val heroic: String? = null,
        val steam: String? = null,
        /** Host /dev/ntsync exists (kernel ntsync driver loaded). */
        val ntsyncDevice: Boolean = false,
        /** Parsed from /proc/version, e.g. 6 to 14; null unknown. */
        val kernel: Pair<Int, Int>? = null,
        /** Sync backends compiled into the installed wineserver. */
        val wineSyncBackends: Set<String> = emptySet()
    ) {
        val gamescopeInstalled: Boolean get() = gamescope != null
    }

    private val BIN_DIRS = listOf(
        "usr/local/bin", "usr/bin", "bin",
        "root/.local/bin", "home/mudif/.local/bin"
    )

    /**
     * Probe the guest rootfs (host [rootfs] dir) for real binaries.
     * A candidate counts only when it is a regular file and either
     * an AArch64 ELF or a script with a shebang (legendary/gogdl
     * are Python). An x86-64 ELF in the guest is not runnable
     * natively and is reported absent, never claimed.
     */
    fun probe(
        rootfs: File,
        wineGuestDir: String? = null,
        ntsyncDevice: File = File("/dev/ntsync"),
        procVersion: String? = runCatching {
            File("/proc/version").readText()
        }.getOrNull()
    ): Probes {
        fun find(name: String): String? {
            for (dir in BIN_DIRS) {
                val f = File(rootfs, "$dir/$name")
                if (isRunnableGuestBinary(f)) return "/$dir/$name"
            }
            // Component-manager layout: opt/mudif-engine/<id>/<ver>/bin/<name>
            val compRoot = File(rootfs, "opt/mudif-engine")
            compRoot.listFiles()?.filter { it.isDirectory }?.forEach { idDir ->
                idDir.listFiles()?.filter { it.isDirectory }?.forEach { ver ->
                    val f = File(ver, "bin/$name")
                    if (isRunnableGuestBinary(f)) {
                        return "/opt/mudif-engine/${idDir.name}/${ver.name}/bin/$name"
                    }
                }
            }
            return null
        }
        val layer = listOf(
            "usr/share/vulkan/implicit_layer.d",
            "usr/local/share/vulkan/implicit_layer.d",
            "etc/vulkan/implicit_layer.d"
        ).firstNotNullOfOrNull { dir ->
            File(rootfs, dir).listFiles()
                ?.firstOrNull {
                    it.isFile && it.name.contains("fossilize", true) &&
                        it.name.endsWith(".json")
                }?.let { "/$dir/${it.name}" }
        }
        return Probes(
            gamescope = find("gamescope"),
            mangohud = find("mangohud"),
            fossilizeReplay = find("fossilize-replay"),
            fossilizeLayer = layer,
            legendary = find("legendary"),
            gogdl = find("gogdl"),
            heroic = find("heroic"),
            steam = find("steam"),
            ntsyncDevice = ntsyncDevice.exists(),
            kernel = parseKernelVersion(procVersion),
            wineSyncBackends = wineGuestDir?.let {
                wineSyncBackends(File(rootfs, it.trimStart('/')))
            } ?: emptySet()
        )
    }

    /** AArch64 ELF (e_machine 0xB7) or shebang script; else false. */
    fun isRunnableGuestBinary(file: File): Boolean {
        if (!file.isFile || file.length() < 4) return false
        val head = ByteArray(64)
        val n = file.inputStream().use { it.read(head) }
        if (n < 4) return false
        if (head[0] == '#'.code.toByte() && head[1] == '!'.code.toByte()) {
            return true
        }
        val elf = head[0] == 0x7F.toByte() && head[1] == 'E'.code.toByte() &&
            head[2] == 'L'.code.toByte() && head[3] == 'F'.code.toByte()
        if (!elf || n < 20) return false
        val machine = (head[18].toInt() and 0xFF) or
            ((head[19].toInt() and 0xFF) shl 8)
        return machine == 0xB7
    }

    fun parseKernelVersion(procVersion: String?): Pair<Int, Int>? {
        if (procVersion.isNullOrBlank()) return null
        val m = Regex("""Linux version (\d+)\.(\d+)""").find(procVersion)
            ?: Regex("""^(\d+)\.(\d+)""").find(procVersion.trim())
            ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    /**
     * Which sync backends the installed wineserver was built with,
     * from marker strings in the binary itself: "/dev/ntsync"
     * (upstream in-process sync), "WINEFSYNC" and "WINEESYNC"
     * (Proton backends). Absent marker = backend not compiled in,
     * whatever the env says.
     */
    fun wineSyncBackends(wineHostDir: File): Set<String> {
        val candidates = listOf(
            "bin/wineserver", "lib/wine/aarch64-unix/wineserver",
            "lib64/wine/aarch64-unix/wineserver",
            "lib/wine/x86_64-unix/wineserver"
        ).map { File(wineHostDir, it) }.filter { it.isFile }
        val found = mutableSetOf<String>()
        for (f in candidates) {
            // wineserver is a few MB; cap the scan honestly.
            val bytes = ByteArray(minOf(f.length(), 32L * 1024 * 1024).toInt())
            var off = 0
            f.inputStream().buffered().use { input ->
                while (off < bytes.size) {
                    val r = input.read(bytes, off, bytes.size - off)
                    if (r < 0) break
                    off += r
                }
            }
            val text = String(bytes, 0, off, Charsets.ISO_8859_1)
            if ("/dev/ntsync" in text) found += "ntsync"
            if ("WINEFSYNC" in text) found += "fsync"
            if ("WINEESYNC" in text) found += "esync"
        }
        return found
    }

    enum class SyncRoute { NTSYNC, FSYNC, ESYNC, WINESERVER, OFF }

    data class SyncDecision(
        val route: SyncRoute,
        val env: Map<String, String>,
        val noteAr: String
    )

    /**
     * Pick the fastest sync the probe actually proves:
     * ntsync (device + backend) > fsync (backend + kernel 5.16+
     * futex_waitv) > esync (backend; eventfd is universal) >
     * plain wineserver. [preference] OFF forces wineserver; a
     * forced route that is not proven falls back with the reason
     * in the note instead of emitting a dead env var.
     */
    fun syncDecision(
        probes: Probes,
        preference: String = "auto"
    ): SyncDecision {
        val pref = preference.lowercase()
        if (pref == "off") {
            return SyncDecision(
                SyncRoute.OFF, mapOf("MUDIF_SYNC_ROUTE" to "off"),
                "مزامنة سريعة مطفية بملف اللعبة"
            )
        }
        val ntsyncOk = probes.ntsyncDevice &&
            "ntsync" in probes.wineSyncBackends
        val kernel = probes.kernel
        val fsyncOk = "fsync" in probes.wineSyncBackends &&
            kernel != null &&
            (kernel.first > 5 || (kernel.first == 5 && kernel.second >= 16))
        val esyncOk = "esync" in probes.wineSyncBackends
        fun decision(route: SyncRoute, note: String): SyncDecision {
            val env = when (route) {
                SyncRoute.FSYNC -> mapOf(
                    "WINEFSYNC" to "1", "MUDIF_SYNC_ROUTE" to "fsync"
                )
                SyncRoute.ESYNC -> mapOf(
                    "WINEESYNC" to "1", "MUDIF_SYNC_ROUTE" to "esync"
                )
                SyncRoute.NTSYNC -> mapOf("MUDIF_SYNC_ROUTE" to "ntsync")
                else -> mapOf("MUDIF_SYNC_ROUTE" to "wineserver")
            }
            return SyncDecision(route, env, note)
        }
        return when {
            pref == "ntsync" && !ntsyncOk ->
                syncDecision(probes, "auto").let {
                    it.copy(noteAr = "ntsync غير مثبت على هاد الجهاز، رجعنا لـ ${it.route.name.lowercase()}")
                }
            pref == "fsync" && !fsyncOk ->
                syncDecision(probes, "auto").let {
                    it.copy(noteAr = "fsync غير مثبت (backend أو نواة 5.16+)، رجعنا لـ ${it.route.name.lowercase()}")
                }
            pref == "esync" && !esyncOk ->
                syncDecision(probes, "auto").let {
                    it.copy(noteAr = "esync غير موجود في Wine المثبت، رجعنا لـ ${it.route.name.lowercase()}")
                }
            pref == "ntsync" || (pref == "auto" && ntsyncOk) ->
                decision(SyncRoute.NTSYNC, "ntsync: /dev/ntsync موجود والـbackend مبني في Wine")
            pref == "fsync" || (pref == "auto" && fsyncOk) ->
                decision(SyncRoute.FSYNC, "fsync: backend Proton + futex_waitv في النواة")
            pref == "esync" || (pref == "auto" && esyncOk) ->
                decision(SyncRoute.ESYNC, "esync: backend Proton موجود")
            else -> decision(
                SyncRoute.WINESERVER,
                "لا ntsync لا fsync لا esync مثبت: مزامنة wineserver العادية"
            )
        }
    }

    // ---------- per-game profile file ----------

    /**
     * One profile file per game (.mudif-profile.txt in the game
     * folder): HUD, sync, gamescope, Fossilize, Wine debug level
     * and validated env overrides. Unknown or dangerous keys are
     * dropped on parse, never passed to the shell.
     */
    data class GameProfile(
        /** off | dxvk | mangohud */
        val hud: String = "off",
        /** auto | ntsync | fsync | esync | off */
        val sync: String = "auto",
        /** auto | on | off (auto = only when FSR route chosen) */
        val gamescope: String = "auto",
        val fossilize: Boolean = false,
        /** Wine debug channels, e.g. "-all" or "err+all,fixme-all". */
        val wineDebug: String = "-all",
        val env: Map<String, String> = emptyMap()
    ) {
        fun serialize(): String = buildString {
            appendLine("# Mudif per-game profile. Keys: hud, sync, gamescope, fossilize, wine_debug, env.KEY")
            appendLine("hud=$hud")
            appendLine("sync=$sync")
            appendLine("gamescope=$gamescope")
            appendLine("fossilize=${if (fossilize) 1 else 0}")
            appendLine("wine_debug=$wineDebug")
            env.toSortedMap().forEach { (k, v) -> appendLine("env.$k=$v") }
        }

        companion object {
            val DEFAULT = GameProfile()

            fun parse(text: String): GameProfile {
                var p = DEFAULT
                val env = LinkedHashMap<String, String>()
                for (raw in text.lines()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val eq = line.indexOf('=')
                    if (eq <= 0) continue
                    val key = line.substring(0, eq).trim()
                    val value = line.substring(eq + 1).trim()
                    when (key) {
                        "hud" -> if (value in setOf("off", "dxvk", "mangohud")) {
                            p = p.copy(hud = value)
                        }
                        "sync" -> if (value in
                            setOf("auto", "ntsync", "fsync", "esync", "off")
                        ) p = p.copy(sync = value)
                        "gamescope" -> if (value in setOf("auto", "on", "off")) {
                            p = p.copy(gamescope = value)
                        }
                        "fossilize" -> p = p.copy(
                            fossilize = value == "1" || value == "true"
                        )
                        "wine_debug" -> if (isSafeWineDebug(value)) {
                            p = p.copy(wineDebug = value)
                        }
                        else -> if (key.startsWith("env.")) {
                            val name = key.removePrefix("env.")
                            if (isSafeEnvOverride(name, value)) env[name] = value
                        }
                    }
                }
                return p.copy(env = env)
            }
        }
    }

    private val ENV_KEY_RE = Regex("[A-Z][A-Z0-9_]{1,63}")
    private val ENV_DENY = setOf(
        "PATH", "LD_PRELOAD", "LD_LIBRARY_PATH", "LD_AUDIT",
        "WINEPREFIX", "WINEDLLPATH", "WINEDLLOVERRIDES", "DISPLAY",
        "VK_ICD_FILENAMES", "VK_DRIVER_FILES", "HOME", "SHELL"
    )
    private val ENV_ALLOW_PREFIX = listOf(
        "DXVK_", "VKD3D_", "MESA_", "FEX_", "BOX64_", "BOX86_",
        "MANGOHUD", "WINE", "GALLIUM_", "ZINK_", "MUDIF_"
    )

    /** Env overrides a profile may set: graphics/translator knobs only. */
    fun isSafeEnvOverride(name: String, value: String): Boolean =
        ENV_KEY_RE.matches(name) && name !in ENV_DENY &&
            ENV_ALLOW_PREFIX.any { name.startsWith(it) } &&
            value.length <= 256 &&
            value.none { it == '\n' || it == '\r' || it == '\u0000' }

    fun isSafeWineDebug(value: String): Boolean =
        value.length in 1..128 &&
            Regex("""[A-Za-z0-9_+\-,.]+""").matches(value)

    fun profileFile(gameHostDir: File) = File(gameHostDir, ".mudif-profile.txt")

    fun loadProfile(gameHostDir: File): GameProfile {
        val f = profileFile(gameHostDir)
        if (!f.isFile) return GameProfile.DEFAULT
        return runCatching { GameProfile.parse(f.readText()) }
            .getOrDefault(GameProfile.DEFAULT)
    }

    fun saveProfile(gameHostDir: File, profile: GameProfile) {
        gameHostDir.mkdirs()
        profileFile(gameHostDir).writeText(profile.serialize())
    }

    // ---------- store adapters: metadata + local registries ----------

    enum class Adapter(
        val store: String,
        val tool: String,
        val license: String,
        val officialUrl: String,
        val bundled: Boolean,
        val routeAr: String
    ) {
        STEAM_LOCAL(
            "Steam", "Steam client (user-installed)", "Proprietary (Valve)",
            "https://store.steampowered.com", false,
            "عميل Steam ARM64 لجهاز Valve وغير مدعوم رسميا على ARM عموما؛ إن ثبتّه بنفسك نقرأ appmanifest المحلي فقط"
        ),
        STEAM_WEB_API(
            "Steam", "Steam Web API GetOwnedGames", "Valve API terms",
            "https://steamcommunity.com/dev/apikey", false,
            "المزامنة الرسمية الوحيدة: مفتاحك الخاص من Valve وبروفايل ظاهر؛ مضيف يقرأ الرد ولا يحفظ مفتاحا"
        ),
        EPIC_LEGENDARY(
            "Epic Games", "Legendary", "GPL-3.0-or-later",
            "https://store.epicgames.com", false,
            "لا API رسمي لمكتبة Epic لطرف ثالث؛ Legendary غير مدمج (GPL وبروتوكول غير رسمي)، إن ثبتّه بنفسك نكشفه ونقرأ سجلّه المحلي"
        ),
        GOG_GOGDL(
            "GOG", "heroic-gogdl", "GPL-3.0",
            "https://www.gog.com", false,
            "لا API رسمي لمكتبة GOG لطرف ثالث؛ gogdl غير مدمج (GPL وبروتوكول غير رسمي)، إن ثبتّه بنفسك نكشفه فقط والتحميل من حسابك"
        ),
        HEROIC(
            "Epic/GOG/Amazon", "Heroic Games Launcher", "GPL-3.0",
            "https://heroicgameslauncher.com", false,
            "Heroic غير مدمج (GPL)؛ إن ثبتّه بنفسك نكشف الـbinary فقط"
        )
    }

    /** One game a real local registry says is installed. */
    data class LocalInstall(
        val store: String,
        val appId: String,
        val name: String,
        /** Guest path of the install dir, "" when registry omits it. */
        val installPath: String,
        val sizeBytes: Long?
    )

    /**
     * Parse Steam appmanifest_*.acf files under a steamapps dir
     * (host side). Only StateFlags with the fully-installed bit
     * (4) count as installed; a partial download is not a game.
     */
    fun parseSteamManifests(steamappsHostDir: File): List<LocalInstall> {
        val files = steamappsHostDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("appmanifest_") &&
                it.name.endsWith(".acf") }
            ?: return emptyList()
        return files.mapNotNull { f ->
            val kv = parseKeyValues(f.readText())
            val appId = kv["appid"] ?: return@mapNotNull null
            val state = kv["stateflags"]?.toLongOrNull() ?: 0
            if (state and 4L == 0L) return@mapNotNull null
            val installDir = kv["installdir"].orEmpty()
            LocalInstall(
                store = "Steam",
                appId = appId,
                name = kv["name"]?.takeIf { it.isNotBlank() } ?: appId,
                installPath = if (installDir.isBlank()) "" else
                    "/root/.steam/steam/steamapps/common/$installDir",
                sizeBytes = kv["sizeondisk"]?.toLongOrNull()
            )
        }.sortedBy { it.name.lowercase() }
    }

    /** Flat "key" "value" pairs from a Steam KeyValues file, lowercased keys. */
    fun parseKeyValues(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val re = Regex(""""([^"]+)"\s+"([^"]*)"""")
        for (m in re.findAll(text)) {
            out.putIfAbsent(m.groupValues[1].lowercase(), m.groupValues[2])
        }
        return out
    }

    /**
     * Parse Legendary's installed.json (the registry Legendary
     * itself writes after a user-run login + install). Mudif
     * reads it; it never creates or edits it.
     */
    fun parseLegendaryInstalled(json: String): List<LocalInstall> {
        val root = MiniJson.parse(json) as? Map<*, *> ?: return emptyList()
        return root.entries.mapNotNull { (key, value) ->
            val entry = value as? Map<*, *> ?: return@mapNotNull null
            val appName = (entry["app_name"] as? String)
                ?: (key as? String) ?: return@mapNotNull null
            LocalInstall(
                store = "Epic Games",
                appId = appName,
                name = (entry["title"] as? String)
                    ?.takeIf { it.isNotBlank() } ?: appName,
                installPath = (entry["install_path"] as? String).orEmpty(),
                sizeBytes = (entry["install_size"] as? Number)?.toLong()
            )
        }.sortedBy { it.name.lowercase() }
    }

    fun legendaryInstalledFile(rootfs: File): File =
        File(rootfs, "root/.config/legendary/installed.json")

    /**
     * Parse an official GetOwnedGames response the user fetched
     * with their own key. Owned is not installed and not a run
     * promise: callers must label these PAGE_ONLY.
     */
    fun parseSteamOwnedGames(json: String): List<LocalInstall> {
        val root = MiniJson.parse(json) as? Map<*, *> ?: return emptyList()
        val response = root["response"] as? Map<*, *> ?: return emptyList()
        val games = response["games"] as? List<*> ?: return emptyList()
        return games.mapNotNull { g ->
            val entry = g as? Map<*, *> ?: return@mapNotNull null
            val appId = (entry["appid"] as? Number)?.toLong()
                ?: return@mapNotNull null
            LocalInstall(
                store = "Steam",
                appId = appId.toString(),
                name = (entry["name"] as? String)
                    ?.takeIf { it.isNotBlank() } ?: appId.toString(),
                installPath = "",
                sizeBytes = null
            )
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * Official owned-games URL template. The key placeholder is
     * the user's own Steam Web API key, filled by the user in
     * their browser; Mudif never collects or stores it.
     */
    const val STEAM_OWNED_GAMES_URL_TEMPLATE =
        "https://api.steampowered.com/IPlayerService/GetOwnedGames/v1/" +
            "?key=YOUR_OWN_KEY&steamid=YOUR_STEAMID64" +
            "&include_appinfo=true&include_played_free_games=true&format=json"

    // ---------- per-game log tail ----------

    /**
     * Last [maxLines] lines of a per-game log, byte-capped so a
     * runaway Wine log cannot OOM the viewer. Reads only the tail.
     */
    fun tailLog(file: File, maxLines: Int = 200, maxBytes: Int = 64 * 1024): String {
        if (!file.isFile) return ""
        val len = file.length()
        val start = maxOf(0L, len - maxBytes)
        val bytes = ByteArray((len - start).toInt())
        file.inputStream().use { input ->
            input.skip(start)
            var off = 0
            while (off < bytes.size) {
                val r = input.read(bytes, off, bytes.size - off)
                if (r < 0) break
                off += r
            }
        }
        var text = String(bytes, Charsets.UTF_8)
        if (start > 0) text = text.substringAfter('\n', text)
        return text.lines().takeLast(maxLines).joinToString("\n").trim()
    }
}

/**
 * Minimal JSON parser for store registry files (objects, arrays,
 * strings with escapes, numbers, booleans, null). Returns null on
 * malformed input instead of guessing. Written clean-room for
 * this file; no third-party JSON code.
 */
object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value() ?: return null
        p.ws()
        if (!p.atEnd()) return null
        return if (v === NULL) null else v
    }

    private class Parser(private val s: String) {
        private var i = 0
        fun atEnd() = i >= s.length
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun value(): Any? {
            ws()
            if (i >= s.length) return null
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", NULL)
                else -> num()
            }
        }

        private fun lit(word: String, v: Any): Any? =
            if (s.startsWith(word, i)) { i += word.length; v } else null

        private fun obj(): Map<String, Any?>? {
            i++ // {
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                val key = str() ?: return null
                ws()
                if (i >= s.length || s[i] != ':') return null
                i++
                val v = value()
                if (v == null && !lastWasNull) return null
                out[key] = if (v === NULL) null else v
                ws()
                if (i >= s.length) return null
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return out }
                    else -> return null
                }
            }
        }

        private fun arr(): List<Any?>? {
            i++ // [
            val out = mutableListOf<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                val v = value()
                if (v == null && !lastWasNull) return null
                out += if (v === NULL) null else v
                ws()
                if (i >= s.length) return null
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return out }
                    else -> return null
                }
            }
        }

        private var lastWasNull = false

        private fun str(): String? {
            if (i >= s.length || s[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) return null
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) return null
                                val hex = s.substring(i, i + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }

        private fun num(): Number? {
            val start = i
            if (i < s.length && s[i] == '-') i++
            var digits = false
            var isDouble = false
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) {
                if (s[i].isDigit()) digits = true
                if (s[i] in ".eE") isDouble = true
                i++
            }
            if (!digits) return null
            val text = s.substring(start, i)
            return if (isDouble) text.toDoubleOrNull()
            else text.toLongOrNull() ?: text.toDoubleOrNull()
        }
    }

    private val NULL = Any()
}
