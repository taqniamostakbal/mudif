package com.bolm.mudif.ui.games

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bolm.mudif.engine.CompatibilityGate
import com.bolm.mudif.engine.ComponentManager
import com.bolm.mudif.engine.ControlProfiles
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.GameCover
import com.bolm.mudif.engine.GameDetector
import com.bolm.mudif.engine.GamePerformance
import com.bolm.mudif.engine.HudStats
import com.bolm.mudif.engine.GuestSession
import com.bolm.mudif.engine.LightEngine
import com.bolm.mudif.engine.MudifCore
import com.bolm.mudif.engine.PcGameLibrary
import com.bolm.mudif.engine.PcStoreAdapters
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
 * Honest limits: no imported game is claimed to run until a
 * measured 30s session on the same phone proves it.
 */
class PcGamesActivity : MudifActivity() {
    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var listLayout: LinearLayout
    private var busy = false
    private var pad: TouchControllerOverlay? = null
    @Volatile private var governorThread: Thread? = null
    @Volatile private var governorRunning = false
    @Volatile private var sessionSamples = mutableListOf<GamePerformance.Sample>()
    @Volatile private var sessionGame: PcGameLibrary.Game? = null
    @Volatile private var sessionScale = 0.0
    @Volatile private var sessionCap = 0
    @Volatile private var sessionStartMs = 0L
    @Volatile private var sessionBatteryStart: Int? = null

    private fun gamesRoot(): File =
        PcGameLibrary.hostGamesRoot(DebianSystem.debianRootfsDir(this))

    private fun components(): Map<String, String> =
        ComponentManager(File(DebianSystem.debianRootfsDir(this), "opt/mudif-engine"))
            .installedGuestPaths()

