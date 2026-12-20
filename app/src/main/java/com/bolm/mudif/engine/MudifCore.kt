package com.bolm.mudif.engine

import java.io.File

/**
 * Mudif Core: one unified layer above FEX/Box64/Wine/DXVK/
 * VKD3D/Turnip/PanVK. It does not replace those engines; it
 * routes each binary by the shortest real path, budgets memory
 * and threads, keeps translation and shader caches per game,
 * substitutes native ARM64 libraries only when they really
 * exist, governs by measurement, learns from every session,
 * and always keeps a safe fallback with rollback.
 *
 * Honest limit, stated in code and UI: "any game" literally is
 * not guaranteed. Kernel anti-cheat, DRM, unsupported CPU
 * instructions, RAM beyond the device, and GPU features the
 * phone does not have can block a title no matter the routing.
 * The goal is the widest compatibility proven by measurement
 * on the same phone, same binary, same route.
 */
object MudifCore {

    data class ThreadBudget(
        val affinity: String,
        val maxThreads: Int,
        val noteAr: String
    )

    data class MemoryBudget(
        val gameRamBudgetMb: Int,
        val textureScale: Double,
        val noteAr: String
    )

    data class CachePlan(
        val root: String,
        val translationCache: String,
        val shaderCache: String,
        val warm: Boolean,
        val sizeBytes: Long
    )

    data class FallbackStep(
        val routeAr: String,
        val whenAr: String,
        val rollbackAr: String
    )

    data class CorePlan(
        val route: LightEngine.Plan,
        val performance: GamePerformance.Profile,
        val benchmark: GamePerformance.BenchmarkChoice,
        val threads: ThreadBudget,
        val memory: MemoryBudget,
        val caches: CachePlan,
        val substitutions: List<GamePerformance.Substitution>,
        val fallbacks: List<FallbackStep>,
        val blockersAr: List<String>,
        val summaryAr: String
    )

    fun threadBudget(capability: GamePerformance.Capability): ThreadBudget {
        val cores = capability.cores
        return when {
            cores >= 8 -> ThreadBudget(
                "4-7", 4,
                "اللعبة على الأنوية الكبيرة، والنظام والترجمة على الباقي"
            )
            cores >= 6 -> ThreadBudget("2-5", 4, "أربعة خيوط على الأنوية القوية")
            cores >= 4 -> ThreadBudget("2-3", 2, "خيطان للعبة حتى لا تختنق الترجمة")
            else -> ThreadBudget("", 0, "عدد الأنوية غير معروف، بلا تقييد")
        }
    }

    fun memoryBudget(
        capability: GamePerformance.Capability,
        performance: GamePerformance.Profile
    ): MemoryBudget {
        val budget = if (capability.ramMb > 0) {
            (capability.ramMb * 0.62).toInt()
        } else 0
        return MemoryBudget(
            gameRamBudgetMb = budget,
            textureScale = performance.textureScale,
            noteAr = if (budget > 0) {
                "سقف ذاكرة اللعبة حوالي $budget MB من ${capability.ramMb} MB، " +
                    "والباقي للنظام والترجمة والدرايفر"
            } else {
                "ذاكرة الجهاز غير مقروءة، بلا سقف مفترض"
            }
        )
    }

    /**
     * Fallback chain, safest last. Every step can roll back:
     * learned profile reset, native overlay off, cache clear,
     * component rollback in ComponentManager.
     */
    fun fallbacks(
        game: PcGameLibrary.Game,
        installed: Map<String, String>
    ): List<FallbackStep> {
        val steps = mutableListOf<FallbackStep>()
        if (game.arch == LightEngine.CpuArch.X86_64 &&
            !installed["fex"].isNullOrBlank() &&
            !installed["box64"].isNullOrBlank()
        ) {
            steps += FallbackStep(
                "FEX أولا، Box64 بديل",
                "إلا فشل FEX في الإقلاع أو علق",
                "الرجوع لملف الأداء المتعلم أو مسحو من البطاقة"
            )
        }
        if (game.graphics == LightEngine.GraphicsApi.DIRECT3D12 &&
            !installed["dxvk"].isNullOrBlank()
        ) {
            steps += FallbackStep(
                "VKD3D-Proton، وDXVK إلا اللعبة عندها مسار Direct3D 11",
                "إلا كان درايفر Vulkan ضعيف مع Direct3D 12",
                "بلا تغيير ملفات اللعبة، غير اختيار المسار"
            )
        }
        steps += FallbackStep(
            "خفض الدقة الداخلية والسقف درجة",
            "إلا قاس الحاكم FPS تحت الهدف أو حرارة عالية",
            "الحاكم يرفع من جديد بعد هامش مستقر"
        )
        steps += FallbackStep(
            "إطفاء استبدال DLL الأصلي",
            "إلا سببت مكتبة أصلية عدم استقرار",
            "زر DLL أصلي في البطاقة، مجلد اللعبة ما كيتبدلش"
        )
        steps += FallbackStep(
            "مسح كاش الشيدر والترجمة",
            "إلا تفسد الكاش بعد تحديث مكون",
            "أول تشغيل موالي يعاود يبنيه"
        )
        steps += FallbackStep(
            "رجوع نسخة المكون السابقة",
            "إلا كسر تحديث DXVK أو Wine أو الدرايفر لعبة كانت خدامة",
            "Rollback في شاشة مكونات محرك ألعاب PC"
        )
        return steps
    }

