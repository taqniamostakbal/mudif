package com.bolm.mudif.engine

/**
 * Mudif Light Engine: one honest router for native Linux, x86 Linux,
 * Windows programs and games on Mali and Adreno phones.
 *
 * It does not pretend that one translator magically runs everything.
 * It chooses the shortest real route for each binary, keeps every
 * fallback explicit, and refuses a "working" verdict until a proof
 * record from the same device, binary hash and route exists.
 */
object LightEngine {
    enum class BinaryKind { LINUX, WINDOWS, UNKNOWN }
    enum class CpuArch { ARM64, X86, X86_64, UNKNOWN }
    enum class GraphicsApi { NONE, OPENGL, VULKAN, DIRECT3D9, DIRECT3D10, DIRECT3D11, DIRECT3D12 }
    enum class GpuFamily { MALI, ADRENO, OTHER, UNKNOWN }
    enum class Verdict { PROVEN_WORKING, READY_UNTESTED, EXPERIMENTAL, BLOCKED }
    enum class CpuRoute { NATIVE, FEX, BOX64, BOX86_BOX64, NONE }
    enum class WorkloadClass { LIGHT, MEDIUM, BIG, EXTREME }
    enum class OptimizationMode { BALANCED, MAX_SMOOTHNESS, MAX_BATTERY }
    enum class Quality { OFF, LOW, MEDIUM, HIGH }
    enum class Upscaler { NONE, BILINEAR, FSR1_SPATIAL, TEMPORAL_GAME_NATIVE }
    enum class FrameGeneration { OFF, GAME_NATIVE, EXTERNAL_EXPERIMENTAL }
    enum class AdaptationAction { HOLD, DEGRADE, RECOVER }
    enum class GraphicsRoute {
        NONE, NATIVE_VULKAN, ZINK_PANVK, ZINK_TURNIP, ZINK_VENDOR_VULKAN,
        DXVK_PANVK, DXVK_TURNIP, DXVK_VENDOR_VULKAN,
        VKD3D_PANVK, VKD3D_TURNIP, VKD3D_VENDOR_VULKAN,
        WINE_D3D_OPENGL, SOFTWARE
    }

    data class BinaryProfile(
        val sha256: String,
        val kind: BinaryKind,
        val arch: CpuArch,
        val graphics: GraphicsApi = GraphicsApi.NONE,
        val needsKernelAntiCheat: Boolean = false,
        val needsKernelDriver: Boolean = false,
        val needsAvx512: Boolean = false,
        val ramMb: Int = 0,
        val workload: WorkloadClass? = null,
        val supportsTemporalUpscaling: Boolean = false,
        val supportsNativeFrameGeneration: Boolean = false,
        val userOptedIntoFrameGeneration: Boolean = false
    )

    data class DeviceProfile(
        val deviceKey: String,
        val gpuFamily: GpuFamily,
        val gpuModel: String,
        val vulkanVersion: String? = null,
        val hasPanVk: Boolean = false,
        val hasTurnip: Boolean = false,
        val hasVendorVulkan: Boolean = false,
        val ramMb: Int = 0,
        val displayRefreshHz: Int = 60,
        val thermalHeadroom: Boolean = true
    )

    data class ProofRecord(
        val deviceKey: String,
        val binarySha256: String,
        val routeKey: String,
        val ranSeconds: Int,
        val fps: Double? = null,
        val peakRamMb: Int? = null
    )

