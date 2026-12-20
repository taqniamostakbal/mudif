package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CompatibilityGateTest {

    private fun game(
        sizeGb: Long = 2,
        graphics: LightEngine.GraphicsApi = LightEngine.GraphicsApi.DIRECT3D11,
        arch: LightEngine.CpuArch = LightEngine.CpuArch.X86_64
    ) = PcGameLibrary.Game(
        id = "g", name = "G", dirName = "g",
        exeRelativePath = "g.exe", arch = arch, graphics = graphics,
        sizeBytes = sizeGb * 1024L * 1024 * 1024,
        exeSha256 = "abc", importedAtMs = 1
    )

    private fun nova9() = GamePerformance.Capability(
        gpuFamily = LightEngine.GpuFamily.ADRENO,
        gpuModel = "Adreno 642L", ramMb = 8192, cores = 8, refreshHz = 90
    )

    private fun weakMali() = GamePerformance.Capability(
        gpuFamily = LightEngine.GpuFamily.MALI,
        gpuModel = "Mali-G57", ramMb = 4096, cores = 8, refreshHz = 90
    )

    private fun installed(dxvk: String = "2.7.1") = mapOf(
        "wine" to "/opt/mudif-engine/wine/11.0",
        "fex" to "/opt/mudif-engine/fex/2612.1",
        "box64" to "/opt/mudif-engine/box64/0.4.4",
        "dxvk" to "/opt/mudif-engine/dxvk/$dxvk",
        "vkd3d-proton" to "/opt/mudif-engine/vkd3d-proton/3.2",
        "turnip" to "/opt/mudif-engine/turnip/26.3.2"
    )

    private fun detection(
        antiCheat: List<String> = emptyList(),
        launchers: List<String> = emptyList(),
        drm: List<String> = emptyList()
    ) = GameDetector.Detection(
        isGame = true, gameScore = 5,
        engine = GameDetector.Engine.UNITY, engineEvidence = "UnityPlayer.dll",
        graphics = setOf(LightEngine.GraphicsApi.DIRECT3D11),
        antiCheat = antiCheat, launchers = launchers, drm = drm,
        suggestedProfile = ControlProfiles.ProfileId.GENERIC,
        profileReasonAr = "", reasonsAr = emptyList()
    )

    private fun evaluate(
        game: PcGameLibrary.Game = game(),
        detection: GameDetector.Detection? = detection(),
        installed: Map<String, String> = installed(),
        capability: GamePerformance.Capability = nova9(),
        features: CompatibilityGate.VulkanFeatures =
            CompatibilityGate.VulkanFeatures(1, 3, sourceAr = "test"),
        history: List<GamePerformance.SessionRecord> = emptyList()
    ) = CompatibilityGate.evaluate(
        game, detection, installed, capability, features, history, "dev1"
    )

    @Test fun `kernel anti-cheat blocks with no try anyway`() {
        val gate = evaluate(detection = detection(antiCheat = listOf("Easy Anti-Cheat")))
        assertEquals(
            CompatibilityGate.MatrixState.BLOCKED_ANTICHEAT, gate.state
        )
        assertFalse(gate.canLaunch)
        assertTrue(gate.guidanceAr.any { it.contains("offline") })
        assertTrue(gate.guidanceAr.any { it.contains("ما كيتجاوزش") })
    }

    @Test fun `denuvo blocks, launcher only warns with official sign-in`() {
        val drm = evaluate(detection = detection(drm = listOf("Denuvo")))
        assertEquals(CompatibilityGate.MatrixState.BLOCKED_DRM, drm.state)
        assertFalse(drm.canLaunch)
        val launcher = evaluate(detection = detection(launchers = listOf("Steam")))
        assertTrue(launcher.canLaunch)
        assertTrue(launcher.warningsAr.any { it.contains("تسجيل دخول رسمي") })
    }

    @Test fun `missing component is its own matrix state`() {
        val gate = evaluate(installed = installed() - "wine")
        assertEquals(
            CompatibilityGate.MatrixState.NEEDS_COMPONENT, gate.state
        )
        assertFalse(gate.canLaunch)
        assertTrue(gate.blockersAr.any { it.contains("Wine") })
    }

    @Test fun `dxvk 3 on adreno 6xx turnip blocks naming the feature`() {
        val gate = evaluate(installed = installed(dxvk = "3.2.1"))
        assertEquals(CompatibilityGate.MatrixState.BLOCKED_GPU, gate.state)
        assertFalse(gate.canLaunch)
        assertTrue(
            gate.gpu.missingFeatureAr!!.contains("storageBuffer8BitAccess")
        )
        assertTrue(gate.guidanceAr.any { it.contains("2.7.1") })
    }

    @Test fun `dxvk 2_7_1 passes and old vulkan blocks exactly`() {
        assertTrue(evaluate().canLaunch)
        val old = evaluate(
            features = CompatibilityGate.VulkanFeatures(1, 1, sourceAr = "test")
        )
        assertEquals(CompatibilityGate.MatrixState.BLOCKED_GPU, old.state)
        assertTrue(old.gpu.missingFeatureAr!!.contains("Vulkan 1.3"))
    }

    @Test fun `unprobed features warn instead of guessing`() {
        val gate = evaluate(
            installed = installed(dxvk = "3.2.1"),
            capability = GamePerformance.Capability(
                gpuFamily = LightEngine.GpuFamily.ADRENO,
                gpuModel = "Adreno 730", ramMb = 12288, cores = 8,
                refreshHz = 120
            ),
            features = CompatibilityGate.VulkanFeatures(sourceAr = "unprobed")
        )
        assertTrue(gate.canLaunch)
        assertTrue(gate.warningsAr.any { it.contains("storageBuffer8BitAccess") })
    }

    @Test fun `vkd3d needs vulkan 1_3 and zink only when present`() {
        val d3d12 = game(graphics = LightEngine.GraphicsApi.DIRECT3D12)
        val old = evaluate(
            game = d3d12,
            features = CompatibilityGate.VulkanFeatures(1, 2, sourceAr = "test")
        )
        assertEquals(CompatibilityGate.MatrixState.BLOCKED_GPU, old.state)
        val gl = game(graphics = LightEngine.GraphicsApi.OPENGL)
        val noZink = CompatibilityGate.gpuChoice(
            gl, installed(), nova9(),
            CompatibilityGate.VulkanFeatures(1, 3), zinkAvailable = false
        )
        assertTrue(noZink.routeAr.contains("WineD3D"))
        val zink = CompatibilityGate.gpuChoice(
            gl, installed(), nova9(),
            CompatibilityGate.VulkanFeatures(1, 3), zinkAvailable = true
        )
        assertTrue(zink.routeAr.contains("Zink"))
    }

    @Test fun `huge game on weak phone blocks on memory with numbers`() {
        val gate = evaluate(
            game = game(sizeGb = 60),
            capability = weakMali(),
            installed = installed() - "turnip"
        )
        assertEquals(CompatibilityGate.MatrixState.BLOCKED_MEMORY, gate.state)
        assertFalse(gate.canLaunch)
        assertTrue(gate.memory.blocked)
        assertTrue(gate.blockersAr.any { it.contains("MB") })
    }

    @Test fun `tight memory forces low profile and texture pool cap`() {
        val plan = CompatibilityGate.memoryPlan(
            game(sizeGb = 10), weakMali(), emptyList(), "dev1"
        )
        assertTrue(plan.lowMemory)
        assertTrue(plan.textureScaleCap <= 0.5)
        assertTrue(plan.texturePoolMb in 128..1024)
        val cmd = PcGameLibrary.launchCommand(
            game(sizeGb = 10), installed() - "turnip",
            LightEngine.GpuFamily.MALI, "Mali-G57", 4096,
            weakMali(), null, memoryPlan = plan
        )
        assertTrue(cmd.contains("MUDIF_LOW_MEMORY='1'"))
        assertTrue(cmd.contains("dxgi.maxDeviceMemory=${plan.texturePoolMb}"))
    }

    @Test fun `measured peak beats estimate`() {
        val history = listOf(
            GamePerformance.SessionRecord(
                scale = 0.67, cap = 30, seconds = 120, avgFps = 29.0,
                minWindowFps = 24.0, frameTimeP95Ms = 40.0,
                peakRamPercent = 50, peakTempC = 39.0,
                batteryDrainPerHour = null, deviceKey = "dev1", atMs = 1
            )
        )
        val plan = CompatibilityGate.memoryPlan(
            game(sizeGb = 60), nova9(), history, "dev1"
        )
        assertEquals(4096, plan.measuredMb)
        assertEquals(4096, plan.estimatedMb)
        assertFalse(plan.blocked)
    }

    @Test fun `proven needs measured 30s on same device`() {
        fun record(seconds: Int, device: String) =
            GamePerformance.SessionRecord(
                scale = 0.75, cap = 30, seconds = seconds, avgFps = 29.0,
                minWindowFps = 25.0, frameTimeP95Ms = 38.0,
                peakRamPercent = 60, peakTempC = 39.0,
                batteryDrainPerHour = null, deviceKey = device, atMs = 1
            )
        assertEquals(
            CompatibilityGate.MatrixState.UNTESTED,
            evaluate(history = listOf(record(20, "dev1"))).state
        )
        assertEquals(
            CompatibilityGate.MatrixState.UNTESTED,
            evaluate(history = listOf(record(120, "other"))).state
        )
        assertEquals(
            CompatibilityGate.MatrixState.PROVEN_WORKING,
            evaluate(history = listOf(record(45, "dev1"))).state
        )
    }

    @Test fun `trim other caches keeps launching game`() {
        val root = Files.createTempDirectory("mudif-trim").toFile()
        val cacheRoot = File(root, "root/.mudif-cache")
        fun fill(id: String, kb: Int, ageMs: Long) {
            val dir = File(cacheRoot, id).apply { mkdirs() }
            File(dir, "shader.bin").writeBytes(ByteArray(kb * 1024))
            dir.setLastModified(ageMs)
        }
        fill("keep", 100, 3000)
        fill("old", 100, 1000)
        fill("newer", 100, 2000)
        val freed = CompatibilityGate.trimOtherCaches(
            root, "keep", maxTotalBytes = 150L * 1024
        )
        assertTrue(freed >= 100L * 1024)
        assertTrue(File(cacheRoot, "keep/shader.bin").exists())
        assertFalse(File(cacheRoot, "old").exists())
        root.deleteRecursively()
    }

    @Test fun `component version parsed from guest path`() {
        assertEquals(
            "2.7.1",
            CompatibilityGate.componentVersion("/opt/mudif-engine/dxvk/2.7.1")
        )
        assertEquals(
            "3.2",
            CompatibilityGate.componentVersion("/opt/mudif-engine/vkd3d-proton/3.2")
        )
        assertEquals(null, CompatibilityGate.componentVersion(null))
    }
}
