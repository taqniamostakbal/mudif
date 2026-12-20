package com.bolm.mudif.ui.games

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bolm.mudif.engine.ComponentManager
import com.bolm.mudif.engine.ControlProfiles
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.GameDetector
import com.bolm.mudif.engine.GuestSession
import com.bolm.mudif.engine.LightEngine
import com.bolm.mudif.engine.PcGameLibrary
import com.bolm.mudif.engine.TerminalSession
import com.bolm.mudif.ui.MudifActivity
import com.bolm.mudif.ui.MudifDialog
import com.bolm.mudif.ui.vnc.VncActivity
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.util.Locale

/**
 * استيراد لعبة PC: folder (SAF tree) or ZIP from the phone, copied
 * into the guest at /root/Games/PC/<game> without touching the
 * source. Exe discovery + PE arch + graphics sniff, library cards
 * with launch/stop/change-exe/delete, missing-component check in
 * Arabic before any launch, and the touch gamepad over the viewer.
 *
 * Honest limits, shown in the UI: importing GTA V or any heavy
 * game does not promise it runs on Nova 9 / Galaxy A07; that is
 * proven only by a 30s run on the same phone. No DRM bypass:
 * games needing kernel anti-cheat or a launcher account stay
 * blocked by their own protection.
 */
class PcGamesActivity : MudifActivity() {
    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var listLayout: LinearLayout
    private var busy = false
    private var pad: TouchControllerOverlay? = null

    private fun gamesRoot(): File =
        PcGameLibrary.hostGamesRoot(DebianSystem.debianRootfsDir(this))

