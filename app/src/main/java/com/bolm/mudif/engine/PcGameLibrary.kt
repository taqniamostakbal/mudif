package com.bolm.mudif.engine

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Imported PC games: a user-owned folder or ZIP copied into the
 * Debian guest, never modified at the source. This object owns the
 * disk truth (scan, PE header, safe extraction, library file,
 * launch command); the Activity owns SAF picking and dialogs.
 *
 * Honesty: importing a game does not make it run. Launch checks
 * the real installed components first and names every missing one
 * in Arabic. No game files, no DRM bypass, no run promise.
 */
object PcGameLibrary {
    const val GUEST_GAMES_ROOT = "/root/Games/PC"

    data class ExeInfo(
        val relativePath: String,
        val arch: LightEngine.CpuArch,
        val graphics: LightEngine.GraphicsApi,
        val sizeBytes: Long,
        val sha256: String
    )

    data class Game(
        val id: String,
        val name: String,
        val dirName: String,
        val exeRelativePath: String,
        val arch: LightEngine.CpuArch,
        val graphics: LightEngine.GraphicsApi,
        val sizeBytes: Long,
        val exeSha256: String,
        val importedAtMs: Long,
        // GameDetector truth, refreshed on import/change-exe/launch.
        val engine: String = GameDetector.Engine.UNKNOWN.name,
        val isGame: Boolean = true,
        val antiCheat: String = "",
        val launchers: String = "",
        /** Serialized ControlProfiles.Mapping chosen for this game. */
        val controlMapping: String = "",
        val perfMode: String = GamePerformance.Mode.AUTO.name,
        val perfLearnedScale: Double = 0.0,
        val perfLearnedCap: Int = 0,
        val nativeSubstitution: Boolean = true,
        /** Real cover from the game files, relative to its dir. */
        val coverPath: String = ""
    ) {
        fun mapping(): ControlProfiles.Mapping =
            ControlProfiles.Mapping.deserialize(
                controlMapping, ControlProfiles.ProfileId.GENERIC
            )
        val guestDir: String get() = "$GUEST_GAMES_ROOT/$dirName"
        val guestExe: String get() = "$guestDir/$exeRelativePath"
        val guestLog: String get() = "/root/.mudif-pc-$id.log"
        val guestPidFile: String get() = "/root/.mudif-pc-$id.pid"
    }

    data class ImportResult(val game: Game, val exes: List<ExeInfo>, val copiedBytes: Long)

    /** Host dir holding imported games inside the guest rootfs. */
    fun hostGamesRoot(rootfsDir: File): File =
        File(rootfsDir, "root/Games/PC").apply { mkdirs() }

    fun sanitizeId(name: String): String {
        val clean = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-").trim('-')
            .take(48)
        return clean.ifEmpty { "pc-game" }
    }

    fun uniqueDirName(root: File, baseName: String): String {
        val base = sanitizeId(baseName)
        if (!File(root, base).exists()) return base
        var i = 2
        while (File(root, "$base-$i").exists()) i++
        return "$base-$i"
    }

    /** Reject absolute paths and any .. escape from [destDir]. */
    fun safeTarget(destDir: File, entryName: String): File {
        val normalized = entryName.replace('\\', '/').trimStart('/')
        require(normalized.isNotBlank()) { "مسار فارغ في الأرشيف" }
        val dest = destDir.canonicalFile
        val target = File(dest, normalized).canonicalFile
        require(target.path == dest.path || target.path.startsWith(dest.path + File.separator)) {
            "مسار خطير خارج مجلد اللعبة: $entryName"
        }
        return target
    }

    /**
     * Extract a ZIP stream into [destDir] (staging). Zip-slip is
     * rejected entry by entry; symlinks in ZIPs are stored as
     * regular files by java.util.zip, so nothing can point out.
     * Progress reports real extracted bytes.
     */
    fun extractZip(input: InputStream, destDir: File, onBytes: (Long) -> Unit = {}): Long {
        destDir.mkdirs()
        var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val target = safeTarget(destDir, entry.name)
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().buffered().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            onBytes(total)
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return total
    }

