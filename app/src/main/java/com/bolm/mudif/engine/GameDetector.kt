package com.bolm.mudif.engine

import java.io.File

/**
 * Game-vs-program detection from real files only: engine
 * signature files, anti-cheat/launcher/DRM file names, graphics
 * DLL names, and documented exe names. Every claim carries its
 * evidence file; unknown stays unknown, never guessed.
 *
 * Control profile suggestion uses only documented signals
 * (known driving/shooter exe names, genre words in the game
 * name). The user can always override it per game.
 */
object GameDetector {

    enum class Engine(val label: String) {
        UNITY("Unity"), UNREAL("Unreal Engine"), SOURCE("Source"),
        IDTECH("id Tech"), CRYENGINE("CryEngine"),
        REDENGINE("REDengine"), RAGE("RAGE"), GODOT("Godot"),
        GAMEMAKER("GameMaker"), RPG_MAKER("RPG Maker"),
        RENPY("Ren'Py"), UNKNOWN("محرك غير معروف")
    }

    data class Detection(
        val isGame: Boolean,
        val gameScore: Int,
        val engine: Engine,
        val engineEvidence: String?,
        val graphics: Set<LightEngine.GraphicsApi>,
        val antiCheat: List<String>,
        val launchers: List<String>,
        val drm: List<String>,
        val suggestedProfile: ControlProfiles.ProfileId,
        val profileReasonAr: String,
        val reasonsAr: List<String>
    ) {
        /** Kernel anti-cheat that Wine/FEX cannot satisfy. */
        val kernelAntiCheat: Boolean get() = antiCheat.any {
            it.contains("Vanguard") || it.contains("Ricochet") ||
                it.contains("Easy Anti-Cheat") || it.contains("BattlEye")
        }

        fun summaryAr(): String {
            val parts = mutableListOf<String>()
            parts += if (isGame) "لعبة" else "برنامج عادي (بلا إشارات لعبة)"
            if (engine != Engine.UNKNOWN) parts += engine.label
            if (graphics.isNotEmpty()) {
                parts += graphics.joinToString("/") { graphicsLabel(it) }
            }
            parts += "تحكم: ${suggestedProfile.labelAr}"
            return parts.joinToString(" · ")
        }

        fun warningAr(): String? {
            val warnings = mutableListOf<String>()
            if (antiCheat.isNotEmpty()) {
                warnings += "حماية ضد الغش: ${antiCheat.joinToString("، ")}" +
                    if (kernelAntiCheat) {
                        " (حماية نواة، غالبا ما غاديش تخدم في Wine/FEX)"
                    } else ""
            }
            if (launchers.isNotEmpty()) {
                warnings += "مشغّل/حساب: ${launchers.joinToString("، ")}" +
                    " (خاص تسجيل دخول رسمي، بلا تجاوز حماية)"
            }
            if (drm.isNotEmpty()) {
                warnings += "حماية نسخ: ${drm.joinToString("، ")}"
            }
            return warnings.takeIf { it.isNotEmpty() }?.joinToString("\n")
        }
    }

    fun graphicsLabel(api: LightEngine.GraphicsApi): String = when (api) {
        LightEngine.GraphicsApi.DIRECT3D12 -> "Direct3D 12"
        LightEngine.GraphicsApi.DIRECT3D11 -> "Direct3D 11"
        LightEngine.GraphicsApi.DIRECT3D10 -> "Direct3D 10"
        LightEngine.GraphicsApi.DIRECT3D9 -> "Direct3D 9"
        LightEngine.GraphicsApi.VULKAN -> "Vulkan"
        LightEngine.GraphicsApi.OPENGL -> "OpenGL"
        LightEngine.GraphicsApi.NONE -> "رسوميات غير معروفة"
    }

    /**
     * Detect from a game folder on disk. [exeRelativePath] is the
     * chosen exe, [exeGraphics] the PE-sniffed API from
     * PcGameLibrary.inspectExe. File walk is capped so a huge
     * GTA-sized folder stays fast (names only, no content read
     * except small marker files).
     */
    fun detect(
        gameDir: File,
        gameName: String,
        exeRelativePath: String,
        exeGraphics: LightEngine.GraphicsApi?
    ): Detection {
        val paths = collectPaths(gameDir)
        return detectFromPaths(paths, gameName, exeRelativePath, exeGraphics)
    }

