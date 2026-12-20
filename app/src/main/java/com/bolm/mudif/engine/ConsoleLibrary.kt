package com.bolm.mudif.engine

import java.io.File

/**
 * Console platforms for the unified library (p241 addendum).
 * Emulators are lawful open-source components, kept separate
 * under their own licences; games, ISO/ROM, BIOS and keys are
 * only ever the user's own files, imported locally. Nothing is
 * downloaded here: no games, no BIOS, no keys, no firmware.
 * Heavy platforms carry an honest device verdict instead of a
 * promise: PS4 and Switch heavy titles are not promised on
 * Nova 9 (Adreno 642L) or Galaxy A07 (Mali-G57).
 */
object ConsoleLibrary {

    enum class Platform(
        val label: String,
        val emulator: String,
        val emulatorLicense: String,
        /** ARM64 route as published upstream; honest, not a promise. */
        val arm64RouteAr: String,
        val needsBiosOrKeys: Boolean,
        val heavy: Boolean,
        /** Official upstream logo; "" = honest generic icon. */
        val logoUrl: String = ""
    ) {
        PS1(
            "PlayStation 1", "DuckStation", "GPL-3.0",
            "نسخة ARM64 موجودة، خفيفة نسبيا", true, false,
            "https://github.com/stenzek.png?size=256"
        ),
        PS2(
            "PlayStation 2", "PCSX2", "GPL-3.0",
            "ARM64 تجريبي، الأصل x86-64", true, true,
            "https://github.com/PCSX2.png?size=256"
        ),
        PS3(
            "PlayStation 3", "RPCS3", "GPL-2.0",
            "ARM64 تجريبي، CPU ثقيل بزاف", true, true,
            "https://github.com/RPCS3.png?size=256"
        ),
        PSP(
            "PlayStation Portable", "PPSSPP", "GPL-2.0-or-later",
            "نسخة ARM64 رسمية مثبتة بالهاش، التشغيل غير مثبت بعد",
            false, false,
            "https://github.com/hrydgard.png?size=256"
        ),
        PS4(
            "PlayStation 4", "shadPS4", "GPL-2.0",
            "لا نسخة Android رسمية، غير موعود على Nova 9/A07",
            true, true,
            "https://github.com/shadps4-emu.png?size=256"
        ),
        XBOX(
            "Xbox", "xemu", "GPL-2.0",
            "ARM64 محدود، تجريبي", true, true,
            "https://github.com/xemu-project.png?size=256"
        ),
        XBOX360(
            "Xbox 360", "Xenia", "BSD-3-Clause",
            "لا مسار ARM64 ناضج، غير موعود", false, true,
            "https://github.com/xenia-project.png?size=256"
        ),
        SWITCH(
            "Nintendo Switch", "Eden", "GPL-3.0-or-later",
            "ARM64 أصلي، الثقيل غير موعود على Nova 9/A07",
            true, true
        ),
        WII(
            "Nintendo Wii", "Dolphin", "GPL-2.0-or-later",
            "نسخة ARM64 موجودة", false, false,
            "https://github.com/dolphin-emu.png?size=256"
        ),
        GAMECUBE(
            "GameCube", "Dolphin", "GPL-2.0-or-later",
            "نسخة ARM64 موجودة", false, false,
            "https://github.com/dolphin-emu.png?size=256"
        ),
        N3DS(
            "Nintendo 3DS", "Azahar", "GPL-2.0-or-later",
            "نسخة ARM64 موجودة", true, false,
            "https://github.com/azahar-emu.png?size=256"
        ),
        NDS(
            "Nintendo DS", "melonDS", "GPL-3.0-or-later",
            "نسخة ARM64 موجودة، خفيفة", true, false,
            "https://github.com/melonDS-emu.png?size=256"
        )
    }

    /** Extensions the user's own dumps may carry, per platform. */
    fun extensionsFor(platform: Platform): Set<String> = when (platform) {
        Platform.PS1 -> setOf("iso", "bin", "cue", "chd", "pbp")
        Platform.PS2 -> setOf("iso", "chd", "cso", "zso")
        Platform.PSP -> setOf("iso", "cso", "pbp", "elf")
        Platform.PS3 -> setOf("iso", "pkg")
        Platform.PS4 -> setOf("pkg")
        Platform.XBOX -> setOf("iso", "xiso")
        Platform.XBOX360 -> setOf("iso", "xex", "god")
        Platform.SWITCH -> setOf("nsp", "xci", "nca")
        Platform.WII -> setOf("iso", "wbfs", "rvz", "wad")
        Platform.GAMECUBE -> setOf("iso", "gcm", "rvz", "ciso")
        Platform.N3DS -> setOf("3ds", "cia", "cci")
        Platform.NDS -> setOf("nds", "srl")
    }