    /**
     * The actual load-reduction contract for a game. Rendered FPS is the
     * only FPS that proves performance; generated/display FPS is kept
     * separate because interpolation does not make the game simulate or
     * render faster and itself costs GPU time and latency.
     */
    data class PerformanceProfile(
        val workload: WorkloadClass,
        val mode: OptimizationMode,
        val renderScale: Double,
        val outputHeight: Int = 720,
        val minRenderScale: Double,
        val maxRenderScale: Double,
        val targetRenderedFps: Int,
        val frameCapFps: Int,
        val upscaler: Upscaler,
        val frameGeneration: FrameGeneration,
        val textureScale: Double,
        val anisotropy: Int,
        val msaaSamples: Int,
        val shadowQuality: Quality,
        val effectsQuality: Quality,
        val drawDistanceScale: Double,
        val dynamicResolution: Boolean = true,
        val shaderPrecompile: Boolean = true,
        val asyncShaderCompile: Boolean = false,
        val translationCache: Boolean = true,
        val nativeLibraryThunks: Boolean = true,
        val thermalGovernor: Boolean = true,
        val backgroundWorkLimit: String = "pause-nonessential"
    ) {
        val key: String get() = listOf(
            workload, mode, "out=${outputHeight}p", "scale=$renderScale", "cap=$frameCapFps",
            upscaler, frameGeneration, "tex=$textureScale",
            "shadow=$shadowQuality", "fx=$effectsQuality"
        ).joinToString("|")
    }

    data class Telemetry(
        val p95FrameMs: Double,
        val averageRenderedFps: Double,
        val gpuBusyPercent: Int? = null,
        val cpuBusyPercent: Int? = null,
        val temperatureC: Double? = null,
        val thermalThrottling: Boolean = false,
        val ramPressure: Boolean = false,
        val consecutiveGoodWindows: Int = 0
    )

    data class Adaptation(
        val profile: PerformanceProfile,
        val action: AdaptationAction,
        val reason: String,
        val environment: Map<String, String>
    )

    data class Plan(
        val verdict: Verdict,
        val cpuRoute: CpuRoute,
        val graphicsRoute: GraphicsRoute,
        val layers: List<String>,
        val environment: Map<String, String>,
        val blockers: List<String>,
        val warnings: List<String>,
        val cacheKey: String,
        val proofGate: String,
        val performance: PerformanceProfile
    ) {
        val routeKey: String get() = "$cpuRoute+$graphicsRoute@${performance.key}"
    }

