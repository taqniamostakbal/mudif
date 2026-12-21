package com.bolm.mudif.ui.store

import android.content.Context
import android.os.Build
import com.bolm.mudif.engine.UnifiedStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Live free catalog. Debian main only (DFSG-free) for the guest
 * architecture, plus Flathub desktop apps whose license is free
 * and whose published arches include the guest. Curated entries
 * win deduplication, so their tested seals and Arabic text stay.
 * Live entries are never marked tested: availability for this
 * architecture is proven by the source index, working on this
 * phone is not, and the card says so.
 */
object LiveCatalog {
    private const val CACHE_MS = 24L * 60 * 60 * 1000

    fun load(context: Context, guestArch: String): List<StoreProgram> {
        val curated = StoreCatalog.load(context)
        // p243: a blank guestArch (Debian not ready / probe
        // failed) used to skip the whole live catalog. Fall back
        // to the phone ABI so Debian/Flathub programs still show.
        val resolved = UnifiedStore.resolveGuestArch(
            guestArch, Build.SUPPORTED_ABIS.firstOrNull() ?: ""
        )
        val arch = debianArch(resolved) ?: return curated
        val live = try {
            cachedOrFetch(context, arch, resolved)
        } catch (e: Exception) {
            emptyList()
        }
        if (live.isEmpty()) return curated
        val curatedApt = curated.mapNotNull { it.apt }.toHashSet()
        val curatedFlatpak = curated.mapNotNull { it.flatpakId }.toHashSet()
        val seen = HashSet<String>()
        val merged = ArrayList<StoreProgram>(curated.size + live.size)
        merged.addAll(curated)
        for (p in live) {
            if (p.apt != null && p.apt in curatedApt) continue
            if (p.flatpakId != null && p.flatpakId in curatedFlatpak) continue
            if (!seen.add(p.id)) continue
            merged.add(p)
        }
        return merged
    }

    private fun debianArch(guestArch: String): String? = when (guestArch) {
        "aarch64", "arm64" -> "arm64"
        "x86_64", "amd64" -> "amd64"
        else -> null
    }

    private fun cachedOrFetch(
        context: Context,
        debianArch: String,
        guestArch: String
    ): List<StoreProgram> {
        val file = File(context.filesDir, "live-catalog-v2-$debianArch.json")
        if (file.isFile && System.currentTimeMillis() - file.lastModified() < CACHE_MS) {
            parseCache(file.readText())?.let { if (it.isNotEmpty()) return it }
        }
        val fresh = fetchDebian(debianArch) + fetchFlathub(guestArch)
        if (fresh.isNotEmpty()) {
            try {
                file.writeText(serialize(fresh))
            } catch (e: Exception) {
                // Cache is an optimisation; the live list still shows.
            }
            return fresh
        }
        // Network failed: a stale cache beats an empty store.
        if (file.isFile) parseCache(file.readText())?.let { return it }
        return emptyList()
    }

    /**
     * Real Debian program icons from the official DEP-11
     * AppStream metadata for trixie/main: Package -> remote
     * 128x128 icon URL on appstream.debian.org. Packages.gz
     * itself publishes no icon, which is why live Debian rows
     * used to fall back to a generic cube. A package with no
     * AppStream icon stays icon-less (honest letter tile in
     * the UI), never a borrowed or invented icon.
     */
    private fun fetchDebianIcons(arch: String): Map<String, String> {
        val url = "https://deb.debian.org/debian/dists/trixie/main/" +
            "dep11/Components-$arch.yml.gz"
        val icons = HashMap<String, String>()
        var pkg = ""
        var icon = ""
        fun flush() {
            if (pkg.isNotBlank() && icon.isNotBlank()) {
                icons.putIfAbsent(pkg, icon)
            }
            pkg = ""; icon = ""
        }
        open(url).use { input ->
            GZIPInputStream(input).bufferedReader().use { reader ->
                reader.forEachLine { line ->
                    val t = line.trim()
                    when {
                        t == "---" -> flush()
                        t.startsWith("Package: ") ->
                            pkg = t.substringAfter(": ").trim()
                        t.startsWith("- url: ") &&
                            t.contains("/icons/128x128/") &&
                            !t.contains("@2") -> {
                            val rel = t.substringAfter("- url: ").trim()
                            icon = "https://appstream.debian.org/" +
                                "media/trixie/$rel"
                        }
                    }
                }
            }
        }
        flush()
        return icons
    }

    private fun fetchDebian(arch: String): List<StoreProgram> {
        val icons = runCatching { fetchDebianIcons(arch) }
            .getOrDefault(emptyMap())
        val url = "https://deb.debian.org/debian/dists/trixie/main/binary-$arch/Packages.gz"
        val out = ArrayList<StoreProgram>()
        open(url).use { input ->
            GZIPInputStream(input).bufferedReader().use { reader ->
                var pkg = ""
                var section = ""
                var desc = ""
                fun flush() {
                    val category = debianCategory(section)
                    if (pkg.isNotBlank() && category != null && isUserPackage(pkg, section)) {
                        out.add(
                            program(
                                id = "debian:$pkg",
                                name = pkg,
                                desc = desc.ifBlank { "برنامج حر من Debian" },
                                category = category,
                                method = "apt",
                                apt = pkg,
                                binary = pkg,
                                flatpakId = null,
                                icon = icons[pkg] ?: "",
                                source = "Debian"
                            )
                        )
                    }
                    pkg = ""; section = ""; desc = ""
                }
                reader.forEachLine { line ->
                    when {
                        line.isBlank() -> flush()
                        line.startsWith("Package: ") -> pkg = line.substringAfter(": ").trim()
                        line.startsWith("Section: ") -> section = line.substringAfter(": ").trim()
                        line.startsWith("Description: ") ->
                            desc = line.substringAfter(": ").trim()
                    }
                }
                flush()
            }
        }
        return out
    }

