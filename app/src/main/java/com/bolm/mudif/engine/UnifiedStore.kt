package com.bolm.mudif.engine

/**
 * Unified Mudif store logic (p241): one honest model over the live
 * free catalog (Debian main + Flathub free), legal game sources
 * (itch.io free/demo), imported PC games with real covers, and the
 * official storefronts. Clean-room concept only: no DroidDeck or
 * KDE code/assets, no piracy source, no DRM bypass, no invented
 * popularity. "Most popular" here means proven on this device or
 * carrying a real tested seal; "editor's choice" means the tested
 * seal only. A storefront with no lawful library API is an
 * official-login route, never a fake synced library.
 */
object UnifiedStore {

    enum class Kind { PROGRAM, LEGAL_GAME, PC_GAME }

    enum class Verdict(val labelAr: String) {
        PROVEN("خدام مثبت بقياس"),
        TESTED_SEAL("مختبر ومثبت بختم حقيقي"),
        ARCH_OK_UNTESTED("متاح لمعمارية جهازك، لم يجرب بعد"),
        PAGE_ONLY("صفحة رسمية، الاستيراد بعد التحميل من الناشر"),
        BLOCKED_PROTECTION("محبوس حماية، الطريق الرسمي فقط"),
        MEASURED_FAIL("جرب ولم يعمل بثبات"),
        UNKNOWN("غير مختبر")
    }

    data class Item(
        val id: String,
        val name: String,
        val summary: String,
        val kind: Kind,
        val source: String,
        val category: String,
        val platforms: List<String>,
        val genre: String,
        val sizeBytes: Long?,
        /** Real icon/cover URL or local cover path; "" = none. */
        val cover: String,
        val testedSeal: String?,
        val installed: Boolean,
        val verdict: Verdict,
        val pageUrl: String
    )

    // ---------- official storefronts, lawful routes only ----------

    enum class Storefront(
        val label: String,
        val officialUrl: String,
        /** True only when a lawful public feed is integrated. */
        val feedIntegrated: Boolean,
        val noteAr: String
    ) {
        STEAM(
            "Steam", "https://store.steampowered.com", false,
            "تسجيل رسمي فقط؛ المزامنة الرسمية الوحيدة Web API بمفتاحك، لا استخراج depot ولا مكتبة مزيفة"
        ),
        EPIC(
            "Epic Games", "https://store.epicgames.com", false,
            "لا API رسمي لمكتبة Epic؛ Legendary GPL غير مدمج، إن ثبتّه بنفسك نكشفه ونقرأ سجلّه المحلي"
        ),
        GOG(
            "GOG", "https://www.gog.com", false,
            "لا API رسمي لمكتبة GOG؛ gogdl GPL غير مدمج، ملفاتك القانونية تستورد كما هي"
        ),
        XBOX(
            "Xbox", "https://www.xbox.com", false,
            "تسجيل رسمي فقط، لا وعد بتشغيل مكتبة Xbox محليا"
        ),
        ITCH(
            "itch.io", "https://itch.io/games/free", true,
            "مجاني وديمو من RSS الرسمي، التحميل من صفحة الناشر"
        ),
        FLATHUB(
            "Flathub", "https://flathub.org", true,
            "رخص حرة فقط ومتحقق من معمارية الضيف"
        ),
        DEBIAN(
            "Debian", "https://packages.debian.org/trixie/", true,
            "Debian main الحر فقط"
        )
    }

    // ---------- engine route, honest per component ----------

    data class EngineRoute(
        val component: String,
        val stateAr: String,
        val usable: Boolean
    )

    /**
     * Route summary from real component states. Proton stays
     * source-required until a lawful redistributable ARM64
     * artifact exists; Wine is the working Windows layer route.
     */
    fun engineRoutes(states: Map<String, String>): List<EngineRoute> {
        fun route(id: String, name: String): EngineRoute {
            val s = states[id] ?: "NOT_INSTALLED"
            return when (s) {
                "INSTALLED" -> EngineRoute(name, "مثبت", true)
                "VENDOR" -> EngineRoute(name, "درايفر النظام", true)
                "SOURCE_REQUIRED" ->
                    EngineRoute(name, "يحتاج بناء مصدر قانوني", false)
                "BROKEN" -> EngineRoute(name, "مثبت لكنه معطوب", false)
                else -> EngineRoute(name, "غير مثبت", false)
            }
        }
        return listOf(
            route("proton", "Proton"),
            route("wine", "Wine"),
            route("fex", "FEX"),
            route("box64", "Box64"),
            route("dxvk", "DXVK"),
            route("vkd3d-proton", "VKD3D-Proton"),
            route("turnip", "Turnip"),
            route("panvk", "PanVK"),
            route("mali-vendor", "Mali vendor Vulkan")
        )
    }

    fun engineReady(routes: List<EngineRoute>): Boolean {
        val usable = routes.filter { it.usable }.map { it.component }.toSet()
        val windows = "Wine" in usable || "Proton" in usable
        val cpu = "FEX" in usable || "Box64" in usable
        val gpu = "DXVK" in usable || "VKD3D-Proton" in usable
        val driver = "Turnip" in usable || "PanVK" in usable ||
            "Mali vendor Vulkan" in usable
        return windows && cpu && gpu && driver
    }