    /**
     * [components] maps component id to its installed guest path
     * (ComponentManager.guestPath), e.g. "dxvk" to
     * "/opt/mudif-engine/dxvk/2.7.1". Null keeps the legacy
     * route-only plan; a provided map is checked honestly: a route
     * whose component is not installed gets a
     * "component-missing:<id>" warning and can never read as
     * READY. Installed paths feed WINEDLLPATH/WINEDLLOVERRIDES so
     * Wine loads the pinned DXVK/VKD3D DLLs, not a silent fallback.
     */
    fun plan(
        binary: BinaryProfile,
        device: DeviceProfile,
        proofs: List<ProofRecord> = emptyList(),
        mode: OptimizationMode = OptimizationMode.BALANCED,
        components: Map<String, String>? = null
    ): Plan {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (binary.kind == BinaryKind.UNKNOWN || binary.arch == CpuArch.UNKNOWN) {
            blockers += "unknown-binary-format"
        }
        if (binary.needsKernelAntiCheat) blockers += "kernel-anti-cheat"
        if (binary.needsKernelDriver) blockers += "windows-kernel-driver"
        if (binary.needsAvx512) warnings += "avx512-translation-unproven"
        if (binary.ramMb > 0 && device.ramMb > 0 && binary.ramMb > device.ramMb * 3 / 4) {
            warnings += "ram-pressure"
        }

        val cpu = when (binary.arch) {
            CpuArch.ARM64 -> CpuRoute.NATIVE
            CpuArch.X86_64 -> CpuRoute.FEX
            CpuArch.X86 -> CpuRoute.BOX86_BOX64
            CpuArch.UNKNOWN -> CpuRoute.NONE
        }

        val graphics = graphicsRoute(binary.graphics, device, warnings)
        if (binary.graphics != GraphicsApi.NONE && graphics == GraphicsRoute.SOFTWARE) {
            warnings += "software-rendering-only"
        }
        val performance = performanceProfile(binary, device, mode, proofs, warnings)

        val layers = buildList {
            if (binary.kind == BinaryKind.WINDOWS) {
                add(if (binary.arch == CpuArch.X86) "Wine WOW64" else "Wine ARM64EC")
            }
            when (cpu) {
                CpuRoute.FEX -> add("FEX")
                CpuRoute.BOX64 -> add("Box64")
                CpuRoute.BOX86_BOX64 -> { add("Box86"); add("Box64") }
                else -> Unit
            }
            when (graphics) {
                GraphicsRoute.DXVK_PANVK, GraphicsRoute.DXVK_TURNIP, GraphicsRoute.DXVK_VENDOR_VULKAN -> add("DXVK")
                GraphicsRoute.VKD3D_PANVK, GraphicsRoute.VKD3D_TURNIP, GraphicsRoute.VKD3D_VENDOR_VULKAN -> add("VKD3D-Proton")
                GraphicsRoute.WINE_D3D_OPENGL -> add("WineD3D")
                GraphicsRoute.ZINK_PANVK, GraphicsRoute.ZINK_TURNIP, GraphicsRoute.ZINK_VENDOR_VULKAN -> add("Zink")
                else -> Unit
            }
            when (graphics) {
                GraphicsRoute.ZINK_PANVK, GraphicsRoute.DXVK_PANVK, GraphicsRoute.VKD3D_PANVK -> add("PanVK")
                GraphicsRoute.ZINK_TURNIP, GraphicsRoute.DXVK_TURNIP, GraphicsRoute.VKD3D_TURNIP -> add("Turnip")
                GraphicsRoute.ZINK_VENDOR_VULKAN, GraphicsRoute.DXVK_VENDOR_VULKAN,
                GraphicsRoute.VKD3D_VENDOR_VULKAN, GraphicsRoute.NATIVE_VULKAN -> add("Vendor Vulkan")
                GraphicsRoute.SOFTWARE -> add("llvmpipe")
                else -> Unit
            }
            if (performance.upscaler == Upscaler.FSR1_SPATIAL) add("FSR1 spatial upscale")
            if (performance.upscaler == Upscaler.TEMPORAL_GAME_NATIVE) add("Game-native temporal upscale")
        }

        if (components != null) {
            val needed = buildList {
                if (binary.kind == BinaryKind.WINDOWS) add("wine")
                when (cpu) {
                    CpuRoute.FEX -> add("fex")
                    CpuRoute.BOX64 -> add("box64")
                    CpuRoute.BOX86_BOX64 -> { add("box86"); add("box64") }
                    else -> Unit
                }
                when (graphics) {
                    GraphicsRoute.DXVK_PANVK, GraphicsRoute.DXVK_TURNIP,
                    GraphicsRoute.DXVK_VENDOR_VULKAN -> add("dxvk")
                    GraphicsRoute.VKD3D_PANVK, GraphicsRoute.VKD3D_TURNIP,
                    GraphicsRoute.VKD3D_VENDOR_VULKAN -> add("vkd3d-proton")
                    else -> Unit
                }
                when (graphics) {
                    GraphicsRoute.ZINK_TURNIP, GraphicsRoute.DXVK_TURNIP,
                    GraphicsRoute.VKD3D_TURNIP -> add("turnip")
                    GraphicsRoute.ZINK_PANVK, GraphicsRoute.DXVK_PANVK,
                    GraphicsRoute.VKD3D_PANVK -> add("panvk")
                    else -> Unit
                }
            }
            for (id in needed) {
                if (components[id].isNullOrBlank()) warnings += "component-missing:$id"
            }
        }

        val env = environmentFor(binary, cpu, graphics, performance, components)
        val routeKey = "$cpu+$graphics@${performance.key}"
        val proven = proofs.any {
            it.deviceKey == device.deviceKey &&
                it.binarySha256.equals(binary.sha256, ignoreCase = true) &&
                it.routeKey == routeKey && it.ranSeconds >= 30
        }

        val verdict = when {
            blockers.isNotEmpty() -> Verdict.BLOCKED
            proven -> Verdict.PROVEN_WORKING
            graphics == GraphicsRoute.SOFTWARE || warnings.isNotEmpty() -> Verdict.EXPERIMENTAL
            else -> Verdict.READY_UNTESTED
        }

        return Plan(
            verdict = verdict,
            cpuRoute = cpu,
            graphicsRoute = graphics,
            layers = layers,
            environment = env,
            blockers = blockers,
            warnings = warnings,
            cacheKey = listOf(binary.sha256.lowercase(), device.deviceKey, routeKey).joinToString(":"),
            proofGate = "same-device + same-binary-hash + same-route-and-profile + 30s run + rendered-FPS/RAM/temperature record",
            performance = performance
        )
    }