    fun collectPaths(gameDir: File, cap: Int = 20000): List<String> {
        if (!gameDir.isDirectory) return emptyList()
        val out = ArrayList<String>()
        gameDir.walkTopDown().maxDepth(6).forEach { file ->
            if (out.size >= cap) return@forEach
            val rel = file.relativeTo(gameDir).path.replace(File.separatorChar, '/')
            if (rel.isNotEmpty()) out += rel
        }
        return out
    }

    fun detectFromPaths(
        rawPaths: List<String>,
        gameName: String,
        exeRelativePath: String,
        exeGraphics: LightEngine.GraphicsApi?
    ): Detection {
        val paths = rawPaths.map { it.replace('\\', '/').lowercase() }
        val names = paths.map { it.substringAfterLast('/') }.toSet()
        val exeName = exeRelativePath.substringAfterLast('/').lowercase()
        val reasons = mutableListOf<String>()

        fun has(name: String) = name in names
        fun pathContains(fragment: String): String? =
            paths.firstOrNull { fragment in it }
        fun nameStarts(prefix: String): String? =
            paths.firstOrNull { it.substringAfterLast('/').startsWith(prefix) }

        // ---- engine signatures (real files, evidence kept) ----
        var engine = Engine.UNKNOWN
        var evidence: String? = null
        fun claim(found: Engine, ev: String?, whyAr: String) {
            if (engine == Engine.UNKNOWN && ev != null) {
                engine = found
                evidence = ev
                reasons += whyAr
            }
        }
        claim(Engine.RAGE,
            pathContains(".rpf")?.takeIf {
                exeName in setOf("gta5.exe", "rdr2.exe", "playgtav.exe") ||
                    pathContains("update/update.rpf") != null
            },
            "ملفات .rpf ديال RAGE")
        claim(Engine.REDENGINE,
            when {
                has("redprelauncher.exe") -> "redprelauncher.exe"
                pathContains("archive/pc/content/") != null &&
                    exeName in setOf("cyberpunk2077.exe", "witcher3.exe") ->
                    "archive/pc/content"
                else -> null
            },
            "ملفات REDengine")
        claim(Engine.UNITY,
            when {
                has("unityplayer.dll") -> "UnityPlayer.dll"
                has("globalgamemanagers") -> "globalgamemanagers"
                pathContains("_data/managed/") != null -> "_Data/Managed"
                else -> null
            },
            "ملفات Unity")
        claim(Engine.UNREAL,
            when {
                nameStarts("pakchunk") != null -> nameStarts("pakchunk")
                pathContains("engine/binaries/") != null -> "Engine/Binaries"
                has("unrealengine") -> "UnrealEngine"
                else -> null
            },
            "ملفات Unreal Engine")
        claim(Engine.CRYENGINE,
            when {
                has("crysystem.dll") -> "CrySystem.dll"
                nameStarts("cryengine") != null -> nameStarts("cryengine")
                else -> null
            },
            "ملفات CryEngine")
        claim(Engine.SOURCE,
            if (has("gameinfo.txt") && (pathContains("/materials/") != null ||
                    pathContains("materials/") != null)
            ) "gameinfo.txt + materials" else null,
            "ملفات Source")
        claim(Engine.IDTECH,
            when {
                nameStarts("idtech") != null -> nameStarts("idtech")
                paths.any { it.endsWith(".pk4") } -> ".pk4"
                else -> null
            },
            "ملفات id Tech")
        claim(Engine.GODOT,
            when {
                has("project.godot") -> "project.godot"
                paths.any { it.endsWith(".pck") } &&
                    nameStarts("godot") != null -> ".pck + Godot"
                else -> null
            },
            "ملفات Godot")
        claim(Engine.GAMEMAKER,
            if (has("data.win")) "data.win" else null,
            "ملف data.win ديال GameMaker")
        claim(Engine.RPG_MAKER,
            when {
                has("rpg_core.js") -> "rpg_core.js"
                paths.any { it.endsWith(".rgss3a") || it.endsWith(".rgss2a") } ->
                    ".rgss"
                else -> null
            },
            "ملفات RPG Maker")
        claim(Engine.RENPY,
            if (pathContains("renpy/") != null && has("script.rpyc")) {
                "renpy/ + script.rpyc"
            } else null,
            "ملفات Ren'Py")

        // ---- graphics from DLL names + PE sniff ----
        val graphics = linkedSetOf<LightEngine.GraphicsApi>()
        if (exeGraphics != null && exeGraphics != LightEngine.GraphicsApi.NONE) {
            graphics += exeGraphics
        }
        if (has("d3d12.dll")) graphics += LightEngine.GraphicsApi.DIRECT3D12
        if (has("d3d11.dll") || has("dxgi.dll")) graphics += LightEngine.GraphicsApi.DIRECT3D11
        if (has("d3d10.dll") || has("d3d10_1.dll")) graphics += LightEngine.GraphicsApi.DIRECT3D10
        if (has("d3d9.dll")) graphics += LightEngine.GraphicsApi.DIRECT3D9
        if (has("vulkan-1.dll")) graphics += LightEngine.GraphicsApi.VULKAN
        if (has("opengl32.dll")) graphics += LightEngine.GraphicsApi.OPENGL

        // ---- anti-cheat / launcher / DRM (file-name truth) ----
        val antiCheat = mutableListOf<String>()
        if (pathContains("easyanticheat") != null) antiCheat += "Easy Anti-Cheat"
        if (has("beclient_x64.dll") || has("beclient.dll") ||
            pathContains("battleye/") != null
        ) antiCheat += "BattlEye"
        if (has("vgk.sys") || pathContains("vanguard/") != null) {
            antiCheat += "Riot Vanguard"
        }
        if (pathContains("ricochet") != null) antiCheat += "Ricochet"
        if (has("gameguard.des") || pathContains("nprotect/") != null) {
            antiCheat += "nProtect GameGuard"
        }
        if (pathContains("xigncode") != null) antiCheat += "XIGNCODE"

        val launchers = mutableListOf<String>()
        if (has("steam_api64.dll") || has("steam_api.dll")) launchers += "Steam"
        if (has("eossdk-win64-shipping.dll") || has("eossdk-win32-shipping.dll")) {
            launchers += "Epic Online Services"
        }
        if (has("galaxy64.dll") || has("galaxy.dll")) launchers += "GOG Galaxy"
        if (has("playgtav.exe") || pathContains("rockstar games launcher") != null) {
            launchers += "Rockstar Games Launcher"
        }
        if (has("uplay_r1_loader64.dll") || pathContains("ubisoft connect") != null) {
            launchers += "Ubisoft Connect"
        }
        if (has("eaappinstaller.exe") || pathContains("electronic arts/") != null) {
            launchers += "EA app"
        }

        val drm = mutableListOf<String>()
        if (pathContains("denuvo") != null) drm += "Denuvo"

        // ---- game vs ordinary program score ----
        var score = 0
        if (engine != Engine.UNKNOWN) score += 3
        if (graphics.isNotEmpty()) score += 2
        if (antiCheat.isNotEmpty() || launchers.isNotEmpty()) score += 2
        if (exeName in KNOWN_GAME_EXES) {
            score += 3
            reasons += "ملف تشغيل لعبة معروف: $exeName"
        }
        val assetDirs = listOf(
            "assets/", "content/", "data/", "pak/", "paks/",
            "textures/", "models/", "audio/", "music/", "levels/",
            "maps/", "saves/"
        )
        if (assetDirs.any { pathContains(it) != null }) {
            score += 1
            reasons += "مجلدات أصول لعبة"
        }
        if (paths.any { it.endsWith(".pak") || it.endsWith(".rpf") ||
                it.endsWith(".wad") || it.endsWith(".assets") }
        ) {
            score += 1
            reasons += "ملفات أصول مضغوطة ديال الألعاب"
        }
        val programSignals = listOf(
            "unins000.exe", "setup.exe", "install.exe"
        )
        if (exeName in programSignals) score -= 3
        val isGame = score >= 3
        if (!isGame) reasons += "ما لقينا إشارات لعبة كافية، كيتعامل كبرنامج عادي"

        // ---- control profile suggestion (documented signals) ----
        val haystack = (gameName + " " + exeName).lowercase()
        val (profile, profileReason) = when {
            exeName in DRIVING_EXES ->
                ControlProfiles.ProfileId.DRIVING to
                    "لعبة قيادة/عالم مفتوح معروفة ($exeName): RT تسارع، LT فرامل"
            DRIVING_WORDS.any { it in haystack } ->
                ControlProfiles.ProfileId.DRIVING to
                    "اسم اللعبة فيه إشارة قيادة"
            exeName in SHOOTER_EXES ->
                ControlProfiles.ProfileId.SHOOTER to
                    "لعبة تصويب معروفة ($exeName): RT إطلاق، LT تصويب"
            SHOOTER_WORDS.any { it in haystack } ->
                ControlProfiles.ProfileId.SHOOTER to
                    "اسم اللعبة فيه إشارة تصويب"
            exeName in PLATFORMER_EXES ->
                ControlProfiles.ProfileId.PLATFORMER to
                    "لعبة منصات معروفة ($exeName)"
            PLATFORMER_WORDS.any { it in haystack } ->
                ControlProfiles.ProfileId.PLATFORMER to
                    "اسم اللعبة فيه إشارة منصات"
            else ->
                ControlProfiles.ProfileId.GENERIC to
                    "بلا إشارة نوع موثقة: ملف عام، بدلو من البطاقة أو القائمة"
        }

        return Detection(
            isGame = isGame,
            gameScore = score,
            engine = engine,
            engineEvidence = evidence,
            graphics = graphics,
            antiCheat = antiCheat,
            launchers = launchers,
            drm = drm,
            suggestedProfile = profile,
            profileReasonAr = profileReason,
            reasonsAr = reasons
        )
    }

