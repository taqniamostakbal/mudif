package com.bolm.mudif.engine

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32

/**
 * Real archive extraction (p241 addendum). Format is detected
 * from content magic, never the extension. Supported: ZIP, 7z,
 * TAR, TAR.GZ, TAR.XZ, TAR.ZST, GZ, XZ, Zstd and ISO9660/Joliet.
 * RAR is detected and named unsupported in the Android extractor:
 * JunRAR is non-free for the MIT core, so the lawful route is
 * libarchive/bsdtar in the guest after its presence is proven. Zip-slip and dangerous links are
 * rejected, space is checked before writing, progress is real
 * bytes, cancel is honoured between entries, ZIP CRC is
 * verified, and the archive SHA-256 is returned. Passwords are
 * supplied by the user per extraction and never stored.
 */
object ArchiveExtractor {

    enum class Format(val label: String, val supported: Boolean) {
        ZIP("ZIP", true),
        SEVEN_Z("7z", true),
        TAR("TAR", true),
        TAR_GZ("TAR.GZ", true),
        TAR_XZ("TAR.XZ", true),
        TAR_ZST("TAR.ZST", true),
        GZ("GZ", true),
        XZ("XZ", true),
        RAR("RAR", false),
        ISO("ISO", true),
        ZSTD("Zstd", true),
        UNKNOWN("غير معروف", false)
    }

    data class Result(
        val format: Format,
        val files: Int,
        val bytes: Long,
        val sha256: String,
        val crcVerified: Boolean
    )

    class ArchiveException(message: String) : Exception(message)

    fun detect(file: File): Format {
        val head = ByteArray(265)
        val read = FileInputStream(file).use { it.read(head) }
        if (read <= 0) return Format.UNKNOWN
        fun starts(vararg bytes: Int): Boolean =
            bytes.indices.all { read > it && head[it] == bytes[it].toByte() }
        return when {
            starts(0x50, 0x4B, 0x03, 0x04) ||
                starts(0x50, 0x4B, 0x05, 0x06) ||
                starts(0x50, 0x4B, 0x07, 0x08) -> Format.ZIP
            starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> Format.SEVEN_Z
            starts(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07) -> Format.RAR
            starts(0x28, 0xB5, 0x2F, 0xFD) ->
                if (ZstdArchiveSupport.looksLikeTar(file)) {
                    Format.TAR_ZST
                } else {
                    Format.ZSTD
                }
            starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> {
                if (looksLikeTarAfter(file, Format.XZ)) {
                    Format.TAR_XZ
                } else {
                    Format.XZ
                }
            }
            starts(0x1F, 0x8B) -> {
                if (looksLikeTarAfter(file, Format.GZ)) {
                    Format.TAR_GZ
                } else {
                    Format.GZ
                }
            }
            read > 262 &&
                String(head, 257, 5, Charsets.US_ASCII) == "ustar" ->
                Format.TAR
            isIso9660(file) -> Format.ISO
            else -> Format.UNKNOWN
        }
    }

    private fun isIso9660(file: File): Boolean = try {
        FileInputStream(file).use { input ->
            val skip = 32769L
            var skipped = 0L
            while (skipped < skip) {
                val n = input.skip(skip - skipped)
                if (n <= 0) break
                skipped += n
            }
            val magic = ByteArray(5)
            input.read(magic) == 5 &&
                String(magic, Charsets.US_ASCII) == "CD001"
        }
    } catch (_: Exception) {
        false
    }

    private fun looksLikeTarAfter(file: File, kind: Format): Boolean =
        try {
            val raw = BufferedInputStream(FileInputStream(file))
            val stream: InputStream = when (kind) {
                Format.GZ -> GzipCompressorInputStream(raw)
                else -> XZCompressorInputStream(raw)
            }
            stream.use {
                val block = ByteArray(512)
                var read = 0
                while (read < 512) {
                    val n = it.read(block, read, 512 - read)
                    if (n < 0) break
                    read += n
                }
                read >= 262 &&
                    String(block, 257, 5, Charsets.US_ASCII) == "ustar"
            }
        } catch (_: Exception) {
            false
        }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Safe target inside dest; shared ArchiveSafety checks. */
    fun safeTarget(destDir: File, entryName: String): File =
        try {
            ArchiveSafety.safeTarget(destDir, entryName)
        } catch (e: ArchiveSafety.UnsafeArchiveException) {
            throw ArchiveException(e.message ?: "مسار خطير في الأرشيف")
        }