    /** Copy a plain file tree (tests + already-local sources). */
    fun copyTree(src: File, destDir: File, onBytes: (Long) -> Unit = {}): Long {
        var total = 0L
        val srcRoot = src.canonicalFile
        srcRoot.walkTopDown().forEach { file ->
            val rel = file.relativeTo(srcRoot).path
            if (rel.isEmpty()) return@forEach
            val target = safeTarget(destDir, rel)
            if (file.isDirectory) {
                target.mkdirs()
            } else if (file.isFile) {
                target.parentFile?.mkdirs()
                file.inputStream().buffered().use { input ->
                    target.outputStream().buffered().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            onBytes(total)
                        }
                    }
                }
            }
        }
        return total
    }

    /**
     * PE header truth: MZ + e_lfanew + PE signature + Machine.
     * 0x8664 = x86-64, 0x14c = i386, 0xAA64 = ARM64.
     * Graphics API is sniffed from imported DLL names present in
     * the file bytes (d3d12/d3d11/d3d9/opengl32/vulkan-1).
     */
    fun inspectExe(file: File, relativePath: String): ExeInfo? {
        if (!file.isFile || file.length() < 64) return null
        val head = ByteArray(minOf(file.length(), 4096).toInt())
        file.inputStream().use { input ->
            var off = 0
            while (off < head.size) {
                val n = input.read(head, off, head.size - off)
                if (n < 0) break
                off += n
            }
        }
        if (head[0] != 'M'.code.toByte() || head[1] != 'Z'.code.toByte()) return null
        val peOff = u32(head, 0x3C)
        if (peOff < 0 || peOff + 6 > head.size) return null
        if (!(head[peOff] == 'P'.code.toByte() && head[peOff + 1] == 'E'.code.toByte() &&
                head[peOff + 2].toInt() == 0 && head[peOff + 3].toInt() == 0)
        ) return null
        val machine = u16(head, peOff + 4)
        val arch = when (machine) {
            0x8664 -> LightEngine.CpuArch.X86_64
            0x14C -> LightEngine.CpuArch.X86
            0xAA64 -> LightEngine.CpuArch.ARM64
            else -> LightEngine.CpuArch.UNKNOWN
        }
        return ExeInfo(relativePath, arch, sniffGraphics(file), file.length(), sha256(file))
    }

    private fun sniffGraphics(file: File): LightEngine.GraphicsApi {
        // Import names sit in .idata; scan up to 16 MB, case-folded.
        val limit = minOf(file.length(), 16L * 1024 * 1024).toInt()
        val bytes = ByteArray(limit)
        file.inputStream().use { input ->
            var off = 0
            while (off < limit) {
                val n = input.read(bytes, off, limit - off)
                if (n < 0) break
                off += n
            }
        }
        val text = String(bytes, Charsets.ISO_8859_1).lowercase()
        return when {
            "d3d12.dll" in text -> LightEngine.GraphicsApi.DIRECT3D12
            "d3d11.dll" in text || "dxgi.dll" in text -> LightEngine.GraphicsApi.DIRECT3D11
            "d3d10" in text -> LightEngine.GraphicsApi.DIRECT3D10
            "d3d9.dll" in text -> LightEngine.GraphicsApi.DIRECT3D9
            "vulkan-1.dll" in text -> LightEngine.GraphicsApi.VULKAN
            "opengl32.dll" in text -> LightEngine.GraphicsApi.OPENGL
            // Unknown Windows game: DXVK route is the useful default
            // check, and the launch message names it as a guess.
            else -> LightEngine.GraphicsApi.DIRECT3D11
        }
    }

    /** Every real .exe under [gameDir], largest first (main exe
     *  is usually the biggest; installers/uninstallers sink). */
    fun scanExes(gameDir: File): List<ExeInfo> {
        if (!gameDir.isDirectory) return emptyList()
        return gameDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("exe", ignoreCase = true) }
            .mapNotNull { file ->
                val rel = file.relativeTo(gameDir).path.replace(File.separatorChar, '/')
                inspectExe(file, rel)
            }
            .sortedWith(
                compareBy<ExeInfo> {
                    val n = it.relativePath.substringAfterLast('/').lowercase()
                    when {
                        "unins" in n || "setup" in n || "install" in n || "redist" in n -> 1
                        else -> 0
                    }
                }.thenByDescending { it.sizeBytes }
            )
            .toList()
    }

    fun dirSize(dir: File): Long =
        if (!dir.exists()) 0 else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ---- library persistence: one escaped TSV line per game ----

    private fun libraryFile(root: File) = File(root, ".mudif-pc-games.tsv")

    fun loadLibrary(root: File): List<Game> {
        val file = libraryFile(root)
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { line ->
            val p = line.split('\t').map { unescape(it) }
            if (p.size < 9) return@mapNotNull null
            Game(
                id = p[0], name = p[1], dirName = p[2], exeRelativePath = p[3],
                arch = runCatching { LightEngine.CpuArch.valueOf(p[4]) }
                    .getOrDefault(LightEngine.CpuArch.UNKNOWN),
                graphics = runCatching { LightEngine.GraphicsApi.valueOf(p[5]) }
                    .getOrDefault(LightEngine.GraphicsApi.DIRECT3D11),
                sizeBytes = p[6].toLongOrNull() ?: 0,
                exeSha256 = p[7],
                importedAtMs = p[8].toLongOrNull() ?: 0,
                // Optional columns: older library files stay readable.
                engine = p.getOrNull(9) ?: GameDetector.Engine.UNKNOWN.name,
                isGame = p.getOrNull(10)?.let { it == "1" } ?: true,
                antiCheat = p.getOrNull(11) ?: "",
                launchers = p.getOrNull(12) ?: "",
                controlMapping = p.getOrNull(13) ?: "",
                perfMode = p.getOrNull(14) ?: GamePerformance.Mode.AUTO.name,
                perfLearnedScale = p.getOrNull(15)?.toDoubleOrNull() ?: 0.0,
                perfLearnedCap = p.getOrNull(16)?.toIntOrNull() ?: 0,
                nativeSubstitution = p.getOrNull(17)?.let { it == "1" } ?: true,
                coverPath = p.getOrNull(18) ?: ""
            )
        }.filter { File(root, it.dirName).isDirectory }
    }

    fun saveLibrary(root: File, games: List<Game>) {
        root.mkdirs()
        val tmp = File(root, ".mudif-pc-games.tsv.tmp")
        tmp.writeText(games.joinToString("\n") { g ->
            listOf(
                g.id, g.name, g.dirName, g.exeRelativePath, g.arch.name,
                g.graphics.name, g.sizeBytes.toString(), g.exeSha256,
                g.importedAtMs.toString(), g.engine,
                if (g.isGame) "1" else "0", g.antiCheat, g.launchers,
                g.controlMapping, g.perfMode,
                g.perfLearnedScale.toString(), g.perfLearnedCap.toString(),
                if (g.nativeSubstitution) "1" else "0", g.coverPath
            ).joinToString("\t") { escape(it) }
        } + if (games.isEmpty()) "" else "\n")
        if (!tmp.renameTo(libraryFile(root))) {
            tmp.copyTo(libraryFile(root), overwrite = true)
            tmp.delete()
        }
    }

    fun updateGame(root: File, game: Game) {
        saveLibrary(root, loadLibrary(root).map { if (it.id == game.id) game else it })
    }

    /**
     * Fold a fresh detection into the stored game. A mapping the
     * user customized is never overwritten by a new suggestion.
     */
    fun applyDetection(game: Game, detection: GameDetector.Detection): Game {
        val current = game.mapping()
        val mapping = if (current.customized) {
            current
        } else {
            ControlProfiles.defaults(detection.suggestedProfile)
        }
        return game.copy(
            engine = detection.engine.name,
            isGame = detection.isGame,
            antiCheat = detection.antiCheat.joinToString("، "),
            launchers = (detection.launchers + detection.drm)
                .joinToString("، "),
            controlMapping = mapping.serialize()
        )
    }

    fun removeGame(root: File, game: Game) {
        val dir = safeTarget(root, game.dirName)
        dir.deleteRecursively()
        saveLibrary(root, loadLibrary(root).filter { it.id != game.id })
    }

    private fun escape(s: String) =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unescape(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    '\\' -> out.append('\\')
                    else -> out.append(s[i + 1])
                }
                i += 2
            } else {
                out.append(s[i]); i++
            }
        }
        return out.toString()
    }

    // ---- launch ----

    /**
     * Missing-component check in Arabic, from the real installed
     * map. Empty list = the chain is present (not a run promise).
     * Driver is a warning, not a blocker: vendor Vulkan is the
     * honest fallback on Mali, Turnip the wanted route on Adreno.
     */
    fun missingComponents(
        game: Game,
        installed: Map<String, String>,
        gpu: LightEngine.GpuFamily
    ): List<String> {
        val missing = mutableListOf<String>()
        if (installed["wine"].isNullOrBlank()) missing += "Wine"
        when (game.arch) {
            LightEngine.CpuArch.X86_64 ->
                if (installed["fex"].isNullOrBlank() && installed["box64"].isNullOrBlank()) {
                    missing += "FEX أو Box64 (ترجمة x86-64)"
                }
            LightEngine.CpuArch.X86 ->
                if (installed["box64"].isNullOrBlank()) {
                    missing += "Box64 (ترجمة 32-bit عبر WOW64)"
                }
            LightEngine.CpuArch.ARM64 -> Unit
            LightEngine.CpuArch.UNKNOWN -> missing += "معمارية exe غير معروفة"
        }
        when (game.graphics) {
            LightEngine.GraphicsApi.DIRECT3D12 ->
                if (installed["vkd3d-proton"].isNullOrBlank()) missing += "VKD3D-Proton (Direct3D 12)"
            LightEngine.GraphicsApi.DIRECT3D9, LightEngine.GraphicsApi.DIRECT3D10,
            LightEngine.GraphicsApi.DIRECT3D11 ->
                if (installed["dxvk"].isNullOrBlank()) missing += "DXVK (Direct3D فوق Vulkan)"
            else -> Unit
        }
        when (gpu) {
            LightEngine.GpuFamily.ADRENO ->
                if (installed["turnip"].isNullOrBlank()) {
                    missing += "Turnip (درايفر Adreno Vulkan)"
                }
            // Mali: vendor Vulkan is the safe route on Mali-G57;
            // PanVK is experimental and optional, never a blocker.
            LightEngine.GpuFamily.MALI -> Unit
            else -> Unit
        }
        return missing
    }

    /**
     * The real guest launch command. Env comes from LightEngine
     * with the installed component paths; Wine runs the exe from
     * its own folder (games load relative assets), output to the
     * per-game log, PID to the per-game pid file for Stop.
     */
    fun launchCommand(
        game: Game,
        installed: Map<String, String>,
        gpu: LightEngine.GpuFamily,
        gpuModel: String,
        ramMb: Int,
        capability: GamePerformance.Capability? = null,
        nativeOverlayGuestDir: String? = null,
        memoryPlan: CompatibilityGate.MemoryPlan? = null,
        probes: PcStoreAdapters.Probes = PcStoreAdapters.Probes(),
        profile: PcStoreAdapters.GameProfile = PcStoreAdapters.GameProfile.DEFAULT
    ): String {
        val plan = LightEngine.plan(
            binary = LightEngine.BinaryProfile(
                sha256 = game.exeSha256,
                kind = LightEngine.BinaryKind.WINDOWS,
                arch = game.arch,
                graphics = game.graphics,
                workload = if (game.sizeBytes >= 20L * 1024 * 1024 * 1024) {
                    LightEngine.WorkloadClass.EXTREME
                } else if (game.sizeBytes >= 5L * 1024 * 1024 * 1024) {
                    LightEngine.WorkloadClass.BIG
                } else null
            ),
            device = LightEngine.DeviceProfile(
                deviceKey = gpuModel,
                gpuFamily = gpu,
                gpuModel = gpuModel,
                hasPanVk = !installed["panvk"].isNullOrBlank(),
                hasTurnip = !installed["turnip"].isNullOrBlank(),
                hasVendorVulkan = true,
                ramMb = ramMb
            ),
            components = installed
        )
        val env = LinkedHashMap(plan.environment)
        // Per-game performance profile: device-bounded, learned
        // from the governor on previous sessions of this game.
        val cap = capability ?: GamePerformance.Capability(
            gpuFamily = gpu, gpuModel = gpuModel, ramMb = ramMb,
            cores = 0, refreshHz = 60,
            gamescopeInstalled = probes.gamescopeInstalled ||
                !installed["gamescope"].isNullOrBlank()
        )
        val mode = runCatching { GamePerformance.Mode.valueOf(game.perfMode) }
            .getOrDefault(GamePerformance.Mode.AUTO)
        val perf = GamePerformance.choose(
            cap, game.sizeBytes, mode,
            game.perfLearnedScale, game.perfLearnedCap
        )
        val cache = GamePerformance.guestCacheRoot(game.id)
        env["MUDIF_PERF_MODE"] = mode.name.lowercase()
        env["MUDIF_RENDER_SCALE"] = perf.renderScale.toString()
        env["MUDIF_INTERNAL_WIDTH"] = perf.internalWidth.toString()
        env["MUDIF_INTERNAL_HEIGHT"] = perf.internalHeight.toString()
        env["MUDIF_FRAME_CAP_FPS"] = perf.frameCapFps.toString()
        env["MUDIF_TARGET_RENDERED_FPS"] = perf.frameCapFps.toString()
        env["MUDIF_TEXTURE_SCALE"] = perf.textureScale.toString()
        env["MUDIF_SHADOW_QUALITY"] = perf.shadowQuality.name.lowercase()
        env["MUDIF_EFFECTS_QUALITY"] = perf.effectsQuality.name.lowercase()
        env["MUDIF_DRAW_DISTANCE_SCALE"] = perf.drawDistanceScale.toString()
        env["MUDIF_UPSCALER"] = perf.upscaler
        env["XDG_CACHE_HOME"] = cache
        env["MESA_SHADER_CACHE_DIR"] = "$cache/mesa"
        env["DXVK_STATE_CACHE_PATH"] = "$cache/dxvk"
        env["DXVK_CONFIG_FILE"] = "$cache/dxvk.conf"
        env["VKD3D_SHADER_CACHE_PATH"] = "$cache/vkd3d"
        env["FEX_APP_DATA_LOCATION"] = "$cache/fex"
        env["BOX64_DYNACACHE_FOLDER"] = "$cache/box64"
        // Sync env only for a backend the probe proved: upstream
        // Wine 11 has no esync/fsync, Proton backends need their
        // marker in wineserver, ntsync needs /dev/ntsync. A dead
        // WINEESYNC=1 claim is never emitted.
        val sync = PcStoreAdapters.syncDecision(probes, profile.sync)
        env.putAll(sync.env)
        // HUD: DXVK_HUD is read by DXVK itself; MangoHud only
        // when its real ARM64 binary was probed in the guest.
        when (profile.hud) {
            "dxvk" -> if (!installed["dxvk"].isNullOrBlank()) {
                env["DXVK_HUD"] = "fps,frametimes,devinfo"
            } else {
                env["MUDIF_HUD_UNAVAILABLE"] = "dxvk-not-installed"
            }
            "mangohud" -> if (probes.mangohud != null) {
                env["MANGOHUD"] = "1"
                env["MANGOHUD_CONFIG"] = "fps,frametime,ram"
            } else {
                env["MUDIF_HUD_UNAVAILABLE"] = "mangohud-not-installed"
            }
        }
        // Fossilize capture only with its real Vulkan layer present.
        val fossilizeOn = profile.fossilize && probes.fossilizeLayer != null
        if (fossilizeOn) {
            env["FOSSILIZE_DUMP_PATH"] = "$cache/fossilize"
            env["MUDIF_FOSSILIZE_LAYER"] = probes.fossilizeLayer!!
        } else if (profile.fossilize) {
            env["MUDIF_FOSSILIZE_UNAVAILABLE"] = "layer-not-installed"
        }
        // Per-game env overrides, already validated on profile parse.
        env.putAll(profile.env)
        if (memoryPlan != null) {
            // Strict-gate memory contract: texture scale is capped
            // by the gate, and DXVK is told the real texture pool
            // ceiling (dxgi.maxDeviceMemory / d3d9.maxAvailableMemory
            // are upstream DXVK config keys, in MB).
            env["MUDIF_LOW_MEMORY"] = if (memoryPlan.lowMemory) "1" else "0"
            env["MUDIF_TEXTURE_POOL_MB"] = memoryPlan.texturePoolMb.toString()
            env["MUDIF_TEXTURE_SCALE"] =
                minOf(perf.textureScale, memoryPlan.textureScaleCap).toString()
            env["MUDIF_RAM_ESTIMATE_MB"] = memoryPlan.estimatedMb.toString()
            env["MUDIF_RAM_BUDGET_MB"] = memoryPlan.budgetMb.toString()
        }
        if (env.containsKey("DXVK_CONFIG")) {
            env["DXVK_CONFIG"] =
                "dxvk.maxFrameRate=${perf.frameCapFps};" +
                "dxgi.maxFrameLatency=1;d3d9.maxFrameLatency=1;" +
                "d3d11.samplerAnisotropy=${perf.anisotropy};" +
                "d3d9.samplerAnisotropy=${perf.anisotropy};" +
                "d3d11.disableMsaa=True" +
                if (memoryPlan != null && memoryPlan.lowMemory) {
                    ";dxgi.maxDeviceMemory=${memoryPlan.texturePoolMb}" +
                    ";d3d9.maxAvailableMemory=${memoryPlan.texturePoolMb}"
                } else ""
        }
        if (env.containsKey("VKD3D_FRAME_RATE")) {
            env["VKD3D_FRAME_RATE"] = perf.frameCapFps.toString()
        }
        if (game.nativeSubstitution && !nativeOverlayGuestDir.isNullOrBlank()) {
            val existing = env["WINEDLLPATH"]
            env["WINEDLLPATH"] = if (existing.isNullOrBlank()) {
                nativeOverlayGuestDir
            } else {
                "$nativeOverlayGuestDir:$existing"
            }
            env["MUDIF_NATIVE_OVERLAY"] = nativeOverlayGuestDir
        }
        env["WINEPREFIX"] = "/root/.mudif-wine-${game.id}"
        env["WINEDEBUG"] = profile.wineDebug
        env["DISPLAY"] = "127.0.0.1:6"
        val exports = env.entries.joinToString(" ") { (k, v) ->
            "$k=${shellQuote(v)}"
        }
        val pathPrefix = env["MUDIF_PATH_PREFIX"]?.let { "$it:" } ?: ""
        val exeDir = game.guestExe.substringBeforeLast('/', game.guestDir)
        // Cache dirs + DXVK config are created on first launch and
        // reused after: shader/translation work is paid once.
        val prewarm = "mkdir -p ${shellQuote(game.guestDir)} " +
            "\"\$HOME/.mudif-wine-${game.id}\" " +
            "${shellQuote("$cache/mesa")} ${shellQuote("$cache/dxvk")} " +
            "${shellQuote("$cache/vkd3d")} ${shellQuote("$cache/fex")} " +
            "${shellQuote("$cache/box64")} " +
            (if (fossilizeOn) "${shellQuote("$cache/fossilize")} " else "") +
            "&& " +
            // Rotate a runaway per-game log before it eats storage;
            // the previous session stays as .old for the viewer.
            "if [ -f ${shellQuote(game.guestLog)} ] && " +
            "[ \$(wc -c < ${shellQuote(game.guestLog)}) -gt 5242880 ]; then " +
            "mv ${shellQuote(game.guestLog)} ${shellQuote(game.guestLog + ".old")}; fi && " +
            "printf 'dxvk.maxFrameRate=%s\n' ${perf.frameCapFps} " +
            "> ${shellQuote("$cache/dxvk.conf")} && "
        val affinity = if (perf.cpuAffinity.isNotBlank()) {
            "if command -v taskset >/dev/null 2>&1; then " +
                "nohup taskset -c ${perf.cpuAffinity} wine ${shellQuote(game.guestExe)}; " +
                "else nohup wine ${shellQuote(game.guestExe)}; fi"
        } else {
            "nohup wine ${shellQuote(game.guestExe)}"
        }
        // gamescope only when a real ARM64 binary was probed in
        // the guest and the per-game profile allows it. The SDL
        // backend nests inside the X11 guest; unproven on device
        // until a phone test says otherwise.
        val gamescopeBin = probes.gamescope
        val runner = if (gamescopeBin != null &&
            profile.gamescope != "off" &&
            (profile.gamescope == "on" || perf.upscaler == "fsr1-gamescope")
        ) {
            "nohup ${shellQuote(gamescopeBin)} --backend sdl -W 1280 -H 720 " +
                "-w ${perf.internalWidth} -h ${perf.internalHeight} " +
                (if (perf.upscaler == "fsr1-gamescope") "--fsr-upscaling " else "") +
                "-- wine ${shellQuote(game.guestExe)}"
        } else affinity
        return prewarm +
            "cd ${shellQuote(exeDir)} && " +
            "export PATH=${shellQuote(pathPrefix)}\"\$PATH\" $exports; " +
            "$runner " +
            "> ${shellQuote(game.guestLog)} 2>&1 & echo \$! > ${shellQuote(game.guestPidFile)}; " +
            "echo mudif-pc-started ${game.id}"
    }

    fun stopCommand(game: Game): String =
        "if [ -f ${shellQuote(game.guestPidFile)} ]; then " +
            "kill \$(cat ${shellQuote(game.guestPidFile)}) 2>/dev/null; fi; " +
            "WINEPREFIX=/root/.mudif-wine-${game.id} wineserver -k 2>/dev/null; " +
            "echo mudif-pc-stopped ${game.id}"

    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun u16(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)
}
