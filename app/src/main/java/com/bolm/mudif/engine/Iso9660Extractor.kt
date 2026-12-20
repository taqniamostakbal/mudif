package com.bolm.mudif.engine

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ISO9660 extraction, clean-room original implementation (MIT,
 * no third-party code). Reads the Primary Volume Descriptor and,
 * when present, a Joliet Supplementary Volume Descriptor
 * (UCS-2BE names, preferred for real filenames). Rock Ridge
 * system-use entries are not interpreted: a Rock-Ridge-only disc
 * extracts with its ISO9660/Joliet names, never invented ones.
 * UDF-only images (NSR02/NSR03, no ISO9660 PVD) are named
 * unsupported instead of being half-read.
 *
 * Safety: every name goes through [ArchiveSafety.safeTarget],
 * directory extents are visited once (cycle = corrupt image),
 * multi-extent files are assembled in order, interleaved files
 * are rejected by name, entry/byte quotas and cancel apply.
 */
object Iso9660Extractor {

    private const val SECTOR = 2048L
    private const val FIRST_VD_SECTOR = 16L
    private const val MAX_VD_SECTORS = 256L

    data class Result(val files: Int, val bytes: Long, val joliet: Boolean)

    class IsoException(message: String) : Exception(message)

    private data class DirRecord(
        val extent: Long,
        val size: Long,
        val isDirectory: Boolean,
        val multiExtent: Boolean,
        val interleaved: Boolean,
        val name: String
    )

    private class Volume(
        val rootExtent: Long,
        val rootSize: Long,
        val joliet: Boolean
    )

    fun isIso9660(file: File): Boolean = try {
        readVolume(file) != null
    } catch (_: Exception) {
        false
    }

    fun extract(
        iso: File,
        destDir: File,
        limits: ArchiveSafety.Limits = ArchiveSafety.Limits(),
        cancel: AtomicBoolean = AtomicBoolean(false),
        onProgress: (bytesDone: Long, entry: String) -> Unit = { _, _ -> }
    ): Result {
        val volume = readVolume(iso)
            ?: throw IsoException(
                "ليست صورة ISO9660 (UDF فقط غير مدعوم بعد)"
            )
        ArchiveSafety.requireSpace(destDir, minOf(iso.length(), limits.maxTotalBytes))
        val quota = ArchiveSafety.Quota(limits)
        val visitedDirs = HashSet<Long>()
        val seenPaths = HashSet<String>()
        var files = 0
        var bytes = 0L

        RandomAccessFile(iso, "r").use { raf ->
            fun walk(extent: Long, size: Long, prefix: String, depth: Int) {
                if (depth > limits.maxDepth) {
                    throw IsoException("مجلدات ISO أعمق من الحد")
                }
                if (!visitedDirs.add(extent)) {
                    throw IsoException("دورة في مجلدات ISO: صورة تالفة")
                }
                val records = readDirectory(raf, extent, size, volume.joliet)
                var i = 0
                while (i < records.size) {
                    if (cancel.get()) throw IsoException("تلغى الفك")
                    val first = records[i]
                    // Assemble multi-extent runs of the same name.
                    val parts = mutableListOf(first)
                    while (parts.last().multiExtent) {
                        i++
                        if (i >= records.size ||
                            records[i].name != first.name ||
                            records[i].isDirectory
                        ) {
                            throw IsoException(
                                "multi-extent ناقص في ISO: ${first.name}"
                            )
                        }
                        parts.add(records[i])
                    }
                    i++
                    if (first.name == "." || first.name == "..") continue
                    val rel = if (prefix.isEmpty()) {
                        first.name
                    } else {
                        "$prefix/${first.name}"
                    }
                    if (!seenPaths.add(rel.lowercase())) {
                        throw IsoException("اسم مكرر في ISO: $rel")
                    }
                    val target = ArchiveSafety.safeTarget(destDir, rel, limits)
                    if (first.isDirectory) {
                        quota.addEntry(0)
                        target.mkdirs()
                        walk(first.extent, first.size, rel, depth + 1)
                    } else {
                        if (parts.any { it.interleaved }) {
                            throw IsoException(
                                "ملف ISO متداخل interleaved غير مدعوم: $rel"
                            )
                        }
                        val total = parts.sumOf { it.size }
                        quota.addEntry(total)
                        target.parentFile?.mkdirs()
                        target.outputStream().use { out ->
                            val buf = ByteArray(65536)
                            for (part in parts) {
                                var remaining = part.size
                                raf.seek(part.extent * SECTOR)
                                while (remaining > 0) {
                                    if (cancel.get()) {
                                        throw IsoException("تلغى الفك")
                                    }
                                    val want = minOf(
                                        buf.size.toLong(), remaining
                                    ).toInt()
                                    val n = raf.read(buf, 0, want)
                                    if (n < 0) {
                                        throw IsoException(
                                            "ISO مقطوعة أثناء قراءة: $rel"
                                        )
                                    }
                                    out.write(buf, 0, n)
                                    remaining -= n
                                    bytes += n
                                }
                            }
                        }
                        files++
                        onProgress(bytes, rel)
                    }
                }
            }
            walk(volume.rootExtent, volume.rootSize, "", 0)
        }
        return Result(files, bytes, volume.joliet)
    }

