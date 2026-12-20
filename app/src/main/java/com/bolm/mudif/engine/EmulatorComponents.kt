package com.bolm.mudif.engine

/**
 * Emulator components as separate upstream programs under their
 * own licences (clean-room Mudif code, MIT). GPL emulator code
 * is never copied into Mudif; an emulator ships only as its own
 * pinned upstream artifact, or not at all.
 *
 * Hard rule enforced by [validate]: an entry may carry a
 * download URL only when the artifact was actually fetched from
 * the official upstream source and hashed locally (exact size +
 * SHA-256 + architecture evidence). Everything else is
 * UNVERIFIED / SOURCE_BUILD_REQUIRED with no URL, so the UI can
 * never offer a download Mudif has not proven. Games, BIOS,
 * keys and firmware are never downloaded: user files only.
 */
object EmulatorComponents {

    enum class Status {
        /** Official ARM64 artifact fetched + hashed locally. */
        PINNED_VERIFIED,

        /** No verified official ARM64 artifact; build or skip. */
        SOURCE_BUILD_REQUIRED,

        /** Named for honesty; route not yet checked. */
        UNVERIFIED
    }

    data class Entry(
        val id: String,
        val name: String,
        val platformAr: String,
        val version: String,
        val license: String,
        val arch: String,
        val status: Status,
        val sourceUrl: String,
        val downloadUrl: String? = null,
        val sha256: String? = null,
        val sizeBytes: Long = 0,
        /** How arch + hash were proven; empty = not proven. */
        val evidenceAr: String = "",
        val needsUserBiosOrKeys: Boolean = false,
        val noteAr: String = ""
    )

