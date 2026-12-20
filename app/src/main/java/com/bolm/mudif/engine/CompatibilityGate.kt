package com.bolm.mudif.engine

import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Strict compatibility gate, evaluated before every launch and
 * shown on the game card as a matrix state.
 *
 * Strict means strict: a known kernel anti-cheat or hard DRM
 * blocks the launch outright (no "try anyway" button), a GPU
 * feature the driver really lacks blocks with the feature named,
 * and a game whose measured/estimated RAM cannot fit the device
 * budget blocks with the numbers shown. Nothing here bypasses
 * DRM or anti-cheat, ever: the guidance is always the official
 * route (official sign-in, official offline mode when the game
 * itself offers one, or the officially supported platform).
 *
 * Unknown stays unknown: a feature nobody probed is a warning,
 * not a block and not a promise. "Proven working" requires a
 * measured session of 30 s+ on this same device; anything else
 * is untested, however complete the component chain looks.
 */
object CompatibilityGate {

    enum class MatrixState(val labelAr: String) {
        PROVEN_WORKING("خدام مثبت في هاد التيليفون"),
        NEEDS_COMPONENT("يحتاج مكون"),
        BLOCKED_ANTICHEAT("محبوس: anti-cheat"),
        BLOCKED_DRM("محبوس: DRM"),
        BLOCKED_MEMORY("محبوس: ذاكرة"),
        BLOCKED_GPU("محبوس: GPU"),
        UNTESTED("غير مختبر في هاد التيليفون")
    }

    /**
     * Real Vulkan facts when a probe provided them. Null fields
     * are unprobed, never assumed. [sourceAr] says where the
     * facts came from so the UI never overstates them.
     */
    data class VulkanFeatures(
        val apiMajor: Int? = null,
        val apiMinor: Int? = null,
        val storageBuffer8BitAccess: Boolean? = null,
        val geometryShader: Boolean? = null,
        val tessellationShader: Boolean? = null,
        val samplerAnisotropy: Boolean? = null,
        val textureCompressionBc: Boolean? = null,
        val sourceAr: String = "غير مفحوص"
    ) {
        fun atLeast(major: Int, minor: Int): Boolean? {
            val a = apiMajor ?: return null
            val b = apiMinor ?: return null
            return a > major || (a == major && b >= minor)
        }
        val versionLabel: String
            get() = if (apiMajor != null && apiMinor != null) {
                "Vulkan $apiMajor.$apiMinor"
            } else "Vulkan غير مفحوص"
    }

    data class GpuChoice(
        val routeAr: String,
        val componentVersion: String?,
        val driverAr: String,
        /** Exact missing feature when the GPU blocks, else null. */
        val missingFeatureAr: String?,
        val adviceAr: String
    )

    data class MemoryPlan(
        val estimatedMb: Int,
        /** Measured peak on this device, null when never measured. */
        val measuredMb: Int?,
        val budgetMb: Int,
        val texturePoolMb: Int,
        val textureScaleCap: Double,
        val lowMemory: Boolean,
        val blocked: Boolean,
        val summaryAr: String
    )

    data class GateResult(
        val state: MatrixState,
        val canLaunch: Boolean,
        val blockersAr: List<String>,
        val warningsAr: List<String>,
        val guidanceAr: List<String>,
        val gpu: GpuChoice,
        val memory: MemoryPlan,
        val summaryAr: String
    )

    /** Anti-cheat that needs a Windows kernel driver: Wine/FEX
     *  cannot satisfy it and we do not try to evade it. */
    val KERNEL_ANTICHEAT = listOf(
        "Riot Vanguard", "Ricochet", "Easy Anti-Cheat", "BattlEye"
    )

    /** Hard DRM that only official activation can satisfy. */
    val HARD_DRM = listOf("Denuvo")

