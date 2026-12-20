package com.bolm.mudif.engine

import java.io.File

/**
 * Real cover art only, from the imported game's own files.
 * Priority: named cover/hero/header/library/capsule images,
 * then logo/icon images, then the exe's embedded PE icon.
 * Nothing is downloaded and nothing is invented: when the game
 * ships no art, callers show a generic icon and say so.
 */
object GameCover {

    data class Cover(val relativePath: String, val source: String)

    private val imageExts = setOf("png", "jpg", "jpeg", "webp", "bmp", "ico")
    private val nameScores = listOf(
        "cover" to 100, "hero" to 95, "header" to 90,
        "library" to 88, "capsule" to 86, "banner" to 82,
        "keyart" to 80, "poster" to 78, "logo" to 60,
        "icon" to 50, "splash" to 45, "background" to 40
    )

    /** Find, copy to a stable name inside the game dir, return it. */
    fun extract(gameDir: File, exeRelativePath: String): Cover? {
        if (!gameDir.isDirectory) return null
        val exe = File(gameDir, exeRelativePath)
        val candidates = gameDir.walkTopDown()
            .maxDepth(4)
            .filter { it.isFile && it.extension.lowercase() in imageExts }
            .filter { !it.name.startsWith(".mudif-cover") }
            .map { it to score(it, gameDir, exe) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .toList()
        val best = candidates.firstOrNull()?.first
        if (best != null) {
            val ext = best.extension.lowercase()
            val dest = File(gameDir, ".mudif-cover.$ext")
            runCatching {
                best.copyTo(dest, overwrite = true)
                return Cover(dest.name, "image:${best.relativeTo(gameDir).path}")
            }
        }
        // Embedded exe icon as honest fallback.
        if (exe.isFile) {
            val ico = PeIcon.extractIco(exe)
            if (ico != null) {
                val dest = File(gameDir, ".mudif-cover.ico")
                runCatching {
                    dest.writeBytes(ico)
                    return Cover(dest.name, "exe-icon")
                }
            }
        }
        return null
    }

    private fun score(file: File, gameDir: File, exe: File): Int {
        val name = file.nameWithoutExtension.lowercase()
        var score = nameScores.firstOrNull { name.contains(it.first) }?.second ?: 0
        if (score == 0) return 0
        // Prefer art near the exe / root, large enough to be a cover.
        val depth = file.relativeTo(gameDir).path.count { it == File.separatorChar }
        score -= depth * 4
        if (file.parentFile == exe.parentFile) score += 8
        val kb = file.length() / 1024
        score += when {
            kb >= 200 -> 12
            kb >= 50 -> 8
            kb >= 10 -> 4
            kb >= 2 -> 1
            else -> -20
        }
        if (file.extension.equals("ico", true)) score -= 15
        return score
    }
}

/** Minimal PE resource reader: RT_GROUP_ICON + RT_ICON -> .ico. */
object PeIcon {
    fun extractIco(exe: File): ByteArray? = runCatching {
        val bytes = exe.readBytes()
        if (bytes.size < 512 || bytes[0] != 'M'.code.toByte()) return null
        fun u16(o: Int) = (bytes[o].toInt() and 0xFF) or
            ((bytes[o + 1].toInt() and 0xFF) shl 8)
        fun u32(o: Int) = (u16(o)) or (u16(o + 2) shl 16)
        val pe = u32(0x3C)
        if (pe + 24 > bytes.size) return null
        val sections = u16(pe + 6)
        val optSize = u16(pe + 20)
        val opt = pe + 24
        val magic = u16(opt)
        val dirs = opt + if (magic == 0x20B) 112 else 96
        val rsrcRva = u32(dirs + 2 * 8)
        if (rsrcRva == 0) return null
        var rsrcOff = -1
        var sec = opt + optSize
        repeat(sections) {
            val vSize = u32(sec + 8); val vAddr = u32(sec + 12)
            val rawSize = u32(sec + 16); val rawPtr = u32(sec + 20)
            if (rsrcRva in vAddr until vAddr + maxOf(vSize, rawSize)) {
                rsrcOff = rawPtr + (rsrcRva - vAddr)
            }
            sec += 40
        }
        if (rsrcOff < 0) return null

        fun entries(dirOff: Int): List<Pair<Int, Int>> {
            val named = u16(dirOff + 12); val ids = u16(dirOff + 14)
            return (0 until named + ids).map {
                val e = dirOff + 16 + it * 8
                u32(e) to u32(e + 4)
            }
        }
        fun dataOf(entryOff: Int): ByteArray? {
            // entryOff is a data-entry offset inside .rsrc.
            val rva = u32(rsrcOff + entryOff)
            val size = u32(rsrcOff + entryOff + 4)
            var off = -1
            var s2 = opt + optSize
            repeat(sections) {
                val vSize = u32(s2 + 8); val vAddr = u32(s2 + 12)
                val rawSize = u32(s2 + 16); val rawPtr = u32(s2 + 20)
                if (rva in vAddr until vAddr + maxOf(vSize, rawSize)) {
                    off = rawPtr + (rva - vAddr)
                }
                s2 += 40
            }
            if (off < 0 || off + size > bytes.size) return null
            return bytes.copyOfRange(off, off + size)
        }
        fun firstData(typeId: Int): ByteArray? {
            val type = entries(rsrcOff).firstOrNull { it.first == typeId }
                ?: return null
            if (type.second >= 0) return null
            val nameDir = rsrcOff + (type.second and 0x7FFFFFFF)
            val name = entries(nameDir).firstOrNull() ?: return null
            if (name.second >= 0) return null
            val langDir = rsrcOff + (name.second and 0x7FFFFFFF)
            val lang = entries(langDir).firstOrNull() ?: return null
            return dataOf(lang.second and 0x7FFFFFFF)
        }
        fun iconById(id: Int): ByteArray? {
            val type = entries(rsrcOff).firstOrNull { it.first == 3 }
                ?: return null
            if (type.second >= 0) return null
            val nameDir = rsrcOff + (type.second and 0x7FFFFFFF)
            val name = entries(nameDir).firstOrNull { it.first == id }
                ?: return null
            if (name.second >= 0) return null
            val langDir = rsrcOff + (name.second and 0x7FFFFFFF)
            val lang = entries(langDir).firstOrNull() ?: return null
            return dataOf(lang.second and 0x7FFFFFFF)
        }
        val group = firstData(14) ?: return null
        if (group.size < 6) return null
        fun gu16(o: Int) = (group[o].toInt() and 0xFF) or
            ((group[o + 1].toInt() and 0xFF) shl 8)
        val count = gu16(4)
        if (count == 0 || group.size < 6 + count * 14) return null
        // Rebuild ICO: header + entries with real offsets + images.
        val images = mutableListOf<ByteArray>()
        val header = ByteArray(6 + count * 16)
        header[2] = 1; header[4] = count.toByte()
        var offset = header.size
        for (i in 0 until count) {
            val g = 6 + i * 14
            val id = gu16(g + 12)
            val img = iconById(id) ?: return null
            images += img
            val e = 6 + i * 16
            System.arraycopy(group, g, header, e, 12)
            header[e + 12] = (offset and 0xFF).toByte()
            header[e + 13] = ((offset shr 8) and 0xFF).toByte()
            header[e + 14] = ((offset shr 16) and 0xFF).toByte()
            header[e + 15] = ((offset shr 24) and 0xFF).toByte()
            offset += img.size
        }
        var out = header
        images.forEach { out += it }
        out
    }.getOrNull()
}
