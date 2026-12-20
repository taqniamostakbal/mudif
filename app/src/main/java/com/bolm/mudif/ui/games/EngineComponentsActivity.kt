package com.bolm.mudif.ui.games

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bolm.mudif.engine.ComponentIndex
import com.bolm.mudif.engine.ComponentManager
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.EngineComponents
import com.bolm.mudif.engine.TerminalSession
import com.bolm.mudif.ui.MudifActivity
import com.bolm.mudif.ui.MudifDialog
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.util.Locale

/**
 * مكونات محرك ألعاب PC: the honest component screen.
 *
 * Every card is one pinned manifest entry with its real state read
 * from disk. Downloadable entries install for real: staging download,
 * SHA-256 verify, atomic activate, previous version kept for rollback,
 * remove deletes the component tree. Source-required entries have NO
 * install button because no verified redistributable ARM64 artifact
 * exists yet; the card says why and links the source.
 * Nothing here claims any game runs: that needs the full chain
 * plus a proof record on the same phone.
 */
class EngineComponentsActivity : MudifActivity() {
    private companion object {
        const val PREFS = "mudif-components"
        const val PREF_CHANNEL = "channel"
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var listLayout: LinearLayout
    private var busy = false

    private fun componentsRoot(): File =
        File(DebianSystem.debianRootfsDir(this), "opt/mudif-engine")

    private fun manager(): ComponentManager {
        val root = componentsRoot()
        val appCtx = applicationContext
        return ComponentManager(root, zstdExtractor = { archive, destDir ->
            // Android has no zstd in stdlib; the Debian guest does the
            // extraction for real (installing zstd from Debian first
            // if missing). Paths are guest paths under /opt.
            fun guest(file: File): String =
                ComponentManager.GUEST_ROOT + "/" +
                    file.relativeTo(root).path.replace(File.separatorChar, '/')
            val cmd = "command -v zstd >/dev/null 2>&1 || apt-get install -y zstd; " +
                "mkdir -p '${guest(destDir)}' && " +
                "tar --zstd -xf '${guest(archive)}' -C '${guest(destDir)}'"
            val result = TerminalSession.runCommandDebian(appCtx, cmd, 180, 900)
            if (result.exitCode != 0) {
                throw IllegalStateException(
                    "guest-extract-failed: " +
                        result.output.lines().lastOrNull { it.isNotBlank() }.orEmpty()
                )
            }
        })
    }

    private fun channel(): ComponentIndex.Channel =
        ComponentIndex.Channel.parse(
            getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(PREF_CHANNEL, "stable") ?: "stable"
        ) ?: ComponentIndex.Channel.STABLE

    private fun channelButtonLabel(): String =
        if (channel() == ComponentIndex.Channel.STABLE) {
            "القناة: stable (بدل لـ nightly)"
        } else {
            "القناة: nightly تجريبية (رجع لـ stable)"
        }

    /**
     * Real device facts for driver auto-pick: Build identity, the
     * Android Vulkan hardware version, and a GPU vendor inferred
     * from SoC hints. The vendor blob version is not readable
     * from here, so it stays null (unprobed) and blob rules in a
     * signed index simply will not fire until a probe exists.
     */
    private fun deviceFacts(): ComponentIndex.DeviceFacts {
        val soc = if (Build.VERSION.SDK_INT >= 31) {
            Build.SOC_MODEL ?: ""
        } else {
            ""
        }
        val hints = listOf(
            Build.HARDWARE, Build.BOARD, Build.DEVICE, Build.MODEL, soc,
            if (Build.VERSION.SDK_INT >= 31) {
                Build.SOC_MANUFACTURER ?: ""
            } else {
                ""
            }
        ).joinToString(" ").lowercase()
        val vendor = when {
            "qcom" in hints || "snapdragon" in hints ||
                "adreno" in hints -> "adreno"
            "mediatek" in hints || "mali" in hints ||
                "helio" in hints || "dimensity" in hints ||
                hints.split(' ').any { it.startsWith("mt") } -> "mali"
            else -> null
        }
        val vulkanVersion = runCatching {
            packageManager.systemAvailableFeatures
                .firstOrNull {
                    it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION
                }?.version
        }.getOrNull()
        return ComponentIndex.DeviceFacts(
            gpuVendor = vendor,
            gpuModel = soc.ifBlank { Build.HARDWARE },
            soc = soc.ifBlank { Build.HARDWARE },
            manufacturer = Build.MANUFACTURER,
            deviceModel = Build.MODEL,
            androidApi = Build.VERSION.SDK_INT,
            vulkanMajor = vulkanVersion?.takeIf { it > 0 }?.shr(22),
            vulkanMinor = vulkanVersion?.takeIf { it > 0 }
                ?.shr(12)?.and(0x3FF),
            vendorBlobVersion = null
        )
    }

    /**
     * Driver auto-pick + signed-index trust state, stated
     * honestly: the pick comes from built-in rules over real
     * device facts, and there is no production signing key or
     * published index yet, so index verification fails closed
     * and the pinned manifest + installed versions stay in
     * charge (fallback) until the owner publishes both.
     */
    private fun driverBanner(mgr: ComponentManager): View {
        val facts = deviceFacts()
        val installedIds = mgr.installedGuestPaths().keys
        val rules = ComponentIndex.defaultDriverRules()
        val driver = ComponentIndex.pickDriver(
            rules, "vulkan-driver", facts, channel(), installedIds
        )
        val dxvk = ComponentIndex.pickDriver(
            rules, "dxvk", facts, channel(), installedIds
        )
        fun driverLabel(pick: ComponentIndex.DriverPick): String {
            val preferred = pick.preferredComponentId ?: return "درايفر النظام"
            val name = EngineComponents.manifest
                .firstOrNull { it.id == preferred }?.name ?: preferred
            return if (pick.needsInstall) {
                "$name (غير مثبت، الحالي درايفر النظام)"
            } else {
                name
            }
        }
        val indexState = if (ComponentIndex.PRODUCTION_TRUSTED_KEYS.isEmpty()) {
            "index الموقع: لا مفتاح إنتاج ولا index منشور بعد، التحقق " +
                "مغلق والمثبت يبقى كما هو."
        } else {
            "index الموقع: مفتاح الإنتاج مضمن."
        }
        return MudifGameUi.banner(
            this, MudifGameUi.BannerKind.INFO,
            "الدرايفر المقترح: ${driverLabel(driver)} · " +
                "DXVK ${dxvk.preferredVersion ?: ""}",
            "${driver.reasonAr} القناة: ${channel().name.lowercase()}. " +
                indexState
        ).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = 0
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(12)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(MudifGameUi.screenBg(this@EngineComponentsActivity))
        }
        val header = MudifGameUi.header(
            this, com.bolm.mudif.R.drawable.ic_g_layers,
            "مكونات المحرك",
            "تثبيت موثق بالهاش ورجوع آمن"
        )
        header.addView(MudifGameUi.button(
            this, "حالة بناء المكونات في CI",
            com.bolm.mudif.R.drawable.ic_g_wrench,
            MudifGameUi.ButtonKind.SECONDARY
        ) {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(ComponentManager.BUILD_WORKFLOW_URL))
            )
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(10)
            }
        })
        header.addView(MudifGameUi.button(
            this, channelButtonLabel(),
            com.bolm.mudif.R.drawable.ic_g_swap,
            MudifGameUi.ButtonKind.SECONDARY
        ) {
            val next = if (channel() == ComponentIndex.Channel.STABLE) {
                ComponentIndex.Channel.NIGHTLY
            } else {
                ComponentIndex.Channel.STABLE
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(PREF_CHANNEL, next.name.lowercase()).apply()
            recreate()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(8)
            }
        })
        root.addView(header)
        val scroll = ScrollView(this)
        listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        scroll.addView(listLayout)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refresh()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun stateText(entry: EngineComponents.Entry, mgr: ComponentManager): String =
        when (mgr.state(entry)) {
            EngineComponents.State.INSTALLED -> "مثبتة ومفعلة"
            EngineComponents.State.BROKEN -> "مكسورة: ملفات ناقصة، عاود التثبيت"
            EngineComponents.State.NOT_INSTALLED -> {
                val active = mgr.status(entry.id).activeVersion
                if (active != null) "غير مفعلة (المفعلة: $active)" else "غير مثبتة"
            }
            EngineComponents.State.SOURCE_REQUIRED ->
                "تحتاج بناء من المصدر"
            EngineComponents.State.VENDOR -> "درايفر النظام"
        }

    private fun componentIcon(entry: EngineComponents.Entry): Int = when {
        entry.id.contains("turnip") || entry.id.contains("panvk") ||
            entry.id.contains("mali") -> com.bolm.mudif.R.drawable.ic_g_chip
        entry.id.contains("dxvk") || entry.id.contains("vkd3d") ->
            com.bolm.mudif.R.drawable.ic_g_layers
        entry.id.contains("wine") || entry.id.contains("proton") ->
            com.bolm.mudif.R.drawable.ic_g_code
        entry.id.contains("fex") || entry.id.contains("box") ->
            com.bolm.mudif.R.drawable.ic_g_swap
        else -> com.bolm.mudif.R.drawable.ic_g_wrench
    }

    private fun refresh() {
        listLayout.removeAllViews()
        val mgr = manager()
        val systemReady = DebianSystem.isReady(this)
        val installedCount = EngineComponents.manifest.count {
            mgr.state(it) == EngineComponents.State.INSTALLED
        }
        listLayout.addView(MudifGameUi.banner(
            this,
            if (systemReady) MudifGameUi.BannerKind.INFO
            else MudifGameUi.BannerKind.WARN,
            if (systemReady) {
                "المثبتة: $installedCount من ${EngineComponents.manifest.size}"
            } else {
                "نظام Debian غير جاهز بعد"
            },
            if (systemReady) {
                "الحالة مقروءة من القرص، ماشي من ذاكرة الواجهة."
            } else {
                "التثبيت يحتاج النظام أولا، والمكونات تسكن داخله في /opt/mudif-engine."
            }
        ).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = 0
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(12)
        })
        if (busy) {
            listLayout.addView(MudifGameUi.banner(
                this, MudifGameUi.BannerKind.INFO,
                "كنثبتو مكون دابا",
                "التقدم الحقيقي في نافذة التثبيت، والأزرار مقفلة حتى يسالي."
            ).apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = 0
                (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(12)
            })
        }
        listLayout.addView(driverBanner(mgr))
        for (entry in EngineComponents.manifest) {
            listLayout.addView(card(entry, mgr, systemReady))
        }
    }

    private fun purposeAr(entry: EngineComponents.Entry): String = when {
        entry.id == "dxvk" -> "يترجم DirectX 9 و10 و11 إلى Vulkan"
        entry.id == "vkd3d-proton" -> "يترجم DirectX 12 إلى Vulkan"
        entry.id == "fex" -> "يترجم برامج x86 وx86-64 إلى ARM64"
        entry.id == "box64" -> "يترجم برامج x86-64 إلى ARM64"
        entry.id == "wine" -> "طبقة تشغيل برامج Windows داخل مضيف"
        entry.id == "proton" -> "طبقة ألعاب Windows من Valve، تحتاج بناء ARM64"
        entry.id == "turnip" -> "درايفر Vulkan مفتوح لمعالجات Adreno"
        entry.id == "panvk" -> "درايفر Vulkan تجريبي لمعالجات Mali"
        entry.id == "gamescope" -> "مصغر دقة ورفع صورة FSR داخل الضيف"
        entry.id == "mangohud" -> "عداد FPS وحرارة حقيقي فوق اللعبة"
        entry.id == "fossilize" -> "حفظ خطوط Vulkan لتسريع الإقلاع"
        else -> "درايفر Vulkan الأصلي من نظام الهاتف"
    }

    private fun card(
        entry: EngineComponents.Entry,
        mgr: ComponentManager,
        systemReady: Boolean
    ): View {
        val card = MudifGameUi.card(this)
        val state = mgr.state(entry)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(MudifGameUi.iconTile(this, componentIcon(entry)).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(12)
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        titles.addView(MudifGameUi.title(this, entry.name, 21f))
        titles.addView(MudifGameUi.body(this, purposeAr(entry), 14f).apply {
            setPadding(0, dp(5), 0, 0)
        })
        titles.addView(MudifGameUi.body(
            this, "الإصدار ${entry.version} · ${stateText(entry, mgr)}", 12.5f,
            android.graphics.Color.parseColor("#C4B5FD")
        ).apply { setPadding(0, dp(4), 0, 0) })
        head.addView(titles)
        head.addView(when (state) {
            EngineComponents.State.INSTALLED -> MudifGameUi.chip(
                this, "مثبتة", com.bolm.mudif.R.drawable.ic_g_check,
                MudifGameUi.GREEN, MudifGameUi.GREEN_BG
            )
            EngineComponents.State.BROKEN -> MudifGameUi.chip(
                this, "مكسورة", com.bolm.mudif.R.drawable.ic_g_alert,
                MudifGameUi.RED, MudifGameUi.RED_BG
            )
            EngineComponents.State.SOURCE_REQUIRED -> MudifGameUi.chip(
                this, "من المصدر", com.bolm.mudif.R.drawable.ic_g_wrench,
                MudifGameUi.AMBER, MudifGameUi.AMBER_BG
            )
            EngineComponents.State.VENDOR -> MudifGameUi.chip(
                this, "النظام", com.bolm.mudif.R.drawable.ic_g_chip
            )
            EngineComponents.State.NOT_INSTALLED -> MudifGameUi.chip(
                this, "غير مثبتة", com.bolm.mudif.R.drawable.ic_g_download
            )
        })
        card.addView(head)

        card.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_monitor,
            "المسار", entry.gpuRoute
        ).apply { setPadding(0, dp(14), 0, 0) })
        card.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_chip,
            "المعمارية", entry.arch
        ))
        card.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_shield,
            "الرخصة", entry.license
        ))
        if (entry.sizeBytes > 0) {
            val mb = entry.sizeBytes / 1024.0 / 1024.0
            val needMb = entry.requiredSpaceBytes / 1024.0 / 1024.0
            card.addView(MudifGameUi.infoRow(
                this, com.bolm.mudif.R.drawable.ic_g_cache,
                "الحجم",
                "${String.format(Locale.US, "%.1f", mb)} MB · مساحة ${String.format(Locale.US, "%.0f", needMb)} MB"
            ))
        }
        val slots = mgr.slotStatus(entry.id)
        if (slots.activeSlot != null &&
            (slots.slotAVersion != null || slots.slotBVersion != null)
        ) {
            val bad = slots.badSlot?.let { " · slot $it فشلت في probe" }
                ?: ""
            card.addView(MudifGameUi.infoRow(
                this, com.bolm.mudif.R.drawable.ic_g_rollback,
                "A/B",
                "A=${slots.slotAVersion ?: "-"} · " +
                    "B=${slots.slotBVersion ?: "-"} · " +
                    "المفعلة ${slots.activeSlot}$bad"
            ))
        }
        if (entry.noteAr.isNotBlank()) {
            card.addView(MudifGameUi.body(this, entry.noteAr, 12.5f).apply {
                setPadding(0, dp(8), 0, 0)
            })
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        if (entry.availability == EngineComponents.Availability.DOWNLOADABLE) {
            if (state != EngineComponents.State.INSTALLED) {
                buttons.addView(MudifGameUi.button(
                    this,
                    if (state == EngineComponents.State.BROKEN) {
                        "إعادة التثبيت"
                    } else "تثبيت",
                    com.bolm.mudif.R.drawable.ic_g_download,
                    MudifGameUi.ButtonKind.PRIMARY
                ) { install(entry) }.apply {
                    isEnabled = systemReady && !busy
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        bottomMargin = dp(10)
                    }
                })
            }
            val status = mgr.status(entry.id)
            if (status.previousVersion != null &&
                state == EngineComponents.State.INSTALLED
            ) {
                buttons.addView(MudifGameUi.button(
                    this, "رجوع لـ ${status.previousVersion}",
                    com.bolm.mudif.R.drawable.ic_g_rollback,
                    MudifGameUi.ButtonKind.SECONDARY
                ) { rollback(entry) }.apply {
                    isEnabled = !busy
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        bottomMargin = dp(10)
                    }
                })
            }
            if (status.installedVersions.isNotEmpty()) {
                buttons.addView(MudifGameUi.button(
                    this, "حذف", com.bolm.mudif.R.drawable.ic_g_trash,
                    MudifGameUi.ButtonKind.DANGER
                ) { confirmRemove(entry) }.apply {
                    isEnabled = !busy
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        bottomMargin = dp(10)
                    }
                })
            }
        }
        buttons.addView(MudifGameUi.button(
            this, "المصدر", com.bolm.mudif.R.drawable.ic_g_code,
            MudifGameUi.ButtonKind.SECONDARY
        ) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.sourceUrl)))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
        card.addView(buttons)
        return card
    }

    private fun install(entry: EngineComponents.Entry) {
        if (busy) return
        busy = true
        refresh()
        val progress = MudifDialog.progress(this, "${entry.name} ${entry.version}")
        progress.setIndeterminate(false)
        progress.setProgress(0)
        progress.setStatus("تحميل من المصدر الرسمي...")
        val mgr = manager()
        Thread {
            var error: String? = null
            try {
                mgr.install(entry) { bytes ->
                    val pct = if (entry.sizeBytes > 0) {
                        (bytes * 1000 / entry.sizeBytes).toInt().coerceIn(0, 1000)
                    } else 0
                    uiHandler.post {
                        progress.setProgress(pct)
                        progress.setStatus(
                            "تحميل: ${bytes / 1024 / 1024} / ${entry.sizeBytes / 1024 / 1024} MB"
                        )
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            uiHandler.post {
                progress.dismiss()
                busy = false
                refresh()
                if (error == null) {
                    Snackbar.make(
                        listLayout,
                        "تثبت ${entry.name} ${entry.version} وتحقق SHA-256",
                        Snackbar.LENGTH_LONG
                    ).show()
                } else {
                    MudifDialog.info(
                        this,
                        "فشل التثبيت",
                        "${entry.name} ${entry.version}\n$error\nالنسخة السابقة بقات كما هي.",
                        "حسنا"
                    )
                }
            }
        }.start()
    }

    private fun rollback(entry: EngineComponents.Entry) {
        if (busy) return
        val mgr = manager()
        val version = mgr.rollback(entry.id)
        refresh()
        Snackbar.make(
            listLayout,
            if (version != null) "رجعنا بـ ${entry.name} إلى $version" else "لا توجد نسخة سابقة",
            Snackbar.LENGTH_LONG
        ).show()
    }

    private fun confirmRemove(entry: EngineComponents.Entry) {
        if (busy) return
        MudifDialog.info(
            this,
            "حذف ${entry.name}",
            "غادي تحذف كل النسخ المثبتة من ${entry.name} من /opt/mudif-engine.",
            "حذف",
            onPositive = {
                manager().remove(entry.id)
                refresh()
                Snackbar.make(listLayout, "تحذف ${entry.name}", Snackbar.LENGTH_LONG).show()
            },
            negative = "إلغاء"
        )
    }
}
