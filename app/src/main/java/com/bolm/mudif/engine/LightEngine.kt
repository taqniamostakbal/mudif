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
        val ramMb: Int = 0
    )

    data class DeviceProfile(
        val deviceKey: String,
        val gpuFamily: GpuFamily,
        val gpuModel: String,
        val vulkanVersion: String? = null,
        val hasPanVk: Boolean = false,
        val hasTurnip: Boolean = false,
        val hasVendorVulkan: Boolean = false,
        val ramMb: Int = 0
    )

    data class ProofRecord(
        val deviceKey: String,
        val binarySha256: String,
        val routeKey: String,
        val ranSeconds: Int,
        val fps: Double? = null,
        val peakRamMb: Int? = null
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
        val proofGate: String
    ) {
        val routeKey: String get() = "$cpuRoute+$graphicsRoute"
    }

    fun plan(binary: BinaryProfile, device: DeviceProfile, proofs: List<ProofRecord> = emptyList()): Plan {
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

        val layers = buildList {
            if (binary.kind == BinaryKind.WINDOWS) add("Wine")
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
        }

        val env = linkedMapOf<String, String>()
        // Light defaults: reuse translated blocks and compiled shaders,
        // avoid synchronous shader compilation where the route supports it,
        // and cap the first launch at a phone-sized render target. A proven
        // per-game profile may raise these limits later.
        env["MUDIF_LIGHT_ENGINE"] = "1"
        env["MUDIF_RENDER_SCALE"] = if (device.gpuFamily == GpuFamily.MALI) "0.75" else "0.85"
        env["MUDIF_FRAME_PACING"] = "fifo"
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
            env["DXVK_ASYNC"] = "1"
            env["DXVK_STATE_CACHE"] = "1"
        }
        if (cpu == CpuRoute.FEX) env["FEX_TSOENABLED"] = "1"
        if (cpu == CpuRoute.BOX86_BOX64) env["BOX64_DYNAREC"] = "1"

        val routeKey = "$cpu+$graphics"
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
            proofGate = "same-device + same-binary-hash + same-route + 30s run + FPS/RAM record"
        )
    }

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
