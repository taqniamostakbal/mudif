package com.bolm.mudif.engine

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Real component manager for the PC-game engine tranche.
 *
 * Honesty contract:
 * - Only pinned upstream artifacts are downloadable: exact version,
 *   HTTPS URL on an allow-listed official host, exact byte size and
 *   SHA-256 verified BEFORE anything is installed. An entry without
 *   a verified official artifact is SOURCE_BUILD_REQUIRED or
 *   VENDOR_SYSTEM and gets no install action at all.
 * - Install = download to staging, verify size + hash, extract to
 *   staging, verify required files, then atomic rename into
 *   <id>/<version> and atomic active-pointer swap. The previous
 *   version directory is kept, so rollback is a pointer swap back.
 * - State is read from disk every time: NOT_INSTALLED, INSTALLED
 *   (active version, marker + required files present) or BROKEN
 *   (active pointer exists but files are missing). Nothing is
 *   cached in memory and no progress is invented: progress reports
 *   real downloaded bytes against the pinned size.
 *
 * Clean-room: components are upstream projects under their own
 * licences (see each entry), never code or assets copied from
 * DroidDeck, MaliBridge or Winlator.
 */
object EngineComponents {
    enum class Availability { DOWNLOADABLE, SOURCE_BUILD_REQUIRED, VENDOR_SYSTEM }
    enum class ArchiveKind { TAR_GZ, TAR_ZST, NONE }
    enum class State { NOT_INSTALLED, INSTALLED, BROKEN, SOURCE_REQUIRED, VENDOR }

    data class Entry(
        val id: String,
        val name: String,
        val version: String,
        val license: String,
        val arch: String,
        val gpuRoute: String,
        val availability: Availability,
        val sourceUrl: String,
        val downloadUrl: String? = null,
        val sha256: String? = null,
        val sizeBytes: Long = 0,
        val archiveKind: ArchiveKind = ArchiveKind.NONE,
        val requiredFiles: List<String> = emptyList(),
        val noteAr: String = ""
    ) {
        /** Download + extracted tree + staging copy, honest estimate. */
        val requiredSpaceBytes: Long get() = if (sizeBytes > 0) sizeBytes * 3 else 0
    }