    /** PVD, or Joliet SVD when present; null = not ISO9660. */
    private fun readVolume(file: File): Volume? {
        if (file.length() < (FIRST_VD_SECTOR + 1) * SECTOR) return null
        RandomAccessFile(file, "r").use { raf ->
            var pvd: Volume? = null
            var joliet: Volume? = null
            var sector = FIRST_VD_SECTOR
            while (sector < FIRST_VD_SECTOR + MAX_VD_SECTORS) {
                val offset = sector * SECTOR
                if (offset + SECTOR > file.length()) break
                val vd = ByteArray(SECTOR.toInt())
                raf.seek(offset)
                raf.readFully(vd)
                val id = String(vd, 1, 5, Charsets.US_ASCII)
                if (id != "CD001") break
                val type = vd[0].toInt() and 0xFF
                if (type == 255) break
                if (type == 1 || type == 2) {
                    val root = parseRecord(vd, 156, jolietNames = false)
                    if (root != null) {
                        val escape = String(vd, 88, 3, Charsets.US_ASCII)
                        val isJoliet = type == 2 &&
                            (escape == "%/@" || escape == "%/C" ||
                                escape == "%/E")
                        if (isJoliet) {
                            joliet = Volume(root.extent, root.size, true)
                        } else if (type == 1) {
                            pvd = Volume(root.extent, root.size, false)
                        }
                    }
                }
                sector++
            }
            return joliet ?: pvd
        }
    }

    private fun readDirectory(
        raf: RandomAccessFile,
        extent: Long,
        size: Long,
        jolietNames: Boolean
    ): List<DirRecord> {
        if (size < 0 || size > 256L * 1024 * 1024) {
            throw IsoException("حجم مجلد ISO غير معقول: $size")
        }
        val data = ByteArray(size.toInt())
        raf.seek(extent * SECTOR)
        raf.readFully(data)
        val out = mutableListOf<DirRecord>()
        var pos = 0
        while (pos < data.size) {
            val len = data[pos].toInt() and 0xFF
            if (len == 0) {
                // Padding to the next sector boundary.
                val next = ((pos / SECTOR.toInt()) + 1) * SECTOR.toInt()
                if (next <= pos) break
                pos = next
                continue
            }
            if (len < 34 || pos + len > data.size) {
                throw IsoException("سجل مجلد ISO تالف")
            }
            parseRecord(data, pos, jolietNames)?.let { out.add(it) }
            pos += len
        }
        return out
    }

    private fun parseRecord(
        data: ByteArray,
        off: Int,
        jolietNames: Boolean
    ): DirRecord? {
        val len = data[off].toInt() and 0xFF
        if (len < 34 || off + len > data.size) return null
        val extent = u32le(data, off + 2)
        val size = u32le(data, off + 10)
        val flags = data[off + 25].toInt() and 0xFF
        val unitSize = data[off + 26].toInt() and 0xFF
        val gapSize = data[off + 27].toInt() and 0xFF
        val nameLen = data[off + 32].toInt() and 0xFF
        if (33 + nameLen > len) {
            throw IsoException("اسم مدخل ISO أطول من السجل")
        }
        val rawName = data.copyOfRange(off + 33, off + 33 + nameLen)
        val name = when {
            nameLen == 1 && rawName[0].toInt() == 0 -> "."
            nameLen == 1 && rawName[0].toInt() == 1 -> ".."
            jolietNames -> String(rawName, Charsets.UTF_16BE)
            else -> String(rawName, Charsets.US_ASCII)
        }.let { cleanName(it, jolietNames) }
        return DirRecord(
            extent = extent,
            size = size,
            isDirectory = flags and 0x02 != 0,
            multiExtent = flags and 0x80 != 0,
            interleaved = unitSize != 0 || gapSize != 0,
            name = name
        )
    }

    /** Strip the ";1" version suffix and trailing dot of ISO names. */
    private fun cleanName(name: String, joliet: Boolean): String {
        if (name == "." || name == "..") return name
        var clean = name
        val semi = clean.lastIndexOf(';')
        if (semi > 0 && clean.substring(semi + 1).all { it.isDigit() }) {
            clean = clean.substring(0, semi)
        }
        if (!joliet && clean.endsWith(".")) clean = clean.dropLast(1)
        return clean
    }

    private fun u32le(data: ByteArray, off: Int): Long =
        (data[off].toLong() and 0xFF) or
            ((data[off + 1].toLong() and 0xFF) shl 8) or
            ((data[off + 2].toLong() and 0xFF) shl 16) or
            ((data[off + 3].toLong() and 0xFF) shl 24)
}
