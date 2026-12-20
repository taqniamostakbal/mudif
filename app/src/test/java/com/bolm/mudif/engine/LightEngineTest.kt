package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LightEngineTest {
    private val a07 = LightEngine.DeviceProfile(
        deviceKey = "galaxy-a07-mali-g57",
        gpuFamily = LightEngine.GpuFamily.MALI,
        gpuModel = "Mali-G57 MC2",
        vulkanVersion = "1.3",
        hasPanVk = true,
        hasVendorVulkan = true,
        ramMb = 4096
    )
    private val nova9 = LightEngine.DeviceProfile(
        deviceKey = "huawei-nova9-adreno642l",
        gpuFamily = LightEngine.GpuFamily.ADRENO,
        gpuModel = "Adreno 642L",
        hasTurnip = true,
        hasVendorVulkan = true,
        ramMb = 8192
    )

    @Test fun `native ARM Linux stays native`() {
        val p = LightEngine.plan(
            LightEngine.BinaryProfile("aa", LightEngine.BinaryKind.LINUX, LightEngine.CpuArch.ARM64, LightEngine.GraphicsApi.OPENGL),
            a07
        )
        assertEquals(LightEngine.CpuRoute.NATIVE, p.cpuRoute)
        assertEquals(LightEngine.GraphicsRoute.ZINK_PANVK, p.graphicsRoute)
        assertEquals(LightEngine.Verdict.EXPERIMENTAL, p.verdict)
    }

    @Test fun `Windows D3D11 on Mali uses Wine FEX DXVK PanVK`() {
        val p = LightEngine.plan(
            LightEngine.BinaryProfile("bb", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64, LightEngine.GraphicsApi.DIRECT3D11),
            a07
        )
        assertEquals(listOf("Wine ARM64EC", "FEX", "DXVK", "PanVK", "FSR1 spatial upscale"), p.layers)
        assertEquals("0.75", p.environment["MUDIF_RENDER_SCALE"])
    }

    @Test fun `Windows D3D12 on Adreno uses VKD3D Turnip`() {
        val p = LightEngine.plan(
            LightEngine.BinaryProfile("cc", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64, LightEngine.GraphicsApi.DIRECT3D12),
            nova9
        )
        assertEquals(listOf("Wine ARM64EC", "FEX", "VKD3D-Proton", "Turnip"), p.layers)
        assertEquals(LightEngine.Verdict.READY_UNTESTED, p.verdict)
    }

    @Test fun `kernel anti-cheat is blocked honestly`() {
        val p = LightEngine.plan(
            LightEngine.BinaryProfile(
                "dd", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64,
                LightEngine.GraphicsApi.DIRECT3D11, needsKernelAntiCheat = true
            ), nova9
        )
        assertEquals(LightEngine.Verdict.BLOCKED, p.verdict)
        assertTrue(p.blockers.contains("kernel-anti-cheat"))
    }

    @Test fun `big game on Mali renders about 480p at capped thirty`() {
        val p = LightEngine.plan(
            LightEngine.BinaryProfile(
                "big1", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64,
                LightEngine.GraphicsApi.DIRECT3D11, ramMb = 4096,
                workload = LightEngine.WorkloadClass.BIG,
                userOptedIntoFrameGeneration = true
            ), a07
        )
        assertEquals(720, p.performance.outputHeight)
        assertEquals(0.67, p.performance.renderScale, 0.001)
        assertEquals(30, p.performance.targetRenderedFps)
        assertEquals(30, p.performance.frameCapFps)
        assertEquals(LightEngine.Upscaler.FSR1_SPATIAL, p.performance.upscaler)
        assertEquals(LightEngine.FrameGeneration.OFF, p.performance.frameGeneration)
        assertEquals(LightEngine.Quality.OFF, p.performance.shadowQuality)
        assertTrue(p.environment["DXVK_CONFIG"]!!.contains("dxvk.maxFrameRate=30"))
        assertTrue(p.environment["DXVK_CONFIG"]!!.contains("d3d11.disableMsaa=True"))
        assertEquals("arm64ec", p.environment["MUDIF_WINE_ARCH"])
        assertTrue(p.warnings.contains("frame-generation-needs-stable-30-rendered-fps"))
    }

    @Test fun `frame generation only after stable rendered thirty proof`() {
        val binary = LightEngine.BinaryProfile(
            "big2", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64,
            LightEngine.GraphicsApi.DIRECT3D11, ramMb = 4096,
            workload = LightEngine.WorkloadClass.BIG,
            userOptedIntoFrameGeneration = true
        )
        val p = LightEngine.plan(
            binary, nova9.copy(displayRefreshHz = 120),
            listOf(LightEngine.ProofRecord(nova9.deviceKey, "big2", "previous-profile", 30, 31.0, 2200))
        )
        assertEquals(LightEngine.FrameGeneration.EXTERNAL_EXPERIMENTAL, p.performance.frameGeneration)
        assertTrue(p.warnings.contains("generated-frames-are-not-rendered-fps"))
    }

    @Test fun `governor degrades immediately and recovers only with sustained headroom`() {
        val plan = LightEngine.plan(
            LightEngine.BinaryProfile(
                "big3", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64,
                LightEngine.GraphicsApi.DIRECT3D11, workload = LightEngine.WorkloadClass.BIG
            ), nova9
        )
        val hot = LightEngine.adapt(
            plan.performance,
            LightEngine.Telemetry(45.0, 22.0, gpuBusyPercent = 96, temperatureC = 44.0)
        )
        assertEquals(LightEngine.AdaptationAction.DEGRADE, hot.action)
        assertEquals(24, hot.profile.frameCapFps)
        assertTrue(hot.profile.renderScale < plan.performance.renderScale)

        val oneGood = LightEngine.adapt(
            plan.performance,
            LightEngine.Telemetry(20.0, 50.0, temperatureC = 36.0, consecutiveGoodWindows = 1)
        )
        assertEquals(LightEngine.AdaptationAction.HOLD, oneGood.action)
        val sustained = LightEngine.adapt(
            plan.performance,
            LightEngine.Telemetry(20.0, 50.0, temperatureC = 36.0, consecutiveGoodWindows = 3)
        )
        assertEquals(LightEngine.AdaptationAction.RECOVER, sustained.action)
        assertTrue(sustained.profile.renderScale > plan.performance.renderScale)
    }

    @Test fun `working requires same device hash route and thirty seconds`() {
        val binary = LightEngine.BinaryProfile("ee", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64, LightEngine.GraphicsApi.DIRECT3D11)
        val untested = LightEngine.plan(binary, nova9)
        assertEquals(LightEngine.Verdict.READY_UNTESTED, untested.verdict)
        val proven = LightEngine.plan(
            binary, nova9,
            listOf(LightEngine.ProofRecord(nova9.deviceKey, "ee", untested.routeKey, 30, 42.0, 1800))
        )
        assertEquals(LightEngine.Verdict.PROVEN_WORKING, proven.verdict)
    }
}