    fun evaluate(
        game: PcGameLibrary.Game,
        detection: GameDetector.Detection?,
        installed: Map<String, String>,
        capability: GamePerformance.Capability,
        features: VulkanFeatures,
        history: List<GamePerformance.SessionRecord>,
        deviceKey: String,
        zinkAvailable: Boolean = false
    ): GateResult {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val guidance = mutableListOf<String>()
        var state: MatrixState? = null
        fun block(s: MatrixState, msg: String) {
            blockers += msg
            if (state == null) state = s
        }

        // ---- anti-cheat: kernel means blocked, no try-anyway ----
        val antiCheat = detection?.antiCheat
            ?: game.antiCheat.split("، ").filter { it.isNotBlank() }
        val kernel = antiCheat.filter { name ->
            KERNEL_ANTICHEAT.any { name.contains(it, ignoreCase = true) }
        }
        if (kernel.isNotEmpty()) {
            block(
                MatrixState.BLOCKED_ANTICHEAT,
                "حماية ضد الغش بنواة Windows (${kernel.joinToString("، ")}): " +
                    "Wine/FEX ما عندهمش نواة Windows، والتشغيل محبوس بصراحة"
            )
            guidance += "العب النسخة الرسمية المدعومة على منصتها، أو وضع offline " +
                "رسمي إن وفرته اللعبة بنفسها بلا anti-cheat. " +
                "مضيف ما كيتجاوزش الحماية وما كيخفيش راسو منها."
        }
        val otherAc = antiCheat - kernel.toSet()
        if (otherAc.isNotEmpty()) {
            warnings += "حماية ضد الغش (${otherAc.joinToString("، ")}): " +
                "قد ترفض Wine حتى بلا نواة، والتجربة هي الحكم"
        }

        // ---- DRM / launcher: official route only ----
        val drm = detection?.drm ?: emptyList()
        val hardDrm = drm.filter { name ->
            HARD_DRM.any { name.contains(it, ignoreCase = true) }
        }
        if (hardDrm.isNotEmpty()) {
            block(
                MatrixState.BLOCKED_DRM,
                "حماية نسخ (${hardDrm.joinToString("، ")}): التفعيل الرسمي " +
                    "هو الطريق الوحيد، والتشغيل محبوس حتى يتفعل رسميا"
            )
            guidance += "فعّل اللعبة من المتجر أو المشغّل الرسمي بحسابك. " +
                "مضيف ما كيكسرش DRM وما كيستعملش نسخ معدلة."
        }
        val launchers = detection?.launchers
            ?: game.launchers.split("، ").filter { it.isNotBlank() }
        if (launchers.isNotEmpty()) {
            warnings += "مشغّل/حساب (${launchers.joinToString("، ")}): " +
                "خاص تسجيل دخول رسمي داخل المشغّل، بلا تجاوز"
            guidance += "سجل دخولك رسميا في ${launchers.joinToString("، ")} " +
                "إلا طلبته اللعبة، بنفس حسابك اللي شريتي بيه."
        }

        // ---- components ----
        val missing = PcGameLibrary.missingComponents(
            game, installed, capability.gpuFamily
        )
        if (missing.isNotEmpty()) {
            block(
                MatrixState.NEEDS_COMPONENT,
                "مكونات ناقصة: ${missing.joinToString("، ")}"
            )
            guidance += "ثبت الناقص من شاشة مكونات محرك ألعاب PC وعاود."
        }

        // ---- GPU route + exact missing feature ----
        val gpu = gpuChoice(game, installed, capability, features, zinkAvailable)
        if (gpu.missingFeatureAr != null) {
            block(
                MatrixState.BLOCKED_GPU,
                "GPU/درايفر ناقصو ${gpu.missingFeatureAr}"
            )
            guidance += gpu.adviceAr
        } else if (gpu.adviceAr.isNotBlank()) {
            warnings += gpu.adviceAr
        }

        // ---- memory: measured beats estimated, budget is hard ----
        val memory = memoryPlan(game, capability, history, deviceKey)
        if (memory.blocked) {
            block(
                MatrixState.BLOCKED_MEMORY,
                "ذاكرة اللعبة المقدرة ${memory.estimatedMb} MB فوق سقف " +
                    "الجهاز ${memory.budgetMb} MB حتى بملف ذاكرة منخفضة"
            )
            guidance += "سكر تطبيقات أخرى، أو العب على جهاز بذاكرة أكبر. " +
                "مضيف ما غاديش يطلق لعبة غادي تقتلها الذاكرة في الوسط."
        } else if (memory.lowMemory) {
            warnings += "ذاكرة ضيقة: ملف ذاكرة منخفضة مفعل " +
                "(خامات x${memory.textureScaleCap}، سقف خامات " +
                "${memory.texturePoolMb} MB، إفراغ كاش ألعاب أخرى قبل التشغيل)"
        }
        if (capability.ramMb <= 0) {
            warnings += "ذاكرة الجهاز غير مقروءة، تقدير الذاكرة بلا سقف مؤكد"
        }

        // ---- proven only from a measured 30 s+ session here ----
        val proven = history.any {
            it.deviceKey == deviceKey && it.seconds >= 30 && it.avgFps > 0
        }
        val finalState = state ?: if (proven) {
            MatrixState.PROVEN_WORKING
        } else MatrixState.UNTESTED
        val summary = "التوافق: ${finalState.labelAr} · ${gpu.routeAr} · " +
            memory.summaryAr
        return GateResult(
            state = finalState,
            canLaunch = blockers.isEmpty(),
            blockersAr = blockers,
            warningsAr = warnings,
            guidanceAr = guidance,
            gpu = gpu,
            memory = memory,
            summaryAr = summary
        )
    }