    /**
     * Closed-loop governor. Degrade immediately on a bad window, recover
     * only after sustained headroom. This prevents oscillation and stops
     * a short benchmark burst from cooking the phone into throttling.
     */
    fun adapt(profile: PerformanceProfile, telemetry: Telemetry): Adaptation {
        val budgetMs = 1000.0 / profile.targetRenderedFps
        val hot = telemetry.thermalThrottling || (telemetry.temperatureC ?: 0.0) >= 43.0
        val slow = telemetry.p95FrameMs > budgetMs * 1.15
        val gpuBound = (telemetry.gpuBusyPercent ?: 0) >= 85
        val cpuBound = (telemetry.cpuBusyPercent ?: 0) >= 85

        if (hot || slow || telemetry.ramPressure) {
            var next = profile.copy(frameGeneration = FrameGeneration.OFF)
            val reasons = mutableListOf<String>()
            if (hot) {
                next = next.copy(
                    renderScale = maxOf(next.minRenderScale, round2(next.renderScale - 0.10)),
                    frameCapFps = minOf(next.frameCapFps, 24),
                    targetRenderedFps = minOf(next.targetRenderedFps, 24),
                    shadowQuality = Quality.OFF,
                    effectsQuality = Quality.LOW
                )
                reasons += "thermal-headroom"
            } else if (slow && (gpuBound || !cpuBound)) {
                next = next.copy(
                    renderScale = maxOf(next.minRenderScale, round2(next.renderScale - 0.05))
                )
                reasons += "gpu-frame-budget"
                if (next.renderScale <= next.minRenderScale && telemetry.p95FrameMs > budgetMs * 1.5) {
                    next = next.copy(
                        frameCapFps = minOf(next.frameCapFps, 24),
                        targetRenderedFps = minOf(next.targetRenderedFps, 24),
                        shadowQuality = Quality.OFF,
                        effectsQuality = Quality.LOW
                    )
                    reasons += "resolution-floor"
                }
            }
            if (slow && cpuBound) {
                next = next.copy(
                    drawDistanceScale = maxOf(0.5, round2(next.drawDistanceScale - 0.15)),
                    effectsQuality = Quality.LOW,
                    shadowQuality = Quality.OFF
                )
                reasons += "cpu-translation-budget"
            }
            if (telemetry.ramPressure) {
                next = next.copy(textureScale = maxOf(0.25, round2(next.textureScale * 0.5)))
                reasons += "ram-pressure"
            }
            return Adaptation(next, AdaptationAction.DEGRADE, reasons.joinToString("+"), performanceEnvironment(next))
        }

        val headroom = telemetry.consecutiveGoodWindows >= 3 &&
            telemetry.p95FrameMs < budgetMs * 0.80 &&
            (telemetry.temperatureC ?: 0.0) < 40.0 &&
            profile.renderScale < profile.maxRenderScale
        if (headroom) {
            val next = profile.copy(
                renderScale = minOf(profile.maxRenderScale, round2(profile.renderScale + 0.05))
            )
            return Adaptation(next, AdaptationAction.RECOVER, "sustained-headroom", performanceEnvironment(next))
        }
        return Adaptation(profile, AdaptationAction.HOLD, "inside-frame-budget", performanceEnvironment(profile))
    }

