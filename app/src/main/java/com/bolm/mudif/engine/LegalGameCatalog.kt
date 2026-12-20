package com.bolm.mudif.engine

import org.json.JSONObject
import java.io.BufferedReader
import java.util.Locale

/**
 * Legal game sources for real trials (p240).
 *
 * Every card comes from a real official source record, never from
 * a hand-written list: Flathub free-license games (arch-checked),
 * Debian main games (DFSG-free, size from the Packages index), and
 * itch.io free/demo games from the official free RSS feed.
 * No piracy source, no DRM bypass, no invented numbers: a field
 * the source does not publish (e.g. Flathub download size) stays
 * null and the card says the size is unknown.
 */
object LegalGameCatalog {

    enum class Source(val labelAr: String) {
        FLATHUB("Flathub حر"),
        DEBIAN("Debian حر"),
        ITCH("itch.io مجاني")
    }

    enum class InstallKind { FLATPAK, APT, OFFICIAL_PAGE }

    data class LegalGame(
        val id: String,
        val name: String,
        val summary: String,
        val source: Source,
        /** Platforms the source itself declares, e.g. Linux/Windows. */
        val platforms: List<String>,
        /** Genre/category as the source declares it; "" = undeclared. */
        val genre: String,
        /** Real size from the source index; null = not published. */
        val sizeBytes: Long?,
        /** Real cover/icon URL from the source; "" = none published. */
        val coverUrl: String,
        val license: String,
        val installKind: InstallKind,
        /** flatpak app id / apt package / official page URL. */
        val installRef: String,
        val pageUrl: String,
        val demo: Boolean,
        /** Source index proves a build for the guest arch. */
        val archVerified: Boolean
    )

    // ---------- Flathub (free license only, arch-checked) ----------

    fun parseFlathub(json: String, guestArch: String): List<LegalGame> {
        val wantArch = if (guestArch == "x86_64" || guestArch == "amd64") {
            "x86_64"
        } else {
            "aarch64"
        }
        val hits = JSONObject(json).optJSONArray("hits") ?: return emptyList()
        val out = ArrayList<LegalGame>()
        for (i in 0 until hits.length()) {
            val o = hits.optJSONObject(i) ?: continue
            if (!o.optBoolean("is_free_license", false)) continue
            val arches = o.optJSONArray("arches")
            var hasArch = false
            if (arches != null) {
                for (j in 0 until arches.length()) {
                    if (arches.optString(j) == wantArch) hasArch = true
                }
            }
            if (!hasArch) continue
            val appId = o.optString("app_id")
            if (appId.isBlank()) continue
            val subs = o.optJSONArray("sub_categories")
            val genre = if (subs != null && subs.length() > 0) {
                subs.optString(0)
            } else {
                ""
            }
            out.add(
                LegalGame(
                    id = "flathub:$appId",
                    name = o.optString("name").ifBlank { appId },
                    summary = o.optString("summary"),
                    source = Source.FLATHUB,
                    platforms = listOf("Linux"),
                    genre = genre,
                    sizeBytes = null,
                    coverUrl = o.optString("icon"),
                    license = o.optString("project_license"),
                    installKind = InstallKind.FLATPAK,
                    installRef = appId,
                    pageUrl = "https://flathub.org/apps/$appId",
                    demo = false,
                    archVerified = true
                )
            )
        }
        return out
    }

    /** Real screenshot cover from the Flathub appstream record. */
    fun parseFlathubCover(appstreamJson: String): String {
        val shots = JSONObject(appstreamJson).optJSONArray("screenshots")
            ?: return ""
        for (i in 0 until shots.length()) {
            val sizes = shots.optJSONObject(i)?.optJSONArray("sizes") ?: continue
            var best = ""
            var bestW = -1
            for (j in 0 until sizes.length()) {
                val s = sizes.optJSONObject(j) ?: continue
                val w = s.optString("width").toIntOrNull() ?: 0
                if (w > bestW) {
                    bestW = w
                    best = s.optString("src")
                }
            }
            if (best.isNotBlank()) return best
        }
        return ""
    }

    // ---------- Debian main games (size from Packages index) ----------