    fun blockersAr(
        game: PcGameLibrary.Game,
        detection: GameDetector.Detection?
    ): List<String> {
        val out = mutableListOf<String>()
        if (game.antiCheat.isNotBlank()) {
            out += "حماية ضد الغش (${game.antiCheat}) قد تحتاج نواة Windows، " +
                "وهادشي ما كاينش في Wine/FEX"
        }
        if (game.launchers.isNotBlank()) {
            out += "مشغّل/حماية (${game.launchers}) خاصو تسجيل رسمي، بلا تجاوز"
        }
        if (game.arch == LightEngine.CpuArch.UNKNOWN) {
            out += "معمارية exe غير معروفة"
        }
        if (detection != null && !detection.isGame) {
            out += "هادا مصنف برنامج عادي ماشي لعبة"
        }
        return out
    }

    /**
     * Build the full core plan for one launch. Pure except for
     * cache size and substitution scan on host files.
     */
    fun plan(
        game: PcGameLibrary.Game,
        installed: Map<String, String>,
        capability: GamePerformance.Capability,
        rootfsDir: File,
        gameDir: File,
        nativeDirs: List<File>,
        detection: GameDetector.Detection? = null,
        deviceKey: String
    ): CorePlan {
        val mode = runCatching { GamePerformance.Mode.valueOf(game.perfMode) }
            .getOrDefault(GamePerformance.Mode.AUTO)
        val fallback = GamePerformance.choose(
            capability, game.sizeBytes, mode,
            game.perfLearnedScale, game.perfLearnedCap
        )
        val benchmark = GamePerformance.benchmarkChoice(
            capability,
            GamePerformance.loadHistory(rootfsDir, game.id),
            fallback.renderScale, fallback.frameCapFps, deviceKey
        )
        val performance = GamePerformance.choose(
            capability, game.sizeBytes, mode,
            benchmark.scale, benchmark.cap
        )
        val route = LightEngine.plan(
            binary = LightEngine.BinaryProfile(
                sha256 = game.exeSha256,
                kind = LightEngine.BinaryKind.WINDOWS,
                arch = game.arch,
                graphics = game.graphics,
                workload = performance.workload
            ),
            device = LightEngine.DeviceProfile(
                deviceKey = deviceKey,
                gpuFamily = capability.gpuFamily,
                gpuModel = capability.gpuModel,
                hasPanVk = !installed["panvk"].isNullOrBlank(),
                hasTurnip = !installed["turnip"].isNullOrBlank(),
                hasVendorVulkan = true,
                ramMb = capability.ramMb,
                displayRefreshHz = capability.refreshHz,
                thermalHeadroom = !capability.hot
            ),
            mode = when (mode) {
                GamePerformance.Mode.PERFORMANCE ->
                    LightEngine.OptimizationMode.MAX_BATTERY
                GamePerformance.Mode.QUALITY ->
                    LightEngine.OptimizationMode.MAX_SMOOTHNESS
                else -> LightEngine.OptimizationMode.BALANCED
            },
            components = installed
        )
        val cacheRoot = GamePerformance.guestCacheRoot(game.id)
        val caches = CachePlan(
            root = cacheRoot,
            translationCache = "$cacheRoot/fex+$cacheRoot/box64",
            shaderCache = "$cacheRoot/dxvk+$cacheRoot/vkd3d+$cacheRoot/mesa",
            warm = GamePerformance.cacheWarm(rootfsDir, game.id),
            sizeBytes = GamePerformance.cacheSizeBytes(rootfsDir, game.id)
        )
        val substitutions = if (game.nativeSubstitution) {
            GamePerformance.scanSubstitutions(gameDir, nativeDirs)
        } else emptyList()
        val blockers = blockersAr(game, detection)
        val summary = "الطريق: ${route.layers.joinToString(" + ")}، " +
            "${performance.summaryAr}، " +
            (if (caches.warm) "الكاش دافئ" else "الكاش يبنى أول تشغيل") +
            (if (substitutions.isNotEmpty()) {
                "، ${substitutions.size} مكتبة أصلية ARM64"
            } else "") +
            ". ${benchmark.reasonAr}."
        return CorePlan(
            route = route,
            performance = performance,
            benchmark = benchmark,
            threads = threadBudget(capability),
            memory = memoryBudget(capability, performance),
            caches = caches,
            substitutions = substitutions,
            fallbacks = fallbacks(game, installed),
            blockersAr = blockers,
            summaryAr = summary
        )
    }
}
