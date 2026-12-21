package com.bolm.mudif.ui.games

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.bolm.mudif.R
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.HudStats
import com.bolm.mudif.engine.InstallService
import com.bolm.mudif.engine.InstallState
import com.bolm.mudif.engine.LegalGameCatalog
import com.bolm.mudif.engine.LegalGameCatalog.LegalGame
import com.bolm.mudif.ui.MudifDialog
import com.bolm.mudif.ui.apps.AppLauncher
import com.bolm.mudif.ui.store.ProgramStore
import com.bolm.mudif.ui.store.StoreProgram
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Legal game sources (p240): real free/open-source/demo games from
 * Flathub, Debian main and itch.io free RSS. Every card is a real
 * source record with its real cover; install goes through the
 * store's real install path; itch cards open the publisher page
 * (download there, then import). The 30 s trial launches the
 * installed game and records measured FPS/RAM, or says no data.
 */
class LegalGamesActivity : FragmentActivity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var listBox: LinearLayout
    private lateinit var statusLine: TextView
    private lateinit var genreBox: LinearLayout
    private var games: List<LegalGame> = emptyList()
    private var filter = LegalGameCatalog.Filter()
    private val trials = HashMap<String, LegalGameCatalog.TrialRecord>()
    private val installed = HashMap<String, Boolean>()
    private var guestArch = ""
    private var trialRunning = false

    /** Host fragment for the shared AppLauncher path. */
    class HostFragment : Fragment()
    private val host = HostFragment()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (supportFragmentManager.findFragmentByTag("host") == null) {
            supportFragmentManager.beginTransaction()
                .add(host, "host").commitNow()
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(MudifGameUi.screenBg(this@LegalGamesActivity))
        }
        root.addView(
            MudifGameUi.header(
                this, R.drawable.ic_g_gamepad, "مصادر ألعاب قانونية",
                "مجانية ومفتوحة وديمو رسمي فقط، بلا قرصنة"
            )
        )
        statusLine = MudifGameUi.body(this, "كنجيبو الكتالوج من المصادر الرسمية…")
        statusLine.setPadding(
            MudifGameUi.dp(this, 16), 0, MudifGameUi.dp(this, 16), 0
        )
        root.addView(statusLine)
        root.addView(filterRow())
        genreBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(genreBox)
        val scroll = ScrollView(this)
        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                MudifGameUi.dp(this@LegalGamesActivity, 16),
                MudifGameUi.dp(this@LegalGamesActivity, 8),
                MudifGameUi.dp(this@LegalGamesActivity, 16),
                MudifGameUi.dp(this@LegalGamesActivity, 32)
            )
        }
        scroll.addView(listBox)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        loadTrials()
        loadCatalog()
    }

    // ---------- filters ----------

    private fun chipRow(labels: List<Pair<String, () -> Unit>>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                MudifGameUi.dp(this@LegalGamesActivity, 12),
                MudifGameUi.dp(this@LegalGamesActivity, 4),
                MudifGameUi.dp(this@LegalGamesActivity, 12), 0
            )
        }
        for ((label, action) in labels) {
            val chip = MudifGameUi.chip(this, label)
            chip.isClickable = true
            chip.setOnClickListener { action(); render() }
            row.addView(chip)
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun filterRow(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        box.addView(chipRow(listOf(
            "كل المصادر" to { filter = filter.copy(source = null) },
            "Flathub" to {
                filter = filter.copy(source = LegalGameCatalog.Source.FLATHUB)
            },
            "Debian" to {
                filter = filter.copy(source = LegalGameCatalog.Source.DEBIAN)
            },
            "itch.io" to {
                filter = filter.copy(source = LegalGameCatalog.Source.ITCH)
            }
        )))
        box.addView(chipRow(listOf(
            "كل المنصات" to { filter = filter.copy(platform = null) },
            "Linux" to { filter = filter.copy(platform = "Linux") },
            "Windows" to { filter = filter.copy(platform = "Windows") },
            "Android" to { filter = filter.copy(platform = "Android") }
        )))
        val mb = 1024L * 1024
        box.addView(chipRow(listOf(
            "كل الأحجام" to { filter = filter.copy(maxSizeBytes = null) },
            "حتى 50 MB" to { filter = filter.copy(maxSizeBytes = 50 * mb) },
            "حتى 200 MB" to { filter = filter.copy(maxSizeBytes = 200 * mb) },
            "حتى 1 GB" to { filter = filter.copy(maxSizeBytes = 1024 * mb) }
        )))
        return box
    }

    // ---------- catalog load ----------

    private fun loadCatalog() {
        val appCtx = applicationContext
        Thread {
            guestArch = if (DebianSystem.isReady(appCtx)) {
                ProgramStore.guestArch(appCtx)
            } else {
                "aarch64"
            }
            val arch = guestArch.ifBlank { "aarch64" }
            val all = ArrayList<LegalGame>()
            val errors = ArrayList<String>()
            runCatching {
                var page = 1
                while (page <= 8) {
                    val json = fetchText(
                        "https://flathub.org/api/v2/collection/category/game" +
                            "?page=$page&per_page=100&locale=en"
                    )
                    val parsed = LegalGameCatalog.parseFlathub(json, arch)
                    all.addAll(parsed)
                    if (!json.contains("\"hits\"") || parsed.isEmpty() &&
                        page > 1
                    ) break
                    page++
                }
            }.onFailure { errors.add("Flathub") }
            runCatching {
                val debArch = if (arch == "x86_64") "amd64" else "arm64"
                val conn = open(
                    "https://deb.debian.org/debian/dists/trixie/main/" +
                        "binary-$debArch/Packages.gz"
                )
                conn.inputStream.use { input ->
                    GZIPInputStream(input).bufferedReader().use { reader ->
                        all.addAll(LegalGameCatalog.parseDebianGames(reader))
                    }
                }
            }.onFailure { errors.add("Debian") }
            runCatching {
                all.addAll(
                    LegalGameCatalog.parseItchRss(
                        fetchText("https://itch.io/games/free.xml")
                    )
                )
            }.onFailure { errors.add("itch.io") }
            val dedup = all.distinctBy { it.id }
                .sortedWith(
                    compareBy<LegalGame> { it.source.ordinal }
                        .thenBy { it.name.lowercase() }
                )
            ui.post {
                games = dedup
                statusLine.text = if (dedup.isEmpty()) {
                    "ما وصل حتى مصدر، تحقق من الإنترنت وعاود"
                } else {
                    "${dedup.size} لعبة حقيقية من المصادر الرسمية" +
                        if (errors.isEmpty()) "" else
                            " · فشل: ${errors.joinToString()}"
                }
                genreBox.removeAllViews()
                val genres = LegalGameCatalog.genresOf(dedup).take(24)
                if (genres.isNotEmpty()) {
                    genreBox.addView(chipRow(
                        listOf("كل الأنواع" to {
                            filter = filter.copy(genre = null)
                        }) + genres.map { g ->
                            g to { filter = filter.copy(genre = g) }
                        }
                    ))
                }
                render()
                refreshInstalled()
            }
        }.start()
    }

    private fun refreshInstalled() {
        if (!DebianSystem.isReady(this)) return
        val programs = games.mapNotNull { toStoreProgram(it) }
        Thread {
            val map = ProgramStore.batchStatus(applicationContext, programs)
                ?: return@Thread
            ui.post {
                installed.putAll(map)
                render()
            }
        }.start()
    }

    // ---------- render ----------

    private fun render() {
        if (!::listBox.isInitialized) return
        listBox.removeAllViews()
        val shown = LegalGameCatalog.applyFilter(games, filter).take(120)
        if (games.isNotEmpty() && shown.isEmpty()) {
            listBox.addView(
                MudifGameUi.emptyState(
                    this, R.drawable.ic_g_search, "حتى لعبة بهاد الفلاتر",
                    "بدل المصدر أو المنصة أو الحجم"
                )
            )
            return
        }
        for (game in shown) listBox.addView(card(game))
        if (shown.size == 120) {
            listBox.addView(
                MudifGameUi.body(
                    this, "كنعرضو أول 120، ضيق الفلاتر باش تشوف الباقي"
                )
            )
        }
    }

    private fun card(game: LegalGame): View {
        val card = MudifGameUi.card(this)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                MudifGameUi.dp(this@LegalGamesActivity, 84),
                MudifGameUi.dp(this@LegalGamesActivity, 64)
            ).apply { marginEnd = MudifGameUi.dp(this@LegalGamesActivity, 10) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = MudifGameUi.rounded(
                this@LegalGamesActivity,
                MudifGameUi.chipBg(this@LegalGamesActivity), 14
            )
            clipToOutline = true
            setImageResource(R.drawable.ic_g_gamepad)
            setColorFilter(android.graphics.Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(18, 18, 18, 18)
        }
        loadCover(game, cover)
        top.addView(cover)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(MudifGameUi.title(this, game.name, 17f))
        val meta = listOf(
            game.source.labelAr,
            game.platforms.joinToString("/"),
            game.genre,
            if (game.demo) "ديمو" else "",
            LegalGameCatalog.sizeLabelAr(game.sizeBytes)
        ).filter { it.isNotBlank() }.joinToString(" · ")
        texts.addView(MudifGameUi.body(this, meta))
        if (game.summary.isNotBlank()) {
            texts.addView(MudifGameUi.body(this, game.summary))
        }
        top.addView(texts)
        card.addView(top)

        val trial = trials[game.id]
        val compat = LegalGameCatalog.compatOf(game, trial)
        card.addView(MudifGameUi.body(this, "التوافق: ${compat.labelAr}"))
        if (trial != null) {
            card.addView(
                MudifGameUi.body(this, LegalGameCatalog.trialLabelAr(trial))
            )
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val isInstalled = installed[game.id] == true
        when (game.installKind) {
            LegalGameCatalog.InstallKind.OFFICIAL_PAGE -> {
                actions.addView(actionButton("صفحة الناشر الرسمية", true) {
                    startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(game.pageUrl))
                    )
                })
                actions.addView(actionButton("استورد بعد التحميل", false) {
                    startActivity(Intent(this, PcGamesActivity::class.java))
                })
            }
            else -> {
                if (isInstalled) {
                    actions.addView(actionButton("تجربة 30 ثانية", true) {
                        runTrial(game)
                    })
                    actions.addView(actionButton("تشغيل", false) {
                        launchGame(game)
                    })
                } else {
                    actions.addView(actionButton("تثبيت مجاني", true) {
                        installGame(game)
                    })
                }
            }
        }
        card.addView(actions)
        return card
    }

    private fun actionButton(
        label: String,
        primary: Boolean,
        onClick: () -> Unit
    ): View {
        val b = MudifGameUi.button(
            this, label, null,
            if (primary) MudifGameUi.ButtonKind.PRIMARY
            else MudifGameUi.ButtonKind.SECONDARY,
            onClick
        )
        b.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = MudifGameUi.dp(this@LegalGamesActivity, 6)
            topMargin = MudifGameUi.dp(this@LegalGamesActivity, 8)
        }
        return b
    }

    private fun loadCover(game: LegalGame, into: ImageView) {
        if (game.coverUrl.isBlank()) return
        val tag = game.id
        into.tag = tag
        Thread {
            var url = game.coverUrl
            if (game.source == LegalGameCatalog.Source.FLATHUB) {
                runCatching {
                    val shot = LegalGameCatalog.parseFlathubCover(
                        fetchText(
                            "https://flathub.org/api/v2/appstream/" +
                                game.installRef
                        )
                    )
                    if (shot.isNotBlank()) url = shot
                }
            }
            val bmp = runCatching {
                open(url).inputStream.use { BitmapFactory.decodeStream(it) }
            }.getOrNull() ?: return@Thread
            ui.post { if (into.tag == tag) { into.clearColorFilter(); into.setPadding(0, 0, 0, 0); into.scaleType = ImageView.ScaleType.CENTER_CROP; into.setImageBitmap(bmp) } }
        }.start()
    }

    // ---------- install / launch / trial ----------

    private fun toStoreProgram(game: LegalGame): StoreProgram? {
        if (game.installKind == LegalGameCatalog.InstallKind.OFFICIAL_PAGE) {
            return null
        }
        val flatpak = game.installKind == LegalGameCatalog.InstallKind.FLATPAK
        return StoreProgram(
            id = game.id, name = game.name, nameEn = game.name,
            desc = game.summary, category = "games",
            method = if (flatpak) "flatpak" else "apt",
            apt = if (flatpak) null else game.installRef,
            binary = if (flatpak) "flatpak" else game.installRef,
            deb = null, debArm64 = null, debPackage = null, script = null,
            font = null, win32 = null, icon = game.coverUrl, flags = null,
            runAs = null, process = null, tested = null,
            source = game.source.labelAr,
            flatpakId = if (flatpak) game.installRef else null
        )
    }

    private fun installGame(game: LegalGame) {
        val program = toStoreProgram(game) ?: return
        if (!DebianSystem.isReady(this)) {
            Toast.makeText(
                this, getString(R.string.store_system_not_ready),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val progress = MudifDialog.progress(this, game.name)
        progress.setStatus(getString(R.string.store_status_installing))
        progress.setIndeterminate(true)
        val control = ProgramStore.DownloadControl()
        progress.setInstallControls({ control.paused }, { control.pause() }, { control.resume() }, { control.cancel() })
        InstallService.start(
            applicationContext,
            getString(R.string.ui_service_install_program, game.name)
        )
        Thread {
            val result = runCatching {
                ProgramStore.install(
                    applicationContext, program, guestArch.ifBlank { "aarch64" },
                    onProgress = { stage, pct ->
                        ui.post {
                            progress.setStatus(stage)
                            if (pct != null) progress.setProgress(pct * 10)
                        }
                    },
                    control = control
                )
            }.getOrNull()
            val verified = runCatching {
                ProgramStore.verify(applicationContext, program).first
            }.getOrDefault(false)
            ui.post {
                progress.dismiss()
                InstallService.stop(applicationContext)
                val ok = result?.exitCode == 0 && verified
                Toast.makeText(
                    this,
                    if (ok) "تثبتت ${game.name}، جربها 30 ثانية"
                    else "فشل تثبيت ${game.name}",
                    Toast.LENGTH_LONG
                ).show()
                if (ok) {
                    installed[game.id] = true
                    render()
                }
            }
        }.start()
    }

    private fun launchGame(game: LegalGame) {
        val program = toStoreProgram(game) ?: return
        AppLauncher.launch(host, program)
    }

    /**
     * Real 30 s trial: launch, then sample the X server FPS counter
     * and device RAM every 5 s for 30 s. The verdict is stored and
     * shown on the card; no samples means no verdict.
     */
    private fun runTrial(game: LegalGame) {
        if (trialRunning) return
        trialRunning = true
        launchGame(game)
        Toast.makeText(
            this, "تجربة 30 ثانية: العب دابا، كنقيسو FPS وRAM",
            Toast.LENGTH_LONG
        ).show()
        Thread {
            val fps = ArrayList<Double>()
            val ram = ArrayList<Int>()
            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < 30_000) {
                try {
                    Thread.sleep(5000)
                } catch (_: InterruptedException) {
                    break
                }
                runCatching {
                    val proc = Runtime.getRuntime().exec(
                        arrayOf("logcat", "-d", "-t", "300", "-s", "LorieNative")
                    )
                    val text = proc.inputStream.bufferedReader().readText()
                    proc.waitFor()
                    HudStats.parseFpsFromLogcat(
                        text, System.currentTimeMillis()
                    ).fps?.toDouble()?.let { fps.add(it) }
                }
                runCatching {
                    val am = getSystemService(ACTIVITY_SERVICE)
                        as android.app.ActivityManager
                    val info = android.app.ActivityManager.MemoryInfo()
                    am.getMemoryInfo(info)
                    if (info.totalMem > 0) {
                        ram.add(
                            ((info.totalMem - info.availMem) * 100 /
                                info.totalMem).toInt()
                        )
                    }
                }
            }
            val seconds = ((System.currentTimeMillis() - start) / 1000).toInt()
            val record = LegalGameCatalog.judgeTrial(
                game.id, seconds, fps, ram, System.currentTimeMillis()
            )
            saveTrial(record)
            ui.post {
                trialRunning = false
                trials[game.id] = record
                Toast.makeText(
                    this, LegalGameCatalog.trialLabelAr(record),
                    Toast.LENGTH_LONG
                ).show()
                render()
            }
        }.start()
    }

    private fun trialsFile() = File(filesDir, "legal-game-trials.txt")

    private fun loadTrials() {
        runCatching {
            if (trialsFile().isFile) {
                trialsFile().readLines().forEach { line ->
                    LegalGameCatalog.TrialRecord.parse(line)?.let {
                        trials[it.gameId] = it
                    }
                }
            }
        }
    }

    private fun saveTrial(record: LegalGameCatalog.TrialRecord) {
        runCatching {
            val kept = trials.values.filter { it.gameId != record.gameId }
            trialsFile().writeText(
                (kept + record).joinToString("\n") { it.serialize() }
            )
        }
    }

    // ---------- net ----------

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            setRequestProperty("User-Agent", "Mudif")
        }

    private fun fetchText(url: String): String =
        open(url).inputStream.bufferedReader().use { it.readText() }
}
