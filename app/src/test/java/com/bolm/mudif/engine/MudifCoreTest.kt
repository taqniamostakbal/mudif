package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MudifCoreTest {

    private fun game() = PcGameLibrary.Game(
        id = "big", name = "Big", dirName = "big",
        exeRelativePath = "big.exe",
        arch = LightEngine.CpuArch.X86_64,
        graphics = LightEngine.GraphicsApi.DIRECT3D11,
        sizeBytes = 10L * 1024 * 1024 * 1024,
        exeSha256 = "abc", importedAtMs = 1
    )

    private fun nova9() = GamePerformance.Capability(
        gpuFamily = LightEngine.GpuFamily.ADRENO,
        gpuModel = "Adreno 642L", ramMb = 8192, cores = 8, refreshHz = 90
    )

    @Test fun `core plan routes shortest path with budgets and fallback`() {
        val root = Files.createTempDirectory("mudif-core").toFile()
        val gameDir = File(root, "big").apply { mkdirs() }
        val installed = mapOf(
            "wine" to "/opt/mudif-engine/wine/11.0",
            "fex" to "/opt/mudif-engine/fex/2612.1",
            "box64" to "/opt/mudif-engine/box64/0.4.4",
            "dxvk" to "/opt/mudif-engine/dxvk/2.7.1",
            "turnip" to "/opt/mudif-engine/turnip/26.3.2"
        )
        val plan = MudifCore.plan(
            game(), installed, nova9(), root, gameDir,
            emptyList(), deviceKey = "nova9"
        )
        assertEquals(LightEngine.CpuRoute.FEX, plan.route.cpuRoute)
        assertEquals(
            LightEngine.GraphicsRoute.DXVK_TURNIP, plan.route.graphicsRoute
        )
        assertEquals("4-7", plan.threads.affinity)
        assertTrue(plan.memory.gameRamBudgetMb in 4000..6000)
        assertTrue(plan.fallbacks.size >= 4)
        assertTrue(plan.summaryAr.contains("FEX"))
        assertTrue(plan.caches.translationCache.contains("fex"))
        root.deleteRecursively()
    }

    @Test fun `anti-cheat is an honest blocker not a promise`() {
        val blocked = game().copy(antiCheat = "Easy Anti-Cheat")
        val blockers = MudifCore.blockersAr(blocked, null)
        assertTrue(blockers.any { it.contains("نواة") })
    }

    @Test fun `thread and memory budgets stay inside device`() {
        val weak = GamePerformance.Capability(
            gpuFamily = LightEngine.GpuFamily.MALI,
            gpuModel = "Mali-G57", ramMb = 4096, cores = 8, refreshHz = 90
        )
        val perf = GamePerformance.choose(
            weak, 60L * 1024 * 1024 * 1024, GamePerformance.Mode.AUTO
        )
        val memory = MudifCore.memoryBudget(weak, perf)
        assertTrue(memory.gameRamBudgetMb < weak.ramMb)
        assertEquals(0.25, memory.textureScale, 0.001)
    }
}
