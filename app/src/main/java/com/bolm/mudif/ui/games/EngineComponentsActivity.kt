package com.bolm.mudif.ui.games

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
 * from disk. Downloadable entries (DXVK, VKD3D-Proton) install for
 * real: staging download, SHA-256 verify, atomic activate, previous
 * version kept for rollback, remove deletes the component tree.
 * Source-required entries (FEX, Box64, Wine, Proton, Turnip, PanVK)
 * have NO install button because no verified official redistributable
 * ARM64 artifact exists yet; the card says why and links the source.
 * Nothing here claims GTA V or any game runs: that needs the full
 * chain plus a proof record on the same phone.
 */
class EngineComponentsActivity : MudifActivity() {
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#593BFE"))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        header.addView(TextView(this).apply {
            text = "مكونات محرك ألعاب PC"
            textSize = 24f
            setTextColor(Color.WHITE)
        })
        header.addView(TextView(this).apply {
            text = "تثبيت حقيقي بهاش SHA-256 مثبت. اللي ما عندوش artifact موثق ما عندوش زر تثبيت مزيف. Wine وحدو حوالي 474 MB."
            textSize = 14f
            setTextColor(Color.parseColor("#DCD6FF"))
        })
        header.addView(Button(this).apply {
            text = "حالة بناء المكونات في CI"
            setOnClickListener {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(ComponentManager.BUILD_WORKFLOW_URL))
                )
            }
        })
        root.addView(header)
        val scroll = ScrollView(this)
        listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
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
                "تحتاج بناء من المصدر: CI جاهز، التثبيت بعد تثبيت الهاش الحقيقي"
            EngineComponents.State.VENDOR -> "درايفر النظام"
        }

    private fun refresh() {
        listLayout.removeAllViews()
        val mgr = manager()
        val systemReady = DebianSystem.isReady(this)
        if (!systemReady) {
            listLayout.addView(TextView(this).apply {
                text = "نظام Debian غير جاهز بعد: التثبيت يحتاج النظام أولا، والمكونات تسكن داخله في /opt/mudif-engine."
                textSize = 15f
                setPadding(dp(8), dp(8), dp(8), dp(8))
            })
        }
        for (entry in EngineComponents.manifest) {
            listLayout.addView(card(entry, mgr, systemReady))
        }
    }

    private fun card(
        entry: EngineComponents.Entry,
        mgr: ComponentManager,
        systemReady: Boolean
    ): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(12)
            }
            setBackgroundColor(Color.parseColor("#F3F0FF"))
        }
        card.addView(TextView(this).apply {
            text = "${entry.name} ${entry.version}"
            textSize = 18f
            setTextColor(Color.parseColor("#241B4D"))
        })
        val sizeLine = if (entry.sizeBytes > 0) {
            val mb = entry.sizeBytes / 1024.0 / 1024.0
            val needMb = entry.requiredSpaceBytes / 1024.0 / 1024.0
            "\nالحجم: ${String.format(Locale.US, "%.1f", mb)} MB، مساحة مطلوبة تقريبا ${String.format(Locale.US, "%.0f", needMb)} MB"
        } else ""
        card.addView(TextView(this).apply {
            text = "الحالة: ${stateText(entry, mgr)}\n" +
                "الرخصة: ${entry.license}\n" +
                "المعمارية: ${entry.arch}\n" +
                "مسار GPU: ${entry.gpuRoute}$sizeLine\n" +
                entry.noteAr
            textSize = 14f
            setTextColor(Color.parseColor("#3A3266"))
        })
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
            setPadding(0, dp(8), 0, 0)
        }
        val state = mgr.state(entry)
        if (entry.availability == EngineComponents.Availability.DOWNLOADABLE) {
            if (state != EngineComponents.State.INSTALLED) {
                buttons.addView(actionButton("تثبيت") { install(entry) }.apply {
                    isEnabled = systemReady && !busy
                })
            }
            val status = mgr.status(entry.id)
            if (status.previousVersion != null && state == EngineComponents.State.INSTALLED) {
                buttons.addView(actionButton("رجوع لـ ${status.previousVersion}") {
                    rollback(entry)
                }.apply { isEnabled = !busy })
            }
            if (status.installedVersions.isNotEmpty()) {
                buttons.addView(actionButton("حذف") { confirmRemove(entry) }.apply {
                    isEnabled = !busy
                })
            }
        }
        buttons.addView(actionButton("المصدر والرخصة") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.sourceUrl)))
        })
        card.addView(buttons)
        return card
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = dp(8)
            }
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