    /**
     * Pick the graphics route from real installed components and
     * probed features. DXVK 3.x needs Vulkan 1.4 +
     * storageBuffer8BitAccess; DXVK 2.7.1 and VKD3D-Proton 3.2
     * need Vulkan 1.3. Turnip on Adreno 6xx is documented in our
     * own component manifest as lacking storageBuffer8BitAccess,
     * so that combination blocks with the feature named instead
     * of failing silently at game start.
     */
    fun gpuChoice(
        game: PcGameLibrary.Game,
        installed: Map<String, String>,
        capability: GamePerformance.Capability,
        features: VulkanFeatures,
        zinkAvailable: Boolean = false
    ): GpuChoice {
        val driver = when {
            capability.gpuFamily == LightEngine.GpuFamily.ADRENO &&
                !installed["turnip"].isNullOrBlank() -> "Turnip"
            capability.gpuFamily == LightEngine.GpuFamily.MALI &&
                !installed["panvk"].isNullOrBlank() -> "PanVK (تجريبي على Mali)"
            else -> "درايفر Vulkan ديال النظام"
        }
        val dxvkVersion = componentVersion(installed["dxvk"])
        return when (game.graphics) {
            LightEngine.GraphicsApi.DIRECT3D9,
            LightEngine.GraphicsApi.DIRECT3D10,
            LightEngine.GraphicsApi.DIRECT3D11 -> {
                val major = dxvkVersion?.substringBefore('.')?.toIntOrNull()
                when {
                    dxvkVersion == null -> GpuChoice(
                        "DXVK فوق $driver", null, driver, null,
                        "DXVK غير مثبت بعد"
                    )
                    major != null && major >= 3 -> {
                        val vulkan14 = features.atLeast(1, 4)
                        val knownMissing = when {
                            features.storageBuffer8BitAccess == false ->
                                "storageBuffer8BitAccess (خاص DXVK $dxvkVersion)"
                            driver == "Turnip" && isAdreno6xx(capability.gpuModel) ->
                                "storageBuffer8BitAccess " +
                                    "(Turnip على Adreno 6xx ما كيوفرهاش)"
                            vulkan14 == false ->
                                "Vulkan 1.4 (عندك ${features.versionLabel}، " +
                                    "وDXVK $dxvkVersion خاصو 1.4)"
                            else -> null
                        }
                        if (knownMissing != null) {
                            GpuChoice(
                                "DXVK $dxvkVersion فوق $driver", dxvkVersion,
                                driver, knownMissing,
                                "ثبت DXVK 2.7.1 من مكونات محرك ألعاب PC: " +
                                    "هي النسخة المتوافقة مع هاد الدرايفر."
                            )
                        } else {
                            GpuChoice(
                                "DXVK $dxvkVersion فوق $driver", dxvkVersion,
                                driver, null,
                                if (features.storageBuffer8BitAccess == null) {
                                    "DXVK $dxvkVersion خاصو Vulkan 1.4 و" +
                                        "storageBuffer8BitAccess، والخاصية " +
                                        "غير مفحوصة في هاد الدرايفر (${features.sourceAr})"
                                } else ""
                            )
                        }
                    }
                    else -> {
                        val vulkan13 = features.atLeast(1, 3)
                        if (vulkan13 == false) {
                            GpuChoice(
                                "DXVK $dxvkVersion فوق $driver", dxvkVersion,
                                driver,
                                "Vulkan 1.3 (عندك ${features.versionLabel}، " +
                                    "وDXVK $dxvkVersion خاصو 1.3)",
                                "حدّث درايفر Vulkan إن أمكن، أو لعبة " +
                                    "Direct3D أقدم بمسار WineD3D."
                            )
                        } else {
                            GpuChoice(
                                "DXVK $dxvkVersion فوق $driver", dxvkVersion,
                                driver, null,
                                if (vulkan13 == null) {
                                    "نسخة Vulkan غير مفحوصة (${features.sourceAr})، " +
                                        "وDXVK $dxvkVersion خاصو 1.3"
                                } else ""
                            )
                        }
                    }
                }
            }
            LightEngine.GraphicsApi.DIRECT3D12 -> {
                val vkd3dVersion = componentVersion(installed["vkd3d-proton"])
                val vulkan13 = features.atLeast(1, 3)
                when {
                    vkd3dVersion == null -> GpuChoice(
                        "VKD3D-Proton فوق $driver", null, driver, null,
                        "VKD3D-Proton غير مثبت بعد"
                    )
                    vulkan13 == false -> GpuChoice(
                        "VKD3D-Proton $vkd3dVersion فوق $driver",
                        vkd3dVersion, driver,
                        "Vulkan 1.3 (عندك ${features.versionLabel}، " +
                            "وVKD3D-Proton خاصو 1.3)",
                        "إلا اللعبة عندها مسار Direct3D 11، بدلو من " +
                            "إعداداتها الرسمية وخليه على DXVK 2.7.1."
                    )
                    else -> GpuChoice(
                        "VKD3D-Proton $vkd3dVersion فوق $driver",
                        vkd3dVersion, driver, null,
                        listOfNotNull(
                            if (vulkan13 == null) {
                                "نسخة Vulkan غير مفحوصة (${features.sourceAr})"
                            } else null,
                            if (features.geometryShader == false) {
                                "geometryShader غير متوفرة، بعض ألعاب " +
                                    "Direct3D 12 غادي ترفض"
                            } else null,
                            if (features.tessellationShader == false) {
                                "tessellationShader غير متوفرة، بعض ألعاب " +
                                    "Direct3D 12 غادي ترفض"
                            } else null
                        ).joinToString("؛ ")
                    )
                }
            }
            LightEngine.GraphicsApi.VULKAN -> GpuChoice(
                "Vulkan مباشرة فوق $driver", null, driver,
                if (features.atLeast(1, 1) == false) {
                    "Vulkan 1.1 (عندك ${features.versionLabel})"
                } else null,
                if (features.apiMajor == null) {
                    "نسخة Vulkan غير مفحوصة (${features.sourceAr})"
                } else ""
            )
            LightEngine.GraphicsApi.OPENGL -> if (zinkAvailable) {
                GpuChoice(
                    "OpenGL عبر Zink فوق $driver", null, driver, null, ""
                )
            } else {
                GpuChoice(
                    "OpenGL عبر WineD3D/درايفر النظام", null, driver, null,
                    "Zink غير موجود في النظام الضيف، المسار هو OpenGL " +
                        "الأصلي بلا ترجمة Vulkan"
                )
            }
            LightEngine.GraphicsApi.NONE -> GpuChoice(
                "بلا رسوميات معروفة", null, driver, null,
                "واجهة الرسوميات غير مكتشفة من ملفات اللعبة"
            )
        }
    }

