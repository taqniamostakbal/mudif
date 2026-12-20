package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PcGameLibraryTest {
    private fun tempDir(): File = Files.createTempDirectory("pcgame-test").toFile()

    /** Minimal real PE header: MZ, e_lfanew, PE sig, Machine. */
    private fun peBytes(machine: Int, dllNames: List<String>, pad: Int = 2048): ByteArray {
        val bytes = ByteArray(512 + pad)
        bytes[0] = 'M'.code.toByte(); bytes[1] = 'Z'.code.toByte()
        val peOff = 0x80
        bytes[0x3C] = peOff.toByte()
        bytes[peOff] = 'P'.code.toByte(); bytes[peOff + 1] = 'E'.code.toByte()
        bytes[peOff + 4] = (machine and 0xFF).toByte()
        bytes[peOff + 5] = ((machine shr 8) and 0xFF).toByte()
        var at = 256
        for (name in dllNames) {
            val raw = name.toByteArray(Charsets.US_ASCII)
            raw.copyInto(bytes, at)
            at += raw.size + 1
        }
        return bytes
    }

    @Test
    fun peArchAndGraphicsDetected() {
        val dir = tempDir()
        val exe = File(dir, "game.exe")
        exe.writeBytes(peBytes(0x8664, listOf("d3d11.dll", "dxgi.dll")))
        val info = PcGameLibrary.inspectExe(exe, "game.exe")!!
        assertEquals(LightEngine.CpuArch.X86_64, info.arch)
        assertEquals(LightEngine.GraphicsApi.DIRECT3D11, info.graphics)
        assertEquals(64, info.sha256.length)

        val exe32 = File(dir, "old.exe")
        exe32.writeBytes(peBytes(0x14C, listOf("d3d9.dll")))
        val info32 = PcGameLibrary.inspectExe(exe32, "old.exe")!!
        assertEquals(LightEngine.CpuArch.X86, info32.arch)
        assertEquals(LightEngine.GraphicsApi.DIRECT3D9, info32.graphics)
    }

    @Test
    fun scanExesPrefersMainOverInstaller() {
        val dir = tempDir()
        File(dir, "setup.exe").writeBytes(peBytes(0x8664, emptyList(), pad = 9000))
        File(dir, "bin").mkdirs()
        File(dir, "bin/game.exe").writeBytes(peBytes(0x8664, listOf("d3d12.dll")))
        File(dir, "readme.txt").writeText("hi")
        val exes = PcGameLibrary.scanExes(dir)
        assertEquals(2, exes.size)
        assertEquals("bin/game.exe", exes[0].relativePath)
        assertEquals(LightEngine.GraphicsApi.DIRECT3D12, exes[0].graphics)
    }

    @Test
    fun zipExtractAndZipSlipRejected() {
        val dir = tempDir()
        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("game/game.exe"))
                zip.write(peBytes(0x8664, listOf("d3d11.dll")))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("game/data.bin"))
                zip.write(ByteArray(1000) { 7 })
                zip.closeEntry()
            }
        }.toByteArray()
        val dest = File(dir, "out")
        val total = PcGameLibrary.extractZip(ByteArrayInputStream(zipBytes), dest)
        assertTrue(total > 1000)
        assertTrue(File(dest, "game/game.exe").isFile)
        assertEquals(1, PcGameLibrary.scanExes(dest).size)

        val evil = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("../evil.exe"))
                zip.write(peBytes(0x8664, emptyList()))
                zip.closeEntry()
            }
        }.toByteArray()
        try {
            PcGameLibrary.extractZip(ByteArrayInputStream(evil), File(dir, "out2"))
            fail("zip-slip must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(!File(dir, "evil.exe").exists())
        }
    }

    @Test
    fun libraryRoundTripAndRemove() {
        val root = tempDir()
        val gameDir = File(root, "my-game").apply { mkdirs() }
        File(gameDir, "game.exe").writeBytes(peBytes(0x8664, listOf("d3d11.dll")))
        val game = PcGameLibrary.Game(
            id = "my-game", name = "My\tGame", dirName = "my-game",
            exeRelativePath = "game.exe", arch = LightEngine.CpuArch.X86_64,
            graphics = LightEngine.GraphicsApi.DIRECT3D11,
            sizeBytes = 1234, exeSha256 = "a".repeat(64), importedAtMs = 42
        )
        PcGameLibrary.saveLibrary(root, listOf(game))
        val loaded = PcGameLibrary.loadLibrary(root)
        assertEquals(1, loaded.size)
        assertEquals("My\tGame", loaded[0].name)
        assertEquals("/root/Games/PC/my-game/game.exe", loaded[0].guestExe)
        PcGameLibrary.removeGame(root, game)
        assertTrue(!gameDir.exists())
        assertTrue(PcGameLibrary.loadLibrary(root).isEmpty())
    }

    @Test
    fun missingComponentsNamedInArabic() {
        val game = PcGameLibrary.Game(
            id = "g", name = "G", dirName = "g", exeRelativePath = "g.exe",
            arch = LightEngine.CpuArch.X86_64,
            graphics = LightEngine.GraphicsApi.DIRECT3D11,
            sizeBytes = 1, exeSha256 = "b".repeat(64), importedAtMs = 0
        )
        val missing = PcGameLibrary.missingComponents(
            game, emptyMap(), LightEngine.GpuFamily.ADRENO
        )
        assertTrue(missing.any { "Wine" in it })
        assertTrue(missing.any { "FEX" in it })
        assertTrue(missing.any { "DXVK" in it })
        assertTrue(missing.any { "Turnip" in it })

        val full = mapOf(
            "wine" to "/opt/mudif-engine/wine/11.0",
            "box64" to "/opt/mudif-engine/box64/0.4.4",
            "dxvk" to "/opt/mudif-engine/dxvk/2.7.1",
            "turnip" to "/opt/mudif-engine/turnip/26.3.2"
        )
        assertTrue(
            PcGameLibrary.missingComponents(game, full, LightEngine.GpuFamily.ADRENO)
                .isEmpty()
        )
    }

    @Test
    fun launchCommandCarriesRealPathsEnvAndLog() {
        val game = PcGameLibrary.Game(
            id = "gta-like", name = "Heavy", dirName = "gta-like",
            exeRelativePath = "bin/Heavy.exe", arch = LightEngine.CpuArch.X86_64,
            graphics = LightEngine.GraphicsApi.DIRECT3D11,
            sizeBytes = 60L * 1024 * 1024 * 1024,
            exeSha256 = "c".repeat(64), importedAtMs = 0
        )
        val installed = mapOf(
            "wine" to "/opt/mudif-engine/wine/11.0",
            "fex" to "/opt/mudif-engine/fex/2612.1",
            "dxvk" to "/opt/mudif-engine/dxvk/2.7.1",
            "turnip" to "/opt/mudif-engine/turnip/26.3.2"
        )
        val cmd = PcGameLibrary.launchCommand(
            game, installed, LightEngine.GpuFamily.ADRENO, "Nova 9", 8192
        )
        assertTrue("wine '/root/Games/PC/gta-like/bin/Heavy.exe'" in cmd)
        assertTrue("WINEPREFIX='/root/.mudif-wine-gta-like'" in cmd)
        assertTrue("WINEDLLPATH=" in cmd && "dxvk/2.7.1/x64" in cmd)
        assertTrue("VK_ICD_FILENAMES=" in cmd && "freedreno_icd.json" in cmd)
        assertTrue(".mudif-pc-gta-like.log" in cmd)
        assertTrue(".mudif-pc-gta-like.pid" in cmd)
        assertTrue("MUDIF_RENDER_SCALE" in cmd)
        val stop = PcGameLibrary.stopCommand(game)
        assertTrue("wineserver -k" in stop)
    }

    @Test
    fun realCoverExtractedWithPriorityAndNoCoverIsHonest() {
        val dir = tempDir()
        File(dir, "game.exe").writeBytes(peBytes(0x8664, listOf("d3d11.dll")))
        File(dir, "logo.png").writeBytes(ByteArray(60_000) { 1 })
        File(dir, "assets").mkdirs()
        val coverBytes = ByteArray(80_000) { 2 }
        File(dir, "assets/cover.jpg").writeBytes(coverBytes)
        val cover = GameCover.extract(dir, "game.exe")!!
        assertEquals(".mudif-cover.jpg", cover.relativePath)
        assertTrue(cover.source.contains("cover.jpg"))
        assertTrue(File(dir, cover.relativePath).readBytes().contentEquals(coverBytes))

        val bare = tempDir()
        File(bare, "game.exe").writeBytes(peBytes(0x8664, emptyList()))
        assertEquals(null, GameCover.extract(bare, "game.exe"))
    }
}
