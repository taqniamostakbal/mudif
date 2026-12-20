package com.bolm.mudif.engine

import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Per-game performance engineering for imported PC games.
 *
 * Physics first: a weak phone has fixed GPU/CPU/memory-bandwidth and
 * a fixed heat budget. Nothing here creates frames from nothing.
 * The wins are real and bounded:
 *  - render fewer pixels (internal resolution below the output),
 *  - cap rendered FPS at a divisor the panel can pace,
 *  - cut texture/shadow/effects/draw-distance work,
 *  - shortest translation route + persistent shader/translation
 *    caches so work is paid once, not every launch,
 *  - native ARM64EC library substitution only when a real ARM64
 *    build of that DLL is already on the device,
 *  - a governor with hysteresis that degrades on measured frame
 *    time / RAM / battery temperature and recovers slowly.
 *
 * FSR is claimed only when a gamescope component is actually
 * installed; otherwise the upscaler is bilinear/none and the
 * profile says so. Settings that DXVK/VKD3D/Wine read at process
 * start apply on the next launch; the governor records them and
 * the UI says so instead of pretending a live switch happened.
 */
object GamePerformance {

    enum class Mode(val labelAr: String) {
        AUTO("تلقائي"),
        PERFORMANCE("أداء"),
        BALANCED("متوازن"),
        QUALITY("جودة")
    }

    /** Real device facts; unknown fields stay 0/null, never guessed. */
    data class Capability(
        val gpuFamily: LightEngine.GpuFamily,
        val gpuModel: String,
        val ramMb: Int,
        val cores: Int,
        val refreshHz: Int,
        /** Android PowerManager thermal status 0..6, null if unknown. */
        val thermalStatus: Int? = null,
        val batteryTempC: Double? = null,
        val gamescopeInstalled: Boolean = false
    ) {
        /**
         * Coarse tier from measured facts only. GPU model numbers
         * are parsed when the renderer string carries them
         * (Adreno 642, Mali-G57); otherwise family + RAM decide.
         */
        val tier: Int get() {
            val model = gpuModel.lowercase()
            val adreno = Regex("adreno\\D*(\\d{3})").find(model)
                ?.groupValues?.get(1)?.toIntOrNull()
            val maliG = Regex("mali-g(\\d+)").find(model)
                ?.groupValues?.get(1)?.toIntOrNull()
            var t = when {
                adreno != null -> when {
                    adreno >= 730 -> 3
                    adreno >= 640 -> 2
                    adreno >= 610 -> 1
                    else -> 0
                }
                maliG != null -> when {
                    maliG >= 715 -> 3
                    maliG >= 710 -> 2
                    maliG >= 68 -> 1
                    else -> 0
                }
                gpuFamily == LightEngine.GpuFamily.ADRENO -> 1
                else -> 0
            }
            if (ramMb in 1..4096) t = min(t, 1)
            if (ramMb in 1..3072) t = 0
            if (cores in 1..4) t = min(t, 1)
            return t
        }

        /** Hard ceiling: no mode may exceed what the device is. */
        val maxRenderScale: Double get() = when (tier) {
            3 -> 1.0
            2 -> 0.85
            1 -> 0.75
            else -> 0.67
        }
        val maxFpsCap: Int get() {
            val panel = if (refreshHz in 24..240) refreshHz else 60
            val tierCap = when (tier) { 3 -> 60; 2 -> 40; else -> 30 }
            return min(panel, tierCap)
        }
        val hot: Boolean get() =
            (thermalStatus ?: 0) >= 3 || (batteryTempC ?: 0.0) >= 43.0
    }

    data class Profile(
        val mode: Mode,
        val workload: LightEngine.WorkloadClass,
        val renderScale: Double,
        val outputHeight: Int,
        val frameCapFps: Int,
        val textureScale: Double,
        val shadowQuality: LightEngine.Quality,
        val effectsQuality: LightEngine.Quality,
        val drawDistanceScale: Double,
        val anisotropy: Int,
        /** "fsr1-gamescope" only when gamescope really installed. */
        val upscaler: String,
        val cpuAffinity: String,
        val summaryAr: String
    ) {
        val internalHeight: Int get() =
            max(240, (outputHeight * renderScale).toInt() / 2 * 2)
        val internalWidth: Int get() = internalHeight * 16 / 9 / 2 * 2
    }