    // ---------- sections from real signals only ----------

    /** Proven here first: measured pass, tested seal, installed. */
    fun mostPopular(items: List<Item>, limit: Int = 12): List<Item> =
        items.filter {
            it.verdict == Verdict.PROVEN ||
                it.verdict == Verdict.TESTED_SEAL || it.installed
        }.sortedWith(
            compareByDescending<Item> { it.verdict == Verdict.PROVEN }
                .thenByDescending { it.verdict == Verdict.TESTED_SEAL }
                .thenByDescending { it.installed }
                .thenBy { it.name.lowercase() }
        ).take(limit)

    /** Editor's choice = real tested seal, nothing else. */
    fun editorsChoice(items: List<Item>, limit: Int = 12): List<Item> =
        items.filter { !it.testedSeal.isNullOrBlank() }
            .sortedBy { it.name.lowercase() }.take(limit)

    fun categoryCounts(items: List<Item>): Map<String, Int> =
        items.groupingBy { it.category }.eachCount()

    // ---------- filters ----------

    data class Filter(
        val query: String = "",
        val source: String? = null,
        val platform: String? = null,
        val genre: String? = null,
        val maxSizeBytes: Long? = null,
        val installedOnly: Boolean = false
    )

    fun applyFilter(items: List<Item>, f: Filter): List<Item> =
        items.filter { item ->
            (f.source == null || item.source == f.source) &&
                (f.platform == null || f.platform in item.platforms) &&
                (f.genre == null ||
                    item.genre.equals(f.genre, true) ||
                    item.category.equals(f.genre, true)) &&
                // Unknown size is not "too big": catalog programs
                // publish no size, and hiding them all under a
                // size chip emptied the store (p243). Known sizes
                // still respect the cap; unknown stays visible
                // with its honest "size not published" label.
                (f.maxSizeBytes == null ||
                    item.sizeBytes == null ||
                    item.sizeBytes <= f.maxSizeBytes) &&
                (!f.installedOnly || item.installed) &&
                (f.query.isBlank() ||
                    item.name.contains(f.query, true) ||
                    item.summary.contains(f.query, true))
        }

    /**
     * Guest arch for the live catalog. When Debian is not ready
     * yet (or the guest probe failed) guestArch is blank and the
     * live Debian/Flathub catalog was skipped entirely, leaving
     * only the curated list (p243). The phone ABI is the honest
     * fallback: arm64-v8a guests are aarch64, x86_64 stays x86_64,
     * anything else has no live catalog.
     */
    fun resolveGuestArch(guestArch: String, abi: String): String =
        when (guestArch) {
            "aarch64", "arm64", "x86_64", "amd64" -> guestArch
            else -> when (abi) {
                "arm64-v8a" -> "aarch64"
                "x86_64" -> "x86_64"
                else -> ""
            }
        }

    fun sourcesOf(items: List<Item>): List<String> =
        items.map { it.source }.distinct().sorted()

    fun platformsOf(items: List<Item>): List<String> =
        items.flatMap { it.platforms }.distinct().sorted()

    fun genresOf(items: List<Item>): List<String> =
        (items.map { it.genre } + items.map { it.category })
            .filter { it.isNotBlank() }.distinct().sorted()

    // ---------- verdicts ----------

    fun programVerdict(
        testedSeal: String?,
        trial: LegalGameCatalog.TrialRecord?
    ): Verdict = when {
        trial?.verdict == LegalGameCatalog.TrialVerdict.PASS ->
            Verdict.PROVEN
        trial?.verdict == LegalGameCatalog.TrialVerdict.FAIL ->
            Verdict.MEASURED_FAIL
        !testedSeal.isNullOrBlank() -> Verdict.TESTED_SEAL
        else -> Verdict.ARCH_OK_UNTESTED
    }

    fun pcGameVerdict(
        antiCheat: String,
        launchers: String,
        trial: LegalGameCatalog.TrialRecord?
    ): Verdict = when {
        trial?.verdict == LegalGameCatalog.TrialVerdict.PASS ->
            Verdict.PROVEN
        trial?.verdict == LegalGameCatalog.TrialVerdict.FAIL ->
            Verdict.MEASURED_FAIL
        antiCheat.isNotBlank() -> Verdict.BLOCKED_PROTECTION
        launchers.isNotBlank() -> Verdict.PAGE_ONLY
        else -> Verdict.UNKNOWN
    }

    // ---------- session save (per game, measured only) ----------

    data class SessionSave(
        val gameId: String,
        val profile: String,
        val seconds: Int,
        val avgFps: Double?,
        val peakRamPercent: Int?,
        val savedAtMs: Long
    ) {
        fun serialize(): String = listOf(
            gameId, profile, seconds, avgFps ?: "",
            peakRamPercent ?: "", savedAtMs
        ).joinToString("|")

        companion object {
            fun parse(line: String): SessionSave? {
                val p = line.split("|")
                if (p.size != 6) return null
                return SessionSave(
                    gameId = p[0], profile = p[1],
                    seconds = p[2].toIntOrNull() ?: return null,
                    avgFps = p[3].toDoubleOrNull(),
                    peakRamPercent = p[4].toIntOrNull(),
                    savedAtMs = p[5].toLongOrNull() ?: return null
                )
            }
        }
    }
}