    fun platformForExtension(ext: String): List<Platform> =
        Platform.entries.filter {
            ext.lowercase().trimStart('.') in extensionsFor(it)
        }

    data class ConsoleGame(
        val name: String,
        val platform: Platform,
        val filePath: String,
        val sizeBytes: Long,
        /** Real cover beside the game file; "" = none in his files. */
        val coverPath: String,
        val biosOrKeysPresent: Boolean
    )

    private val COVER_NAMES = listOf(
        "cover", "front", "boxart", "box", "poster", "artwork"
    )
    private val COVER_EXTS = setOf("jpg", "jpeg", "png", "webp")

    /** Real cover from the user's own folder only, never fetched. */
    fun findCover(gameFile: File): String {
        val dir = gameFile.parentFile ?: return ""
        val base = gameFile.nameWithoutExtension.lowercase()
        val files = dir.listFiles()?.filter { it.isFile } ?: return ""
        val exact = files.firstOrNull {
            it.nameWithoutExtension.lowercase() == base &&
                it.extension.lowercase() in COVER_EXTS
        }
        if (exact != null) return exact.absolutePath
        val named = files.firstOrNull {
            it.nameWithoutExtension.lowercase() in COVER_NAMES &&
                it.extension.lowercase() in COVER_EXTS
        }
        return named?.absolutePath ?: ""
    }

    /**
     * BIOS/keys presence by file name in the user's folder only.
     * Presence is reported, contents are never read or fetched.
     */
    fun biosOrKeysPresent(dir: File): Boolean {
        val names = dir.listFiles()?.map { it.name.lowercase() }
            ?: return false
        return names.any {
            it.startsWith("bios") || it.endsWith(".bios") ||
                it == "prod.keys" || it == "title.keys" ||
                it.startsWith("firmware") || it.endsWith(".fw")
        }
    }

    /** Scan one imported folder; platform must be chosen by user
     *  when an extension is shared (iso), never guessed. */
    fun scanFolder(dir: File, platform: Platform): List<ConsoleGame> {
        if (!dir.isDirectory) return emptyList()
        val exts = extensionsFor(platform)
        val bios = biosOrKeysPresent(dir)
        return (dir.listFiles()?.filter { it.isFile } ?: emptyList())
            .filter { it.extension.lowercase() in exts }
            .sortedBy { it.name.lowercase() }
            .map { file ->
                ConsoleGame(
                    name = file.nameWithoutExtension,
                    platform = platform,
                    filePath = file.absolutePath,
                    sizeBytes = file.length(),
                    coverPath = findCover(file),
                    biosOrKeysPresent = bios
                )
            }
    }

    enum class ConsoleVerdict(val labelAr: String) {
        PROVEN("خدام مثبت بقياس"),
        MEASURED_FAIL("جرب ولم يعمل بثبات"),
        NEEDS_USER_BIOS("خاص BIOS/keys ديالك من جهازك"),
        HEAVY_UNPROMISED("ثقيل، غير موعود على هذا التيليفون"),
        UNTESTED("غير مختبر بعد")
    }

    fun verdictOf(
        game: ConsoleGame,
        trial: LegalGameCatalog.TrialRecord?
    ): ConsoleVerdict = when {
        trial?.verdict == LegalGameCatalog.TrialVerdict.PASS ->
            ConsoleVerdict.PROVEN
        trial?.verdict == LegalGameCatalog.TrialVerdict.FAIL ->
            ConsoleVerdict.MEASURED_FAIL
        game.platform.needsBiosOrKeys && !game.biosOrKeysPresent ->
            ConsoleVerdict.NEEDS_USER_BIOS
        game.platform.heavy -> ConsoleVerdict.HEAVY_UNPROMISED
        else -> ConsoleVerdict.UNTESTED
    }
}