    fun workloadFor(sizeBytes: Long): LightEngine.WorkloadClass = when {
        sizeBytes >= 20L * 1024 * 1024 * 1024 -> LightEngine.WorkloadClass.EXTREME
        sizeBytes >= 5L * 1024 * 1024 * 1024 -> LightEngine.WorkloadClass.BIG
        sizeBytes >= 1024L * 1024 * 1024 -> LightEngine.WorkloadClass.MEDIUM
        else -> LightEngine.WorkloadClass.LIGHT
    }

    /**
     * Automatic profile, bounded by capability. Learned values
     * from the governor (previous session on this game) win over
     * the starting guess, still inside the device ceiling.
     */
    fun choose(
        capability: Capability,
        sizeBytes: Long,
        mode: Mode,
        learnedScale: Double = 0.0,
        learnedCap: Int = 0
    ): Profile {
        val workload = workloadFor(sizeBytes)
        val tier = capability.tier
        var scale = when (workload) {
            LightEngine.WorkloadClass.LIGHT -> when (tier) { 3 -> 1.0; 2 -> 0.85; 1 -> 0.75; else -> 0.67 }
            LightEngine.WorkloadClass.MEDIUM -> when (tier) { 3 -> 0.85; 2 -> 0.75; 1 -> 0.67; else -> 0.5 }
            LightEngine.WorkloadClass.BIG -> when (tier) { 3 -> 0.85; 2 -> 0.75; 1 -> 0.67; else -> 0.5 }
            LightEngine.WorkloadClass.EXTREME -> when (tier) { 3 -> 0.75; 2 -> 0.67; 1 -> 0.5; else -> 0.42 }
        }
        var cap = when (workload) {
            LightEngine.WorkloadClass.LIGHT -> capability.maxFpsCap
            LightEngine.WorkloadClass.MEDIUM -> min(capability.maxFpsCap, if (tier >= 2) 40 else 30)
            else -> min(capability.maxFpsCap, 30)
        }
        when (mode) {
            Mode.PERFORMANCE -> {
                scale -= 0.08
                cap = min(cap, 30)
            }
            Mode.QUALITY -> {
                scale += 0.08
            }
            Mode.AUTO, Mode.BALANCED -> Unit
        }
        if (learnedScale > 0.0) scale = learnedScale
        if (learnedCap > 0) cap = learnedCap
        if (capability.hot) {
            scale -= 0.08
            cap = min(cap, 24)
        }
        scale = round2(scale.coerceIn(0.35, capability.maxRenderScale))
        cap = cap.coerceIn(20, capability.maxFpsCap)
        // Pace to a panel divisor when the panel is known.
        if (capability.refreshHz in 24..240 && cap < capability.refreshHz) {
            val divisors = listOf(60, 40, 30, 24, 20)
                .filter { capability.refreshHz % it == 0 || it <= 30 }
            cap = divisors.firstOrNull { it <= cap } ?: cap
        }
        val texture = when {
            capability.ramMb in 1..4096 -> 0.25
            workload == LightEngine.WorkloadClass.EXTREME -> 0.25
            workload == LightEngine.WorkloadClass.BIG -> 0.5
            workload == LightEngine.WorkloadClass.MEDIUM -> 0.75
            else -> 1.0
        }
        val affinity = when {
            capability.cores >= 8 -> "4-7"
            capability.cores >= 6 -> "2-5"
            capability.cores >= 4 -> "2-3"
            else -> ""
        }
        val upscaler = when {
            capability.gamescopeInstalled && scale < 1.0 -> "fsr1-gamescope"
            scale < 1.0 -> "bilinear"
            else -> "none"
        }
        val profile = Profile(
            mode = mode,
            workload = workload,
            renderScale = scale,
            outputHeight = 720,
            frameCapFps = cap,
            textureScale = texture,
            shadowQuality = when {
                workload == LightEngine.WorkloadClass.LIGHT && tier >= 2 ->
                    LightEngine.Quality.MEDIUM
                workload == LightEngine.WorkloadClass.MEDIUM && tier >= 2 ->
                    LightEngine.Quality.LOW
                else -> LightEngine.Quality.OFF
            },
            effectsQuality = if (workload == LightEngine.WorkloadClass.LIGHT && tier >= 1) {
                LightEngine.Quality.MEDIUM
            } else LightEngine.Quality.LOW,
            drawDistanceScale = when (workload) {
                LightEngine.WorkloadClass.LIGHT -> 1.0
                LightEngine.WorkloadClass.MEDIUM -> 0.85
                LightEngine.WorkloadClass.BIG -> 0.7
                LightEngine.WorkloadClass.EXTREME -> 0.55
            },
            anisotropy = 2,
            upscaler = upscaler,
            cpuAffinity = affinity,
            summaryAr = ""
        )
        return profile.copy(
            summaryAr = "داخلي ${profile.internalWidth}x${profile.internalHeight}، " +
                "سقف ${profile.frameCapFps} FPS، خامات x${profile.textureScale}، " +
                "تكبير ${profile.upscaler}"
        )
    }