    fun extract(
        archive: File,
        destDir: File,
        password: CharArray? = null,
        cancel: AtomicBoolean = AtomicBoolean(false),
        onProgress: (bytesDone: Long, entry: String) -> Unit = { _, _ -> }
    ): Result {
        val format = detect(archive)
        if (!format.supported) {
            throw ArchiveException(
                if (format == Format.RAR) {
                    "RAR مكشوف لكن غير مدعوم داخل التطبيق: " +
                        "الطريق القانوني هو bsdtar داخل الضيف " +
                        "بعد إثبات وجوده. " + RarGuestBridge.limitsAr
                } else {
                    "صيغة ${format.label} مكشوفة لكن غير مدعومة بعد في مضيف"
                }
            )
        }
        destDir.mkdirs()
        val free = destDir.usableSpace
        if (free in 1 until archive.length()) {
            throw ArchiveException(
                "مساحة غير كافية: خاص على الأقل حجم الأرشيف"
            )
        }
        val hash = sha256(archive)
        var files = 0
        var bytes = 0L
        var crcOk = false
        when (format) {
            Format.ZIP -> {
                // commons-compress cannot decrypt ZIP; encrypted
                // entries are named, never silently failed.
                ZipFile.builder().setFile(archive).get().use { zip ->
                    val entries = zip.entries
                    while (entries.hasMoreElements()) {
                        if (cancel.get()) {
                            throw ArchiveException("تلغى الفك")
                        }
                        val entry = entries.nextElement()
                        if (entry.generalPurposeBit.usesEncryption()) {
                            throw ArchiveException(
                                "ZIP مشفر بكلمة سر: غير مدعوم بعد"
                            )
                        }
                        val target = safeTarget(destDir, entry.name)
                        if (entry.isDirectory) {
                            target.mkdirs()
                            continue
                        }
                        if (entry.isUnixSymlink) {
                            throw ArchiveException(
                                "رابط رمزي خطير: ${entry.name}"
                            )
                        }
                        target.parentFile?.mkdirs()
                        val crc = CRC32()
                        zip.getInputStream(entry).use { input ->
                            target.outputStream().use { out ->
                                val buf = ByteArray(65536)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    crc.update(buf, 0, n)
                                    bytes += n
                                }
                            }
                        }
                        if (entry.crc >= 0 && crc.value != entry.crc) {
                            throw ArchiveException(
                                "CRC ما تطابقش: ${entry.name}"
                            )
                        }
                        files++
                        onProgress(bytes, entry.name)
                    }
                    crcOk = true
                }
            }
            Format.SEVEN_Z -> {
                val builder = SevenZFile.builder().setFile(archive)
                if (password != null) builder.setPassword(password)
                builder.get().use { seven ->
                    while (true) {
                        if (cancel.get()) {
                            throw ArchiveException("تلغى الفك")
                        }
                        val entry = seven.nextEntry ?: break
                        val target = safeTarget(destDir, entry.name)
                        if (entry.isDirectory) {
                            target.mkdirs()
                            continue
                        }
                        target.parentFile?.mkdirs()
                        target.outputStream().use { out ->
                            val buf = ByteArray(65536)
                            while (true) {
                                val n = seven.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                bytes += n
                            }
                        }
                        files++
                        onProgress(bytes, entry.name)
                    }
                }
            }
            Format.TAR, Format.TAR_GZ, Format.TAR_XZ -> {
                val raw = BufferedInputStream(FileInputStream(archive))
                val stream: InputStream = when (format) {
                    Format.TAR_GZ -> GzipCompressorInputStream(raw)
                    Format.TAR_XZ -> XZCompressorInputStream(raw)
                    else -> raw
                }
                TarArchiveInputStream(stream).use { tar ->
                    while (true) {
                        if (cancel.get()) {
                            throw ArchiveException("تلغى الفك")
                        }
                        val entry = tar.nextEntry ?: break
                        val target = safeTarget(destDir, entry.name)
                        if (entry.isSymbolicLink || entry.isLink) {
                            throw ArchiveException(
                                "رابط خطير في TAR: ${entry.name}"
                            )
                        }
                        if (entry.isDirectory) {
                            target.mkdirs()
                            continue
                        }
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
            }
            Format.GZ, Format.XZ -> {
                val raw = BufferedInputStream(FileInputStream(archive))
                val stream: InputStream = if (format == Format.GZ) {
                    GzipCompressorInputStream(raw)
                } else {
                    XZCompressorInputStream(raw)
                }
                val name = archive.name
                    .removeSuffix(".gz").removeSuffix(".xz")
                    .ifBlank { "output" }
                val target = safeTarget(destDir, name)
                stream.use { input ->
                    target.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            if (cancel.get()) {
                                throw ArchiveException("تلغى الفك")
                            }
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            bytes += n
                            onProgress(bytes, name)
                        }
                    }
                }
                files = 1
            }
            Format.ISO -> {
                val r = Iso9660Extractor.extract(
                    archive, destDir,
                    cancel = cancel, onProgress = onProgress
                )
                files = r.files
                bytes = r.bytes
            }
            Format.ZSTD, Format.TAR_ZST -> {
                val r = ZstdArchiveSupport.extract(
                    archive, destDir,
                    cancel = cancel, onProgress = onProgress
                )
                files = r.files
                bytes = r.bytes
            }
            else -> throw ArchiveException("صيغة غير مدعومة")
        }
        return Result(format, files, bytes, hash, crcOk)
    }
}