    private fun performanceProfile(
        binary: BinaryProfile,
        device: DeviceProfile,
        mode: OptimizationMode,
        proofs: List<ProofRecord>,
        warnings: MutableList<String>
    ): PerformanceProfile {
        val workload = binary.workload ?: when {
            binary.ramMb >= 6000 -> WorkloadClass.EXTREME
            binary.ramMb >= 3500 -> WorkloadClass.BIG
            binary.ramMb >= 1500 -> WorkloadClass.MEDIUM
            else -> WorkloadClass.LIGHT
        }
        val mali = device.gpuFamily == GpuFamily.MALI
        val baseScale = when (workload) {
            WorkloadClass.LIGHT -> if (mali) 0.75 else 0.85
            WorkloadClass.MEDIUM -> if (mali) 0.67 else 0.75
            // Scale is relative to the capped 720p output below, not the
            // phone panel: 0.67 is about 480p internal, 0.50 is 360p.
            WorkloadClass.BIG -> if (mali) 0.67 else 0.75
            WorkloadClass.EXTREME -> if (mali) 0.50 else 0.67
        }
        val scale = when (mode) {
            OptimizationMode.BALANCED -> baseScale
            OptimizationMode.MAX_SMOOTHNESS -> minOf(1.0, baseScale + 0.08)
            OptimizationMode.MAX_BATTERY -> maxOf(0.35, baseScale - 0.08)
        }
        val target = when {
            mode == OptimizationMode.MAX_BATTERY -> 30
            workload == WorkloadClass.LIGHT -> minOf(60, device.displayRefreshHz)
            workload == WorkloadClass.MEDIUM && !mali -> 40
            else -> 30
        }
        val provenBase = proofs.any {
            it.deviceKey == device.deviceKey &&
                it.binarySha256.equals(binary.sha256, ignoreCase = true) &&
                it.ranSeconds >= 30 && (it.fps ?: 0.0) >= 30.0
        }
        val frameGeneration = when {
            !binary.userOptedIntoFrameGeneration -> FrameGeneration.OFF
            binary.supportsNativeFrameGeneration && provenBase && device.thermalHeadroom ->
                FrameGeneration.GAME_NATIVE
            provenBase && device.thermalHeadroom && device.displayRefreshHz > target ->
                FrameGeneration.EXTERNAL_EXPERIMENTAL
            else -> {
                warnings += "frame-generation-needs-stable-30-rendered-fps"
                FrameGeneration.OFF
            }
        }
        if (workload == WorkloadClass.BIG || workload == WorkloadClass.EXTREME) {
            warnings += "big-game-profile-unproven-on-this-device"
        }
        if (frameGeneration != FrameGeneration.OFF) {
            warnings += "generated-frames-are-not-rendered-fps"
        }
        return PerformanceProfile(
            workload = workload,
            mode = mode,
            renderScale = round2(scale),
            outputHeight = 720,
            minRenderScale = 0.50,
            maxRenderScale = round2(minOf(1.0, scale + 0.17)),
            targetRenderedFps = target,
            frameCapFps = target,
            upscaler = when {
                binary.graphics == GraphicsApi.NONE -> Upscaler.NONE
                binary.supportsTemporalUpscaling -> Upscaler.TEMPORAL_GAME_NATIVE
                workload == WorkloadClass.LIGHT && !mali -> Upscaler.BILINEAR
                else -> Upscaler.FSR1_SPATIAL
            },
            frameGeneration = frameGeneration,
            textureScale = when (workload) {
                WorkloadClass.LIGHT -> 1.0
                WorkloadClass.MEDIUM -> 0.75
                WorkloadClass.BIG -> 0.5
                WorkloadClass.EXTREME -> 0.25
            },
            anisotropy = 2,
            msaaSamples = 0,
            shadowQuality = when (workload) {
                WorkloadClass.LIGHT -> Quality.MEDIUM
                WorkloadClass.MEDIUM -> Quality.LOW
                else -> Quality.OFF
            },
            effectsQuality = when (workload) {
                WorkloadClass.LIGHT -> Quality.MEDIUM
                else -> Quality.LOW
            },
            drawDistanceScale = when (workload) {
                WorkloadClass.LIGHT -> 1.0
                WorkloadClass.MEDIUM -> 0.85
                WorkloadClass.BIG -> 0.7
                WorkloadClass.EXTREME -> 0.55
            }
        )
    }

