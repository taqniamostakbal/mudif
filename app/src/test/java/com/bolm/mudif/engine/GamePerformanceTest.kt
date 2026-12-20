package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GamePerformanceTest {

    private fun nova9() = GamePerformance.Capability(
        gpuFamily = LightEngine.GpuFamily.ADRENO,
        gpuModel = "Adreno 642L", ramMb = 8192, cores = 8, refreshHz = 90
    )

    private fun a07() = GamePerformance.Capability(
        gpuFamily = LightEngine.GpuFamily.MALI,
        gpuModel = "Mali-G57 MC2", ramMb = 4096, cores = 8, refreshHz = 90
    )

    @Test fun `weak Mali big game is bounded to low internal resolution`() {
        val p = GamePerformance.choose(
            a07(), 60L * 1024 * 1024 * 1024, GamePerformance.Mode.QUALITY
        )
        assertTrue(p.renderScale <= a07().maxRenderScale)
        assertTrue(p.internalHeight <= 480)
        assertTrue(p.frameCapFps <= 30)
        assertEquals(0.25, p.textureScale, 0.001)
        assertEquals(LightEngine.Quality.OFF, p.shadowQuality)
    }

    @Test fun `Nova 9 big game renders about 540p capped thirty`() {
        val p = GamePerformance.choose(
            nova9(), 10L * 1024 * 1024 * 1024, GamePerformance.Mode.AUTO
        )
        assertEquals(0.75, p.renderScale, 0.001)
        assertEquals(540, p.internalHeight)
        assertEquals(30, p.frameCapFps)
        assertEquals("4-7", p.cpuAffinity)
    }

    @Test fun `quality mode never exceeds device ceiling`() {
        for (cap in listOf(nova9(), a07())) {
            val p = GamePerformance.choose(
                cap, 100L * 1024 * 1024, GamePerformance.Mode.QUALITY,
                learnedScale = 1.0, learnedCap = 120
            )
            assertTrue(p.renderScale <= cap.maxRenderScale)
            assertTrue(p.frameCapFps <= cap.maxFpsCap)
        }
    }

    @Test fun `fsr claimed only with real gamescope`() {
        val without = GamePerformance.choose(
            nova9(), 10L * 1024 * 1024 * 1024, GamePerformance.Mode.AUTO
        )
        assertEquals("bilinear", without.upscaler)
        val with = GamePerformance.choose(
            nova9().copy(gamescopeInstalled = true),
            10L * 1024 * 1024 * 1024, GamePerformance.Mode.AUTO
        )
        assertEquals("fsr1-gamescope", with.upscaler)
    }

    @Test fun `hot device starts degraded`() {
        val p = GamePerformance.choose(
            nova9().copy(thermalStatus = 3, batteryTempC = 44.0),
            10L * 1024 * 1024 * 1024, GamePerformance.Mode.AUTO
        )
        assertTrue(p.frameCapFps <= 24)
        assertTrue(p.renderScale < 0.75)
    }

    @Test fun `governor degrades after two bad windows not one`() {
        val g = GamePerformance.Governor(nova9(), 0.75, 30)
        val bad = GamePerformance.Sample(18.0, 60, 38.0, 0)
        assertEquals("hold", g.onSample(bad).action)
        val d = g.onSample(bad)
        assertEquals("degrade", d.action)
        assertTrue(d.newScale < 0.75)
        assertTrue(d.appliesNextLaunch)
    }

    @Test fun `governor emergency acts at once and recovers slowly`() {
        val g = GamePerformance.Governor(nova9(), 0.75, 30)
        val hot = GamePerformance.Sample(30.0, 60, 44.0, 3)
        assertEquals("degrade", g.onSample(hot).action)
        val good = GamePerformance.Sample(30.0, 60, 37.0, 0)
        var recovered = false
        repeat(12) {
            if (g.onSample(good).action == "recover") recovered = true
        }
        assertTrue(recovered)
        assertTrue(g.scale <= nova9().maxRenderScale)
    }

    @Test fun `governor never goes below floor`() {
        val g = GamePerformance.Governor(a07(), 0.42, 24)
        val hot = GamePerformance.Sample(10.0, 95, 45.0, 4)
        repeat(10) { g.onSample(hot) }
        assertTrue(g.scale >= 0.35)
        assertTrue(g.cap >= 20)
    }

    @Test fun `cache size warm and clear are real`() {
        val root = Files.createTempDirectory("mudif-perf").toFile()
        val cache = GamePerformance.hostCacheRoot(root, "game1")
        File(cache, "dxvk").mkdirs()
        File(cache, "dxvk/state.bin").writeBytes(ByteArray(1234))
        assertEquals(1234L, GamePerformance.cacheSizeBytes(root, "game1"))
        assertTrue(GamePerformance.cacheWarm(root, "game1"))
        assertEquals(1234L, GamePerformance.clearCache(root, "game1"))
        assertEquals(0L, GamePerformance.cacheSizeBytes(root, "game1"))
        root.deleteRecursively()
    }

    @Test fun `native substitution requires real ARM64 PE`() {
        val root = Files.createTempDirectory("mudif-native").toFile()
        val game = File(root, "game").apply { mkdirs() }
        val native = File(root, "native").apply { mkdirs() }
        File(game, "d3d11.dll").writeBytes(pe(0x8664))
        File(native, "d3d11.dll").writeBytes(pe(0xAA64))
        File(game, "dxgi.dll").writeBytes(pe(0x8664))
        File(native, "dxgi.dll").writeBytes(pe(0x8664)) // x86: rejected
        val subs = GamePerformance.scanSubstitutions(game, listOf(native))
        assertEquals(listOf("d3d11.dll"), subs.map { it.dll })
        root.deleteRecursively()
    }

    @Test fun `launch command carries profile caches and affinity`() {
        val game = PcGameLibrary.Game(
            id = "big", name = "Big", dirName = "big",
            exeRelativePath = "big.exe",
            arch = LightEngine.CpuArch.X86_64,
            graphics = LightEngine.GraphicsApi.DIRECT3D11,
            sizeBytes = 10L * 1024 * 1024 * 1024,
            exeSha256 = "abc", importedAtMs = 1
        )
        val installed = mapOf(
            "wine" to "/opt/mudif-engine/wine/11.0",
            "fex" to "/opt/mudif-engine/fex/2612.1",
            "dxvk" to "/opt/mudif-engine/dxvk/2.7.1",
            "turnip" to "/opt/mudif-engine/turnip/26.3.2"
        )
        val cmd = PcGameLibrary.launchCommand(
            game, installed, LightEngine.GpuFamily.ADRENO,
            "Adreno 642L", 8192, nova9(),
            GamePerformance.guestOverlayDir("big")
        )
        assertTrue(cmd.contains("MUDIF_INTERNAL_HEIGHT='540'"))
        assertTrue(cmd.contains("MESA_SHADER_CACHE_DIR='/root/.mudif-cache/big/mesa'"))
        assertTrue(cmd.contains("DXVK_STATE_CACHE_PATH='/root/.mudif-cache/big/dxvk'"))
        assertTrue(cmd.contains("taskset -c 4-7"))
        assertTrue(cmd.contains("native-overlay"))
        assertTrue(!cmd.contains("gamescope"))
    }

    private fun record(
        scale: Double, avg: Double, floor: Double, temp: Double,
        seconds: Int = 180, cap: Int = 30
    ) = GamePerformance.SessionRecord(
        scale = scale, cap = cap, seconds = seconds, avgFps = avg,
        minWindowFps = floor, frameTimeP95Ms = 1000.0 / floor,
        peakRamPercent = 70, peakTempC = temp,
        batteryDrainPerHour = 20.0, deviceKey = "nova9", atMs = 1
    )

    @Test fun `stable cool profile scores above throttling higher scale`() {
        val stable = record(0.67, 30.0, 27.0, 38.0)
        val hot = record(0.85, 31.0, 14.0, 46.0)
        assertTrue(
            GamePerformance.scoreSession(stable) >
                GamePerformance.scoreSession(hot)
        )
    }

    @Test fun `benchmark explores up only when stable and cool`() {
        val choice = GamePerformance.benchmarkChoice(
            nova9(), listOf(record(0.67, 30.0, 27.0, 38.0)),
            0.75, 30, "nova9"
        )
        assertTrue(choice.exploring)
        assertEquals(0.72, choice.scale, 0.001)
    }

    @Test fun `benchmark explores down when measured profile throttles`() {
        val choice = GamePerformance.benchmarkChoice(
            nova9(), listOf(record(0.75, 22.0, 12.0, 45.0)),
            0.75, 30, "nova9"
        )
        assertTrue(choice.exploring)
        assertEquals(0.67, choice.scale, 0.001)
    }

    @Test fun `benchmark ignores other device history`() {
        val other = record(0.5, 30.0, 28.0, 37.0)
            .copy(deviceKey = "a07")
        val choice = GamePerformance.benchmarkChoice(
            nova9(), listOf(other), 0.75, 30, "nova9"
        )
        assertEquals(0.75, choice.scale, 0.001)
        assertTrue(choice.exploring)
    }

    @Test fun `session aggregation and history round trip`() {
        val samples = listOf(
            GamePerformance.Sample(30.0, 60, 38.0, 0),
            GamePerformance.Sample(28.0, 65, 39.0, 0),
            GamePerformance.Sample(24.0, 70, 40.0, 1)
        )
        val rec = GamePerformance.sessionFromSamples(
            0.67, 30, samples, 120, 90, 89, "nova9", 42
        )!!
        assertEquals(24.0, rec.minWindowFps, 0.001)
        assertEquals(30.0, rec.batteryDrainPerHour!!, 0.001)
        val root = Files.createTempDirectory("mudif-bench").toFile()
        GamePerformance.appendHistory(root, "g1", rec)
        val loaded = GamePerformance.loadHistory(root, "g1")
        assertEquals(1, loaded.size)
        assertEquals(rec.avgFps, loaded[0].avgFps, 0.001)
        root.deleteRecursively()
    }

    private fun pe(machine: Int): ByteArray {
        val bytes = ByteArray(512)
        bytes[0] = 'M'.code.toByte()
        bytes[1] = 'Z'.code.toByte()
        bytes[0x3C] = 0x80.toByte()
        bytes[0x80] = 'P'.code.toByte()
        bytes[0x81] = 'E'.code.toByte()
        bytes[0x84] = (machine and 0xFF).toByte()
        bytes[0x85] = ((machine shr 8) and 0xFF).toByte()
        return bytes
    }
}