    /**
     * Pinned manifest. Hashes and sizes below were computed from the
     * official release artifacts themselves on 2026-12-20, not copied
     * from a secondary page. Entries with no verified official
     * redistributable ARM64/Android artifact stay source-required:
     * inventing a download for them would be a fake component.
     */
    val manifest: List<Entry> = listOf(
        Entry(
            id = "dxvk", name = "DXVK", version = "2.7.1", license = "Zlib",
            arch = "Windows DLLs x86 + x86-64 (Wine)", gpuRoute = "Vulkan 1.3: Turnip / PanVK / vendor",
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/doitsujin/dxvk/releases/tag/v2.7.1",
            downloadUrl = "https://github.com/doitsujin/dxvk/releases/download/v2.7.1/dxvk-2.7.1.tar.gz",
            sha256 = "d85ce7c79f57ecd765aaa1b9e7007cb875e6fde9f6d331df799bce73d513ce87",
            sizeBytes = 10310666, archiveKind = ArchiveKind.TAR_GZ,
            requiredFiles = listOf("x64/d3d11.dll", "x64/dxgi.dll", "x64/d3d9.dll", "x32/d3d11.dll"),
            noteAr = "النسخة المتوافقة مع Adreno 642L وMali-G57: Direct3D 9/10/11 فوق Vulkan 1.3."
        ),
        Entry(
            id = "dxvk", name = "DXVK", version = "3.2.1", license = "Zlib",
            arch = "Windows DLLs x86 + x86-64 (Wine)", gpuRoute = "Vulkan 1.4 + storageBuffer8BitAccess",
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/doitsujin/dxvk/releases/tag/v3.2.1",
            downloadUrl = "https://github.com/doitsujin/dxvk/releases/download/v3.2.1/dxvk-3.2.1.tar.gz",
            sha256 = "18798917339c189a6b310f7f72a52fb85bbffc3b2c947b7934b5d271e522405c",
            sizeBytes = 18671440, archiveKind = ArchiveKind.TAR_GZ,
            requiredFiles = listOf("x64/d3d11.dll", "x64/dxgi.dll", "x64/d3d9.dll", "x32/d3d11.dll"),
            noteAr = "حديثة، لكن Turnip على Adreno 6xx لا يوفر storageBuffer8BitAccess، فقد ترفض البدء على Nova 9."
        ),
        Entry(
            id = "vkd3d-proton", name = "VKD3D-Proton", version = "3.2", license = "LGPL-2.1",
            arch = "Windows DLLs x86 + x86-64 (Wine)", gpuRoute = "Vulkan 1.3: Turnip / PanVK / vendor",
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/HansKristian-Work/vkd3d-proton/releases/tag/v3.2",
            downloadUrl = "https://github.com/HansKristian-Work/vkd3d-proton/releases/download/v3.2/vkd3d-proton-3.2.tar.zst",
            sha256 = "48c7bec7ce0846d045d97998a66a9d1a34bc7643ef6dae75a3cb81e810d08d9b",
            sizeBytes = 5739576, archiveKind = ArchiveKind.TAR_ZST,
            requiredFiles = listOf("x64/d3d12.dll", "x64/d3d12core.dll"),
            noteAr = "Direct3D 12 فوق Vulkan. غير مثبت بعد على Nova 9 ولا A07."
        ),
        Entry(
            id = "fex", name = "FEX", version = "2612.1", license = "MIT",
            arch = "ARM64 Linux (x86/x86-64 translator)", gpuRoute = "CPU route, GPU via Wine/DXVK",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/FEX-Emu/FEX/releases/tag/FEX-2612.1",
            noteAr = "لا يوجد artifact رسمي جاهز. البناء مجهز في CI (build-engine-components)، والتثبيت يفتح بعد تثبيت هاش الـartifact الحقيقي، بلا زر مزيف."
        ),
        Entry(
            id = "box64", name = "Box64", version = "0.4.4", license = "MIT",
            arch = "ARM64 Linux (x86-64 translator)", gpuRoute = "CPU route, GPU via Wine/DXVK",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/ptitSeb/box64/releases/tag/v0.4.4",
            noteAr = "إصدار upstream الرسمي فيه bundles مكتبات x86 فقط. البناء من المصدر مجهز في CI، والتثبيت يفتح بعد تثبيت الهاش الحقيقي."
        ),
        Entry(
            id = "wine", name = "Wine", version = "11.0", license = "LGPL-2.1-or-later",
            arch = "ARM64EC / WOW64 (source)", gpuRoute = "Windows layer, GPU via DXVK/VKD3D",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://dl.winehq.org/wine/source/11.0/",
            noteAr = "ARM64EC موجود في Wine منذ 10.0، لكن لا يوجد binary رسمي جاهز. البناء مجهز في CI، والتثبيت يفتح بعد تثبيت الهاش الحقيقي."
        ),
        Entry(
            id = "proton", name = "Proton", version = "11.0", license = "Mixed, per-component",
            arch = "ARM64 build requires ARM64 build machine", gpuRoute = "Windows layer, GPU via DXVK/VKD3D",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/ValveSoftware/Proton",
            noteAr = "لا يوجد artifact ARM64 رسمي قابل لإعادة التوزيع. استخراج Steam depot ممنوع هنا."
        ),
        Entry(
            id = "turnip", name = "Mesa Turnip", version = "26.3.2", license = "MIT (Mesa)",
            arch = "ARM64 Android (NDK build)", gpuRoute = "Adreno Vulkan (freedreno/kgsl)",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://docs.mesa3d.org/android.html",
            noteAr = "Mesa لا ينشر binary رسمي. البناء glibc ARM64 بـ freedreno/kgsl مجهز في CI. غير مثبت بعد على Nova 9، والتثبيت يفتح بعد تثبيت الهاش."
        ),
        Entry(
            id = "panvk", name = "Mesa PanVK", version = "26.3.2", license = "MIT (Mesa)",
            arch = "ARM64 Android (NDK build)", gpuRoute = "Mali Vulkan (experimental)",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://docs.mesa3d.org/android.html",
            noteAr = "دعم Mali-G57 غير مثبت كـ conformant في upstream، والبناء في CI تجريبي. المسار الآمن لـ A07 هو vendor Vulkan."
        ),
        Entry(
            id = "mali-vendor", name = "Mali vendor Vulkan", version = "system", license = "Vendor",
            arch = "ARM64 Android system driver", gpuRoute = "Mali vendor Vulkan",
            availability = Availability.VENDOR_SYSTEM,
            sourceUrl = "https://developer.arm.com/Tools%20and%20Software/Mali%20GPU%20Driver",
            noteAr = "درايفر النظام نفسه، لا يحمل ولا يثبت من هنا. هو المسار الأول لـ Samsung A07."
        )
    )