    /**
     * Real guest capability probe: gamescope/MangoHud/Fossilize/
     * store-tool binaries actually present as ARM64 in the
     * rootfs, /dev/ntsync, kernel version, and the sync backends
     * compiled into the installed wineserver. Nothing is claimed
     * from a component name alone.
     */
    private fun probes(installed: Map<String, String>): PcStoreAdapters.Probes =
        PcStoreAdapters.probe(
            DebianSystem.debianRootfsDir(this),
            wineGuestDir = installed["wine"]
        )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(MudifGameUi.screenBg(this@PcGamesActivity))
        }
        val header = MudifGameUi.header(
            this, com.bolm.mudif.R.drawable.ic_g_gamepad,
            "ألعاب PC",
            "مكتبة مضيف المستوردة"
        )
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        actions.addView(MudifGameUi.button(
            this, "استيراد لعبة", com.bolm.mudif.R.drawable.ic_g_plus,
            MudifGameUi.ButtonKind.PRIMARY
        ) { pickFolder() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = dp(8)
            }
        })
        actions.addView(MudifGameUi.button(
            this, "استيراد ZIP", com.bolm.mudif.R.drawable.ic_g_archive,
            MudifGameUi.ButtonKind.SECONDARY
        ) { pickZip() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        header.addView(actions)
        header.addView(MudifGameUi.button(
            this, "مكونات محرك ألعاب PC",
            com.bolm.mudif.R.drawable.ic_g_layers,
            MudifGameUi.ButtonKind.ON_PURPLE
        ) {
            startActivity(
                Intent(this@PcGamesActivity, EngineComponentsActivity::class.java)
            )
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(10)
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
                val cover = GameCover.extract(dest, exe.relativePath)
                val withCover = game.copy(coverPath = cover?.relativePath ?: "")
                val games = PcGameLibrary.loadLibrary(root)
                    .filter { it.id != game.id } + withCover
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
        var games = PcGameLibrary.loadLibrary(gamesRoot())
        // Backfill real covers for games imported before covers existed.
        var changed = false
        games = games.map { game ->
            if (game.coverPath.isBlank()) {
                val cover = GameCover.extract(
                    File(gamesRoot(), game.dirName), game.exeRelativePath
                )
                if (cover != null) {
                    changed = true
                    game.copy(coverPath = cover.relativePath)
                } else game
            } else game
        }
        if (changed) PcGameLibrary.saveLibrary(gamesRoot(), games)
        listLayout.removeAllViews()
        if (games.isEmpty()) {
            listLayout.addView(MudifGameUi.emptyState(
                this, com.bolm.mudif.R.drawable.ic_g_gamepad,
                "ما كاينة حتى لعبة بعد",
                "استورد مجلد لعبة مفكوك أو ZIP من الهاتف. " +
                    "الأصل ما كيتبدلش، والبطاقة تظهر غير من لعبة مستوردة حقيقية.",
                actionLabel = "استيراد لعبة",
                onAction = { pickFolder() }
            ))
            return
        }
        listLayout.addView(heroCard(games.first()))
        listLayout.addView(statsRow(games))
        for (game in games.drop(1)) listLayout.addView(gameRow(game))
        for (game in games) listLayout.addView(gameCard(game))
    }

    private fun coverView(
        game: PcGameLibrary.Game, heightDp: Int, radiusDp: Int
    ): View {
        val file = if (game.coverPath.isBlank()) null
            else File(File(gamesRoot(), game.dirName), game.coverPath)
        val bitmap = file?.takeIf { it.isFile }?.let {
            runCatching {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(it.path, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1080) sample *= 2
                BitmapFactory.decodeFile(
                    it.path,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            }.getOrNull()
        }
        if (bitmap != null) {
            return ImageView(this).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(
                        view: View, outline: Outline
                    ) {
                        outline.setRoundRect(
                            0, 0, view.width, view.height,
                            dp(radiusDp).toFloat()
                        )
                    }
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(-1, dp(heightDp))
                contentDescription = "غلاف ${game.name} الحقيقي"
            }
        }
        // Honest generic cover: no invented art.
        return FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor("#2A0E6E"), MudifGameUi.PURPLE,
                    Color.parseColor("#7A1E3C")
                )
            ).apply { cornerRadius = dp(radiusDp).toFloat() }
            layoutParams = LinearLayout.LayoutParams(-1, dp(heightDp))
            addView(MudifGameUi.icon(
                this@PcGamesActivity,
                com.bolm.mudif.R.drawable.ic_g_gamepad,
                Color.argb(90, 255, 255, 255), 72
            ).apply {
                layoutParams = FrameLayout.LayoutParams(dp(72), dp(72)).apply {
                    gravity = Gravity.CENTER
                }
            })
        }
    }

    /** Reference hero: biggest real cover, name, capsule start. */
    private fun heroCard(game: PcGameLibrary.Game): View {
        val card = MudifGameUi.card(this)
        val frame = FrameLayout(this)
        frame.addView(coverView(game, 260, 24))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(18), dp(14), dp(18), dp(16))
            layoutParams = FrameLayout.LayoutParams(-1, dp(260))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, Color.argb(210, 10, 4, 14))
            ).apply { cornerRadius = dp(24).toFloat() }
        }
        texts.addView(TextView(this).apply {
            text = if (game.coverPath.isBlank()) "بلا غلاف في ملفاتها"
                else "غلاف حقيقي من ملفاتها"
            textSize = 12f
            typeface = MudifGameUi.cairo(this@PcGamesActivity)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = MudifGameUi.rounded(
                this@PcGamesActivity, MudifGameUi.PURPLE, 999
            )
            setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(-2, -2)
        })
        texts.addView(TextView(this).apply {
            text = game.name
            textSize = 30f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = MudifGameUi.cairo(this@PcGamesActivity)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(8), 0, 0)
            includeFontPadding = false
        })
        texts.addView(TextView(this).apply {
            text = game.exeRelativePath + " · " + formatBytes(game.sizeBytes)
            textSize = 12.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = MudifGameUi.cairo(this@PcGamesActivity)
            setTextColor(Color.argb(220, 255, 255, 255))
            setPadding(0, dp(4), 0, 0)
        })
        frame.addView(texts)
        card.addView(frame)
        card.addView(MudifGameUi.button(
            this, "ابدأ", com.bolm.mudif.R.drawable.ic_g_play,
            MudifGameUi.ButtonKind.PRIMARY
        ) { launch(game) }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply {
                topMargin = dp(12)
            }
        })
        return card
    }

    /** Real library statistics only. */
    private fun statsRow(games: List<PcGameLibrary.Game>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        val proven = games.count {
            gateFor(it, null).state ==
                CompatibilityGate.MatrixState.PROVEN_WORKING
        }
        listOf(
            "ألعاب مستوردة" to games.size.toString(),
            "خدامة مثبتة" to proven.toString(),
            "الحجم الكلي" to formatBytes(games.sumOf { it.sizeBytes })
        ).forEachIndexed { i, (label, value) ->
            row.addView(MudifGameUi.statTile(
                this, com.bolm.mudif.R.drawable.ic_g_chart, label, value
            ).apply {
                if (i == 2) {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
                }
            })
        }
        return row
    }

    /** Reference game row with real cover thumb. */
    private fun gameRow(game: PcGameLibrary.Game): View {
        val card = MudifGameUi.card(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        card.addView(coverView(game, 64, 18).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
                marginEnd = dp(12)
            }
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(MudifGameUi.title(this, game.name, 16f))
        texts.addView(MudifGameUi.body(
            this, formatBytes(game.sizeBytes), 12f
        ))
        card.addView(texts)
        card.addView(MudifGameUi.icon(
            this, com.bolm.mudif.R.drawable.ic_g_chevron,
            MudifGameUi.textSoft(this), 20
        ))
        card.isClickable = true
        card.setOnClickListener { launch(game) }
        return card
    }

    private fun gameCard(game: PcGameLibrary.Game): View {
        val card = MudifGameUi.card(this)
        val engineLabel = runCatching {
            GameDetector.Engine.valueOf(game.engine).label
        }.getOrDefault(GameDetector.Engine.UNKNOWN.label)
        val mapping = game.mapping()
        val gate = gateFor(game, null)
        val perfMode = runCatching {
            GamePerformance.Mode.valueOf(game.perfMode)
        }.getOrDefault(GamePerformance.Mode.AUTO)
        val capability = collectCapability()
        val perf = GamePerformance.choose(
            capability, game.sizeBytes, perfMode,
            game.perfLearnedScale, game.perfLearnedCap
        )
        val rootfs = DebianSystem.debianRootfsDir(this)
        val cacheBytes = GamePerformance.cacheSizeBytes(rootfs, game.id)

        // Real cover from the game files, generic icon if absent.
        val coverFrame = FrameLayout(this)
        coverFrame.addView(coverView(game, 180, 24))
        coverFrame.addView(stateChip(gate.state).apply {
            layoutParams = FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.START
                topMargin = dp(10); marginStart = dp(10)
            }
        })
        card.addView(coverFrame)
        card.addView(MudifGameUi.title(this, game.name, 20f).apply {
            setPadding(0, dp(12), 0, 0)
        })
        card.addView(MudifGameUi.body(
            this,
            game.exeRelativePath + " · " + formatBytes(game.sizeBytes),
            12.5f
        ))

        // Meta chips from real detection only.
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        listOf(
            (if (game.isGame) "لعبة" else "برنامج") to
                com.bolm.mudif.R.drawable.ic_g_monitor,
            engineLabel to com.bolm.mudif.R.drawable.ic_g_code,
            archLabel(game.arch) to com.bolm.mudif.R.drawable.ic_g_chip,
            graphicsLabel(game.graphics) to com.bolm.mudif.R.drawable.ic_g_cube
        ).forEachIndexed { i, (label, icon) ->
            chips.addView(MudifGameUi.chip(this, label, icon).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    if (i < 3) marginEnd = dp(8)
                }
            })
        }
        card.addView(chips)

        // Compatibility banner: the matrix state, honestly.
        val bannerKind = when (gate.state) {
            CompatibilityGate.MatrixState.PROVEN_WORKING ->
                MudifGameUi.BannerKind.OK
            CompatibilityGate.MatrixState.UNTESTED ->
                MudifGameUi.BannerKind.INFO
            CompatibilityGate.MatrixState.NEEDS_COMPONENT ->
                MudifGameUi.BannerKind.WARN
            else -> MudifGameUi.BannerKind.BLOCKED
        }
        val bannerDetail = buildString {
            append(gate.gpu.routeAr)
            append(" · ")
            append(gate.memory.summaryAr)
            if (gate.blockersAr.isNotEmpty()) {
                append("\n")
                append(gate.blockersAr.joinToString("؛ "))
            }
            if (gate.state == CompatibilityGate.MatrixState.UNTESTED) {
                append("\nالختم \"خدام\" خاصو جلسة مقاسة 30 ثانية في هاد التيليفون.")
            }
        }
        card.addView(MudifGameUi.banner(
            this, bannerKind,
            "التوافق: ${gate.state.labelAr}", bannerDetail
        ))
        if (game.antiCheat.isNotBlank()) {
            card.addView(MudifGameUi.infoRow(
                this, com.bolm.mudif.R.drawable.ic_g_shield,
                "anti-cheat", game.antiCheat
            ))
        }
        if (game.launchers.isNotBlank()) {
            card.addView(MudifGameUi.infoRow(
                this, com.bolm.mudif.R.drawable.ic_key,
                "مشغّل/حماية", game.launchers + " (تسجيل رسمي)"
            ))
        }

        // Primary actions: play (or why-blocked) + stop.
        val blocked = !gate.canLaunch
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        row1.addView(MudifGameUi.button(
            this,
            if (blocked) "علاش محبوسة؟" else "تشغيل",
            if (blocked) com.bolm.mudif.R.drawable.ic_g_help
            else com.bolm.mudif.R.drawable.ic_g_play,
            if (blocked) MudifGameUi.ButtonKind.DANGER
            else MudifGameUi.ButtonKind.PRIMARY
        ) { launch(game) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = dp(10)
            }
        })
        row1.addView(MudifGameUi.button(
            this, "إيقاف", com.bolm.mudif.R.drawable.ic_g_stop,
            MudifGameUi.ButtonKind.PRIMARY
        ) { stop(game) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        card.addView(row1)

        // Sample A action tiles, every one real.
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        row2.addView(MudifGameUi.smallAction(
            this, "تشغيل", com.bolm.mudif.R.drawable.ic_g_play
        ) { launch(game) })
        row2.addView(MudifGameUi.smallAction(
            this, "السجل", com.bolm.mudif.R.drawable.ic_g_log
        ) { showLog(game) })
        row2.addView(MudifGameUi.smallAction(
            this, "التحكم", com.bolm.mudif.R.drawable.ic_g_sliders
        ) { cycleProfile(game) })
        row2.addView(MudifGameUi.smallAction(
            this, "تغيير exe", com.bolm.mudif.R.drawable.ic_g_swap
        ) { changeExe(game) }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        })
        card.addView(row2)

        val info = MudifGameUi.infoList(this)
        info.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_gamepad,
            "ملف التحكم",
            mapping.profile.labelAr + if (mapping.customized) " (معدّل)" else ""
        ))
        info.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_gauge,
            "الأداء (${perfMode.labelAr})", perf.summaryAr
        ))
        info.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_database,
            "الكاش",
            formatBytes(cacheBytes) +
                if (cacheBytes > 0) " (دافئ)" else " (يبنى أول تشغيل)"
        ))
        info.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_chart,
            "القياسات", benchmarkSummary(game)
        ))
        info.addView(MudifGameUi.infoRow(
            this, com.bolm.mudif.R.drawable.ic_g_layers,
            "نواة مضيف",
            MudifCore.plan(
                game, components(), capability, rootfs,
                File(gamesRoot(), game.dirName),
                listOf(File(rootfs, "opt/mudif-engine")),
                deviceKey = deviceKey()
            ).summaryAr
        ))
        card.addView(info)

        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        row3.addView(MudifGameUi.smallAction(
            this, "حذف اللعبة", com.bolm.mudif.R.drawable.ic_g_trash,
            danger = true
        ) { confirmDelete(game) })
        row3.addView(MudifGameUi.smallAction(
            this, "الأداء",
            com.bolm.mudif.R.drawable.ic_g_tune
        ) {
            val modes = GamePerformance.Mode.values()
            val next = modes[(perfMode.ordinal + 1) % modes.size]
            PcGameLibrary.updateGame(
                gamesRoot(), game.copy(perfMode = next.name)
            )
            refresh()
        })
        row3.addView(MudifGameUi.smallAction(
            this, "مسح الكاش", com.bolm.mudif.R.drawable.ic_g_cache
        ) {
            Thread {
                val cleared = GamePerformance.clearCache(rootfs, game.id)
                uiHandler.post {
                    refresh()
                    Snackbar.make(
                        listLayout,
                        "تمسح كاش ${game.name}: ${formatBytes(cleared)}",
                        Snackbar.LENGTH_SHORT
                    ).show()
                }
            }.start()
        })
        row3.addView(MudifGameUi.smallAction(
            this,
            if (game.nativeSubstitution) "DLL مفعل" else "DLL مطفي",
            com.bolm.mudif.R.drawable.ic_g_code
        ) {
            PcGameLibrary.updateGame(
                gamesRoot(),
                game.copy(nativeSubstitution = !game.nativeSubstitution)
            )
            refresh()
        })
        (row3.getChildAt(row3.childCount - 1).layoutParams as
            LinearLayout.LayoutParams).marginEnd = 0
        card.addView(row3)
        return card
    }

    private fun stateChip(
        state: CompatibilityGate.MatrixState
    ): View = when (state) {
        CompatibilityGate.MatrixState.PROVEN_WORKING -> MudifGameUi.chip(
            this, "خدام مثبت", com.bolm.mudif.R.drawable.ic_g_check,
            MudifGameUi.GREEN, MudifGameUi.GREEN_BG
        )
        CompatibilityGate.MatrixState.UNTESTED -> MudifGameUi.chip(
            this, "غير مختبر", com.bolm.mudif.R.drawable.ic_g_clock
        )
        CompatibilityGate.MatrixState.NEEDS_COMPONENT -> MudifGameUi.chip(
            this, "يحتاج مكون", com.bolm.mudif.R.drawable.ic_g_download,
            MudifGameUi.AMBER, MudifGameUi.AMBER_BG
        )
        else -> MudifGameUi.chip(
            this, "محبوسة", com.bolm.mudif.R.drawable.ic_g_shield,
            MudifGameUi.RED, MudifGameUi.RED_BG
        )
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
            PcStoreAdapters.tailLog(logFile).ifBlank { "السجل فارغ." }
        } else {
            "ما كاينش سجل بعد. شغل اللعبة أولا."
        }
        MudifDialog.info(this, "سجل ${game.name}", text, "حسناً")
    }

    // ---------- performance: capability, governor, native DLLs ----------

    private fun deviceKey(): String =
        (Build.MODEL ?: "android") + "|" + gpuFamily().name

    private fun batteryPercent(): Int? {
        val battery = registerReceiver(
            null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ) ?: return null
        val level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
        return if (level >= 0 && scale > 0) level * 100 / scale else null
    }

    private fun benchmarkSummary(game: PcGameLibrary.Game): String {
        val history = GamePerformance.loadHistory(
            DebianSystem.debianRootfsDir(this), game.id
        ).filter { it.deviceKey == deviceKey() }
        if (history.isEmpty()) return "حتى قياس بعد، أول تشغيل غادي يعلم"
        val best = history.maxByOrNull { GamePerformance.scoreSession(it) }!!
        return "${history.size} جلسة، الأفضل ${best.scale} عند ${best.cap} FPS " +
            "بنقطة ${GamePerformance.scoreSession(best)} " +
            "(متوسط ${best.avgFps} FPS، حرارة ${best.peakTempC})"
    }

    /** Finalize the measured session into benchmark history. */
    private fun finalizeSession() {
        val game = sessionGame ?: return
        val seconds = ((System.currentTimeMillis() - sessionStartMs) / 1000).toInt()
        val record = GamePerformance.sessionFromSamples(
            sessionScale, sessionCap, sessionSamples.toList(), seconds,
            sessionBatteryStart, batteryPercent(), deviceKey(),
            System.currentTimeMillis()
        )
        sessionGame = null
        sessionSamples = mutableListOf()
        if (record == null) return
        val rootfs = DebianSystem.debianRootfsDir(this)
        GamePerformance.appendHistory(rootfs, game.id, record)
        val capability = collectCapability()
        val fallback = GamePerformance.choose(
            capability, game.sizeBytes, GamePerformance.Mode.AUTO
        )
        val choice = GamePerformance.benchmarkChoice(
            capability,
            GamePerformance.loadHistory(rootfs, game.id),
            fallback.renderScale, fallback.frameCapFps, deviceKey()
        )
        val current = PcGameLibrary.loadLibrary(gamesRoot())
            .firstOrNull { it.id == game.id } ?: game
        PcGameLibrary.updateGame(
            gamesRoot(),
            current.copy(
                perfLearnedScale = choice.scale,
                perfLearnedCap = choice.cap
            )
        )
    }

    /**
     * Real Vulkan facts Android exposes: hardware version via
     * PackageManager. Feature bits (storageBuffer8BitAccess...)
     * are not exposed by Android, so they stay null = unprobed;
     * the gate warns instead of guessing.
     */
    private fun vulkanFeatures(): CompatibilityGate.VulkanFeatures {
        val version = runCatching {
            packageManager.systemAvailableFeatures
                .firstOrNull {
                    it.name == "android.hardware.vulkan.version"
                }?.version
        }.getOrNull()
        // Feature version encodes (major shl 22) or (minor shl 12).
        return if (version != null && version > 0) {
            CompatibilityGate.VulkanFeatures(
                apiMajor = version shr 22,
                apiMinor = (version shr 12) and 0x3FF,
                sourceAr = "نسخة Vulkan من نظام Android، الخصائص غير مفحوصة"
            )
        } else {
            CompatibilityGate.VulkanFeatures(
                sourceAr = "Android ما عطاش نسخة Vulkan"
            )
        }
    }

    /** Zink counts only when the guest Mesa really ships it. */
    private fun zinkAvailable(): Boolean {
        val rootfs = DebianSystem.debianRootfsDir(this)
        return listOf(
            "usr/lib/aarch64-linux-gnu/dri/zink_dri.so",
            "usr/lib/x86_64-linux-gnu/dri/zink_dri.so"
        ).any { File(rootfs, it).exists() }
    }

    private fun gateFor(
        game: PcGameLibrary.Game,
        detection: GameDetector.Detection?
    ): CompatibilityGate.GateResult {
        val rootfs = DebianSystem.debianRootfsDir(this)
        return CompatibilityGate.evaluate(
            game = game,
            detection = detection,
            installed = components(),
            capability = collectCapability(),
            features = vulkanFeatures(),
            history = GamePerformance.loadHistory(rootfs, game.id),
            deviceKey = deviceKey(),
            zinkAvailable = zinkAvailable()
        )
    }

    private fun collectCapability(): GamePerformance.Capability {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val display = (getSystemService(DISPLAY_SERVICE)
            as android.hardware.display.DisplayManager)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= 29) {
            runCatching { pm.currentThermalStatus }.getOrNull()
        } else null
        val battery = registerReceiver(
            null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val tempTenths = battery?.getIntExtra(
            android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE
        ) ?: Int.MIN_VALUE
        return GamePerformance.Capability(
            gpuFamily = gpuFamily(),
            gpuModel = listOf(
                Build.MODEL ?: "", Build.HARDWARE ?: "",
                if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL ?: "" else ""
            ).joinToString(" "),
            ramMb = (info.totalMem / (1024 * 1024)).toInt(),
            cores = Runtime.getRuntime().availableProcessors(),
            refreshHz = display?.refreshRate?.toInt() ?: 60,
            thermalStatus = thermal,
            batteryTempC = if (tempTenths == Int.MIN_VALUE) null else tempTenths / 10.0,
            gamescopeInstalled = probes(components()).gamescopeInstalled
        )
    }

    /**
     * Stage real ARM64 DLLs into a per-game overlay outside the
     * game folder. Returns the guest overlay dir or null when no
     * ARM64 build exists on device. Rollback = toggle off; the
     * game folder is never modified.
     */
    private fun stageNativeOverlay(game: PcGameLibrary.Game): String? {
        if (!game.nativeSubstitution) return null
        val rootfs = DebianSystem.debianRootfsDir(this)
        val gameDir = File(gamesRoot(), game.dirName)
        val nativeDirs = listOf(
            File(rootfs, "opt/mudif-engine"),
            File(rootfs, "usr/lib/aarch64-linux-gnu/wine")
        ).filter { it.isDirectory }
        val subs = GamePerformance.scanSubstitutions(gameDir, nativeDirs)
        if (subs.isEmpty()) return null
        val overlay = File(
            GamePerformance.hostCacheRoot(rootfs, game.id), "native-overlay"
        )
        overlay.mkdirs()
        for (sub in subs) {
            File(sub.sourcePath).copyTo(File(overlay, sub.dll), overwrite = true)
        }
        return GamePerformance.guestOverlayDir(game.id)
    }

    /**
     * Governor loop while a game runs: real FPS from the X server
     * frame counter in logcat, real RAM, battery temperature and
     * Android thermal status every 5 s. Decisions persist as the
     * game's learned profile and a decision log; DXVK/Wine read
     * settings at start, so they bite on the next launch.
     */
    private fun startGovernor(game: PcGameLibrary.Game) {
        stopGovernor()
        governorRunning = true
        val capability = collectCapability()
        val mode = runCatching {
            GamePerformance.Mode.valueOf(game.perfMode)
        }.getOrDefault(GamePerformance.Mode.AUTO)
        val start = GamePerformance.choose(
            capability, game.sizeBytes, mode,
            game.perfLearnedScale, game.perfLearnedCap
        )
        val governor = GamePerformance.Governor(
            capability, start.renderScale, start.frameCapFps
        )
        sessionGame = game
        sessionSamples = mutableListOf()
        sessionScale = start.renderScale
        sessionCap = start.frameCapFps
        sessionStartMs = System.currentTimeMillis()
        sessionBatteryStart = batteryPercent()
        governorThread = Thread {
            val rootfs = DebianSystem.debianRootfsDir(this)
            val logFile = File(rootfs, "root/.mudif-perf-${game.id}.log")
            while (governorRunning) {
                try { Thread.sleep(5000) } catch (_: InterruptedException) { break }
                if (!governorRunning) break
                val fps = runCatching {
                    val proc = Runtime.getRuntime().exec(
                        arrayOf("logcat", "-d", "-t", "300", "-s", "LorieNative")
                    )
                    val text = proc.inputStream.bufferedReader().readText()
                    proc.waitFor()
                    HudStats.parseFpsFromLogcat(
                        text, System.currentTimeMillis()
                    ).fps?.toDouble()
                }.getOrNull()
                val am = getSystemService(ACTIVITY_SERVICE)
                    as android.app.ActivityManager
                val info = android.app.ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                val ramPct = if (info.totalMem > 0) {
                    ((info.totalMem - info.availMem) * 100 / info.totalMem).toInt()
                } else null
                val capNow = collectCapability()
                val sample = GamePerformance.Sample(
                    fps = fps,
                    ramUsedPercent = ramPct,
                    batteryTempC = capNow.batteryTempC,
                    thermalStatus = capNow.thermalStatus
                )
                sessionSamples.add(sample)
                val decision = governor.onSample(sample)
                runCatching {
                    logFile.appendText(
                        "${System.currentTimeMillis()} fps=${fps ?: "?"} " +
                            "ram=${ramPct ?: "?"}% temp=${capNow.batteryTempC ?: "?"} " +
                            "${decision.action} scale=${decision.newScale} " +
                            "cap=${decision.newCap} ${decision.reasonAr}\n"
                    )
                }
                if (decision.action != "hold") {
                    val current = PcGameLibrary.loadLibrary(gamesRoot())
                        .firstOrNull { it.id == game.id } ?: game
                    PcGameLibrary.updateGame(
                        gamesRoot(),
                        current.copy(
                            perfLearnedScale = decision.newScale,
                            perfLearnedCap = decision.newCap
                        )
                    )
                }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun stopGovernor() {
        finalizeSession()
        governorRunning = false
        governorThread?.interrupt()
        governorThread = null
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
                // Strict compatibility gate: blocked means blocked.
                // No "try anyway" for kernel anti-cheat, hard DRM,
                // missing GPU feature, or RAM that cannot fit.
                val gate = gateFor(game, detection)
                when {
                    !gate.canLaunch -> MudifDialog.info(
                        this, "التشغيل محبوس: ${game.name}",
                        detection.summaryAr() + "\n" + gate.summaryAr +
                            "\n\n" + gate.blockersAr.joinToString("\n") { "• $it" } +
                            (if (gate.guidanceAr.isNotEmpty()) {
                                "\n\n" + gate.guidanceAr.joinToString("\n")
                            } else ""),
                        if (gate.state ==
                            CompatibilityGate.MatrixState.NEEDS_COMPONENT
                        ) "فتح المكونات" else "حسناً",
                        onPositive = {
                            if (gate.state ==
                                CompatibilityGate.MatrixState.NEEDS_COMPONENT
                            ) {
                                startActivity(
                                    Intent(
                                        this,
                                        EngineComponentsActivity::class.java
                                    )
                                )
                            }
                        }
                    )
                    gate.warningsAr.isNotEmpty() -> MudifDialog.info(
                        this, "تحذير قبل تشغيل ${game.name}",
                        detection.summaryAr() + "\n" + gate.summaryAr +
                            "\n" + gate.warningsAr.joinToString("\n") { "• $it" } +
                            (if (gate.guidanceAr.isNotEmpty()) {
                                "\n\n" + gate.guidanceAr.joinToString("\n")
                            } else "") +
                            "\n\nنكملو بلا تجاوز أي حماية؟",
                        "تشغيل",
                        onPositive = { launchDetected(game, detection, gate) },
                        negative = "إلغاء"
                    )
                    else -> launchDetected(game, detection, gate)
                }
            }
        }.start()
    }

    private fun launchDetected(
        game: PcGameLibrary.Game,
        detection: GameDetector.Detection,
        gate: CompatibilityGate.GateResult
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
        val capability = collectCapability()
        val benchFallback = GamePerformance.choose(
            capability, game.sizeBytes,
            runCatching { GamePerformance.Mode.valueOf(game.perfMode) }
                .getOrDefault(GamePerformance.Mode.AUTO),
            game.perfLearnedScale, game.perfLearnedCap
        )
        val benchChoice = GamePerformance.benchmarkChoice(
            capability,
            GamePerformance.loadHistory(
                DebianSystem.debianRootfsDir(this), game.id
            ),
            benchFallback.renderScale, benchFallback.frameCapFps, deviceKey()
        )
        val tunedGame = game.copy(
            perfLearnedScale = benchChoice.scale,
            perfLearnedCap = benchChoice.cap
        )
        PcGameLibrary.updateGame(gamesRoot(), tunedGame)
        // Tight RAM: free other games' rebuildable caches first;
        // this game's shader cache is never touched.
        if (gate.memory.lowMemory) {
            Thread {
                CompatibilityGate.trimOtherCaches(
                    DebianSystem.debianRootfsDir(this),
                    tunedGame.id,
                    maxTotalBytes = 256L * 1024 * 1024
                )
            }.start()
        }
        val nativeOverlay = runCatching { stageNativeOverlay(tunedGame) }.getOrNull()
        val profile = PcStoreAdapters.loadProfile(
            File(gamesRoot(), tunedGame.dirName)
        )
        val command = PcGameLibrary.launchCommand(
            tunedGame, installed, gpu, Build.MODEL ?: "android",
            capability.ramMb, capability, nativeOverlay,
            memoryPlan = gate.memory,
            probes = probes(installed),
            profile = profile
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
        startGovernor(tunedGame)
        Snackbar.make(
            listLayout,
            "كنشغلو ${game.name}. الحاكم كيراقب FPS والحرارة والذاكرة.",
            Snackbar.LENGTH_LONG
        ).show()
    }

    private fun stop(game: PcGameLibrary.Game) {
        stopGovernor()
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
