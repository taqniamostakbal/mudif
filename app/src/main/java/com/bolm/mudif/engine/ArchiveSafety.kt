package com.bolm.mudif.engine

import java.io.File
import java.nio.file.Files

/**
 * Shared extraction safety for every archive format (clean-room,
 * original Mudif code, MIT). One place owns: path traversal,
 * absolute paths, symlink parents, entry/byte quotas. Format
 * extractors must not re-implement weaker checks of their own.
 */
object ArchiveSafety {

    data class Limits(
        val maxEntries: Int = 100_000,
        val maxTotalBytes: Long = 32L * 1024 * 1024 * 1024,
        val maxEntryBytes: Long = 16L * 1024 * 1024 * 1024,
        val maxDepth: Int = 64,
        val maxNameLength: Int = 255
    )

    class UnsafeArchiveException(message: String) : Exception(message)

    /** Running quota counter; call before writing each entry. */
    class Quota(private val limits: Limits) {
        var entries: Int = 0
            private set
        var totalBytes: Long = 0
            private set

        fun addEntry(sizeBytes: Long) {
            if (sizeBytes < 0) {
                throw UnsafeArchiveException("حجم مدخل سالب في الأرشيف")
            }
            if (sizeBytes > limits.maxEntryBytes) {
                throw UnsafeArchiveException(
                    "مدخل أكبر من الحد المسموح: $sizeBytes"
                )
            }
            entries++
            if (entries > limits.maxEntries) {
                throw UnsafeArchiveException(
                    "عدد المداخل أكبر من الحد: ${limits.maxEntries}"
                )
            }
            totalBytes += sizeBytes
            if (totalBytes > limits.maxTotalBytes) {
                throw UnsafeArchiveException(
                    "الحجم الكلي بعد الفك أكبر من الحد: " +
                        "${limits.maxTotalBytes}"
                )
            }
        }

        /** For streaming formats whose entry size is unknown upfront. */
        fun addStreamedBytes(n: Long) {
            totalBytes += n
            if (totalBytes > limits.maxTotalBytes) {
                throw UnsafeArchiveException(
                    "الحجم الكلي بعد الفك أكبر من الحد: " +
                        "${limits.maxTotalBytes}"
                )
            }
        }
    }

    /**
     * Resolve [entryName] inside [destDir] or throw. Rejects
     * absolute paths, drive paths, ".." segments, NUL/control
     * characters, over-long segments, and any existing symlink
     * component between destDir and the target (a planted link
     * must not redirect a later entry outside).
     */
    fun safeTarget(
        destDir: File,
        entryName: String,
        limits: Limits = Limits()
    ): File {
        if (entryName.isBlank()) {
            throw UnsafeArchiveException("اسم مدخل فارغ في الأرشيف")
        }
        if (entryName.any { it.code < 0x20 || it.code == 0x7F }) {
            throw UnsafeArchiveException(
                "حروف تحكم في اسم المدخل: $entryName"
            )
        }
        val clean = entryName.replace('\\', '/')
        if (clean.startsWith("/") ||
            Regex("^[A-Za-z]:/").containsMatchIn(clean)
        ) {
            throw UnsafeArchiveException(
                "مسار مطلق خطير في الأرشيف: $entryName"
            )
        }
        val segments = clean.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) {
            throw UnsafeArchiveException("اسم مدخل فارغ في الأرشيف")
        }
        if (segments.size > limits.maxDepth) {
            throw UnsafeArchiveException(
                "مسار أعمق من الحد: $entryName"
            )
        }
        for (seg in segments) {
            if (seg == "..") {
                throw UnsafeArchiveException(
                    "مسار خطير في الأرشيف: $entryName"
                )
            }
            if (seg.length > limits.maxNameLength) {
                throw UnsafeArchiveException(
                    "اسم مدخل أطول من الحد: $entryName"
                )
            }
        }
        destDir.mkdirs()
        val destCanon = destDir.canonicalFile
        var current = destCanon
        for (seg in segments) {
            current = File(current, seg)
            if (Files.isSymbolicLink(current.toPath())) {
                throw UnsafeArchiveException(
                    "رابط رمزي في مسار الوجهة: $entryName"
                )
            }
        }
        val canon = current.canonicalPath
        if (canon != destCanon.path &&
            !canon.startsWith(destCanon.path + File.separator)
        ) {
            throw UnsafeArchiveException(
                "مسار خارج الوجهة: $entryName"
            )
        }
        return current
    }

    /** Reject if the destination volume cannot hold [neededBytes]. */
    fun requireSpace(destDir: File, neededBytes: Long) {
        destDir.mkdirs()
        val free = destDir.usableSpace
        if (free in 1 until neededBytes) {
            throw UnsafeArchiveException(
                "مساحة غير كافية: خاص $neededBytes بايت، " +
                    "المتاح $free"
            )
        }
    }
}
