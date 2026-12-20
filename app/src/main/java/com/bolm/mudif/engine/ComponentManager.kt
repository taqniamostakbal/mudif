package com.bolm.mudif.engine

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Real component manager for the PC-game engine tranche.
 *
 * Honesty contract:
 * - Only pinned artifacts are downloadable: exact version,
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
     * Pinned manifest. DXVK/VKD3D hashes were computed from official
     * release artifacts; FEX/Box64/Turnip/PanVK hashes were recomputed
     * locally from the CI-built release assets on 2026-12-20, and Wine
     * uses the published asset size/hash from its CI run. Entries with
     * no verified artifact stay source-required.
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
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/FEX-Emu/FEX/releases/tag/FEX-2612.1",
            downloadUrl = "https://github.com/taqniamostakbal/mudif/releases/download/mudif-engine-components/fex-2612.1.tar.gz",
            sha256 = "faf9b12c4cc27ffb686f78387ffa0c0a4f82a4e48a521309470137733e752965",
            sizeBytes = 5752962, archiveKind = ArchiveKind.TAR_GZ,
            requiredFiles = listOf(
                "bin/FEX", "bin/FEXServer", "lib/libFEXCore.so",
                "lib/wine/aarch64-windows/libarm64ecfex.dll", "LICENSE", "SOURCE.txt"
            ),
            noteAr = "بني في CI من مصدر FEX الرسمي المثبت. فيه ARM64EC DLL، لكن WOW64 DLL غير موجود في هذا الـartifact، وغير مثبت بعد على تيليفونك."
        ),
        Entry(
            id = "box64", name = "Box64", version = "0.4.4", license = "MIT",
            arch = "ARM64 Linux (x86-64 translator)", gpuRoute = "CPU route, GPU via Wine/DXVK",
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://github.com/ptitSeb/box64/releases/tag/v0.4.4",
            downloadUrl = "https://github.com/taqniamostakbal/mudif/releases/download/mudif-engine-components/box64-0.4.4.tar.gz",
            sha256 = "f538b6e3f8bd22b643e8fbc9bf4033a804e06ac54595d18a7f9c51fdce4d4357",
            sizeBytes = 9098412, archiveKind = ArchiveKind.TAR_GZ,
            requiredFiles = listOf(
                "bin/box64", "lib/wine/aarch64-windows/wowbox64.dll",
                "LICENSE", "SOURCE.txt"
            ),
            noteAr = "بني في CI من مصدر Box64 الرسمي المثبت، وفيه WowBox64 DLL. غير مثبت بعد على تيليفونك."
        ),
        Entry(
            id = "wine", name = "Wine", version = "11.0", license = "LGPL-2.1-or-later",
            arch = "ARM64EC / WOW64 (source)", gpuRoute = "Windows layer, GPU via DXVK/VKD3D",
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://dl.winehq.org/wine/source/11.0/",
            downloadUrl = "https://github.com/taqniamostakbal/mudif/releases/download/mudif-engine-components/wine-11.0.tar.gz",
            sha256 = "b26d503c9e032f9f6fa481b98a2947b7386f53d19bc1f7ff6f1b8039e7772bb8",
            sizeBytes = 473952020, archiveKind = ArchiveKind.TAR_GZ,
            requiredFiles = listOf("bin/wine", "LICENSE", "SOURCE.txt"),
            noteAr = "تحذير مساحة: التحميل وحده 474 MB تقريبا، والتثبيت يحتاج مساحة أكبر بكثير أثناء فك الضغط. بني في CI من مصدر Wine الرسمي ARM64EC/aarch64/i386، وغير مثبت بعد على تيليفونك."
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
            arch = "ARM64 glibc (Debian guest)", gpuRoute = "Adreno Vulkan (freedreno/kgsl)",
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://docs.mesa3d.org/android.html",
            downloadUrl = "https://github.com/taqniamostakbal/mudif/releases/download/mudif-engine-components/turnip-26.3.2.tar.gz",
            sha256 = "aac2af19324e07a47ba02f4cfc787b40d075ac20420f298e8566632c1ead521e",
            sizeBytes = 3337399, archiveKind = ArchiveKind.TAR_GZ,
            requiredFiles = listOf(
                "lib/libvulkan_freedreno.so",
                "share/vulkan/icd.d/freedreno_icd.json", "LICENSE", "SOURCE.txt"
            ),
            noteAr = "بني في CI من مصدر Mesa الرسمي المثبت glibc ARM64 بـ freedreno/kgsl. غير مثبت بعد على Nova 9."
        ),
        Entry(
            id = "panvk", name = "Mesa PanVK", version = "26.3.2", license = "MIT (Mesa)",
            arch = "ARM64 glibc (Debian guest)", gpuRoute = "Mali Vulkan (experimental)",
            availability = Availability.DOWNLOADABLE,
            sourceUrl = "https://docs.mesa3d.org/android.html",
            downloadUrl = "https://github.com/taqniamostakbal/mudif/releases/download/mudif-engine-components/panvk-26.3.2.tar.gz",
            sha256 = "be36e7ca399aea1d3f0d27b24c1d80ee35a8aa95e8a6de708f19775e013ea643",
            sizeBytes = 5052277, archiveKind = ArchiveKind.TAR_GZ,
            requiredFiles = listOf(
                "lib/libvulkan_panfrost.so",
                "share/vulkan/icd.d/panfrost_icd.json", "LICENSE", "SOURCE.txt"
            ),
            noteAr = "بني في CI من مصدر Mesa الرسمي المثبت glibc ARM64. دعم Mali-G57 تجريبي وغير مثبت كـ conformant، والمسار الآمن لـ A07 هو vendor Vulkan."
        ),
        Entry(
            id = "gamescope", name = "gamescope", version = "guest",
            license = "BSD-2-Clause",
            arch = "ARM64 Linux (Debian guest package or user build)",
            gpuRoute = "Nested SDL compositor + FSR upscaling",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/ValveSoftware/gamescope",
            noteAr = "لا artifact مضيف جاهز: إن ثبتّ حزمة gamescope داخل الضيف (Debian contrib) أو بنيتها، يكشفها الـprobe ويستعملها FSR. غير مثبت على هاتفك بعد."
        ),
        Entry(
            id = "mangohud", name = "MangoHud", version = "guest",
            license = "MIT",
            arch = "ARM64 Linux (Debian guest package or user build)",
            gpuRoute = "Vulkan/OpenGL HUD overlay",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/flightlessmango/MangoHud",
            noteAr = "HUD حقيقي فقط إن وجد binary ARM64 داخل الضيف؛ ملف اللعبة hud=mangohud. غير مثبت على هاتفك بعد."
        ),
        Entry(
            id = "fossilize", name = "Fossilize", version = "guest",
            license = "MIT",
            arch = "ARM64 Linux (user build)",
            gpuRoute = "Vulkan pipeline capture/replay layer",
            availability = Availability.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/ValveSoftware/Fossilize",
            noteAr = "التقاط pipelines فقط إن وجدت طبقة Vulkan الحقيقية داخل الضيف؛ بلا طبقة لا ادعاء. غير مثبت على هاتفك بعد."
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
        // A version whose slot failed its probe is never a
        // rollback target, even if it is the newest on disk.
        val bad = readTrimmed(badSlotFile(id))
        val badVersion = when (bad?.substringBefore(':')) {
            "A" -> readTrimmed(slotFile(id, Slot.A))
            "B" -> readTrimmed(slotFile(id, Slot.B))
            else -> null
        }
        val previous = versions
            .filter { it != active && it != badVersion }
            .maxOrNull()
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
        installFiles(entry, versionCode = null, onProgress = onProgress)
        recordActivation(entry.id, entry.version)
    }

    /**
     * Download, verify and extract into <id>/<version> WITHOUT
     * activating it. The active pointer and slots are untouched,
     * so any failure here leaves the running version exactly as
     * it was. Activation is a separate, probed step (A/B slots).
     */
    private fun installFiles(
        entry: EngineComponents.Entry,
        versionCode: Long?,
        onProgress: (Long) -> Unit = {}
    ) {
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
                    "license=${entry.license}\nsource=${entry.sourceUrl}\n" +
                    if (versionCode != null) "versionCode=$versionCode\n" else ""
            )
            val target = versionDir(entry.id, entry.version)
            target.parentFile?.mkdirs()
            if (target.exists()) deleteRecursively(target)
            if (!extractDir.renameTo(target)) {
                // Same filesystem normally; copy fallback keeps the
                // old active version live until activation.
                copyRecursively(extractDir, target)
                deleteRecursively(extractDir)
            }
        } finally {
            archive.delete()
            if (extractDir.exists()) deleteRecursively(extractDir)
        }
    }

    /** Pointer swap back to the newest non-active installed version. */
    fun rollback(id: String): String? {
        val previous = status(id).previousVersion ?: return null
        recordActivation(id, previous)
        return previous
    }

    fun remove(id: String) {
        deleteRecursively(componentDir(id))
    }

    // ---------------------------------------------------------------
    // A/B slots with probe-gated activation and rollback
    //
    // Slots are pointers over the existing <id>/<version> trees,
    // not a second copy layout: guest paths stay
    // /opt/mudif-engine/<id>/<version>, which baked prefixes and
    // Vulkan ICD library_path values already assume. Slot A holds
    // one installed version, slot B another; active-slot.txt names
    // the live slot and active.txt is kept mirrored so every
    // existing reader (status, guestPath, LightEngine) is
    // unchanged. A new version is installed into the inactive
    // slot, probed there, and only then flipped live; a failed
    // probe marks that slot bad and the old slot never stops
    // being active. Legacy installs without slot files read as
    // slot A = active version and gain slot files on the next
    // activation.
    // ---------------------------------------------------------------

    enum class Slot {
        A, B;

        fun other(): Slot = if (this == A) B else A
    }

    data class ProbeResult(val ok: Boolean, val detail: String)

    data class SlotStatus(
        val activeSlot: Slot?,
        val slotAVersion: String?,
        val slotBVersion: String?,
        val badSlot: Slot?,
        val badReason: String?
    ) {
        fun versionIn(slot: Slot): String? =
            if (slot == Slot.A) slotAVersion else slotBVersion
    }

    data class SlotInstallResult(
        val activated: Boolean,
        val slot: Slot,
        val version: String,
        val previousVersion: String?,
        val probeDetail: String
    )

    private fun slotFile(id: String, slot: Slot) =
        File(componentDir(id), "slot-${slot.name.lowercase()}.txt")

    private fun activeSlotFile(id: String) =
        File(componentDir(id), "active-slot.txt")

    private fun badSlotFile(id: String) =
        File(componentDir(id), "slot-bad.txt")

    private fun readTrimmed(file: File): String? = try {
        file.readText().trim().ifEmpty { null }
    } catch (e: Exception) {
        null
    }

    fun slotStatus(id: String): SlotStatus {
        var slotA = readTrimmed(slotFile(id, Slot.A))
        val slotB = readTrimmed(slotFile(id, Slot.B))
        var activeSlot = when (readTrimmed(activeSlotFile(id))) {
            "A" -> Slot.A
            "B" -> Slot.B
            else -> null
        }
        val activeVersion = status(id).activeVersion
        if (activeSlot == null && activeVersion != null) {
            // Legacy layout: synthesize slot A from active.txt.
            if (slotA == null) slotA = activeVersion
            activeSlot = when (activeVersion) {
                slotA -> Slot.A
                slotB -> Slot.B
                else -> Slot.A
            }
        }
        val bad = readTrimmed(badSlotFile(id))
        val badSlot = when (bad?.substringBefore(':')) {
            "A" -> Slot.A
            "B" -> Slot.B
            else -> null
        }
        return SlotStatus(
            activeSlot = activeSlot,
            slotAVersion = slotA,
            slotBVersion = slotB,
            badSlot = badSlot,
            badReason = bad?.substringAfter(':', "")?.ifEmpty { null }
        )
    }

    /** versionCode recorded in the active version's marker, if any. */
    fun installedVersionCode(id: String): Long? {
        val active = status(id).activeVersion ?: return null
        val marker = File(versionDir(id, active), MARKER)
        if (!marker.isFile) return null
        return try {
            marker.readLines()
                .firstOrNull { it.startsWith("versionCode=") }
                ?.removePrefix("versionCode=")?.trim()?.toLongOrNull()
        } catch (e: Exception) {
            null
        }
    }

    /** Default probe: marker + every required file really present. */
    fun defaultProbe(entry: EngineComponents.Entry, dir: File): ProbeResult {
        if (!File(dir, MARKER).isFile) {
            return ProbeResult(false, "probe-failed: marker missing in $dir")
        }
        val missing = entry.requiredFiles.filter { !File(dir, it).isFile }
        return if (missing.isEmpty()) {
            ProbeResult(true, "marker + ${entry.requiredFiles.size} files present")
        } else {
            ProbeResult(
                false,
                "probe-failed: missing ${missing.joinToString(",")}"
            )
        }
    }

    /**
     * Install [entry] into the inactive slot, probe it there, and
     * flip it live only if the probe passes. On probe failure the
     * slot is marked bad, the previously active version stays
     * active, and [SlotInstallResult.activated] is false: that is
     * the rollback, done before the bad version ever goes live.
     * Download/hash failures throw (from the verified installer)
     * with the active version likewise untouched.
     */
    fun installToInactiveSlot(
        entry: EngineComponents.Entry,
        versionCode: Long? = null,
        probe: (EngineComponents.Entry, File) -> ProbeResult =
            { e, dir -> defaultProbe(e, dir) },
        onProgress: (Long) -> Unit = {}
    ): SlotInstallResult {
        val before = slotStatus(entry.id)
        val activeVersion = status(entry.id).activeVersion
        if (entry.version == activeVersion) {
            val slot = before.activeSlot ?: Slot.A
            return SlotInstallResult(
                activated = false, slot = slot, version = entry.version,
                previousVersion = activeVersion,
                probeDetail = "already-active:${entry.version}"
            )
        }
        val targetSlot = when {
            before.slotAVersion == entry.version &&
                before.activeSlot != Slot.A -> Slot.A
            before.slotBVersion == entry.version &&
                before.activeSlot != Slot.B -> Slot.B
            else -> (before.activeSlot ?: Slot.A).other()
        }
        installFiles(entry, versionCode, onProgress)
        writeSlot(entry.id, targetSlot, entry.version)
        clearBadSlot(entry.id, targetSlot)
        val dir = versionDir(entry.id, entry.version)
        val probeResult = try {
            probe(entry, dir)
        } catch (e: Exception) {
            ProbeResult(
                false,
                "probe-failed: ${e.message ?: e.javaClass.simpleName}"
            )
        }
        if (!probeResult.ok) {
            markBadSlot(entry.id, targetSlot, probeResult.detail)
            return SlotInstallResult(
                activated = false, slot = targetSlot,
                version = entry.version,
                previousVersion = activeVersion,
                probeDetail = probeResult.detail
            )
        }
        flipActiveSlot(entry.id, targetSlot, entry.version)
        // Post-flip sanity: the live state must read INSTALLED,
        // otherwise flip straight back to the previous slot.
        if (state(entry) != EngineComponents.State.INSTALLED) {
            val previousSlot = before.activeSlot
            if (previousSlot != null && activeVersion != null) {
                flipActiveSlot(entry.id, previousSlot, activeVersion)
            }
            markBadSlot(entry.id, targetSlot, "post-flip state not INSTALLED")
            return SlotInstallResult(
                activated = false, slot = targetSlot,
                version = entry.version,
                previousVersion = activeVersion,
                probeDetail = "probe-failed: post-flip state not INSTALLED"
            )
        }
        return SlotInstallResult(
            activated = true, slot = targetSlot, version = entry.version,
            previousVersion = activeVersion,
            probeDetail = probeResult.detail
        )
    }

    /**
     * Activate an already-installed slot with a health probe:
     * flip, probe the live tree, and flip back (rollback) if the
     * probe fails. Returns true only if the slot stayed live.
     */
    fun activateSlot(
        entry: EngineComponents.Entry,
        slot: Slot,
        probe: (EngineComponents.Entry, File) -> ProbeResult =
            { e, dir -> defaultProbe(e, dir) }
    ): Boolean {
        val before = slotStatus(entry.id)
        val targetVersion = before.versionIn(slot) ?: return false
        if (targetVersion != entry.version) return false
        val previousSlot = before.activeSlot
        val previousVersion = status(entry.id).activeVersion
        flipActiveSlot(entry.id, slot, targetVersion)
        val probeResult = try {
            probe(entry, versionDir(entry.id, targetVersion))
        } catch (e: Exception) {
            ProbeResult(
                false,
                "probe-failed: ${e.message ?: e.javaClass.simpleName}"
            )
        }
        if (probeResult.ok &&
            state(entry) == EngineComponents.State.INSTALLED
        ) {
            clearBadSlot(entry.id, slot)
            return true
        }
        if (previousSlot != null && previousVersion != null) {
            flipActiveSlot(entry.id, previousSlot, previousVersion)
        }
        markBadSlot(entry.id, slot, probeResult.detail)
        return false
    }

    /** Make [version] the active one and record it in its slot. */
    private fun recordActivation(id: String, version: String) {
        val before = slotStatus(id)
        val slot = when {
            before.slotAVersion == version -> Slot.A
            before.slotBVersion == version -> Slot.B
            else -> (before.activeSlot ?: Slot.B).other()
        }
        // Keep the previously active version reachable in the
        // other slot when it is not recorded anywhere yet.
        val previousVersion = status(id).activeVersion
        if (previousVersion != null && previousVersion != version &&
            before.slotAVersion != previousVersion &&
            before.slotBVersion != previousVersion
        ) {
            writeSlot(id, slot.other(), previousVersion)
        }
        writeSlot(id, slot, version)
        flipActiveSlot(id, slot, version)
    }

    private fun writeSlot(id: String, slot: Slot, version: String) {
        val dir = componentDir(id).apply { mkdirs() }
        val tmp = File(dir, "slot-${slot.name.lowercase()}.txt.tmp")
        tmp.writeText(version)
        val target = slotFile(id, slot)
        if (!tmp.renameTo(target)) {
            target.writeText(version)
            tmp.delete()
        }
    }

    private fun flipActiveSlot(id: String, slot: Slot, version: String) {
        val dir = componentDir(id).apply { mkdirs() }
        val tmp = File(dir, "active-slot.txt.tmp")
        tmp.writeText(slot.name)
        val target = activeSlotFile(id)
        if (!tmp.renameTo(target)) {
            target.writeText(slot.name)
            tmp.delete()
        }
        writeActive(id, version)
    }

    private fun markBadSlot(id: String, slot: Slot, reason: String) {
        try {
            componentDir(id).mkdirs()
            badSlotFile(id).writeText(
                "${slot.name}:${reason.replace('\n', ' ')}"
            )
        } catch (e: Exception) {
            // Bad-slot bookkeeping must not mask the real result.
        }
    }

    private fun clearBadSlot(id: String, slot: Slot) {
        val bad = readTrimmed(badSlotFile(id)) ?: return
        if (bad.substringBefore(':') == slot.name) {
            badSlotFile(id).delete()
        }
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
     * Minimal tar reader for .tar.gz release archives. Path
     * traversal entries are rejected. Regular files keep their
     * executable bits (FEX/Box64/Wine are useless without them),
     * safe symlinks/hardlinks are preserved (Wine ships many), and
     * GNU longname/longlink plus pax path/linkpath records are
     * honoured so long Wine paths are not silently dropped.
     */
    private fun extractTarGz(archive: File, destDir: File) {
        val destCanonical = destDir.canonicalPath
        GZIPInputStream(FileInputStream(archive)).use { input ->
            val header = ByteArray(512)
            var pendingPath: String? = null
            var pendingLink: String? = null
            while (true) {
                if (!readFully(input, header)) break
                if (header.all { it == 0.toByte() }) break
                val name = tarString(header, 0, 100)
                val prefix = tarString(header, 345, 155)
                val headerPath = if (prefix.isEmpty()) name else "$prefix/$name"
                val path = pendingPath ?: headerPath
                val linkName = pendingLink ?: tarString(header, 157, 100)
                pendingPath = null
                pendingLink = null
                val size = tarString(header, 124, 12).trim().trim('\u0000')
                    .toLongOrNull(8) ?: 0L
                val mode = tarString(header, 100, 8).trim().trim('\u0000')
                    .toIntOrNull(8) ?: 0
                val type = header[156].toInt().toChar()
                val padded = ((size + 511) / 512) * 512

                fun readEntryBytes(): ByteArray {
                    val data = ByteArray(size.toInt())
                    var off = 0
                    while (off < data.size) {
                        val n = input.read(data, off, data.size - off)
                        if (n < 0) throw IllegalStateException("truncated-archive")
                        off += n
                    }
                    skipFully(input, padded - size)
                    return data
                }

                when (type) {
                    'L' -> { pendingPath = readEntryBytes().toString(Charsets.UTF_8).trim('\u0000'); continue }
                    'K' -> { pendingLink = readEntryBytes().toString(Charsets.UTF_8).trim('\u0000'); continue }
                    'x', 'g' -> {
                        val text = readEntryBytes().toString(Charsets.UTF_8)
                        var i = 0
                        while (i < text.length) {
                            val sp = text.indexOf(' ', i)
                            if (sp < 0) break
                            val len = text.substring(i, sp).toIntOrNull() ?: break
                            if (len <= 0 || i + len > text.length) break
                            val record = text.substring(sp + 1, i + len).trim()
                            when {
                                record.startsWith("path=") -> pendingPath = record.removePrefix("path=")
                                record.startsWith("linkpath=") -> pendingLink = record.removePrefix("linkpath=")
                            }
                            i += len
                        }
                        continue
                    }
                }

                if (path.isBlank() || path.split('/').any { it == ".." }) {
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
                        outFile.setExecutable(true, false)
                        skipFully(input, padded)
                    }
                    '0', '\u0000' -> {
                        outFile.parentFile?.mkdirs()
                        if (Files.isSymbolicLink(outFile.toPath())) outFile.delete()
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
                        outFile.setReadable(true, false)
                        outFile.setWritable(mode and 0b010000000 != 0, true)
                        outFile.setExecutable(mode and 0b001001001 != 0, false)
                    }
                    '2' -> {
                        skipFully(input, padded)
                        val target = linkName.trim()
                        val safe = target.isNotEmpty() && (
                            target.startsWith("$GUEST_ROOT/") ||
                                (!target.startsWith("/") &&
                                    File(outFile.parentFile, target).canonicalPath
                                        .startsWith(destCanonical))
                            )
                        if (safe) {
                            outFile.parentFile?.mkdirs()
                            if (outFile.exists() || Files.isSymbolicLink(outFile.toPath())) {
                                deleteRecursively(outFile)
                            }
                            Files.createSymbolicLink(outFile.toPath(), Paths.get(target))
                        }
                    }
                    '1' -> {
                        skipFully(input, padded)
                        val source = File(destDir, linkName)
                        if (source.isFile &&
                            source.canonicalPath.startsWith(destCanonical)
                        ) {
                            outFile.parentFile?.mkdirs()
                            if (outFile.exists() || Files.isSymbolicLink(outFile.toPath())) {
                                deleteRecursively(outFile)
                            }
                            try {
                                Files.createLink(outFile.toPath(), source.toPath())
                            } catch (e: Exception) {
                                source.copyTo(outFile, overwrite = true)
                                outFile.setExecutable(source.canExecute(), false)
                            }
                        }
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
        if (Files.isSymbolicLink(src.toPath())) {
            dest.parentFile?.mkdirs()
            if (dest.exists() || Files.isSymbolicLink(dest.toPath())) deleteRecursively(dest)
            Files.createSymbolicLink(dest.toPath(), Files.readSymbolicLink(src.toPath()))
        } else if (src.isDirectory) {
            dest.mkdirs()
            src.listFiles()?.forEach { copyRecursively(it, File(dest, it.name)) }
        } else {
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
            dest.setExecutable(src.canExecute(), false)
        }
    }
}