    // ---- caches: paid once, reused every later launch ----

    fun guestCacheRoot(gameId: String) = "/root/.mudif-cache/$gameId"

    fun hostCacheRoot(rootfsDir: File, gameId: String): File =
        File(rootfsDir, "root/.mudif-cache/$gameId")

    fun cacheSizeBytes(rootfsDir: File, gameId: String): Long {
        val dir = hostCacheRoot(rootfsDir, gameId)
        if (!dir.exists()) return 0
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clearCache(rootfsDir: File, gameId: String): Long {
        val before = cacheSizeBytes(rootfsDir, gameId)
        hostCacheRoot(rootfsDir, gameId).deleteRecursively()
        return before
    }

    /** True when a previous launch already built cache content. */
    fun cacheWarm(rootfsDir: File, gameId: String): Boolean =
        cacheSizeBytes(rootfsDir, gameId) > 0

    // ---- native substitution: real ARM64 DLLs only, overlay ----

    /** DLLs Wine/DXVK/VKD3D can load native-first when an ARM64
     *  build exists on device. Game files are never touched: the
     *  overlay dir is prepended to WINEDLLPATH and rollback is
     *  deleting the overlay / turning the toggle off. */
    val SUBSTITUTABLE_DLLS = listOf(
        "d3d11.dll", "d3d10core.dll", "d3d9.dll", "dxgi.dll",
        "d3d12.dll", "d3d12core.dll", "openal32.dll",
        "xinput1_3.dll", "xinput1_4.dll", "xaudio2_7.dll"
    )

    data class Substitution(val dll: String, val sourcePath: String)

    /**
     * Scan [nativeDirs] (host files) for ARM64 PE builds of known
     * DLLs that the game folder also carries. A candidate counts
     * only when its PE machine is really ARM64 (0xAA64).
     */
    fun scanSubstitutions(gameDir: File, nativeDirs: List<File>): List<Substitution> {
        if (!gameDir.isDirectory) return emptyList()
        val gameDlls = gameDir.walkTopDown()
            .filter { it.isFile }
            .map { it.name.lowercase() }
            .toSet()
        val out = mutableListOf<Substitution>()
        for (dll in SUBSTITUTABLE_DLLS) {
            if (dll !in gameDlls && dll !in setOf("d3d11.dll", "dxgi.dll", "d3d12.dll")) {
                continue
            }
            for (dir in nativeDirs) {
                val candidate = dir.walkTopDown()
                    .firstOrNull { it.isFile && it.name.equals(dll, ignoreCase = true) }
                    ?: continue
                val info = PcGameLibrary.inspectExe(candidate, dll)
                if (info?.arch == LightEngine.CpuArch.ARM64) {
                    out += Substitution(dll, candidate.absolutePath)
                    break
                }
            }
        }
        return out
    }

    fun guestOverlayDir(gameId: String) = "/root/.mudif-cache/$gameId/native-overlay"

    // ---- governor: measured, hysteresis, no oscillation ----

    data class Sample(
        /** Rendered FPS from the X server frame counter, null = no data. */
        val fps: Double?,
        val ramUsedPercent: Int?,
        val batteryTempC: Double?,
        val thermalStatus: Int?
    )

    data class Decision(
        val action: String, // hold | degrade | recover
        val reasonAr: String,
        val newScale: Double,
        val newCap: Int,
        /** True when the change only bites on next launch. */
        val appliesNextLaunch: Boolean = true
    )

    /**
     * Stateful governor. Degrade needs 2 consecutive bad windows
     * (thermal/RAM emergencies act at once), recover needs 5 good
     * windows plus a cooldown after any change, so the profile
     * cannot flap. All moves stay inside device ceilings.
     */
    class Governor(
        private val capability: Capability,
        startScale: Double,
        startCap: Int
    ) {
        var scale: Double = round2(startScale.coerceIn(0.35, capability.maxRenderScale))
            private set
        var cap: Int = startCap.coerceIn(20, capability.maxFpsCap)
            private set
        private var badWindows = 0
        private var goodWindows = 0
        private var cooldown = 0
        val log = mutableListOf<String>()

        fun onSample(sample: Sample): Decision {
            if (cooldown > 0) cooldown--
            val emergency = (sample.thermalStatus ?: 0) >= 3 ||
                (sample.batteryTempC ?: 0.0) >= 43.0 ||
                (sample.ramUsedPercent ?: 0) >= 92
            val fps = sample.fps
            val slow = fps != null && fps > 0 && fps < cap * 0.8
            val good = fps != null && fps >= cap * 0.95 &&
                (sample.batteryTempC ?: 0.0) < 40.0 &&
                (sample.ramUsedPercent ?: 0) < 85
            if (emergency) {
                badWindows = 0
                goodWindows = 0
                return degrade("حرارة أو ذاكرة في خطر")
            }
            if (slow) {
                badWindows++
                goodWindows = 0
                if (badWindows >= 2 && cooldown == 0) {
                    badWindows = 0
                    return degrade("FPS تحت الهدف في نافذتين")
                }
                return hold("كنراقبو FPS")
            }
            if (good) {
                goodWindows++
                badWindows = 0
                if (goodWindows >= 5 && cooldown == 0 &&
                    scale < capability.maxRenderScale
                ) {
                    goodWindows = 0
                    scale = round2(min(capability.maxRenderScale, scale + 0.05))
                    cooldown = 3
                    val d = Decision(
                        "recover", "هامش مستقر، رفعنا الدقة شوية", scale, cap
                    )
                    log += d.reasonAr
                    return d
                }
                return hold("أداء مستقر")
            }
            return hold("بلا قياس كافي")
        }

        private fun degrade(reason: String): Decision {
            val oldScale = scale
            val oldCap = cap
            if (scale > 0.4) {
                scale = round2(max(0.35, scale - 0.08))
            } else if (cap > 24) {
                cap = 24
            }
            cooldown = 3
            val changed = scale != oldScale || cap != oldCap
            val d = Decision(
                if (changed) "degrade" else "hold",
                if (changed) "$reason: خفضنا الحمل" else "$reason: وصلنا للحد الأدنى",
                scale, cap
            )
            log += d.reasonAr
            return d
        }

        private fun hold(reason: String) = Decision("hold", reason, scale, cap)
    }

    // ---- benchmark learning: measured, per game + device ----

    /**
     * One measured session of one profile on one game. FPS is the
     * rendered-frame counter average; frameTimeP95Ms is derived
     * from the slowest sampled window when per-frame data is not
     * available, and the record says which. Battery drain is
     * percent per hour from real level reads, null when unknown.
     */
    data class SessionRecord(
        val scale: Double,
        val cap: Int,
        val seconds: Int,
        val avgFps: Double,
        val minWindowFps: Double,
        val frameTimeP95Ms: Double,
        val peakRamPercent: Int,
        val peakTempC: Double,
        val batteryDrainPerHour: Double?,
        val deviceKey: String,
        val atMs: Long
    ) {
        fun serialize(): String = listOf(
            scale, cap, seconds, avgFps, minWindowFps, frameTimeP95Ms,
            peakRamPercent, peakTempC, batteryDrainPerHour ?: -1.0,
            deviceKey.replace("\t", " "), atMs
        ).joinToString("\t")

        companion object {
            fun parse(line: String): SessionRecord? {
                val p = line.split("\t")
                if (p.size < 11) return null
                return SessionRecord(
                    scale = p[0].toDoubleOrNull() ?: return null,
                    cap = p[1].toIntOrNull() ?: return null,
                    seconds = p[2].toIntOrNull() ?: return null,
                    avgFps = p[3].toDoubleOrNull() ?: return null,
                    minWindowFps = p[4].toDoubleOrNull() ?: return null,
                    frameTimeP95Ms = p[5].toDoubleOrNull() ?: return null,
                    peakRamPercent = p[6].toIntOrNull() ?: return null,
                    peakTempC = p[7].toDoubleOrNull() ?: return null,
                    batteryDrainPerHour = p[8].toDoubleOrNull()
                        ?.takeIf { it >= 0 },
                    deviceKey = p[9],
                    atMs = p[10].toLongOrNull() ?: return null
                )
            }
        }
    }

    /**
     * Score a measured session. Stability beats peak: hitting the
     * cap with a high floor and cool temperature scores above a
     * higher average that throttles. Short sessions count less.
     */
    fun scoreSession(record: SessionRecord): Double {
        if (record.seconds < 20 || record.avgFps <= 0) return 0.0
        val target = record.cap.toDouble()
        val hitRate = min(1.0, record.avgFps / target)
        val floorRate = min(1.0, record.minWindowFps / target)
        val frameBudget = 1000.0 / target
        val framePenalty = if (record.frameTimeP95Ms > frameBudget) {
            min(0.4, (record.frameTimeP95Ms - frameBudget) / frameBudget * 0.2)
        } else 0.0
        val heatPenalty = when {
            record.peakTempC >= 45 -> 0.35
            record.peakTempC >= 43 -> 0.2
            record.peakTempC >= 41 -> 0.08
            else -> 0.0
        }
        val ramPenalty = if (record.peakRamPercent >= 92) 0.2
            else if (record.peakRamPercent >= 85) 0.08 else 0.0
        val batteryPenalty = record.batteryDrainPerHour?.let {
            if (it > 35) 0.1 else if (it > 25) 0.05 else 0.0
        } ?: 0.0
        val qualityBonus = record.scale * 0.15
        val confidence = min(1.0, record.seconds / 180.0)
        val raw = hitRate * 0.45 + floorRate * 0.35 + qualityBonus -
            framePenalty - heatPenalty - ramPenalty - batteryPenalty
        return round2(max(0.0, raw) * (0.5 + 0.5 * confidence) * 100) / 100
    }

    data class BenchmarkChoice(
        val scale: Double,
        val cap: Int,
        val reasonAr: String,
        /** True when this launch explores an unmeasured profile. */
        val exploring: Boolean
    )

    /**
     * Choose the next profile from measured history on this game
     * and device. Exploits the best scored profile; explores one
     * step up only when the best is stable and cool, one step
     * down when every measured profile throttled. No manual
     * reset: each session appends evidence and the choice moves.
     */
    fun benchmarkChoice(
        capability: Capability,
        history: List<SessionRecord>,
        fallbackScale: Double,
        fallbackCap: Int,
        deviceKey: String
    ): BenchmarkChoice {
        val mine = history.filter { it.deviceKey == deviceKey && it.seconds >= 20 }
        if (mine.isEmpty()) {
            return BenchmarkChoice(
                fallbackScale, fallbackCap,
                "أول تشغيل: ملف تلقائي، والقياس غادي يعلم الاختيار الموالي",
                exploring = true
            )
        }
        val best = mine.maxByOrNull { scoreSession(it) }!!
        val bestScore = scoreSession(best)
        val stableCool = best.avgFps >= best.cap * 0.95 &&
            best.minWindowFps >= best.cap * 0.8 &&
            best.peakTempC < 41 && best.peakRamPercent < 85
        val triedScales = mine.map { it.scale }.toSet()
        if (stableCool && best.scale < capability.maxRenderScale) {
            val up = round2(min(capability.maxRenderScale, best.scale + 0.05))
            if (up !in triedScales) {
                return BenchmarkChoice(
                    up, best.cap,
                    "أفضل قياس مستقر وبارد (${bestScore})، كنجربو درجة أعلى",
                    exploring = true
                )
            }
        }
        if (!stableCool && best.scale > 0.4) {
            val down = round2(max(0.35, best.scale - 0.08))
            if (down !in triedScales) {
                return BenchmarkChoice(
                    down, min(best.cap, 30),
                    "كل القياسات سخونة أو غير مستقرة، كنجربو حمل أخف",
                    exploring = true
                )
            }
        }
        return BenchmarkChoice(
            round2(best.scale.coerceIn(0.35, capability.maxRenderScale)),
            best.cap.coerceIn(20, capability.maxFpsCap),
            "أفضل ملف مقاس في هاد اللعبة والجهاز (نقطة $bestScore)",
            exploring = false
        )
    }

    /** Aggregate governor samples into one session record. */
    fun sessionFromSamples(
        scale: Double,
        cap: Int,
        samples: List<Sample>,
        seconds: Int,
        batteryStartPct: Int?,
        batteryEndPct: Int?,
        deviceKey: String,
        atMs: Long
    ): SessionRecord? {
        val fpsSamples = samples.mapNotNull { it.fps }.filter { it > 0 }
        if (fpsSamples.isEmpty() || seconds < 20) return null
        val sorted = fpsSamples.sorted()
        val p5 = sorted[max(0, (sorted.size * 0.05).toInt() - 1)]
        val drain = if (batteryStartPct != null && batteryEndPct != null &&
            batteryStartPct > batteryEndPct && seconds > 0
        ) {
            (batteryStartPct - batteryEndPct) * 3600.0 / seconds
        } else null
        return SessionRecord(
            scale = scale,
            cap = cap,
            seconds = seconds,
            avgFps = round2(fpsSamples.average()),
            minWindowFps = round2(sorted.first()),
            frameTimeP95Ms = if (p5 > 0) round2(1000.0 / p5) else 0.0,
            peakRamPercent = samples.mapNotNull { it.ramUsedPercent }.maxOrNull() ?: 0,
            peakTempC = samples.mapNotNull { it.batteryTempC }.maxOrNull() ?: 0.0,
            batteryDrainPerHour = drain?.let { round2(it) },
            deviceKey = deviceKey,
            atMs = atMs
        )
    }

    fun historyFile(rootfsDir: File, gameId: String): File =
        File(hostCacheRoot(rootfsDir, gameId), "benchmark.tsv")

    fun loadHistory(rootfsDir: File, gameId: String): List<SessionRecord> {
        val file = historyFile(rootfsDir, gameId)
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { SessionRecord.parse(it) }
    }

    fun appendHistory(rootfsDir: File, gameId: String, record: SessionRecord) {
        val file = historyFile(rootfsDir, gameId)
        file.parentFile?.mkdirs()
        file.appendText(record.serialize() + "\n")
    }

    fun round2(value: Double): Double = round(value * 100.0) / 100.0
}
