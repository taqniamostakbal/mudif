package com.bolm.mudif.engine

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveExtractorTest {

    private fun tempDir(): File =
        Files.createTempDirectory("archive-test").toFile()

    @Test
    fun zipExtractsWithCrcAndHash() {
        val dir = tempDir()
        try {
            val zip = File(dir, "game.bin")
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("game/readme.txt"))
                out.write("hello".toByteArray())
                out.closeEntry()
            }
            assertEquals(
                ArchiveExtractor.Format.ZIP,
                ArchiveExtractor.detect(zip)
            )
            val dest = File(dir, "out")
            val result = ArchiveExtractor.extract(zip, dest)
            assertEquals(1, result.files)
            assertTrue(result.crcVerified)
            assertEquals(64, result.sha256.length)
            assertEquals(
                "hello",
                File(dest, "game/readme.txt").readText()
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun zipSlipRejected() {
        val dir = tempDir()
        try {
            val zip = File(dir, "evil.zip")
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("../evil.txt"))
                out.write(1)
                out.closeEntry()
            }
            try {
                ArchiveExtractor.extract(zip, File(dir, "out"))
                fail("zip-slip must be rejected")
            } catch (e: ArchiveExtractor.ArchiveException) {
                assertTrue(e.message!!.contains("خطير"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tarGzAndTarXzAndSevenZExtract() {
        val dir = tempDir()
        try {
            fun tarFile(name: String, wrap: (java.io.OutputStream) ->
                java.io.OutputStream): File {
                val file = File(dir, name)
                TarArchiveOutputStream(wrap(file.outputStream()))
                    .use { tar ->
                        val data = "data".toByteArray()
                        val entry = TarArchiveEntry("a.txt")
                        entry.size = data.size.toLong()
                        tar.putArchiveEntry(entry)
                        tar.write(data)
                        tar.closeArchiveEntry()
                    }
                return file
            }
            val tgz = tarFile("a.tgz") { GzipCompressorOutputStream(it) }
            assertEquals(
                ArchiveExtractor.Format.TAR_GZ,
                ArchiveExtractor.detect(tgz)
            )
            assertEquals(
                1, ArchiveExtractor.extract(tgz, File(dir, "o1")).files
            )
            val txz = tarFile("a.txz") { XZCompressorOutputStream(it) }
            assertEquals(
                ArchiveExtractor.Format.TAR_XZ,
                ArchiveExtractor.detect(txz)
            )
            assertEquals(
                1, ArchiveExtractor.extract(txz, File(dir, "o2")).files
            )
            val seven = File(dir, "a.7z")
            SevenZOutputFile(seven).use { out ->
                val entry = SevenZArchiveEntry()
                entry.name = "b.txt"
                entry.size = 4
                out.putArchiveEntry(entry)
                out.write("data".toByteArray())
                out.closeArchiveEntry()
            }
            assertEquals(
                ArchiveExtractor.Format.SEVEN_Z,
                ArchiveExtractor.detect(seven)
            )
            assertEquals(
                1,
                ArchiveExtractor.extract(seven, File(dir, "o3")).files
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rarUnsupportedIsoZstdSupported() {
        val dir = tempDir()
        try {
            val rar = File(dir, "a.rar")
            rar.writeBytes(
                byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01)
            )
            assertEquals(
                ArchiveExtractor.Format.RAR,
                ArchiveExtractor.detect(rar)
            )
            val zstd = File(dir, "a.zst")
            zstd.writeBytes(byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte()))
            assertEquals(
                ArchiveExtractor.Format.ZSTD,
                ArchiveExtractor.detect(zstd)
            )
            val iso = File(dir, "a.iso")
            val bytes = ByteArray(40000)
            "CD001".toByteArray().copyInto(bytes, 32769)
            iso.writeBytes(bytes)
            assertEquals(
                ArchiveExtractor.Format.ISO,
                ArchiveExtractor.detect(iso)
            )
            assertTrue(ArchiveExtractor.Format.ISO.supported)
            assertTrue(ArchiveExtractor.Format.ZSTD.supported)
            try {
                ArchiveExtractor.extract(rar, File(dir, "out"))
                fail("RAR must be named unsupported")
            } catch (e: ArchiveExtractor.ArchiveException) {
                assertTrue(e.message!!.contains("غير مدعوم"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun emulatorDetectionAndFailureReason() {
        val dir = tempDir()
        try {
            val wbfs = File(dir, "game.iso")
            val bytes = ByteArray(1024)
            "WBFS".toByteArray().copyInto(bytes, 0)
            wbfs.writeBytes(bytes)
            val detection = EmulatorEngine.detect(wbfs)
            assertEquals(
                ConsoleLibrary.Platform.WII, detection.platform
            )
            val blocked = EmulatorEngine.plan(
                detection, wbfs.absolutePath,
                emulatorInstalled = false,
                biosOrKeysPresent = true, perfMode = "AUTO"
            )
            assertEquals("", blocked!!.command)
            assertTrue(blocked.blockerAr.contains("غير مثبت"))
            assertEquals(
                "BIOS ناقص أو غير صالح",
                EmulatorEngine.failureReason("missing bios file", 1)
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
