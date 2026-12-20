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
        assertEquals(listOf("Wine", "FEX", "DXVK", "PanVK"), p.layers)
        assertEquals("0.75", p.environment["MUDIF_RENDER_SCALE"])
    }

    @Test fun `Windows D3D12 on Adreno uses VKD3D Turnip`() {
        val p = LightEngine.plan(
            LightEngine.BinaryProfile("cc", LightEngine.BinaryKind.WINDOWS, LightEngine.CpuArch.X86_64, LightEngine.GraphicsApi.DIRECT3D12),
            nova9
        )
        assertEquals(listOf("Wine", "FEX", "VKD3D-Proton", "Turnip"), p.layers)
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
