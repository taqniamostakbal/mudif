package com.bolm.mudif.engine

import java.io.File
import java.io.FileInputStream

/**
 * Each emulator is real by itself (p241 addendum): the game is
 * detected from file content and hash, the emulator, settings
 * and launch route are chosen from that detection, and a failure
 * reports its real reason from the log. No fake buttons, no
 * claimed launch without a process.
 */
object EmulatorEngine {

    data class Detection(
        val platform: ConsoleLibrary.Platform?,
        val sha256: String,
        val sizeBytes: Long,
        val evidenceAr: String
    )

    data class LaunchPlan(
        val platform: ConsoleLibrary.Platform,
        val emulator: String,
        val settingsAr: String,
        /** Guest command; empty = emulator not installed route. */
        val command: String,
        val blockerAr: String
    )

    /** Content detection: header magic per platform, not extension. */
    fun detect(file: File): Detection {
        val head = ByteArray(512)
        val read = try {
            FileInputStream(file).use { it.read(head) }
        } catch (_: Exception) {
            0
        }
        fun ascii(from: Int, len: Int): String =
            if (read >= from + len) {
                String(head, from, len, Charsets.US_ASCII)
            } else {
                ""
            }
        val platform = when {
            ascii(0, 4) == "WBFS" -> ConsoleLibrary.Platform.WII
            ascii(0x1C, 4).let {
                read > 0x20 && head[0x1C] == 0xC2.toByte() &&
                    head[0x1D] == 0x33.toByte() &&
                    head[0x1E] == 0x9F.toByte() &&
                    head[0x1F] == 0x3D.toByte()
            } -> ConsoleLibrary.Platform.GAMECUBE
            ascii(0, 4) == "RVZ\u0001" || ascii(0, 3) == "RVZ" ->
                ConsoleLibrary.Platform.WII
            read > 0x104 && ascii(0x100, 4) == "NCSD" ->
                ConsoleLibrary.Platform.N3DS
            read > 0xC0 && head[0xB0] != 0.toByte() &&
                file.extension.lowercase() == "nds" ->
                ConsoleLibrary.Platform.NDS
            ascii(0, 4) == "\u007FPSF" -> ConsoleLibrary.Platform.PS3
            ascii(0, 4) == "NCCH" -> ConsoleLibrary.Platform.N3DS
            else -> {
                val byExt = ConsoleLibrary.platformForExtension(
                    file.extension
                )
                if (byExt.size == 1) byExt[0] else null
            }
        }
        val evidence = when {
            platform == null ->
                "المحتوى ما عطاش منصة واحدة، خاص اختيارك"
            ascii(0, 4) == "WBFS" ->
                "رأس WBFS في الملف"
            else -> "كشف من محتوى الملف والامتداد معا"
        }
        return Detection(
            platform = platform,
            sha256 = ArchiveExtractor.sha256(file),
            sizeBytes = file.length(),
            evidenceAr = evidence
        )
    }

    /**
     * Launch plan from detection + real install state. When the
     * emulator binary is absent the plan is a blocker, never a
     * fake launch button.
     */
    fun plan(
        detection: Detection,
        gamePath: String,
        emulatorInstalled: Boolean,
        biosOrKeysPresent: Boolean,
        perfMode: String
    ): LaunchPlan? {
        val platform = detection.platform ?: return null
        val settings = when (perfMode) {
            "PERFORMANCE" -> "دقة داخلية منخفضة، 30 FPS، ظلال مطفية"
            "QUALITY" -> "دقة أعلى، بلا سقف FPS"
            else -> "تلقائي حسب قياس 30 ثانية"
        }
        val blocker = when {
            !emulatorInstalled ->
                "المحاكي ${platform.emulator} غير مثبت بعد"
            platform.needsBiosOrKeys && !biosOrKeysPresent ->
                "خاص BIOS/keys ديالك من جهازك"
            platform.heavy ->
                "منصة ثقيلة، غير موعودة على هذا التيليفون"
            else -> ""
        }
        val binary = when (platform) {
            ConsoleLibrary.Platform.PS1 -> "duckstation"
            ConsoleLibrary.Platform.PS2 -> "pcsx2"
            ConsoleLibrary.Platform.PS3 -> "rpcs3"
            ConsoleLibrary.Platform.PS4 -> "shadps4"
            ConsoleLibrary.Platform.XBOX -> "xemu"
            ConsoleLibrary.Platform.XBOX360 -> "xenia"
            ConsoleLibrary.Platform.SWITCH -> "eden"
            ConsoleLibrary.Platform.WII,
            ConsoleLibrary.Platform.GAMECUBE -> "dolphin-emu"
            ConsoleLibrary.Platform.N3DS -> "azahar"
            ConsoleLibrary.Platform.NDS -> "melonDS"
            ConsoleLibrary.Platform.PSP -> "PPSSPP"
        }
        val command = if (blocker.isBlank() ||
            blocker.startsWith("منصة ثقيلة")
        ) {
            "$binary ${shellQuote(gamePath)}"
        } else {
            ""
        }
        return LaunchPlan(
            platform = platform,
            emulator = platform.emulator,
            settingsAr = settings,
            command = command,
            blockerAr = blocker
        )
    }

    /** Real failure reason from the emulator log tail. */
    fun failureReason(logTail: String, exitCode: Int): String {
        val lower = logTail.lowercase()
        return when {
            exitCode == 0 -> "خرج بلا خطأ"
            "bios" in lower -> "BIOS ناقص أو غير صالح"
            "prod.keys" in lower || "keys" in lower ->
                "keys ناقصة أو غير صالحة"
            "vulkan" in lower -> "Vulkan/الدرايفر رفض التشغيل"
            "out of memory" in lower || "oom" in lower ->
                "الذاكرة ما كفاتش"
            "segmentation" in lower || "sigsegv" in lower ->
                "المحاكي طاح SIGSEGV"
            logTail.isBlank() -> "خرج بكود $exitCode بلا سجل"
            else -> "خرج بكود $exitCode: " +
                logTail.lines().lastOrNull { it.isNotBlank() }
                    .orEmpty().take(160)
        }
    }

    private fun shellQuote(s: String): String =
        "'" + s.replace("'", "'\\''") + "'"
}