    val manifest: List<Entry> = listOf(
        Entry(
            id = "melonds",
            name = "melonDS",
            platformAr = "Nintendo DS",
            version = "1.1",
            license = "GPL-3.0-or-later",
            arch = "Linux ARM64 AppImage (Debian guest)",
            status = Status.PINNED_VERIFIED,
            sourceUrl = "https://melonds.kuribo64.net/downloads.php",
            downloadUrl =
                "https://melonds.kuribo64.net/downloads/" +
                    "melonDS-1.1-appimage-aarch64.zip",
            sha256 =
                "c537ae018d6dcedfe9da0317a1d5c0163e69201e23abfa163" +
                    "fa2a63e437ace09",
            sizeBytes = 33_391_635,
            evidenceAr = "تحمل من موقع المشروع الرسمي وتجزأ محليا " +
                "2026-12-20، والهاش مطابق للمنشور عندهم، وداخل " +
                "الZIP كاين melonDS-aarch64.AppImage واحد.",
            needsUserBiosOrKeys = false,
            noteAr = "مكون منفصل برخصتو GPL، ماشي جزء من كود " +
                "Mudif. التشغيل على التيليفون غير مثبت بعد."
        ),
        Entry(
            id = "ppsspp",
            name = "PPSSPP",
            platformAr = "PSP",
            version = "1.20.4",
            license = "GPL-2.0-or-later",
            arch = "Linux aarch64 AppImage (Debian guest)",
            status = Status.PINNED_VERIFIED,
            sourceUrl = "https://github.com/hrydgard/ppsspp",
            downloadUrl =
                "https://github.com/hrydgard/ppsspp/releases/" +
                    "download/v1.20.4/" +
                    "PPSSPP-v1.20.4-anylinux-aarch64.AppImage",
            sha256 =
                "18c1d515fd99b0b10ca5fa8cbab192f6d4c9d8a10381e16f5" +
                    "de8fb8f9d39bbe1",
            sizeBytes = 48_581_283,
            evidenceAr = "تحمل من GitHub الرسمي وتجزأ محليا " +
                "2026-12-20، ورأس ELF فيه e_machine=0xb7 " +
                "(AArch64). السكريبت القديم كان بلا hash pin.",
            needsUserBiosOrKeys = false,
            noteAr = "مكون منفصل برخصتو GPL. خاص السكريبت يتحقق " +
                "من هاد الهاش قبل الفك. التيليفون غير مثبت بعد."
        ),
        // Everything below: no artifact was fetched and hashed in
        // this tranche, so no download URL exists. Labels stay
        // honest until each one is proven the same way.
        Entry(
            id = "dolphin", name = "Dolphin",
            platformAr = "GameCube / Wii", version = "",
            license = "GPL-2.0-or-later",
            arch = "Android arm64-v8a (official Play listing)",
            status = Status.UNVERIFIED,
            sourceUrl = "https://dolphin-emu.org/",
            noteAr = "كاينة نسخة Android رسمية 64-bit، لكن حتى " +
                "artifact ما تجزأ هنا: بلا رابط تحميل حتى يثبت."
        ),
        Entry(
            id = "duckstation", name = "DuckStation",
            platformAr = "PlayStation 1", version = "",
            license = "GPL-3.0",
            arch = "ARM64 route unverified here",
            status = Status.UNVERIFIED,
            sourceUrl = "https://github.com/stenzek/duckstation",
            needsUserBiosOrKeys = true,
            noteAr = "BIOS ديالك من جهازك فقط، ما كيتحملش من هنا."
        ),
        Entry(
            id = "azahar", name = "Azahar",
            platformAr = "Nintendo 3DS", version = "",
            license = "GPL-2.0-or-later",
            arch = "ARM64 route unverified here",
            status = Status.UNVERIFIED,
            sourceUrl = "https://github.com/azahar-emu/azahar",
            needsUserBiosOrKeys = true,
            noteAr = "keys ديالك من جهازك فقط."
        ),
        Entry(
            id = "pcsx2", name = "PCSX2",
            platformAr = "PlayStation 2", version = "",
            license = "GPL-3.0",
            arch = "x86-64 origin, ARM64 experimental",
            status = Status.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/PCSX2/pcsx2",
            needsUserBiosOrKeys = true,
            noteAr = "ثقيل وتجريبي على ARM64، غير موعود على " +
                "Nova 9/A07."
        ),
        Entry(
            id = "rpcs3", name = "RPCS3",
            platformAr = "PlayStation 3", version = "",
            license = "GPL-2.0",
            arch = "ARM64 experimental, heavy CPU",
            status = Status.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/RPCS3/rpcs3",
            needsUserBiosOrKeys = true,
            noteAr = "غير موعود على Nova 9/A07."
        ),
        Entry(
            id = "shadps4", name = "shadPS4",
            platformAr = "PlayStation 4", version = "",
            license = "GPL-2.0",
            arch = "No official Android ARM64 artifact proven",
            status = Status.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/shadps4-emu/shadPS4",
            needsUserBiosOrKeys = true,
            noteAr = "غير موعود على Nova 9/A07."
        ),
        Entry(
            id = "xemu", name = "xemu",
            platformAr = "Xbox", version = "",
            license = "GPL-2.0",
            arch = "ARM64 limited/experimental",
            status = Status.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/xemu-project/xemu",
            needsUserBiosOrKeys = true,
            noteAr = "غير موعود على Nova 9/A07."
        ),
        Entry(
            id = "xenia", name = "Xenia",
            platformAr = "Xbox 360", version = "",
            license = "BSD-3-Clause",
            arch = "No mature ARM64 route proven",
            status = Status.SOURCE_BUILD_REQUIRED,
            sourceUrl = "https://github.com/xenia-project/xenia",
            noteAr = "غير موعود على Nova 9/A07."
        ),
        Entry(
            id = "eden", name = "Eden",
            platformAr = "Nintendo Switch", version = "",
            license = "GPL-3.0-or-later",
            arch = "ARM64 native, heavy titles unpromised",
            status = Status.UNVERIFIED,
            sourceUrl = "https://github.com/eden-emulator/eden",
            needsUserBiosOrKeys = true,
            noteAr = "prod.keys ديالك من جهازك فقط، والثقيل غير " +
                "موعود على Nova 9/A07."
        )
    )

    private val SHA256_RE = Regex("[0-9a-f]{64}")

    /** Returns contract violations; empty list = manifest honest. */
    fun validate(entries: List<Entry> = manifest): List<String> {
        val problems = mutableListOf<String>()
        for (e in entries) {
            if (e.status == Status.PINNED_VERIFIED) {
                if (e.downloadUrl == null ||
                    !e.downloadUrl.startsWith("https://")
                ) {
                    problems.add("${e.id}: pinned without https URL")
                }
                if (e.sha256 == null || !SHA256_RE.matches(e.sha256)) {
                    problems.add("${e.id}: pinned without sha256")
                }
                if (e.sizeBytes <= 0) {
                    problems.add("${e.id}: pinned without size")
                }
                if (e.evidenceAr.isBlank()) {
                    problems.add("${e.id}: pinned without evidence")
                }
            } else {
                if (e.downloadUrl != null || e.sha256 != null) {
                    problems.add(
                        "${e.id}: unverified entry carries a " +
                            "download/hash claim"
                    )
                }
            }
            if (e.license.isBlank() || e.sourceUrl.isBlank()) {
                problems.add("${e.id}: missing license/source")
            }
        }
        val ids = entries.map { it.id }
        if (ids.size != ids.toSet().size) {
            problems.add("duplicate emulator ids")
        }
        return problems
    }
}