    private val KNOWN_GAME_EXES = setOf(
        "gta5.exe", "rdr2.exe", "cyberpunk2077.exe", "witcher3.exe",
        "eldenring.exe", "sekiro.exe", "darksoulsiii.exe",
        "hl2.exe", "cs2.exe", "dota2.exe", "portal2.exe",
        "doom.exe", "doometernalx64vk.exe", "quake.exe",
        "minecraft.exe", "terraria.exe", "stardew valley.exe",
        "hollow knight.exe", "celeste.exe", "cuphead.exe",
        "fifa23.exe", "fc24.exe", "pes2021.exe", "efootball.exe",
        "forzahorizon5.exe", "nfsheat.exe", "needforspeedheat.exe"
    )

    private val DRIVING_EXES = setOf(
        "gta5.exe", "rdr2.exe", "forzahorizon5.exe", "forzahorizon4.exe",
        "nfsheat.exe", "needforspeedheat.exe", "fifa23.exe",
        "fc24.exe", "pes2021.exe", "efootball.exe",
        "eurotrucks2.exe", "amtrucks.exe", "assettocorsa.exe"
    )

    private val SHOOTER_EXES = setOf(
        "cs2.exe", "hl2.exe", "doom.exe", "doometernalx64vk.exe",
        "quake.exe", "portal2.exe", "valorant.exe",
        "cod.exe", "modernwarfare.exe", "apex_legends.exe",
        "fortniteclient-win64-shipping.exe", "overwatch.exe"
    )

    private val PLATFORMER_EXES = setOf(
        "celeste.exe", "hollow knight.exe", "cuphead.exe",
        "terraria.exe", "stardew valley.exe", "ori.exe",
        "oriandtheblindforest.exe", "shovel knight.exe"
    )

    private val DRIVING_WORDS = listOf(
        "racing", "race", "drift", "driving", "grand theft",
        "need for speed", "forza", "truck simulator", "سباق", "قيادة"
    )

    private val SHOOTER_WORDS = listOf(
        "shooter", "doom", "quake", "counter-strike", "تصويب"
    )

    private val PLATFORMER_WORDS = listOf(
        "platformer", "celeste", "hollow knight", "منصات"
    )
}