    private fun components(): Map<String, String> =
        ComponentManager(File(DebianSystem.debianRootfsDir(this), "opt/mudif-engine"))
            .installedGuestPaths()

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
            text = "ألعاب PC المستوردة"
            textSize = 24f
            setTextColor(Color.WHITE)
        })
        header.addView(TextView(this).apply {
            text = "استورد مجلد لعبة مفكوك أو ZIP من الهاتف. الأصل ما كيتبدلش. " +
                "الاستيراد ما كيعنيش أن لعبة ثقيلة بحال GTA V غادي تخدم في Nova 9 أو A07: " +
                "الإثبات هو تشغيل 30 ثانية في نفس التيليفون."
            textSize = 14f
            setTextColor(Color.parseColor("#DCD6FF"))
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Button(this).apply {
            text = "استيراد مجلد لعبة"
            setOnClickListener { pickFolder() }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        actions.addView(Button(this).apply {
            text = "استيراد ZIP"
            setOnClickListener { pickZip() }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        header.addView(actions)
        header.addView(Button(this).apply {
            text = "مكونات محرك ألعاب PC"
            setOnClickListener {
                startActivity(Intent(this@PcGamesActivity, EngineComponentsActivity::class.java))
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

    override fun onResume() {
        super.onResume()
        if (::listLayout.isInitialized) refresh()
    }

    // ---------- SAF picking ----------

    private fun pickFolder() {
        if (busy) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION") startActivityForResult(intent, REQ_FOLDER)
    }

    private fun pickZip() {
        if (busy) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "application/zip"
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION") startActivityForResult(intent, REQ_ZIP)
    }

    @Deprecated("SAF result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_FOLDER -> importFolder(uri)
            REQ_ZIP -> importZip(uri)
        }
    }

    private data class SafEntry(val docId: String, val name: String, val isDir: Boolean, val size: Long)

    private fun safChildren(treeUri: Uri, parentDocId: String): List<SafEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val out = mutableListOf<SafEntry>()
        contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            ),
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val mime = cursor.getString(2) ?: ""
                out += SafEntry(
                    docId = cursor.getString(0) ?: continue,
                    name = cursor.getString(1) ?: continue,
                    isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                    size = if (cursor.isNull(3)) 0 else cursor.getLong(3)
                )
            }
        }
        return out
    }

    private fun safName(uri: Uri, isTree: Boolean): String {
        val docUri = if (isTree) {
            DocumentsContract.buildDocumentUriUsingTree(
                uri, DocumentsContract.getTreeDocumentId(uri)
            )
        } else uri
        contentResolver.query(
            docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0) ?: "PC Game"
        }
        return "PC Game"
    }

    private fun safSize(uri: Uri): Long {
        contentResolver.query(
            uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0)
        }
        return 0
    }

    private fun importFolder(treeUri: Uri) {
        val name = safName(treeUri, isTree = true)
        runImport(name) { staging, onBytes ->
            // First pass: real total size for progress + space check.
            var total = 0L
            fun measure(docId: String) {
                for (child in safChildren(treeUri, docId)) {
                    if (child.isDir) measure(child.docId) else total += child.size
                }
            }
            measure(DocumentsContract.getTreeDocumentId(treeUri))
            checkSpace(total)
            var copied = 0L
            fun copy(docId: String, destDir: File) {
                destDir.mkdirs()
                for (child in safChildren(treeUri, docId)) {
                    val target = PcGameLibrary.safeTarget(destDir, child.name)
                    if (child.isDir) {
                        copy(child.docId, target)
                    } else {
                        target.parentFile?.mkdirs()
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.docId)
                        val input = contentResolver.openInputStream(docUri)
                            ?: throw IllegalStateException("ما قدرناش نقراو ${child.name}")
                        input.buffered().use { stream ->
                            target.outputStream().buffered().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = stream.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    copied += n
                                    onBytes(copied, total)
                                }
                            }
                        }
                    }
                }
            }
            copy(DocumentsContract.getTreeDocumentId(treeUri), staging)
            copied
        }
    }

    private fun importZip(uri: Uri) {
        val rawName = safName(uri, isTree = false)
        val name = rawName.removeSuffix(".zip").removeSuffix(".ZIP")
        val zipSize = safSize(uri)
        runImport(name) { staging, onBytes ->
            // Extracted size unknown before reading; require the ZIP
            // size x3 free as an honest floor, progress in real bytes.
            if (zipSize > 0) checkSpace(zipSize * 3)
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("ما قدرناش نقراو ملف ZIP")
            input.use { stream ->
                PcGameLibrary.extractZip(stream, staging) { bytes ->
                    onBytes(bytes, 0)
                }
            }
        }
    }

    private fun checkSpace(needed: Long) {
        val usable = gamesRoot().usableSpace
        if (needed > 0 && usable in 1 until needed) {
            throw IllegalStateException(
                "المساحة ما كافياش: خاص ${formatBytes(needed)} وباقي ${formatBytes(usable)}"
            )
        }
    }

    /**
     * Shared import tail: staging copy, exe scan, exe choice when
     * several, atomic rename into the library, save. Any failure
     * deletes staging and leaves the source and library untouched.
     */
    private fun runImport(
        name: String,
        copyInto: (staging: File, onBytes: (Long, Long) -> Unit) -> Long
    ) {
        if (busy) return
        busy = true
        val progress = MudifDialog.progress(this, "استيراد $name")
        progress.setIndeterminate(true)
        progress.setStatus("كنسخو اللعبة لداخل مضيف… الأصل ما كيتبدلش")
        val root = gamesRoot()
        val dirName = PcGameLibrary.uniqueDirName(root, name)
        val staging = File(root, ".staging-$dirName")
        Thread {
            try {
                staging.deleteRecursively()
                staging.mkdirs()
                val copied = copyInto(staging) { bytes, total ->
                    uiHandler.post {
                        if (total > 0) {
                            progress.setIndeterminate(false)
                            progress.setProgress((bytes * 1000 / total).toInt())
                            progress.setStatus(
                                "كنسخو… ${formatBytes(bytes)} من ${formatBytes(total)}"
                            )
                        } else {
                            progress.setStatus("كنفكو ZIP… ${formatBytes(bytes)}")
                        }
                    }
                }
                val exes = PcGameLibrary.scanExes(staging)
                if (exes.isEmpty()) {
                    throw IllegalStateException(
                        "ما لقينا حتى ملف .exe صالح في هاد المجلد. " +
                            "تأكد أن المجلد هو مجلد اللعبة المفكوك، ماشي installer بوحدو."
                    )
                }
                uiHandler.post {
                    progress.dismiss()
                    chooseExe(name, dirName, staging, exes, copied)
                }
            } catch (e: Exception) {
                staging.deleteRecursively()
                uiHandler.post {
                    progress.dismiss()
                    busy = false
                    MudifDialog.info(
                        this, "فشل الاستيراد",
                        e.message ?: "خطأ غير معروف", "حسناً"
                    )
                }
            }
        }.start()
    }

    private fun chooseExe(
        name: String, dirName: String, staging: File,
        exes: List<PcGameLibrary.ExeInfo>, copied: Long
    ) {
        if (exes.size == 1) {
            finishImport(name, dirName, staging, exes[0], copied)
            return
        }
        val labels = exes.map {
            "${it.relativePath} · ${archLabel(it.arch)} · ${formatBytes(it.sizeBytes)}"
        }
        MudifDialog.info(
            this, "اختار ملف تشغيل اللعبة",
            labels.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n") +
                "\n\nالأول هو المرجح (الأكبر، ماشي installer).",
            "الأول: ${exes[0].relativePath.substringAfterLast('/')}",
            onPositive = { finishImport(name, dirName, staging, exes[0], copied) },
            neutral = if (exes.size > 1) "الثاني" else null,
            onNeutral = { finishImport(name, dirName, staging, exes[1], copied) },
            negative = "إلغاء الاستيراد",
            onNegative = {
                staging.deleteRecursively()
                busy = false
            }
        )
    }

    private fun finishImport(
        name: String, dirName: String, staging: File,
        exe: PcGameLibrary.ExeInfo, copied: Long
    ) {
        Thread {
            try {
                val root = gamesRoot()
                val dest = File(root, dirName)
                if (!staging.renameTo(dest)) {
                    staging.copyRecursively(dest, overwrite = false)
                    staging.deleteRecursively()
                }
                val detection = GameDetector.detect(
                    dest, name, exe.relativePath, exe.graphics
                )
                val game = PcGameLibrary.applyDetection(
                    PcGameLibrary.Game(
                        id = dirName,
                        name = name,
                        dirName = dirName,
                        exeRelativePath = exe.relativePath,
                        arch = exe.arch,
                        graphics = exe.graphics,
                        sizeBytes = PcGameLibrary.dirSize(dest),
                        exeSha256 = exe.sha256,
                        importedAtMs = System.currentTimeMillis()
                    ),
                    detection
                )
                val games = PcGameLibrary.loadLibrary(root)
                    .filter { it.id != game.id } + game
                PcGameLibrary.saveLibrary(root, games)
                uiHandler.post {
                    busy = false
                    refresh()
                    Snackbar.make(
                        listLayout,
                        "تستوردات ${game.name} (${formatBytes(copied)}). " +
                            detection.summaryAr() + ". " +
                            "التشغيل باقي خاصو إثبات في هاد التيليفون.",
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                uiHandler.post {
                    busy = false
                    MudifDialog.info(this, "فشل الاستيراد", e.message ?: "خطأ", "حسناً")
                }
            }
        }.start()
    }

    // ---------- library UI ----------

    private fun refresh() {
        val games = PcGameLibrary.loadLibrary(gamesRoot())
        listLayout.removeAllViews()
        if (games.isEmpty()) {
            listLayout.addView(TextView(this).apply {
                text = "ما كاينة حتى لعبة PC مستوردة بعد.\n" +
                    "استورد مجلد لعبة مفكوك أو ZIP من الهاتف، وغادي تظهر هنا ببطاقة تشغيل."
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(32), dp(16), dp(32))
            })
            return
        }
        for (game in games) listLayout.addView(gameCard(game))
    }

    private fun gameCard(game: PcGameLibrary.Game): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F1EDFF"))
                setStroke(dp(1), Color.parseColor("#593BFE"))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, 0, 0, dp(12))
            }
        }
        card.addView(TextView(this).apply {
            text = game.name
            textSize = 19f
            setTextColor(Color.parseColor("#241B4D"))
        })
        val engineLabel = runCatching {
            GameDetector.Engine.valueOf(game.engine).label
        }.getOrDefault(GameDetector.Engine.UNKNOWN.label)
        val mapping = game.mapping()
        val missing = PcGameLibrary.missingComponents(
            game, components(), gpuFamily()
        )
        card.addView(TextView(this).apply {
            text = "${game.exeRelativePath}\n" +
                (if (game.isGame) "لعبة" else "برنامج عادي، يد اللمس ما غاديش تظهر") +
                " · $engineLabel · ${archLabel(game.arch)} · " +
                "${graphicsLabel(game.graphics)} · ${formatBytes(game.sizeBytes)}\n" +
                "ملف التحكم: ${mapping.profile.labelAr}" +
                (if (mapping.customized) " (معدّل)" else "") + "\n" +
                (if (missing.isEmpty()) {
                    "المكونات: السلسلة كاملة (ماشي وعد تشغيل)"
                } else {
                    "المكونات الناقصة: ${missing.joinToString("، ")}"
                }) +
                (if (game.antiCheat.isNotBlank()) {
                    "\nحماية ضد الغش: ${game.antiCheat}"
                } else "") +
                (if (game.launchers.isNotBlank()) {
                    "\nمشغّل/حماية: ${game.launchers} (تسجيل رسمي، بلا تجاوز)"
                } else "") +
                "\nغير مثبتة بعد في هاد التيليفون حتى تخدم 30 ثانية."
            textSize = 13f
            setTextColor(Color.parseColor("#4A4370"))
        })
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(Button(this).apply {
            text = "تشغيل"
            setOnClickListener { launch(game) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row1.addView(Button(this).apply {
            text = "إيقاف"
            setOnClickListener { stop(game) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        card.addView(row1)
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(Button(this).apply {
            text = "تغيير exe"
            setOnClickListener { changeExe(game) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row2.addView(Button(this).apply {
            text = "السجل"
            setOnClickListener { showLog(game) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row2.addView(Button(this).apply {
            text = "حذف"
            setOnClickListener { confirmDelete(game) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        card.addView(row2)
        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row3.addView(Button(this).apply {
            text = "ملف التحكم: ${mapping.profile.labelAr}"
            setOnClickListener { cycleProfile(game) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row3.addView(Button(this).apply {
            text = "إعادة تعيين التحكم"
            setOnClickListener {
                val reset = game.copy(
                    controlMapping = ControlProfiles
                        .defaults(mapping.profile).serialize()
                )
                PcGameLibrary.updateGame(gamesRoot(), reset)
                refresh()
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        card.addView(row3)
        return card
    }

    private fun cycleProfile(game: PcGameLibrary.Game) {
        val ids = ControlProfiles.ProfileId.values()
        val next = ids[(game.mapping().profile.ordinal + 1) % ids.size]
        PcGameLibrary.updateGame(
            gamesRoot(),
            game.copy(
                controlMapping = ControlProfiles.defaults(next).serialize()
            )
        )
        refresh()
        Snackbar.make(
            listLayout,
            "ملف تحكم ${game.name}: ${next.labelAr}",
            Snackbar.LENGTH_SHORT
        ).show()
    }

    private fun changeExe(game: PcGameLibrary.Game) {
        val dir = File(gamesRoot(), game.dirName)
        Thread {
            val exes = PcGameLibrary.scanExes(dir)
            uiHandler.post {
                if (exes.isEmpty()) {
                    MudifDialog.info(this, game.name, "ما لقينا حتى exe.", "حسناً")
                    return@post
                }
                val labels = exes.mapIndexed { i, e ->
                    "${i + 1}. ${e.relativePath} · ${archLabel(e.arch)}"
                }.joinToString("\n")
                MudifDialog.info(
                    this, "تغيير ملف التشغيل",
                    labels + "\n\nالحالي: ${game.exeRelativePath}",
                    "الأول",
                    onPositive = { applyExe(game, exes[0]) },
                    neutral = if (exes.size > 1) "الثاني" else null,
                    onNeutral = { applyExe(game, exes[1]) },
                    negative = "إلغاء"
                )
            }
        }.start()
    }

    private fun applyExe(game: PcGameLibrary.Game, exe: PcGameLibrary.ExeInfo) {
        val root = gamesRoot()
        val detection = GameDetector.detect(
            File(root, game.dirName), game.name, exe.relativePath, exe.graphics
        )
        val updated = PcGameLibrary.applyDetection(
            game.copy(
                exeRelativePath = exe.relativePath, arch = exe.arch,
                graphics = exe.graphics, exeSha256 = exe.sha256
            ),
            detection
        )
        PcGameLibrary.saveLibrary(
            root, PcGameLibrary.loadLibrary(root).map { if (it.id == game.id) updated else it }
        )
        refresh()
    }

    private fun confirmDelete(game: PcGameLibrary.Game) {
        MudifDialog.info(
            this, "حذف ${game.name}؟",
            "غادي يتمسح غير النسخة المستوردة داخل مضيف (${formatBytes(game.sizeBytes)}). " +
                "المجلد الأصلي في الهاتف ما غاديش يتمس.",
            "حذف",
            onPositive = {
                Thread {
                    PcGameLibrary.removeGame(gamesRoot(), game)
                    uiHandler.post { refresh() }
                }.start()
            },
            negative = "إلغاء"
        )
    }

    private fun showLog(game: PcGameLibrary.Game) {
        val logFile = File(
            DebianSystem.debianRootfsDir(this),
            game.guestLog.trimStart('/')
        )
        val text = if (logFile.isFile) {
            logFile.readLines().takeLast(60).joinToString("\n")
                .ifBlank { "السجل فارغ." }
        } else {
            "ما كاينش سجل بعد. شغل اللعبة أولا."
        }
        MudifDialog.info(this, "سجل ${game.name}", text, "حسناً")
    }

    // ---------- launch / stop ----------

    private fun gpuFamily(): LightEngine.GpuFamily {
        val hints = listOf(
            Build.HARDWARE, Build.BOARD, Build.DEVICE, Build.MODEL,
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "",
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else ""
        ).joinToString(" ").lowercase()
        return when {
            "qcom" in hints || "snapdragon" in hints || "adreno" in hints ||
                "sm" in hints && "galaxy" !in hints -> LightEngine.GpuFamily.ADRENO
            "mt" in hints || "mediatek" in hints || "mali" in hints ||
                "helio" in hints || "dimensity" in hints -> LightEngine.GpuFamily.MALI
            else -> LightEngine.GpuFamily.UNKNOWN
        }
    }

    private fun launch(rawGame: PcGameLibrary.Game) {
        // Fresh detection from real files before every launch:
        // engine, anti-cheat/launcher, game-vs-program, profile.
        Thread {
            val detection = GameDetector.detect(
                File(gamesRoot(), rawGame.dirName), rawGame.name,
                rawGame.exeRelativePath, rawGame.graphics
            )
            val game = PcGameLibrary.applyDetection(rawGame, detection)
            PcGameLibrary.updateGame(gamesRoot(), game)
            uiHandler.post {
                val warning = detection.warningAr()
                if (warning != null) {
                    MudifDialog.info(
                        this, "تحذير قبل تشغيل ${game.name}",
                        detection.summaryAr() + "\n" + warning +
                            "\n\nنكملو المحاولة بلا تجاوز أي حماية؟",
                        "تشغيل",
                        onPositive = { launchDetected(game, detection) },
                        negative = "إلغاء"
                    )
                } else {
                    launchDetected(game, detection)
                }
            }
        }.start()
    }

    private fun launchDetected(
        game: PcGameLibrary.Game,
        detection: GameDetector.Detection
    ) {
        if (!DebianSystem.isReady(this)) {
            MudifDialog.info(
                this, game.name,
                "نظام Debian ديال مضيف ما واجدش بعد. كمل إعداد مضيف أولا.",
                "حسناً"
            )
            return
        }
        val installed = components()
        val gpu = gpuFamily()
        val missing = PcGameLibrary.missingComponents(game, installed, gpu)
        if (missing.isNotEmpty()) {
            MudifDialog.info(
                this, "ناقصين مكونات قبل التشغيل",
                "اللعبة مستوردة، ولكن المحرك ناقصو:\n" +
                    missing.joinToString("\n") { "• $it" } +
                    "\n\nثبتهم من مكونات محرك ألعاب PC، ومن بعد عاود التشغيل. " +
                    "ما غاديش نشغلو اللعبة بسلسلة ناقصة ونقولو خدامة.",
                "فتح المكونات",
                onPositive = {
                    startActivity(
                        Intent(this, EngineComponentsActivity::class.java)
                    )
                },
                negative = "إلغاء"
            )
            return
        }
        val ramMb = try {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            val info = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            (info.totalMem / (1024 * 1024)).toInt()
        } catch (_: Exception) { 0 }
        val command = PcGameLibrary.launchCommand(
            game, installed, gpu, Build.MODEL ?: "android", ramMb
        )
        // Touch pad only for a detected game, never for an
        // ordinary program. Mapping edits persist per game.
        if (detection.isGame) {
            val overlay = TouchControllerOverlay(
                this,
                initialMapping = game.mapping(),
                onMappingChanged = { next ->
                    PcGameLibrary.updateGame(
                        gamesRoot(),
                        game.copy(controlMapping = next.serialize())
                    )
                }
            )
            pad = overlay
            if (overlay.canDraw()) {
                overlay.show()
            } else {
                Snackbar.make(
                    listLayout,
                    "يد اللمس خاصها إذن الظهور فوق التطبيقات من إعدادات مضيف.",
                    Snackbar.LENGTH_LONG
                ).show()
            }
        } else {
            pad?.hide()
            pad = null
            Snackbar.make(
                listLayout,
                "هادا برنامج عادي ماشي لعبة: يد اللمس ما غاديش تظهر.",
                Snackbar.LENGTH_LONG
            ).show()
        }
        if (GuestSession.alive && GuestSession.booted) {
            val sent = GuestSession.sendCommand(command)
            if (!sent) {
                MudifDialog.info(
                    this, game.name,
                    "ما قدرناش نصيفطو أمر التشغيل للجلسة. افتح سطح المكتب وعاود.",
                    "حسناً"
                )
                return
            }
            startActivity(Intent(this, VncActivity::class.java))
        } else {
            // Desktop boots first, then the pending command fires
            // through the same verified VncActivity path as apps.
            startActivity(Intent(this, VncActivity::class.java).apply {
                putExtra(VncActivity.EXTRA_LAUNCH_APP, command)
                putExtra(VncActivity.EXTRA_LAUNCH_NAME, game.name)
                putExtra(VncActivity.EXTRA_LAUNCH_LOG, game.guestLog)
                putExtra(
                    VncActivity.EXTRA_LAUNCH_PROCESS,
                    game.exeRelativePath.substringAfterLast('/')
                )
            })
        }
        Snackbar.make(
            listLayout,
            "كنشغلو ${game.name}. إلا ما بان والو، شوف السجل في البطاقة.",
            Snackbar.LENGTH_LONG
        ).show()
    }

    private fun stop(game: PcGameLibrary.Game) {
        pad?.hide()
        pad = null
        Thread {
            val result = TerminalSession.runCommandDebian(
                this, PcGameLibrary.stopCommand(game), 20, 60
            )
            uiHandler.post {
                Snackbar.make(
                    listLayout,
                    if (result.exitCode == 0) "توقفات ${game.name}."
                    else "الإيقاف ما تأكدش: ${result.output.lines().lastOrNull { it.isNotBlank() } ?: ""}",
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    private fun archLabel(arch: LightEngine.CpuArch): String = when (arch) {
        LightEngine.CpuArch.X86_64 -> "Windows 64-bit"
        LightEngine.CpuArch.X86 -> "Windows 32-bit"
        LightEngine.CpuArch.ARM64 -> "Windows ARM64"
        LightEngine.CpuArch.UNKNOWN -> "معمارية غير معروفة"
    }

    private fun graphicsLabel(api: LightEngine.GraphicsApi): String = when (api) {
        LightEngine.GraphicsApi.DIRECT3D12 -> "Direct3D 12"
        LightEngine.GraphicsApi.DIRECT3D11 -> "Direct3D 11"
        LightEngine.GraphicsApi.DIRECT3D10 -> "Direct3D 10"
        LightEngine.GraphicsApi.DIRECT3D9 -> "Direct3D 9"
        LightEngine.GraphicsApi.VULKAN -> "Vulkan"
        LightEngine.GraphicsApi.OPENGL -> "OpenGL"
        LightEngine.GraphicsApi.NONE -> "رسوميات غير معروفة"
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 ->
            String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 ->
            String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_FOLDER = 7401
        private const val REQ_ZIP = 7402
    }
}
