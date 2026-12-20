package com.bolm.mudif.engine

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zstd and TAR.ZST extraction (clean-room Mudif code, MIT).
 *
 * Engine: Apache Commons Compress 1.26.1 (Apache-2.0, already a
 * Mudif dependency) whose ZstdCompressorInputStream needs the
 * zstd-jni runtime at execution time: com.github.luben:zstd-jni
 * 1.6.0-2, BSD-2-Clause bindings + BSD-3-Clause native Zstd.
 * The published AAR (minSdk 21) was verified to carry
 * jni/arm64-v8a and jni/x86_64 natives; see LICENSE-EVIDENCE.md.
 * Without that dependency this code compiles but throws at
 * runtime, so the dependency and this file land together or
 * not at all. Zstd frames carry their own content checksum when
 * the producer wrote one; a corrupt frame fails the read.
 */
object ZstdArchiveSupport {

    data class Result(val files: Int, val bytes: Long, val tar: Boolean)

    class ZstdException(message: String) : Exception(message)

    /** True when the decompressed head is a ustar TAR header. */
    fun looksLikeTar(file: File): Boolean = try {
        openZstd(file).use { input ->
            val block = ByteArray(512)
            var read = 0
            while (read < 512) {
                val n = input.read(block, read, 512 - read)
                if (n < 0) break
                read += n
            }
            read >= 262 &&
                String(block, 257, 5, Charsets.US_ASCII) == "ustar"
        }
    } catch (_: Exception) {
        false
    }

    fun extract(
        archive: File,
        destDir: File,
        limits: ArchiveSafety.Limits = ArchiveSafety.Limits(),
        cancel: AtomicBoolean = AtomicBoolean(false),
        onProgress: (bytesDone: Long, entry: String) -> Unit = { _, _ -> }
    ): Result =
        if (looksLikeTar(archive)) {
            extractTar(archive, destDir, limits, cancel, onProgress)
        } else {
            extractSingle(archive, destDir, limits, cancel, onProgress)
        }

    private fun openZstd(file: File): InputStream =
        ZstdCompressorInputStream(
            BufferedInputStream(FileInputStream(file))
        )

    private fun extractSingle(
        archive: File,
        destDir: File,
        limits: ArchiveSafety.Limits,
        cancel: AtomicBoolean,
        onProgress: (Long, String) -> Unit
    ): Result {
        val name = archive.name
            .removeSuffix(".zst").removeSuffix(".zstd")
            .ifBlank { "output" }
        val target = ArchiveSafety.safeTarget(destDir, name, limits)
        val quota = ArchiveSafety.Quota(limits)
        quota.addEntry(0)
        var bytes = 0L
        openZstd(archive).use { input ->
            target.parentFile?.mkdirs()
            target.outputStream().use { out ->
                val buf = ByteArray(65536)
                while (true) {
                    if (cancel.get()) throw ZstdException("تلغى الفك")
                    val n = input.read(buf)
                    if (n < 0) break
                    quota.addStreamedBytes(n.toLong())
                    out.write(buf, 0, n)
                    bytes += n
                    onProgress(bytes, name)
                }
            }
        }
        return Result(files = 1, bytes = bytes, tar = false)
    }

    private fun extractTar(
        archive: File,
        destDir: File,
        limits: ArchiveSafety.Limits,
        cancel: AtomicBoolean,
        onProgress: (Long, String) -> Unit
    ): Result {
        val quota = ArchiveSafety.Quota(limits)
        var files = 0
        var bytes = 0L
        TarArchiveInputStream(openZstd(archive)).use { tar ->
            while (true) {
                if (cancel.get()) throw ZstdException("تلغى الفك")
                val entry = tar.nextEntry ?: break
                val target =
                    ArchiveSafety.safeTarget(destDir, entry.name, limits)
                if (entry.isSymbolicLink || entry.isLink) {
                    throw ZstdException(
                        "رابط خطير في TAR.ZST: ${entry.name}"
                    )
                }
                if (entry.isDirectory) {
                    quota.addEntry(0)
                    target.mkdirs()
                    continue
                }
                quota.addEntry(entry.size.coerceAtLeast(0))
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = tar.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        bytes += n
                    }
                }
                files++
                onProgress(bytes, entry.name)
            }
        }
        return Result(files = files, bytes = bytes, tar = true)
    }
}
