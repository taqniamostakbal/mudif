package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream

class ComponentManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Minimal ustar writer for a lawful local fixture archive. */
    private fun tarGz(files: Map<String, String>): File {
        val archive = tmp.newFile("fixture-${System.nanoTime()}.tar.gz")
        GZIPOutputStream(FileOutputStream(archive)).use { gz ->
            for ((path, content) in files) {
                val data = content.toByteArray()
                val header = ByteArray(512)
                fun put(offset: Int, text: String) {
                    text.toByteArray().copyInto(header, offset)
                }
                put(0, path)
                put(100, "0000644\u0000")
                put(108, "0000000\u0000")
                put(116, "0000000\u0000")
                put(124, "%011o\u0000".format(data.size))
                put(136, "%011o\u0000".format(0))
                for (i in 148 until 156) header[i] = ' '.code.toByte()
                header[156] = '0'.code.toByte()
                put(257, "ustar\u0000")
                val checksum = header.sumOf { it.toInt() and 0xFF }
                put(148, "%06o\u0000 ".format(checksum))
                gz.write(header)
                gz.write(data)
                val pad = (512 - data.size % 512) % 512
                gz.write(ByteArray(pad))
            }
            gz.write(ByteArray(1024))
        }
        return archive
    }

    private fun entry(version: String, archive: File, sha: String = ComponentManager.sha256(archive)) =
        EngineComponents.Entry(
            id = "dxvk", name = "DXVK", version = version, license = "Zlib",
            arch = "test", gpuRoute = "test",
            availability = EngineComponents.Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/doitsujin/dxvk",
            downloadUrl = "https://github.com/doitsujin/dxvk/releases/download/v$version/dxvk-$version.tar.gz",
            sha256 = sha, sizeBytes = archive.length(),
            archiveKind = EngineComponents.ArchiveKind.TAR_GZ,
            requiredFiles = listOf("x64/d3d11.dll")
        )

    private fun manager(root: File, archive: File) = ComponentManager(
        root,
        downloader = { _, dest, onBytes ->
            archive.copyTo(dest, overwrite = true)
            onBytes(dest.length())
        }
    )

    @Test fun `install verifies hash activates and reports installed`() {
        val root = tmp.newFolder("root")
        val archive = tarGz(mapOf("dxvk-1.0/x64/d3d11.dll" to "dll-bytes"))
        val mgr = manager(root, archive)
        val e = entry("1.0", archive)
        assertEquals(EngineComponents.State.NOT_INSTALLED, mgr.state(e))
        mgr.install(e)
        assertEquals(EngineComponents.State.INSTALLED, mgr.state(e))
        assertEquals("/opt/mudif-engine/dxvk/1.0", mgr.guestPath("dxvk"))
        assertTrue(File(root, "dxvk/1.0/x64/d3d11.dll").isFile)
    }

    @Test fun `hash mismatch is rejected and nothing activates`() {
        val root = tmp.newFolder("root")
        val archive = tarGz(mapOf("dxvk-1.0/x64/d3d11.dll" to "dll-bytes"))
        val mgr = manager(root, archive)
        val e = entry("1.0", archive, sha = "0".repeat(64))
        try {
            mgr.install(e)
            fail("expected sha256 rejection")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.startsWith("sha256-mismatch"))
        }
        assertEquals(EngineComponents.State.NOT_INSTALLED, mgr.state(e))
        assertNull(mgr.guestPath("dxvk"))
    }

    @Test fun `second version installs then rollback returns to first`() {
        val root = tmp.newFolder("root")
        val a1 = tarGz(mapOf("dxvk-1.0/x64/d3d11.dll" to "v1"))
        val a2 = tarGz(mapOf("dxvk-2.0/x64/d3d11.dll" to "v2-longer"))
        manager(root, a1).install(entry("1.0", a1))
        val mgr = manager(root, a2)
        mgr.install(entry("2.0", a2))
        assertEquals("2.0", mgr.status("dxvk").activeVersion)
        assertEquals("1.0", mgr.rollback("dxvk"))
        assertEquals("1.0", mgr.status("dxvk").activeVersion)
        assertEquals(EngineComponents.State.INSTALLED, mgr.state(entry("1.0", a1)))
    }

    @Test fun `missing file after install reads broken and remove clears`() {
        val root = tmp.newFolder("root")
        val archive = tarGz(mapOf("dxvk-1.0/x64/d3d11.dll" to "dll"))
        val mgr = manager(root, archive)
        val e = entry("1.0", archive)
        mgr.install(e)
        File(root, "dxvk/1.0/x64/d3d11.dll").delete()
        assertEquals(EngineComponents.State.BROKEN, mgr.state(e))
        mgr.remove("dxvk")
        assertEquals(EngineComponents.State.NOT_INSTALLED, mgr.state(e))
        assertNull(mgr.rollback("dxvk"))
    }

    @Test fun `untrusted host and source-required entries cannot install`() {
        val root = tmp.newFolder("root")
        val archive = tarGz(mapOf("dxvk-2.7.1/x64/d3d11.dll" to "dll"))
        val mgr = manager(root, archive)
        val evil = entry("1.0", archive).copy(
            downloadUrl = "https://example.com/dxvk.tar.gz"
        )
        try {
            mgr.install(evil)
            fail("expected untrusted-source rejection")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.startsWith("untrusted-source"))
        }
        val proton = EngineComponents.manifest.first { it.id == "proton" }
        try {
            mgr.install(proton)
            fail("expected not-downloadable rejection")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.startsWith("not-downloadable"))
        }
        assertEquals(EngineComponents.State.SOURCE_REQUIRED, mgr.state(proton))
    }

    @Test fun `manifest pins are complete and honest`() {
        for (e in EngineComponents.manifest) {
            assertTrue(e.sourceUrl.startsWith("https://"))
            assertTrue(e.license.isNotBlank())
            if (e.availability == EngineComponents.Availability.DOWNLOADABLE) {
                assertTrue(e.downloadUrl!!.startsWith("https://github.com/"))
                assertTrue(e.sha256!!.matches(Regex("[0-9a-f]{64}")))
                assertTrue(e.sizeBytes > 0)
                assertTrue(e.requiredFiles.isNotEmpty())
            } else {
                // No fake download for source/vendor entries.
                assertNull(e.downloadUrl)
                assertNull(e.sha256)
            }
        }
        val ids = EngineComponents.manifest.map { it.id }.toSet()
        assertTrue(
            ids.containsAll(
                listOf("dxvk", "vkd3d-proton", "fex", "box64", "wine", "proton", "turnip", "panvk", "mali-vendor")
            )
        )
    }

    @Test fun `light engine uses installed paths and flags missing components`() {
        val nova9 = LightEngine.DeviceProfile(
            deviceKey = "huawei-nova9-adreno642l",
            gpuFamily = LightEngine.GpuFamily.ADRENO,
            gpuModel = "Adreno 642L",
            hasTurnip = true,
            hasVendorVulkan = true,
            ramMb = 8192
        )
        val binary = LightEngine.BinaryProfile(
            "dd", LightEngine.BinaryKind.WINDOWS,
            LightEngine.CpuArch.X86_64, LightEngine.GraphicsApi.DIRECT3D11
        )
        val missing = LightEngine.plan(binary, nova9, components = emptyMap())
        assertTrue("component-missing:dxvk" in missing.warnings)
        assertTrue("component-missing:fex" in missing.warnings)
        assertTrue("component-missing:wine" in missing.warnings)
        assertTrue("component-missing:turnip" in missing.warnings)
        assertEquals(LightEngine.Verdict.EXPERIMENTAL, missing.verdict)

        val installed = LightEngine.plan(
            binary, nova9,
            components = mapOf(
                "dxvk" to "/opt/mudif-engine/dxvk/2.7.1",
                "fex" to "/opt/mudif-engine/fex/2612.1",
                "wine" to "/opt/mudif-engine/wine/11.0",
                "turnip" to "/opt/mudif-engine/turnip/26.3.2"
            )
        )
        assertTrue(installed.warnings.none { it.startsWith("component-missing") })
        assertEquals(
            "/opt/mudif-engine/dxvk/2.7.1/x64:" +
                "/opt/mudif-engine/fex/2612.1/lib/wine/aarch64-windows",
            installed.environment["WINEDLLPATH"]
        )
        assertEquals(
            "/opt/mudif-engine/fex/2612.1/bin:/opt/mudif-engine/wine/11.0/bin",
            installed.environment["MUDIF_PATH_PREFIX"]
        )
        assertEquals(
            "/opt/mudif-engine/turnip/26.3.2/share/vulkan/icd.d/freedreno_icd.json",
            installed.environment["VK_ICD_FILENAMES"]
        )
        assertEquals(
            "d3d11,d3d10core,d3d9,dxgi=n,b",
            installed.environment["WINEDLLOVERRIDES"]
        )
        assertEquals("/opt/mudif-engine/dxvk/2.7.1", installed.environment["MUDIF_DXVK_DIR"])
    }

    @Test fun `stage2 and mesa pins match published assets`() {
        val byId = EngineComponents.manifest.associateBy { it.id }
        assertEquals(5752962L, byId.getValue("fex").sizeBytes)
        assertEquals(
            "faf9b12c4cc27ffb686f78387ffa0c0a4f82a4e48a521309470137733e752965",
            byId.getValue("fex").sha256
        )
        assertTrue("bin/FEX" in byId.getValue("fex").requiredFiles)
        assertEquals(9098412L, byId.getValue("box64").sizeBytes)
        assertEquals(
            "f538b6e3f8bd22b643e8fbc9bf4033a804e06ac54595d18a7f9c51fdce4d4357",
            byId.getValue("box64").sha256
        )
        assertTrue("bin/box64" in byId.getValue("box64").requiredFiles)
        assertEquals(473952020L, byId.getValue("wine").sizeBytes)
        assertEquals(
            "b26d503c9e032f9f6fa481b98a2947b7386f53d19bc1f7ff6f1b8039e7772bb8",
            byId.getValue("wine").sha256
        )
        assertTrue(byId.getValue("wine").noteAr.contains("474 MB"))
        for (id in listOf("fex", "box64", "wine")) {
            assertEquals(
                EngineComponents.Availability.DOWNLOADABLE,
                byId.getValue(id).availability
            )
            assertTrue(
                byId.getValue(id).downloadUrl!!.startsWith(
                    "https://github.com/taqniamostakbal/mudif/releases/download/" +
                        "mudif-engine-components/"
                )
            )
        }
        assertEquals(3337399L, byId.getValue("turnip").sizeBytes)
        assertEquals(
            "aac2af19324e07a47ba02f4cfc787b40d075ac20420f298e8566632c1ead521e",
            byId.getValue("turnip").sha256
        )
        assertTrue(
            "lib/libvulkan_freedreno.so" in byId.getValue("turnip").requiredFiles
        )
        assertTrue(
            "share/vulkan/icd.d/freedreno_icd.json" in
                byId.getValue("turnip").requiredFiles
        )
        assertEquals(5052277L, byId.getValue("panvk").sizeBytes)
        assertEquals(
            "be36e7ca399aea1d3f0d27b24c1d80ee35a8aa95e8a6de708f19775e013ea643",
            byId.getValue("panvk").sha256
        )
        assertTrue(
            "lib/libvulkan_panfrost.so" in byId.getValue("panvk").requiredFiles
        )
        assertTrue(
            "share/vulkan/icd.d/panfrost_icd.json" in
                byId.getValue("panvk").requiredFiles
        )
        for (id in listOf("turnip", "panvk")) {
            assertEquals(
                EngineComponents.Availability.DOWNLOADABLE,
                byId.getValue(id).availability
            )
            assertTrue(
                byId.getValue(id).downloadUrl!!.startsWith(
                    "https://github.com/taqniamostakbal/mudif/releases/download/" +
                        "mudif-engine-components/"
                )
            )
        }
    }

    @Test fun `tar extraction keeps executable bits and safe symlinks`() {
        val root = tmp.newFolder("root-exec")
        val archive = tmp.newFile("exec.tar.gz")
        ProcessBuilder(
            "sh", "-c",
            "d=\$(mktemp -d); mkdir -p \$d/pkg/bin; " +
                "printf '#!/bin/sh\n' > \$d/pkg/bin/tool; chmod 755 \$d/pkg/bin/tool; " +
                "ln -s tool \$d/pkg/bin/tool-link; " +
                "tar -czf " + archive.absolutePath + " -C \$d pkg"
        ).redirectErrorStream(true).start().waitFor()
        val e = EngineComponents.Entry(
            id = "fex", name = "FEX", version = "test", license = "MIT",
            arch = "test", gpuRoute = "test",
            availability = EngineComponents.Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/FEX-Emu/FEX",
            downloadUrl = "https://github.com/taqniamostakbal/mudif/releases/download/x/fex.tar.gz",
            sha256 = ComponentManager.sha256(archive), sizeBytes = archive.length(),
            archiveKind = EngineComponents.ArchiveKind.TAR_GZ,
            requiredFiles = listOf("bin/tool")
        )
        manager(root, archive).install(e)
        assertTrue(File(root, "fex/test/bin/tool").canExecute())
        assertTrue(
            java.nio.file.Files.isSymbolicLink(
                File(root, "fex/test/bin/tool-link").toPath()
            )
        )
    }

    @Test fun `installed guest paths come from disk only`() {
        val root = tmp.newFolder("root-paths")
        val archive = tarGz(mapOf("dxvk-2.7.1/x64/d3d11.dll" to "dll"))
        val mgr = manager(root, archive)
        assertTrue(mgr.installedGuestPaths().isEmpty())
        mgr.install(entry("2.7.1", archive))
        assertEquals(
            mapOf("dxvk" to "/opt/mudif-engine/dxvk/2.7.1"),
            mgr.installedGuestPaths()
        )
    }
}