    private fun isUserPackage(pkg: String, section: String): Boolean {
        if (section in setOf("libs", "libdevel", "devel", "debug", "doc", "metapackages")) {
            return false
        }
        if (pkg.startsWith("lib") && !pkg.startsWith("libreoffice")) return false
        return !pkg.endsWith("-dev") && !pkg.endsWith("-dbg") &&
            !pkg.endsWith("-doc") && !pkg.endsWith("-data") &&
            !pkg.endsWith("-common") && !pkg.endsWith("-dbg-sym") &&
            !pkg.startsWith("fonts-") || section == "fonts"
    }

    private fun debianCategory(section: String): String? = when (section) {
        "games" -> "games"
        "net", "web", "mail", "news" -> "internet"
        "editors", "graphics", "sound", "video" -> "media"
        "office", "text" -> "office"
        "science", "math", "education" -> "dev"
        "fonts" -> "fonts"
        "admin", "utils", "misc", "x11", "gnome", "kde", "xfce",
        "system", "shells", "database", "interpreters", "python",
        "java", "ruby", "perl", "otherosfs", "embedded", "electronics",
        "hamradio", "introspection", "lisp", "ocaml", "php", "vcs" -> "system"
        else -> null
    }

    private fun fetchFlathub(guestArch: String): List<StoreProgram> {
        val wantArch = if (guestArch == "x86_64" || guestArch == "amd64") "x86_64" else "aarch64"
        val categories = listOf(
            "game" to "games", "network" to "internet", "office" to "office",
            "audio-video" to "media", "graphics" to "media",
            "development" to "dev", "education" to "dev", "science" to "dev",
            "system" to "system", "utility" to "system"
        )
        val out = ArrayList<StoreProgram>()
        val seen = HashSet<String>()
        for ((remote, category) in categories) {
            var page = 1
            while (page <= 30) {
                val url = "https://flathub.org/api/v2/collection/category/$remote" +
                    "?page=$page&per_page=100&locale=en"
                val hits = try {
                    JSONObject(open(url).bufferedReader().use { it.readText() })
                        .optJSONArray("hits") ?: JSONArray()
                } catch (e: Exception) {
                    break
                }
                if (hits.length() == 0) break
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
                    if (appId.isBlank() || !seen.add(appId)) continue
                    val name = o.optString("name").ifBlank { appId }
                    out.add(
                        program(
                            id = "flathub:$appId",
                            name = name,
                            desc = o.optString("summary")
                                .ifBlank { "تطبيق حر من Flathub" },
                            category = category,
                            method = "flatpak",
                            apt = null,
                            binary = "flatpak",
                            flatpakId = appId,
                            icon = o.optString("icon"),
                            source = "Flathub"
                        )
                    )
                }
                if (hits.length() < 100) break
                page++
            }
        }
        return out
    }

    private fun program(
        id: String, name: String, desc: String, category: String,
        method: String, apt: String?, binary: String?,
        flatpakId: String?, icon: String, source: String
    ) = StoreProgram(
        id = id, name = name, nameEn = name, desc = desc,
        category = category, method = method, apt = apt, binary = binary,
        deb = null, debArm64 = null, debPackage = null, script = null,
        font = null, win32 = null, icon = icon, flags = null,
        runAs = null, process = null, tested = null,
        source = source, flatpakId = flatpakId
    )

    private fun open(url: String) =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            setRequestProperty("User-Agent", "Mudif")
        }.inputStream

    private fun serialize(programs: List<StoreProgram>): String {
        val arr = JSONArray()
        for (p in programs) {
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("desc", p.desc)
                put("category", p.category); put("method", p.method)
                put("apt", p.apt ?: JSONObject.NULL)
                put("binary", p.binary ?: JSONObject.NULL)
                put("flatpakId", p.flatpakId ?: JSONObject.NULL)
                put("icon", p.icon); put("source", p.source)
            })
        }
        return JSONObject().put("programs", arr).toString()
    }

    private fun parseCache(text: String): List<StoreProgram>? = try {
        val arr = JSONObject(text).getJSONArray("programs")
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            program(
                id = o.getString("id"), name = o.getString("name"),
                desc = o.optString("desc"), category = o.getString("category"),
                method = o.getString("method"),
                apt = o.optString("apt").takeIf { it.isNotBlank() && it != "null" },
                binary = o.optString("binary").takeIf { it.isNotBlank() && it != "null" },
                flatpakId = o.optString("flatpakId")
                    .takeIf { it.isNotBlank() && it != "null" },
                icon = o.optString("icon"), source = o.optString("source", "Debian")
            )
        }
    } catch (e: Exception) {
        null
    }
}