    fun parseDebianGames(reader: BufferedReader): List<LegalGame> {
        val out = ArrayList<LegalGame>()
        var pkg = ""
        var section = ""
        var desc = ""
        var size = -1L
        var installedKb = -1L
        fun flush() {
            if (pkg.isNotBlank() && section == "games" &&
                !pkg.endsWith("-data") && !pkg.endsWith("-dbg") &&
                !pkg.startsWith("lib")
            ) {
                out.add(
                    LegalGame(
                        id = "debian:$pkg",
                        name = pkg,
                        summary = desc,
                        source = Source.DEBIAN,
                        platforms = listOf("Linux"),
                        genre = "games",
                        sizeBytes = when {
                            installedKb > 0 -> installedKb * 1024
                            size > 0 -> size
                            else -> null
                        },
                        coverUrl = "",
                        license = "DFSG-free (Debian main)",
                        installKind = InstallKind.APT,
                        installRef = pkg,
                        pageUrl = "https://packages.debian.org/trixie/$pkg",
                        demo = false,
                        archVerified = true
                    )
                )
            }
            pkg = ""; section = ""; desc = ""; size = -1; installedKb = -1
        }
        reader.forEachLine { line ->
            when {
                line.isBlank() -> flush()
                line.startsWith("Package: ") ->
                    pkg = line.substringAfter(": ").trim()
                line.startsWith("Section: ") ->
                    section = line.substringAfter(": ").trim()
                line.startsWith("Description: ") ->
                    desc = line.substringAfter(": ").trim()
                line.startsWith("Size: ") ->
                    size = line.substringAfter(": ").trim().toLongOrNull() ?: -1
                line.startsWith("Installed-Size: ") ->
                    installedKb =
                        line.substringAfter(": ").trim().toLongOrNull() ?: -1
            }
        }
        flush()
        return out
    }

    // ---------- itch.io free/demo (official RSS) ----------