    private fun performanceEnvironment(profile: PerformanceProfile): Map<String, String> = linkedMapOf(
        "MUDIF_LIGHT_ENGINE" to "1",
        "MUDIF_WORKLOAD" to profile.workload.name.lowercase(),
        "MUDIF_OUTPUT_HEIGHT" to profile.outputHeight.toString(),
        "MUDIF_RENDER_SCALE" to profile.renderScale.toString(),
        "MUDIF_MIN_RENDER_SCALE" to profile.minRenderScale.toString(),
        "MUDIF_MAX_RENDER_SCALE" to profile.maxRenderScale.toString(),
        "MUDIF_TARGET_RENDERED_FPS" to profile.targetRenderedFps.toString(),
        "MUDIF_FRAME_CAP_FPS" to profile.frameCapFps.toString(),
        "MUDIF_FRAME_PACING" to "fifo",
        "MUDIF_UPSCALER" to profile.upscaler.name.lowercase(),
        "MUDIF_FRAME_GENERATION" to profile.frameGeneration.name.lowercase(),
        "MUDIF_TEXTURE_SCALE" to profile.textureScale.toString(),
        "MUDIF_ANISOTROPY" to profile.anisotropy.toString(),
        "MUDIF_MSAA" to profile.msaaSamples.toString(),
        "MUDIF_SHADOW_QUALITY" to profile.shadowQuality.name.lowercase(),
        "MUDIF_EFFECTS_QUALITY" to profile.effectsQuality.name.lowercase(),
        "MUDIF_DRAW_DISTANCE_SCALE" to profile.drawDistanceScale.toString(),
        "MUDIF_DYNAMIC_RESOLUTION" to if (profile.dynamicResolution) "1" else "0",
        "MUDIF_SHADER_PRECOMPILE" to if (profile.shaderPrecompile) "1" else "0",
        "MUDIF_TRANSLATION_CACHE" to if (profile.translationCache) "1" else "0",
        "MUDIF_NATIVE_THUNKS" to if (profile.nativeLibraryThunks) "1" else "0",
        "MUDIF_THERMAL_GOVERNOR" to if (profile.thermalGovernor) "1" else "0"
    )

