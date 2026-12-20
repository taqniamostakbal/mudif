package com.bolm.mudif.engine

import java.io.File

/**
 * RAR extraction route (clean-room Mudif code, MIT).
 *
 * Decision, with evidence in LICENSE-EVIDENCE.md:
 * - JunRAR 8.1.2 reads RAR4+RAR5 in pure Java, but its licence
 *   is the UnRAR licence: free to use for extraction, NOT free
 *   software (field-of-use restriction, may not be used to
 *   develop a RAR-compatible archiver). Bundling it in the MIT
 *   core would make the shipped app non-free and break the
 *   F-Droid libre build. It may only ever ship as a clearly
 *   labelled separate optional component, never silently.
 * - libarchive (BSD-2-Clause, independent RAR reader, not
 *   derived from UnRAR source) reads RAR4 and RAR5. Limits,
 *   stated to the user, never hidden: no encrypted RAR (data or
 *   headers), no solid RAR4 (solid RAR5 works), multi-volume
 *   sets are unreliable. No RAR creation, ever.
 *
 * Route: the Debian guest's bsdtar (libarchive-tools package)
 * as a separate guest component, invoked with an argument list,
 * never a shell string. This file only builds and validates the
 * plan; the guest runner executes it and reports the real exit
 * code and stderr. Until bsdtar presence in the guest image is
 * proven on device, RAR stays labelled UNPROVEN, not supported.
 */
object RarGuestBridge {

    const val limitsAr: String =
        "RAR عبر libarchive (BSD): كيقرا RAR4 وRAR5 بلا كلمة سر. " +
            "المشفر، وsolid RAR4، والمقسم على أجزاء بزاف غير مدعومين. " +
            "إنشاء RAR ممنوع قانونيا."

    enum class RarKind { RAR4, RAR5, UNKNOWN }

    /** RAR signature: 52 61 72 21 1A 07 00 (v4) / 01 00 (v5). */
    fun detectKind(head: ByteArray): RarKind {
        val sig = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)
        if (head.size < 8) return RarKind.UNKNOWN
        for (i in sig.indices) if (head[i] != sig[i]) return RarKind.UNKNOWN
        return when {
            head[6] == 0x00.toByte() -> RarKind.RAR4
            head[6] == 0x01.toByte() && head[7] == 0x00.toByte() ->
                RarKind.RAR5
            else -> RarKind.UNKNOWN
        }
    }

    data class Plan(
        /** Argument list for the guest runner; no shell involved. */
        val argv: List<String>,
        val kind: RarKind,
        /** Honest limits shown to the user before extraction. */
        val limitsAr: String
    )

    /**
     * Build the bsdtar extraction plan. Paths must already be
     * guest paths inside the user's own imported folder and a
     * fresh empty destination; both are validated here so a
     * crafted name cannot become an option or escape.
     */
    fun plan(guestArchivePath: String, guestDestDir: String): Plan {
        requireSafeGuestPath(guestArchivePath)
        requireSafeGuestPath(guestDestDir)
        val head = try {
            File(guestArchivePath).inputStream().use { it.readNBytes(8) }
        } catch (_: Exception) {
            ByteArray(0)
        }
        val kind = detectKind(head)
        if (kind == RarKind.UNKNOWN) {
            throw IllegalArgumentException(
                "توقيع RAR غير معروف، ما غاديش نجرب الفك"
            )
        }
        return Plan(
            argv = listOf(
                "bsdtar",
                // Do not restore permissions/ownership from archive.
                "--no-same-owner",
                "--no-same-permissions",
                // No -P/--insecure: bsdtar must keep its
                // default refusal of absolute/.. entry paths,
                // and auditExtracted re-checks on Android side.
                "-x",
                "-f", guestArchivePath,
                "-C", guestDestDir
            ),
            kind = kind,
            limitsAr = limitsAr
        )
    }

    private fun requireSafeGuestPath(path: String) {
        require(path.startsWith("/")) { "مسار guest خاصو يكون مطلق" }
        require(!path.startsWith("-")) { "مسار كيبدا بـ - مرفوض" }
        require(path.none { it.code < 0x20 }) { "حروف تحكم في المسار" }
        require(path.split('/').none { it == ".." }) {
            "مسار فيه .. مرفوض"
        }
    }

    /**
     * Post-extraction audit on the Android side: every extracted
     * path must stay inside destDir and no symlink may point
     * outside it. bsdtar is trusted for decoding, never for
     * where files land. Returns the offending paths, empty = ok.
     */
    fun auditExtracted(destDir: File): List<String> {
        val destCanon = destDir.canonicalPath
        val bad = mutableListOf<String>()
        destDir.walkTopDown().forEach { file ->
            val canon = file.canonicalPath
            if (canon != destCanon &&
                !canon.startsWith(destCanon + File.separator)
            ) {
                bad.add(file.path)
            }
        }
        return bad
    }
}