    fun isAdreno6xx(gpuModel: String): Boolean {
        val n = Regex("adreno\\D*(\\d{3})").find(gpuModel.lowercase())
            ?.groupValues?.get(1)?.toIntOrNull() ?: return false
        return n in 600..699
    }

    /** Installed guest path carries the pinned version segment. */
    fun componentVersion(guestPath: String?): String? {
        if (guestPath.isNullOrBlank()) return null
        return Regex("""/(\d+\.\d+(?:\.\d+)?)(?:/|$)""")
            .findAll(guestPath).lastOrNull()?.groupValues?.get(1)
    }

    /**
     * RAM estimate: a measured peak on this device wins; else a
     * workload heuristic labelled as an estimate. 32-bit games
     * are capped by their address space. Budget is the MudifCore
     * 62% ceiling; beyond 130% of it even the low-memory profile
     * cannot save the launch, so the gate blocks with numbers.
     */
    fun memoryPlan(
        game: PcGameLibrary.Game,
        capability: GamePerformance.Capability,
        history: List<GamePerformance.SessionRecord>,
        deviceKey: String
    ): MemoryPlan {
        val measured = if (capability.ramMb > 0) {
            history.filter { it.deviceKey == deviceKey && it.peakRamPercent > 0 }
                .maxOfOrNull { it.peakRamPercent * capability.ramMb / 100 }
        } else null
        val workload = GamePerformance.workloadFor(game.sizeBytes)
        var estimate = measured ?: when (workload) {
            LightEngine.WorkloadClass.LIGHT -> 640
            LightEngine.WorkloadClass.MEDIUM -> 1792
            LightEngine.WorkloadClass.BIG -> 3584
            LightEngine.WorkloadClass.EXTREME -> 6144
        }
        if (game.arch == LightEngine.CpuArch.X86) {
            estimate = min(estimate, 3072)
        }
        val budget = if (capability.ramMb > 0) {
            (capability.ramMb * 0.62).toInt()
        } else 0
        val lowMemory = budget > 0 && estimate > budget * 0.8
        val blocked = budget > 0 && estimate > budget * 1.3
        val texturePool = when {
            budget <= 0 -> 512
            lowMemory -> max(128, (budget * 0.3).toInt())
            else -> min(2048, max(256, (budget * 0.45).toInt()))
        }
        val textureCap = when {
            blocked || (budget > 0 && estimate > budget) -> 0.25
            lowMemory -> 0.5
            workload == LightEngine.WorkloadClass.EXTREME -> 0.25
            workload == LightEngine.WorkloadClass.BIG -> 0.5
            else -> 1.0
        }
        val summary = if (measured != null) {
            "ذاكرة مقاسة في هاد التيليفون: ذروة $measured MB" +
                if (budget > 0) " من سقف $budget MB" else ""
        } else {
            "ذاكرة مقدرة حوالي $estimate MB (تقدير من حجم اللعبة، ماشي قياس)" +
                if (budget > 0) " من سقف $budget MB" else ""
        }
        return MemoryPlan(
            estimatedMb = estimate,
            measuredMb = measured,
            budgetMb = budget,
            texturePoolMb = texturePool,
            textureScaleCap = textureCap,
            lowMemory = lowMemory,
            blocked = blocked,
            summaryAr = summary
        )
    }

    /**
     * Free non-essential cache before a tight launch: other
     * games' shader/translation caches are rebuildable, so the
     * oldest go first until the total fits [maxTotalBytes]. The
     * launching game's own cache is never touched. Returns the
     * bytes actually freed.
     */
    fun trimOtherCaches(
        rootfsDir: File,
        keepGameId: String,
        maxTotalBytes: Long
    ): Long {
        val root = File(rootfsDir, "root/.mudif-cache")
        if (!root.isDirectory) return 0
        fun sizeOf(dir: File): Long =
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return 0
        var total = dirs.sumOf { sizeOf(it) }
        if (total <= maxTotalBytes) return 0
        var freed = 0L
        val others = dirs.filter { it.name != keepGameId }
            .sortedBy { it.lastModified() }
        for (dir in others) {
            if (total <= maxTotalBytes) break
            val size = sizeOf(dir)
            if (dir.deleteRecursively()) {
                freed += size
                total -= size
            }
        }
        return freed
    }
}