    fun entriesFor(id: String): List<Entry> = manifest.filter { it.id == id }
}

class ComponentManager(
    private val root: File,
    private val downloader: (url: String, dest: File, onBytes: (Long) -> Unit) -> Unit = ::downloadHttps,
    private val zstdExtractor: ((archive: File, destDir: File) -> Unit)? = null
) {
    data class Status(
        val activeVersion: String?,
        val installedVersions: List<String>,
        val previousVersion: String?
    )

    companion object {
        const val GUEST_ROOT = "/opt/mudif-engine"

        /** CI that builds the source-required components (stage 1). */
        const val BUILD_WORKFLOW_URL =
            "https://github.com/taqniamostakbal/mudif/actions/workflows/build-engine-components.yml"

        /** Rolling prerelease holding the CI-built component assets. */
        const val COMPONENTS_RELEASE_TAG = "mudif-engine-components"
        private const val MARKER = ".mudif-component"
        private const val ACTIVE = "active.txt"
        private val ALLOWED_HOSTS = setOf("github.com", "dl.winehq.org")
        private val SHA256_RE = Regex("[0-9a-f]{64}")

        /** Default real downloader: HTTPS, redirects, byte progress. */
        fun downloadHttps(url: String, dest: File, onBytes: (Long) -> Unit) {
            var current = url
            var redirects = 0
            while (true) {
                val conn = URL(current).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 30000
                conn.readTimeout = 60000
                conn.setRequestProperty("User-Agent", "Mudif-ComponentManager")
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("redirect without Location")
                    conn.disconnect()
                    if (++redirects > 5) throw IllegalStateException("too many redirects")
                    current = URL(URL(current), loc).toString()
                    continue
                }
                if (code != 200) {
                    conn.disconnect()
                    throw IllegalStateException("HTTP $code")
                }
                conn.inputStream.use { input ->
                    FileOutputStream(dest).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            onBytes(total)
                        }
                    }
                }
                conn.disconnect()
                return
            }
        }

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private fun componentDir(id: String) = File(root, id)
    private fun versionDir(id: String, version: String) = File(componentDir(id), version)
    private fun stagingDir() = File(root, ".staging")

    /** Guest-visible path of the active version, or null. */
    fun guestPath(id: String): String? {
        val active = status(id).activeVersion ?: return null
        return "$GUEST_ROOT/$id/$active"
    }

    /**
     * Guest paths of every component actually installed on disk,
     * keyed by id: the map LightEngine.plan(components=...) eats.
     * Read from disk each call; a component with no active version
     * is absent, never guessed.
     */
    fun installedGuestPaths(): Map<String, String> =
        EngineComponents.manifest.map { it.id }.distinct()
            .mapNotNull { id -> guestPath(id)?.let { id to it } }
            .toMap()

    fun status(id: String): Status {
        val dir = componentDir(id)
        val versions = dir.listFiles()
            ?.filter { it.isDirectory && File(it, MARKER).isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
        val active = try {
            File(dir, ACTIVE).readText().trim().ifEmpty { null }
        } catch (e: Exception) {
            null
        }
        val previous = versions.filter { it != active }.maxOrNull()
        return Status(active, versions, previous)
    }

    fun state(entry: EngineComponents.Entry): EngineComponents.State {
        when (entry.availability) {
            EngineComponents.Availability.SOURCE_BUILD_REQUIRED ->
                return EngineComponents.State.SOURCE_REQUIRED
            EngineComponents.Availability.VENDOR_SYSTEM ->
                return EngineComponents.State.VENDOR
            EngineComponents.Availability.DOWNLOADABLE -> Unit
        }
        val st = status(entry.id)
        if (st.activeVersion != entry.version) return EngineComponents.State.NOT_INSTALLED
        val dir = versionDir(entry.id, entry.version)
        val ok = File(dir, MARKER).isFile &&
            entry.requiredFiles.all { File(dir, it).isFile }
        return if (ok) EngineComponents.State.INSTALLED else EngineComponents.State.BROKEN
    }

    /**
     * Install one pinned entry. Throws with an honest reason on any
     * failure and leaves the previous active version untouched.
     * [onProgress] receives real downloaded bytes; total is the
     * pinned [EngineComponents.Entry.sizeBytes].
     */
    fun install(entry: EngineComponents.Entry, onProgress: (Long) -> Unit = {}) {
        validatePinned(entry)
        root.mkdirs()
        val usable = root.usableSpace
        if (usable in 1 until entry.requiredSpaceBytes) {
            throw IllegalStateException(
                "insufficient-space: need ${entry.requiredSpaceBytes} bytes, free $usable"
            )
        }
        val staging = stagingDir().apply { mkdirs() }
        val archive = File(staging, "${entry.id}-${entry.version}.archive")
        val extractDir = File(staging, "${entry.id}-${entry.version}.extract")
        try {
            archive.delete()
            downloader(entry.downloadUrl!!, archive, onProgress)
            if (archive.length() != entry.sizeBytes) {
                throw IllegalStateException(
                    "size-mismatch: got ${archive.length()}, pinned ${entry.sizeBytes}"
                )
            }
            val digest = sha256(archive)
            if (!digest.equals(entry.sha256, ignoreCase = true)) {
                throw IllegalStateException("sha256-mismatch: got $digest")
            }
            deleteRecursively(extractDir)
            extractDir.mkdirs()
            when (entry.archiveKind) {
                EngineComponents.ArchiveKind.TAR_GZ -> extractTarGz(archive, extractDir)
                EngineComponents.ArchiveKind.TAR_ZST -> {
                    val extractor = zstdExtractor
                        ?: throw IllegalStateException("zstd-extractor-unavailable")
                    extractor(archive, extractDir)
                }
                EngineComponents.ArchiveKind.NONE ->
                    throw IllegalStateException("no-archive-kind")
            }
            flattenSingleTopDir(extractDir)
            val missing = entry.requiredFiles.filter { !File(extractDir, it).isFile }
            if (missing.isNotEmpty()) {
                throw IllegalStateException("missing-required-files: ${missing.joinToString(",")}")
            }
            File(extractDir, MARKER).writeText(
                "id=${entry.id}\nversion=${entry.version}\nsha256=${entry.sha256}\n" +
                    "license=${entry.license}\nsource=${entry.sourceUrl}\n"
            )
            val target = versionDir(entry.id, entry.version)
            target.parentFile?.mkdirs()
            if (target.exists()) deleteRecursively(target)
            if (!extractDir.renameTo(target)) {
                // Same filesystem normally; copy fallback keeps the
                // old active version live until the swap below.
                copyRecursively(extractDir, target)
                deleteRecursively(extractDir)
            }
            writeActive(entry.id, entry.version)
        } finally {
            archive.delete()
            if (extractDir.exists()) deleteRecursively(extractDir)
        }
    }

    /** Pointer swap back to the newest non-active installed version. */
    fun rollback(id: String): String? {
        val previous = status(id).previousVersion ?: return null
        writeActive(id, previous)
        return previous
    }

    fun remove(id: String) {
        deleteRecursively(componentDir(id))
    }

    private fun writeActive(id: String, version: String) {
        val dir = componentDir(id).apply { mkdirs() }
        val tmp = File(dir, "$ACTIVE.tmp")
        tmp.writeText(version)
        val active = File(dir, ACTIVE)
        if (!tmp.renameTo(active)) {
            active.writeText(version)
            tmp.delete()
        }
    }

    private fun validatePinned(entry: EngineComponents.Entry) {
        if (entry.availability != EngineComponents.Availability.DOWNLOADABLE) {
            throw IllegalStateException("not-downloadable: ${entry.id} ${entry.version}")
        }
        val url = entry.downloadUrl ?: throw IllegalStateException("missing-download-url")
        val parsed = URL(url)
        if (parsed.protocol != "https" || parsed.host !in ALLOWED_HOSTS) {
            throw IllegalStateException("untrusted-source: $url")
        }
        val sha = entry.sha256 ?: throw IllegalStateException("missing-sha256")
        if (!SHA256_RE.matches(sha.lowercase())) {
            throw IllegalStateException("invalid-sha256-pin")
        }
        if (entry.sizeBytes <= 0) throw IllegalStateException("missing-size-pin")
    }

    /** Archives ship one top folder (dxvk-2.7.1/x64/...): flatten it. */
    private fun flattenSingleTopDir(dir: File) {
        val children = dir.listFiles() ?: return
        if (children.size != 1 || !children[0].isDirectory) return
        val top = children[0]
        top.listFiles()?.forEach { child ->
            if (!child.renameTo(File(dir, child.name))) {
                if (child.isDirectory) copyRecursively(child, File(dir, child.name))
                else child.copyTo(File(dir, child.name), overwrite = true)
            }
        }
        deleteRecursively(top)
    }

    /**
     * Minimal ustar reader for .tar.gz release archives. Path
     * traversal entries are rejected; only regular files and
     * directories are written, symlinks are skipped.
     */
    private fun extractTarGz(archive: File, destDir: File) {
        val destCanonical = destDir.canonicalPath
        GZIPInputStream(FileInputStream(archive)).use { input ->
            val header = ByteArray(512)
            while (true) {
                if (!readFully(input, header)) break
                if (header.all { it == 0.toByte() }) break
                val name = tarString(header, 0, 100)
                val prefix = tarString(header, 345, 155)
                val path = if (prefix.isEmpty()) name else "$prefix/$name"
                val size = tarString(header, 124, 12).trim().trim('\u0000')
                    .toLongOrNull(8) ?: 0L
                val type = header[156].toInt().toChar()
                val padded = ((size + 511) / 512) * 512
                if (path.isBlank() || path.contains("..")) {
                    skipFully(input, padded)
                    continue
                }
                val outFile = File(destDir, path)
                if (!outFile.canonicalPath.startsWith(destCanonical)) {
                    skipFully(input, padded)
                    continue
                }
                when (type) {
                    '5' -> {
                        outFile.mkdirs()
                        skipFully(input, padded)
                    }
                    '0', '\u0000' -> {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out ->
                            var remaining = size
                            val buf = ByteArray(64 * 1024)
                            while (remaining > 0) {
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                                if (n < 0) throw IllegalStateException("truncated-archive")
                                out.write(buf, 0, n)
                                remaining -= n
                            }
                        }
                        skipFully(input, padded - size)
                    }
                    else -> skipFully(input, padded)
                }
            }
        }
    }

    private fun tarString(header: ByteArray, offset: Int, length: Int): String {
        val end = (offset until offset + length)
            .firstOrNull { header[it] == 0.toByte() } ?: (offset + length)
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val n = input.read(buf, read, buf.size - read)
            if (n < 0) return read > 0
            read += n
        }
        return true
    }

    private fun skipFully(input: java.io.InputStream, bytes: Long) {
        var remaining = bytes
        val buf = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) return
            remaining -= n
        }
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        file.delete()
    }

    private fun copyRecursively(src: File, dest: File) {
        if (src.isDirectory) {
            dest.mkdirs()
            src.listFiles()?.forEach { copyRecursively(it, File(dest, it.name)) }
        } else {
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
        }
    }
}