    private val ITCH_ITEM = Regex("""<item>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
    private val ITCH_TITLE = Regex("""<title>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL)
    private val ITCH_LINK = Regex("""<link>(.*?)</link>""", RegexOption.DOT_MATCHES_ALL)
    private val ITCH_IMG = Regex("""<img[^>]+src="([^"]+)"""")
    private val ITCH_TAG = Regex("""\[([^\]]+)\]""")
    private val ITCH_PLATFORMS = setOf("Windows", "macOS", "Linux", "Android")

    fun parseItchRss(xml: String): List<LegalGame> {
        val out = ArrayList<LegalGame>()
        for (m in ITCH_ITEM.findAll(xml)) {
            val item = m.groupValues[1]
            val rawTitle = unescapeXml(
                ITCH_TITLE.find(item)?.groupValues?.get(1) ?: continue
            ).trim()
            val link = unescapeXml(
                ITCH_LINK.find(item)?.groupValues?.get(1) ?: ""
            ).trim()
            if (rawTitle.isBlank() || !link.startsWith("https://")) continue
            val tags = ITCH_TAG.findAll(rawTitle).map { it.groupValues[1].trim() }
                .toList()
            val name = rawTitle.replace(ITCH_TAG, "").trim()
                .ifBlank { rawTitle }
            val platforms = tags.filter { it in ITCH_PLATFORMS }
            val genre = tags.firstOrNull {
                it !in ITCH_PLATFORMS && !it.equals("Free", true) &&
                    !it.equals("DEMO", true) && !it.contains("Off", true)
            } ?: ""
            val cover = ITCH_IMG.find(item)?.groupValues?.get(1) ?: ""
            out.add(
                LegalGame(
                    id = "itch:$link",
                    name = name,
                    summary = "",
                    source = Source.ITCH,
                    platforms = platforms,
                    genre = genre,
                    sizeBytes = null,
                    coverUrl = unescapeXml(cover),
                    license = "مجاني/ديمو من الناشر على itch.io",
                    installKind = InstallKind.OFFICIAL_PAGE,
                    installRef = link,
                    pageUrl = link,
                    demo = tags.any { it.equals("DEMO", true) } ||
                        name.contains("(demo)", true),
                    archVerified = false
                )
            )
        }
        return out
    }

    private fun unescapeXml(s: String): String = s
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&amp;", "&")

    // ---------- filters ----------

    data class Filter(
        val source: Source? = null,
        val platform: String? = null,
        val genre: String? = null,
        /** Max size in bytes; unknown-size games are excluded. */
        val maxSizeBytes: Long? = null,
        val query: String = ""
    )

    fun applyFilter(games: List<LegalGame>, f: Filter): List<LegalGame> =
        games.filter { g ->
            (f.source == null || g.source == f.source) &&
                (f.platform == null || f.platform in g.platforms) &&
                (f.genre == null || g.genre.equals(f.genre, true)) &&
                (f.maxSizeBytes == null ||
                    (g.sizeBytes != null && g.sizeBytes <= f.maxSizeBytes)) &&
                (f.query.isBlank() ||
                    g.name.contains(f.query, true) ||
                    g.summary.contains(f.query, true))
        }

    fun genresOf(games: List<LegalGame>): List<String> =
        games.map { it.genre }.filter { it.isNotBlank() }
            .distinct().sorted()

    fun platformsOf(games: List<LegalGame>): List<String> =
        games.flatMap { it.platforms }.distinct().sorted()

    // ---------- honest compatibility ----------

    enum class Compat(val labelAr: String) {
        PROVEN("خدام مثبت بقياس"),
        ARCH_OK_UNTESTED("متاح لمعمارية جهازك، لم يجرب بعد"),
        PAGE_ONLY("صفحة رسمية، الاستيراد بعد التحميل من الناشر"),
        MEASURED_FAIL("جرب ولم يعمل بثبات")
    }

    fun compatOf(game: LegalGame, trial: TrialRecord?): Compat = when {
        trial != null && trial.verdict == TrialVerdict.PASS -> Compat.PROVEN
        trial != null && trial.verdict == TrialVerdict.FAIL ->
            Compat.MEASURED_FAIL
        game.installKind == InstallKind.OFFICIAL_PAGE -> Compat.PAGE_ONLY
        else -> Compat.ARCH_OK_UNTESTED
    }

    // ---------- 30 second trial ----------

    enum class TrialVerdict { PASS, FAIL, NO_DATA }

    /**
     * One real 30 s trial: FPS samples from the X server frame
     * counter and RAM percent samples, both measured on device.
     * No samples = NO_DATA, never a guessed verdict.
     */
    data class TrialRecord(
        val gameId: String,
        val seconds: Int,
        val avgFps: Double?,
        val minFps: Double?,
        val peakRamPercent: Int?,
        val verdict: TrialVerdict,
        val atMs: Long
    ) {
        fun serialize(): String = listOf(
            gameId, seconds, avgFps ?: "", minFps ?: "",
            peakRamPercent ?: "", verdict.name, atMs
        ).joinToString("|")

        companion object {
            fun parse(line: String): TrialRecord? {
                val p = line.split("|")
                if (p.size != 7) return null
                return TrialRecord(
                    gameId = p[0],
                    seconds = p[1].toIntOrNull() ?: return null,
                    avgFps = p[2].toDoubleOrNull(),
                    minFps = p[3].toDoubleOrNull(),
                    peakRamPercent = p[4].toIntOrNull(),
                    verdict = runCatching { TrialVerdict.valueOf(p[5]) }
                        .getOrNull() ?: return null,
                    atMs = p[6].toLongOrNull() ?: return null
                )
            }
        }
    }

    fun judgeTrial(
        gameId: String,
        seconds: Int,
        fpsSamples: List<Double>,
        ramSamples: List<Int>,
        atMs: Long
    ): TrialRecord {
        val real = fpsSamples.filter { it > 0 }
        if (seconds < 25 || real.isEmpty()) {
            return TrialRecord(
                gameId, seconds, null, null,
                ramSamples.maxOrNull(), TrialVerdict.NO_DATA, atMs
            )
        }
        val avg = real.average()
        val min = real.min()
        val verdict = if (avg >= 20.0 && min >= 10.0) {
            TrialVerdict.PASS
        } else {
            TrialVerdict.FAIL
        }
        return TrialRecord(
            gameId, seconds, avg, min, ramSamples.maxOrNull(), verdict, atMs
        )
    }

    fun trialLabelAr(t: TrialRecord): String = when (t.verdict) {
        TrialVerdict.PASS -> String.format(
            Locale.US, "تجربة %d ثانية: %.1f FPS متوسط، RAM ذروة %s%%",
            t.seconds, t.avgFps ?: 0.0, t.peakRamPercent?.toString() ?: "؟"
        )
        TrialVerdict.FAIL -> String.format(
            Locale.US, "تجربة %d ثانية: %.1f FPS متوسط، غير ثابت",
            t.seconds, t.avgFps ?: 0.0
        )
        TrialVerdict.NO_DATA -> "تجربة بلا قياس FPS، لا حكم"
    }

    fun sizeLabelAr(sizeBytes: Long?): String {
        if (sizeBytes == null) return "الحجم غير منشور في المصدر"
        val mb = sizeBytes / (1024.0 * 1024.0)
        return if (mb >= 1024) {
            String.format(Locale.US, "%.2f GB", mb / 1024)
        } else {
            String.format(Locale.US, "%.0f MB", mb)
        }
    }
}