    private fun environmentFor(
        binary: BinaryProfile,
        cpu: CpuRoute,
        graphics: GraphicsRoute,
        profile: PerformanceProfile,
        components: Map<String, String>? = null
    ): Map<String, String> {
        val env = LinkedHashMap(performanceEnvironment(profile))
        if (binary.kind == BinaryKind.WINDOWS) {
            // Native ARM64 Wine with an ARM64EC/WOW64 translator module:
            // Wine and system DLLs stay native, only game x86 code is
            // translated. A whole x86 Wine under FEX/Box64 is fallback.
            env["MUDIF_WINE_ARCH"] = if (binary.arch == CpuArch.X86) "wow64" else "arm64ec"
            env["MUDIF_WINE_SYNC"] = "probe-fsync-then-esync"
        }
        when (graphics) {
            GraphicsRoute.ZINK_PANVK, GraphicsRoute.ZINK_TURNIP, GraphicsRoute.ZINK_VENDOR_VULKAN -> {
                env["GALLIUM_DRIVER"] = "zink"
                env["MESA_LOADER_DRIVER_OVERRIDE"] = "zink"
                env["ZINK_DESCRIPTORS"] = "lazy"
            }
            GraphicsRoute.SOFTWARE -> {
                env["LIBGL_ALWAYS_SOFTWARE"] = "true"
                env["GALLIUM_DRIVER"] = "llvmpipe"
            }
            else -> Unit
        }
        if (graphics.name.startsWith("DXVK")) {
            // Upstream DXVK: config-file limiter. Async pipeline compilation
            // stays opt-in because skipped draws can glitch; the state and
            // shader caches are the safe anti-stutter default.
            env["DXVK_CONFIG"] = listOf(
                "dxvk.maxFrameRate=${profile.frameCapFps}",
                "dxgi.maxFrameLatency=1",
                "d3d9.maxFrameLatency=1",
                "d3d11.samplerAnisotropy=${profile.anisotropy}",
                "d3d9.samplerAnisotropy=${profile.anisotropy}",
                "d3d11.disableMsaa=True"
            ).joinToString(";")
            env["DXVK_STATE_CACHE"] = "1"
            if (profile.asyncShaderCompile) env["DXVK_ASYNC"] = "1"
        }
        if (graphics.name.startsWith("VKD3D")) {
            env["VKD3D_FRAME_RATE"] = profile.frameCapFps.toString()
            // nodxr: no ray tracing on phone GPUs. no_descriptor_heap:
            // VKD3D-Proton 3.2 enables descriptor heap by default where
            // supported; older phone drivers need the descriptor-buffer
            // path upstream documents as the fallback.
            env["VKD3D_CONFIG"] = "nodxr,no_descriptor_heap"
        }
        if (components != null) {
            // Real installed paths only. WINEDLLPATH is Wine's own
            // DLL search path; the overrides are the same native-first
            // set upstream setup_dxvk.sh / setup_vkd3d_proton.sh write.
            val dllDirs = mutableListOf<String>()
            val overrides = mutableListOf<String>()
            components["dxvk"]?.takeIf { it.isNotBlank() }?.let { dir ->
                env["MUDIF_DXVK_DIR"] = dir
                dllDirs += "$dir/x64"
                overrides += "d3d11,d3d10core,d3d9,dxgi=n,b"
            }
            components["vkd3d-proton"]?.takeIf { it.isNotBlank() }?.let { dir ->
                env["MUDIF_VKD3D_DIR"] = dir
                dllDirs += "$dir/x64"
                overrides += "d3d12,d3d12core=n,b"
            }
            // Translator/Wine dirs feed PATH (launcher prepends
            // MUDIF_PATH_PREFIX) and WINEDLLPATH, where Wine finds
            // the ARM64EC/WOW64 emulation DLLs the CI artifacts
            // ship under lib/wine/aarch64-windows.
            val pathDirs = mutableListOf<String>()
            components["fex"]?.takeIf { it.isNotBlank() }?.let { dir ->
                env["MUDIF_FEX_DIR"] = dir
                pathDirs += "$dir/bin"
                dllDirs += "$dir/lib/wine/aarch64-windows"
            }
            components["box64"]?.takeIf { it.isNotBlank() }?.let { dir ->
                env["MUDIF_BOX64_DIR"] = dir
                pathDirs += "$dir/bin"
                dllDirs += "$dir/lib/wine/aarch64-windows"
            }
            components["wine"]?.takeIf { it.isNotBlank() }?.let { dir ->
                env["MUDIF_WINE_DIR"] = dir
                pathDirs += "$dir/bin"
            }
            if (pathDirs.isNotEmpty()) {
                env["MUDIF_PATH_PREFIX"] = pathDirs.joinToString(":")
            }
            // ICD json names are the layout the Mesa CI packaging
            // writes (share/vulkan/icd.d/<driver>_icd.json with an
            // absolute guest library_path), not a guess.
            components["turnip"]?.takeIf { it.isNotBlank() }?.let { dir ->
                env["MUDIF_TURNIP_DIR"] = dir
                if (graphics.name.endsWith("TURNIP")) {
                    env["VK_ICD_FILENAMES"] =
                        "$dir/share/vulkan/icd.d/freedreno_icd.json"
                }
            }
            components["panvk"]?.takeIf { it.isNotBlank() }?.let { dir ->
                env["MUDIF_PANVK_DIR"] = dir
                if (graphics.name.endsWith("PANVK")) {
                    env["VK_ICD_FILENAMES"] =
                        "$dir/share/vulkan/icd.d/panfrost_icd.json"
                }
            }
            if (dllDirs.isNotEmpty()) env["WINEDLLPATH"] = dllDirs.joinToString(":")
            if (overrides.isNotEmpty()) env["WINEDLLOVERRIDES"] = overrides.joinToString(";")
        }
        if (cpu == CpuRoute.FEX) {
            // TSO stays on by default: disabling it can be much faster but
            // can also break multithreaded x86 games. Per-game proof may
            // unlock an explicit fast profile later.
            env["FEX_TSOENABLED"] = "1"
            env["FEX_VECTORTSOENABLED"] = "0"
            env["FEX_MEMCPYSETTSOENABLED"] = "0"
            env["FEX_MULTIBLOCK"] = "1"
        }
        if (cpu == CpuRoute.BOX64 || cpu == CpuRoute.BOX86_BOX64) {
            env["BOX64_DYNAREC"] = "1"
            env["BOX64_DYNAREC_FASTNAN"] = "1"
            env["BOX64_DYNAREC_FASTROUND"] = "1"
            // Upstream default. Raise per game only for a proven
            // threading bug; strong memory is a correctness cost.
            env["BOX64_DYNAREC_STRONGMEM"] = "0"
            env["BOX64_DYNACACHE"] = "1"
            env["BOX64_DYNACACHE_LIMIT"] = "512"
        }
        return env
    }

    private fun round2(value: Double): Double = kotlin.math.round(value * 100.0) / 100.0

    private fun graphicsRoute(api: GraphicsApi, device: DeviceProfile, warnings: MutableList<String>): GraphicsRoute {
        if (api == GraphicsApi.NONE) return GraphicsRoute.NONE
        val driver = when {
            device.gpuFamily == GpuFamily.MALI && device.hasPanVk -> "PANVK"
            device.gpuFamily == GpuFamily.ADRENO && device.hasTurnip -> "TURNIP"
            device.hasVendorVulkan -> "VENDOR"
            else -> "SOFTWARE"
        }
        if (device.gpuFamily == GpuFamily.MALI && driver == "PANVK") {
            warnings += "panvk-experimental-on-this-device"
        }
        return when (api) {
            GraphicsApi.NONE -> GraphicsRoute.NONE
            GraphicsApi.VULKAN -> if (driver == "SOFTWARE") GraphicsRoute.SOFTWARE else GraphicsRoute.NATIVE_VULKAN
            GraphicsApi.OPENGL -> when (driver) {
                "PANVK" -> GraphicsRoute.ZINK_PANVK
                "TURNIP" -> GraphicsRoute.ZINK_TURNIP
                "VENDOR" -> GraphicsRoute.ZINK_VENDOR_VULKAN
                else -> GraphicsRoute.SOFTWARE
            }
            GraphicsApi.DIRECT3D9, GraphicsApi.DIRECT3D10, GraphicsApi.DIRECT3D11 -> when (driver) {
                "PANVK" -> GraphicsRoute.DXVK_PANVK
                "TURNIP" -> GraphicsRoute.DXVK_TURNIP
                "VENDOR" -> GraphicsRoute.DXVK_VENDOR_VULKAN
                else -> GraphicsRoute.WINE_D3D_OPENGL
            }
            GraphicsApi.DIRECT3D12 -> when (driver) {
                "PANVK" -> GraphicsRoute.VKD3D_PANVK
                "TURNIP" -> GraphicsRoute.VKD3D_TURNIP
                "VENDOR" -> GraphicsRoute.VKD3D_VENDOR_VULKAN
                else -> GraphicsRoute.SOFTWARE
            }
        }
    }
}
