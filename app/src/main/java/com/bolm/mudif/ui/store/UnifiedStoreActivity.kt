package com.bolm.mudif.ui.store

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.bolm.mudif.R
import com.bolm.mudif.engine.ComponentManager
import com.bolm.mudif.engine.ConsoleLibrary
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.EngineComponents
import com.bolm.mudif.engine.HudStats
import com.bolm.mudif.engine.InstallService
import com.bolm.mudif.engine.InstallState
import com.bolm.mudif.engine.LegalGameCatalog
import com.bolm.mudif.engine.PcGameLibrary
import com.bolm.mudif.engine.PulseAudio
import com.bolm.mudif.engine.UnifiedStore
import com.bolm.mudif.ui.MudifDialog
import com.bolm.mudif.ui.apps.AppLauncher
import com.bolm.mudif.ui.games.EngineComponentsActivity
import com.bolm.mudif.ui.games.LegalGamesActivity
import com.bolm.mudif.ui.games.MudifGameUi
import com.bolm.mudif.ui.games.PcGamesActivity
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Unified Mudif store (p241): Discover concept in Mudif identity.
 * Search, categories, most-popular and editor's-choice from real
 * signals only, real icons/covers, detail page, install/update/
 * remove/open with verify, Debian main + Flathub free + itch.io
 * free/demo, imported PC library with real covers, console
 * platforms with lawful emulators and the user's own dumps,
 * official storefronts, engine route, honest verdicts and a
 * measured 30 s trial. No fake games, no piracy, no DRM bypass.
 */
class UnifiedStoreActivity : FragmentActivity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var listBox: LinearLayout
    private lateinit var statusLine: TextView
    private var items: List<UnifiedStore.Item> = emptyList()
    private val programs = HashMap<String, StoreProgram>()
    private val legalGames = HashMap<String, LegalGameCatalog.LegalGame>()
    private var filter = UnifiedStore.Filter()
    private var showLimit = 120
    private var guestArch = ""
    private var loadError = ""
    private var trialRunning = false
    private val trials = HashMap<String, LegalGameCatalog.TrialRecord>()

    class HostFragment : Fragment()
    private val host = HostFragment()

    override fun onResume() {
        super.onResume()
        InstallState.summary(this)?.let { toast(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (supportFragmentManager.findFragmentByTag("host") == null) {
            supportFragmentManager.beginTransaction()
                .add(host, "host").commitNow()
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(MudifGameUi.screenBg(this@UnifiedStoreActivity))
        }
        root.addView(
            MudifGameUi.header(
                this, R.drawable.ic_g_cube, "متجر مضيف الموحد",
                "برامج وألعاب حقيقية، حكم توافق صريح، بلا وهم"
            )
        )
        val search = EditText(this).apply {
            hint = "ابحث في المتجر والمكتبة"
            setTextColor(MudifGameUi.textMain(this@UnifiedStoreActivity))
            setHintTextColor(MudifGameUi.textSoft(this@UnifiedStoreActivity))
            typeface = MudifGameUi.cairo(this@UnifiedStoreActivity)
            background = MudifGameUi.rounded(
                this@UnifiedStoreActivity,
                MudifGameUi.chipBg(this@UnifiedStoreActivity), 16
            )
            setPadding(
                MudifGameUi.dp(this@UnifiedStoreActivity, 14),
                MudifGameUi.dp(this@UnifiedStoreActivity, 10),
                MudifGameUi.dp(this@UnifiedStoreActivity, 14),
                MudifGameUi.dp(this@UnifiedStoreActivity, 10)
            )
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(
                    MudifGameUi.dp(this@UnifiedStoreActivity, 16), 0,
                    MudifGameUi.dp(this@UnifiedStoreActivity, 16),
                    MudifGameUi.dp(this@UnifiedStoreActivity, 6)
                )
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?, a: Int, b: Int, c: Int
                ) {}
                override fun onTextChanged(
                    s: CharSequence?, a: Int, b: Int, c: Int
                ) {}
                override fun afterTextChanged(s: Editable?) {
                    filter = filter.copy(query = s?.toString() ?: "")
                    showLimit = 120
                    render()
                }
            })
        }
        root.addView(search)
        statusLine = MudifGameUi.body(this, "كنجيبو الكتالوج الحقيقي…")
        statusLine.setPadding(
            MudifGameUi.dp(this, 16), 0, MudifGameUi.dp(this, 16), 0
        )
        root.addView(statusLine)
        root.addView(filterRows())
        val scroll = ScrollView(this)
        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                MudifGameUi.dp(this@UnifiedStoreActivity, 16),
                MudifGameUi.dp(this@UnifiedStoreActivity, 8),
                MudifGameUi.dp(this@UnifiedStoreActivity, 16),
                MudifGameUi.dp(this@UnifiedStoreActivity, 32)
            )
        }
        scroll.addView(listBox)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        loadTrials()
        loadAll()
    }

    private fun chipRow(labels: List<Pair<String, () -> Unit>>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                MudifGameUi.dp(this@UnifiedStoreActivity, 12),
                MudifGameUi.dp(this@UnifiedStoreActivity, 4),
                MudifGameUi.dp(this@UnifiedStoreActivity, 12), 0
            )
        }
        for ((label, action) in labels) {
            val chip = MudifGameUi.chip(this, label)
            chip.isClickable = true
            chip.setOnClickListener {
                action(); showLimit = 120; render()
            }
            row.addView(chip)
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun filterRows(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        box.addView(chipRow(listOf(
            "كل المصادر" to { filter = filter.copy(source = null) },
            // p243: the curated catalog source is "Mudif"; without
            // this chip its 1,228 programs had no source filter.
            "برامج مضيف" to { filter = filter.copy(source = "Mudif") },
            "Debian" to { filter = filter.copy(source = "Debian") },
            "Flathub" to { filter = filter.copy(source = "Flathub") },
            "itch.io مجاني" to {
                filter = filter.copy(source = "itch.io مجاني")
            },
            "مكتبة PC" to { filter = filter.copy(source = "مكتبة PC") },
            "المثبتة" to {
                filter = filter.copy(installedOnly = !filter.installedOnly)
            }
        )))
        box.addView(chipRow(listOf(
            "كل المنصات" to { filter = filter.copy(platform = null) },
            "Linux" to { filter = filter.copy(platform = "Linux") },
            "Windows" to { filter = filter.copy(platform = "Windows") }
            // No Android chip: no item carries that platform, so
            // the chip only ever emptied the store (p243).
        )))
        val mb = 1024L * 1024
        box.addView(chipRow(listOf(
            "كل الأحجام" to { filter = filter.copy(maxSizeBytes = null) },
            "حتى 50 MB" to { filter = filter.copy(maxSizeBytes = 50 * mb) },
            "حتى 200 MB" to {
                filter = filter.copy(maxSizeBytes = 200 * mb)
            },
            "حتى 1 GB" to {
                filter = filter.copy(maxSizeBytes = 1024 * mb)
            }
        )))
        return box
    }

    // ---------- load ----------

    private fun loadAll() {
        val appCtx = applicationContext
        Thread {
            val errors = ArrayList<String>()
            guestArch = if (DebianSystem.isReady(appCtx)) {
                runCatching { ProgramStore.guestArch(appCtx) }
                    .getOrDefault("")
            } else {
                ""
            }
            val arch = guestArch.ifBlank { "aarch64" }
            val catalog = runCatching {
                LiveCatalog.load(appCtx, guestArch)
            }.getOrElse { errors.add("الكتالوج"); emptyList() }
            val legal = ArrayList<LegalGameCatalog.LegalGame>()
            runCatching {
                var page = 1
                while (page <= 4) {
                    val parsed = LegalGameCatalog.parseFlathub(
                        fetchText(
                            "https://flathub.org/api/v2/collection/" +
                                "category/game?page=$page&per_page=100" +
                                "&locale=en"
                        ), arch
                    )
                    legal.addAll(parsed)
                    if (parsed.isEmpty()) break
                    page++
                }
            }.onFailure { errors.add("Flathub") }
            runCatching {
                legal.addAll(
                    LegalGameCatalog.parseItchRss(
                        fetchText("https://itch.io/games/free.xml")
                    )
                )
            }.onFailure { errors.add("itch.io") }
            val pcGames = runCatching {
                val root = PcGameLibrary.hostGamesRoot(
                    DebianSystem.debianRootfsDir(appCtx)
                )
                PcGameLibrary.loadLibrary(root)
            }.getOrDefault(emptyList())
            val installedMap = if (DebianSystem.isReady(appCtx)) {
                runCatching {
                    ProgramStore.batchStatus(appCtx, catalog)
                }.getOrNull() ?: emptyMap()
            } else {
                emptyMap()
            }
            val built = ArrayList<UnifiedStore.Item>()
            for (p in catalog) {
                programs[p.id] = p
                built.add(
                    UnifiedStore.Item(
                        id = p.id, name = p.name, summary = p.desc,
                        kind = UnifiedStore.Kind.PROGRAM,
                        source = p.source, category = p.category,
                        platforms = listOf(
                            if (p.method == "win32") "Windows" else "Linux"
                        ),
                        genre = p.category, sizeBytes = null,
                        cover = p.icon, testedSeal = p.tested,
                        installed = installedMap[p.id] == true,
                        verdict = UnifiedStore.programVerdict(
                            p.tested, trials[p.id]
                        ),
                        pageUrl = ""
                    )
                )
            }
            for (g in legal.distinctBy { it.id }) {
                if (programs.containsKey(g.id)) continue
                legalGames[g.id] = g
                built.add(
                    UnifiedStore.Item(
                        id = g.id, name = g.name, summary = g.summary,
                        kind = UnifiedStore.Kind.LEGAL_GAME,
                        source = g.source.labelAr, category = "games",
                        platforms = g.platforms, genre = g.genre,
                        sizeBytes = g.sizeBytes, cover = g.coverUrl,
                        testedSeal = null,
                        installed = installedMap[g.id] == true,
                        verdict = when (
                            LegalGameCatalog.compatOf(g, trials[g.id])
                        ) {
                            LegalGameCatalog.Compat.PROVEN ->
                                UnifiedStore.Verdict.PROVEN
                            LegalGameCatalog.Compat.MEASURED_FAIL ->
                                UnifiedStore.Verdict.MEASURED_FAIL
                            LegalGameCatalog.Compat.PAGE_ONLY ->
                                UnifiedStore.Verdict.PAGE_ONLY
                            LegalGameCatalog.Compat.ARCH_OK_UNTESTED ->
                                UnifiedStore.Verdict.ARCH_OK_UNTESTED
                        },
                        pageUrl = g.pageUrl
                    )
                )
            }
            for (g in pcGames) {
                built.add(
                    UnifiedStore.Item(
                        id = "pc:${g.id}", name = g.name,
                        summary = "${g.engine} · ${g.graphics}",
                        kind = UnifiedStore.Kind.PC_GAME,
                        source = "مكتبة PC", category = "games",
                        platforms = listOf("Windows"), genre = g.engine,
                        sizeBytes = g.sizeBytes, cover = g.coverPath,
                        testedSeal = null, installed = true,
                        verdict = UnifiedStore.pcGameVerdict(
                            g.antiCheat, g.launchers, trials["pc:${g.id}"]
                        ),
                        pageUrl = ""
                    )
                )
            }
            ui.post {
                items = built
                loadError = errors.joinToString()
                statusLine.text = when {
                    built.isEmpty() ->
                        "ما وصل حتى مصدر، تحقق من الإنترنت وعاود"
                    loadError.isBlank() ->
                        "${built.size} عنصر حقيقي من المصادر والمكتبة"
                    else -> "${built.size} عنصر · فشل: $loadError"
                }
                render()
            }
        }.start()
    }

    // ---------- render ----------

    private fun sectionTitle(text: String): View =
        MudifGameUi.title(this, text, 18f).apply {
            setPadding(0, MudifGameUi.dp(this@UnifiedStoreActivity, 14), 0,
                MudifGameUi.dp(this@UnifiedStoreActivity, 8))
        }

    private fun render() {
        if (!::listBox.isInitialized) return
        listBox.removeAllViews()
        if (items.isEmpty()) {
            listBox.addView(
                MudifGameUi.emptyState(
                    this, R.drawable.ic_g_search,
                    if (loadError.isBlank()) "كنحملو…" else "فشل التحميل",
                    if (loadError.isBlank()) {
                        "الكتالوج الحقيقي كيوصل من Debian وFlathub وitch.io"
                    } else {
                        "فشل: $loadError"
                    }
                )
            )
            val retry = MudifGameUi.button(
                this, "عاود المحاولة", R.drawable.ic_g_rollback,
                MudifGameUi.ButtonKind.PRIMARY
            ) { loadAll() }
            listBox.addView(retry)
            return
        }
        val filtered = UnifiedStore.applyFilter(items, filter)
        if (filtered.isEmpty()) {
            listBox.addView(
                MudifGameUi.emptyState(
                    this, R.drawable.ic_g_search, "حتى عنصر بهاد الفلاتر",
                    "بدل البحث أو المصدر أو المنصة أو الحجم"
                )
            )
            return
        }
        val browsing = filter.query.isBlank() && filter.source == null &&
            filter.platform == null && filter.genre == null &&
            filter.maxSizeBytes == null && !filter.installedOnly
        if (browsing) {
            val popular = UnifiedStore.mostPopular(filtered)
            if (popular.isNotEmpty()) {
                listBox.addView(sectionTitle("الأكثر إثباتا على جهازك"))
                popular.forEach { listBox.addView(card(it)) }
            }
            val editors = UnifiedStore.editorsChoice(filtered)
            if (editors.isNotEmpty()) {
                listBox.addView(sectionTitle("اختيار المحرر، مختبر فعلا"))
                editors.forEach { listBox.addView(card(it)) }
            }
            listBox.addView(sectionTitle("التصنيفات"))
            val counts = UnifiedStore.categoryCounts(filtered)
            listBox.addView(chipRow(
                counts.entries.sortedByDescending { it.value }
                    .take(16).map { (cat, n) ->
                        "$cat · $n" to {
                            filter = filter.copy(genre = cat)
                        }
                    }
            ))
        }
        // p243: programs first. The storefront/engine/console
        // cards used to sit above this list, burying every
        // program under a long scroll, and the list silently
        // stopped at 120 of ~27k. Cards now follow the list and
        // "show more" pages through the rest.
        listBox.addView(sectionTitle("الكل · ${filtered.size}"))
        filtered.take(showLimit).forEach { listBox.addView(card(it)) }
        if (filtered.size > showLimit) {
            val more = MudifGameUi.button(
                this, "عرض المزيد (${filtered.size - showLimit} باقي)",
                null, MudifGameUi.ButtonKind.SECONDARY
            ) {
                showLimit += 120
                render()
            }
            listBox.addView(more)
        }
        if (browsing) {
            listBox.addView(storefrontCard())
            listBox.addView(engineCard())
            listBox.addView(consoleCard())
        }
    }

    private fun storefrontCard(): View {
        val card = MudifGameUi.card(this)
        card.addView(MudifGameUi.title(this, "المتاجر الرسمية", 17f))
        for (store in UnifiedStore.Storefront.entries) {
            card.addView(
                MudifGameUi.body(
                    this,
                    "${store.label}: ${store.noteAr}" +
                        if (store.feedIntegrated) " · مدمج" else " · رسمي فقط"
                )
            )
            val b = MudifGameUi.button(
                this, "افتح ${store.label} الرسمي", null,
                MudifGameUi.ButtonKind.SECONDARY
            ) {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(store.officialUrl))
                )
            }
            b.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = MudifGameUi.dp(this@UnifiedStoreActivity, 6)
            }
            card.addView(b)
        }
        return card
    }

    private fun engineCard(): View {
        val card = MudifGameUi.card(this)
        card.addView(MudifGameUi.title(this, "محرك ألعاب PC", 17f))
        val manager = ComponentManager(
            File(DebianSystem.debianRootfsDir(this), "opt/mudif-engine")
        )
        val states = EngineComponents.manifest.map { it.id }.distinct()
            .associateWith { id ->
                val entry = EngineComponents.entriesFor(id).first()
                manager.state(entry).name
            }
        val routes = UnifiedStore.engineRoutes(states)
        for (route in routes) {
            card.addView(
                MudifGameUi.body(
                    this, "${route.component}: ${route.stateAr}"
                )
            )
        }
        card.addView(
            MudifGameUi.body(
                this,
                if (UnifiedStore.engineReady(routes)) {
                    "المسار كامل: Windows + ترجمة CPU + Direct3D + درايفر"
                } else {
                    "المسار ناقص، ثبت المكونات قبل أي وعد بالتشغيل"
                }
            )
        )
        val b = MudifGameUi.button(
            this, "مكونات المحرك", R.drawable.ic_g_wrench,
            MudifGameUi.ButtonKind.PRIMARY
        ) {
            startActivity(Intent(this, EngineComponentsActivity::class.java))
        }
        card.addView(b)
        return card
    }

    private fun consoleCard(): View {
        val card = MudifGameUi.card(this)
        card.addView(MudifGameUi.title(this, "منصات الكونسول", 17f))
        card.addView(
            MudifGameUi.body(
                this,
                "محاكيات قانونية، وألعابك وBIOS وkeys من ملفاتك فقط. " +
                    "لا تحميل ألعاب ولا BIOS ولا keys."
            )
        )
        for (platform in ConsoleLibrary.Platform.entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, MudifGameUi.dp(this@UnifiedStoreActivity, 5), 0,
                    MudifGameUi.dp(this@UnifiedStoreActivity, 5))
            }
            // Uniform Mudif tile: same size, radius, shadow and
            // background for every emulator; the official upstream
            // logo inside is FIT_CENTER with padding, never cropped
            // or distorted. No official logo = generic icon.
            val tile = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                background = MudifGameUi.rounded(
                    this@UnifiedStoreActivity,
                    MudifGameUi.chipBg(this@UnifiedStoreActivity), 16,
                    MudifGameUi.cardStroke(this@UnifiedStoreActivity)
                )
                elevation = MudifGameUi.dp(
                    this@UnifiedStoreActivity, 3
                ).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    MudifGameUi.dp(this@UnifiedStoreActivity, 52),
                    MudifGameUi.dp(this@UnifiedStoreActivity, 52)
                ).apply {
                    marginEnd = MudifGameUi.dp(this@UnifiedStoreActivity, 10)
                }
            }
            val logo = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    MudifGameUi.dp(this@UnifiedStoreActivity, 40),
                    MudifGameUi.dp(this@UnifiedStoreActivity, 40)
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(R.drawable.ic_g_gamepad)
                setColorFilter(android.graphics.Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(18, 18, 18, 18)
            }
            if (platform.logoUrl.isNotBlank()) {
                val tag = platform.name
                logo.tag = tag
                Thread {
                    val bmp = runCatching {
                        open(platform.logoUrl).inputStream.use {
                            BitmapFactory.decodeStream(it)
                        }
                    }.getOrNull() ?: return@Thread
                    ui.post {
                        if (logo.tag == tag) { logo.clearColorFilter(); logo.setImageBitmap(bmp) }
                    }
                }.start()
            }
            tile.addView(logo)
            row.addView(tile)
            row.addView(
                MudifGameUi.body(
                    this,
                    "${platform.label}: ${platform.emulator} " +
                        "(${platform.emulatorLicense}) · " +
                        platform.arm64RouteAr +
                        if (platform.needsBiosOrKeys) {
                            " · خاص BIOS/keys ديالك"
                        } else {
                            ""
                        }
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
            )
            card.addView(row)
        }
        val b = MudifGameUi.button(
            this, "استورد لعبتك القانونية", R.drawable.ic_g_folder,
            MudifGameUi.ButtonKind.PRIMARY
        ) {
            startActivity(Intent(this, PcGamesActivity::class.java))
        }
        card.addView(b)
        return card
    }

    private fun card(item: UnifiedStore.Item): View {
        val card = MudifGameUi.card(this)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                MudifGameUi.dp(this@UnifiedStoreActivity, 72),
                MudifGameUi.dp(this@UnifiedStoreActivity, 72)
            ).apply { marginEnd = MudifGameUi.dp(this@UnifiedStoreActivity, 10) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = MudifGameUi.rounded(
                this@UnifiedStoreActivity,
                MudifGameUi.chipBg(this@UnifiedStoreActivity), 14
            )
            clipToOutline = true
            setImageResource(R.drawable.ic_g_cube)
            setColorFilter(android.graphics.Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(18, 18, 18, 18)
        }
        loadCover(item, cover)
        top.addView(cover)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(MudifGameUi.title(this, item.name, 16f))
        val meta = listOf(
            item.source, item.category,
            item.platforms.joinToString("/"),
            LegalGameCatalog.sizeLabelAr(item.sizeBytes),
            if (item.installed) "مثبت" else ""
        ).filter { it.isNotBlank() }.joinToString(" · ")
        texts.addView(MudifGameUi.body(this, meta))
        if (item.summary.isNotBlank()) {
            texts.addView(MudifGameUi.body(this, item.summary))
        }
        texts.addView(
            MudifGameUi.body(this, "التوافق: ${item.verdict.labelAr}")
        )
        top.addView(texts)
        card.addView(top)
        card.isClickable = true
        card.setOnClickListener { showDetail(item) }
        return card
    }

    private fun loadCover(item: UnifiedStore.Item, into: ImageView) {
        if (item.cover.isBlank()) return
        val tag = item.id
        into.tag = tag
        Thread {
            val bmp = runCatching {
                if (item.cover.startsWith("http")) {
                    open(item.cover).inputStream.use {
                        BitmapFactory.decodeStream(it)
                    }
                } else {
                    BitmapFactory.decodeFile(item.cover)
                }
            }.getOrNull() ?: return@Thread
            ui.post { if (into.tag == tag) { into.clearColorFilter(); into.setPadding(0, 0, 0, 0); into.scaleType = ImageView.ScaleType.CENTER_CROP; into.setImageBitmap(bmp) } }
        }.start()
    }

    // ---------- detail ----------

    private fun showDetail(item: UnifiedStore.Item) {
        listBox.removeAllViews()
        val back = MudifGameUi.button(
            this, "رجوع للمتجر", null, MudifGameUi.ButtonKind.SECONDARY
        ) { render() }
        listBox.addView(back)
        listBox.addView(card(item))
        val detail = MudifGameUi.card(this)
        detail.addView(MudifGameUi.title(this, "التفاصيل", 17f))
        detail.addView(MudifGameUi.body(this, "المصدر: ${item.source}"))
        detail.addView(MudifGameUi.body(this, "التصنيف: ${item.category}"))
        detail.addView(
            MudifGameUi.body(
                this, "المنصات: ${item.platforms.joinToString("/")}"
            )
        )
        detail.addView(
            MudifGameUi.body(
                this,
                "الحجم: ${LegalGameCatalog.sizeLabelAr(item.sizeBytes)}"
            )
        )
        detail.addView(
            MudifGameUi.body(this, "التوافق: ${item.verdict.labelAr}")
        )
        item.testedSeal?.let {
            detail.addView(MudifGameUi.body(this, "ختم الاختبار: $it"))
        }
        trials[item.id]?.let {
            detail.addView(
                MudifGameUi.body(this, LegalGameCatalog.trialLabelAr(it))
            )
        }
        listBox.addView(detail)
        val program = programs[item.id] ?: legalProgram(item)
        if (item.kind == UnifiedStore.Kind.PC_GAME) {
            listBox.addView(action("افتح مكتبة PC والتحكم", true) {
                startActivity(Intent(this, PcGamesActivity::class.java))
            })
        } else if (program != null) {
            if (item.installed) {
                listBox.addView(action("فتح", true) {
                    AppLauncher.launch(host, program)
                })
                listBox.addView(action("تجربة 30 ثانية FPS/RAM", false) {
                    runTrial(item, program)
                })
                listBox.addView(action("تحديث مع التحقق", false) {
                    installOrUpdate(item, program)
                })
                listBox.addView(action("حذف مع التحقق", false) {
                    uninstall(item, program)
                })
            } else {
                listBox.addView(action("تثبيت مجاني مع التحقق", true) {
                    installOrUpdate(item, program)
                })
            }
        }
        if (item.pageUrl.isNotBlank()) {
            listBox.addView(action("الصفحة الرسمية", false) {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(item.pageUrl))
                )
            })
            listBox.addView(action("استورد بعد التحميل الرسمي", false) {
                startActivity(Intent(this, PcGamesActivity::class.java))
            })
        }
        if (item.kind == UnifiedStore.Kind.LEGAL_GAME) {
            listBox.addView(action("كل مصادر الألعاب القانونية", false) {
                startActivity(Intent(this, LegalGamesActivity::class.java))
            })
        }
    }

    private fun action(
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
        b.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = MudifGameUi.dp(this@UnifiedStoreActivity, 8)
        }
        return b
    }

    private fun legalProgram(item: UnifiedStore.Item): StoreProgram? {
        val game = legalGames[item.id] ?: return null
        if (game.installKind ==
            LegalGameCatalog.InstallKind.OFFICIAL_PAGE
        ) {
            return null
        }
        val flatpak =
            game.installKind == LegalGameCatalog.InstallKind.FLATPAK
        return StoreProgram(
            id = game.id, name = game.name, nameEn = game.name,
            desc = game.summary, category = "games",
            method = if (flatpak) "flatpak" else "apt",
            apt = if (flatpak) null else game.installRef,
            binary = if (flatpak) "flatpak" else game.installRef,
            deb = null, debArm64 = null, debPackage = null,
            script = null, font = null, win32 = null,
            icon = game.coverUrl, flags = null, runAs = null,
            process = null, tested = null, source = game.source.labelAr,
            flatpakId = if (flatpak) game.installRef else null
        )
    }

    private fun installOrUpdate(item: UnifiedStore.Item, program: StoreProgram) {
        if (!DebianSystem.isReady(this)) {
            toast(getString(R.string.store_system_not_ready))
            return
        }
        val progress = MudifDialog.progress(this, item.name)
        progress.setStatus(getString(R.string.store_status_installing))
        progress.setIndeterminate(true)
        val control = ProgramStore.DownloadControl()
        progress.setInstallControls({ control.paused }, { control.pause() }, { control.resume() }, { control.cancel() })
        InstallService.start(
            applicationContext,
            getString(R.string.ui_service_install_program, item.name)
        )
        Thread {
            val result = runCatching {
                ProgramStore.install(
                    applicationContext, program,
                    guestArch.ifBlank { "aarch64" },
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
                toast(
                    if (ok) "تم والتحقق أكد: ${item.name}"
                    else "فشل أو التحقق ما أكدش: ${item.name}"
                )
                if (ok) loadAll()
            }
        }.start()
    }

    private fun uninstall(item: UnifiedStore.Item, program: StoreProgram) {
        Thread {
            val result = runCatching {
                ProgramStore.uninstall(applicationContext, program)
            }.getOrNull()
            val still = runCatching {
                ProgramStore.verify(applicationContext, program).first
            }.getOrDefault(true)
            ui.post {
                val ok = result?.exitCode == 0 && !still
                toast(
                    if (ok) "تحذف والتحقق أكد: ${item.name}"
                    else "الحذف ما تأكدش: ${item.name}"
                )
                if (ok) loadAll()
            }
        }.start()
    }

    private fun runTrial(item: UnifiedStore.Item, program: StoreProgram) {
        if (trialRunning) return
        trialRunning = true
        AppLauncher.launch(host, program)
        toast("تجربة 30 ثانية: كنقيسو FPS وRAM")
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
                item.id, seconds, fps, ram, System.currentTimeMillis()
            )
            saveTrial(record)
            saveSession(item, record)
            ui.post {
                trialRunning = false
                trials[item.id] = record
                toast(LegalGameCatalog.trialLabelAr(record) + " · " + PulseAudio.metrics().labelAr())
                loadAll()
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

    private fun saveSession(
        item: UnifiedStore.Item,
        record: LegalGameCatalog.TrialRecord
    ) {
        runCatching {
            val file = File(filesDir, "unified-store-sessions.txt")
            val old = if (file.isFile) {
                file.readLines().mapNotNull {
                    UnifiedStore.SessionSave.parse(it)
                }.filter { it.gameId != item.id }
            } else {
                emptyList()
            }
            val save = UnifiedStore.SessionSave(
                gameId = item.id, profile = item.category,
                seconds = record.seconds, avgFps = record.avgFps,
                peakRamPercent = record.peakRamPercent,
                savedAtMs = record.atMs
            )
            file.writeText(
                (old + save).joinToString("\n") { it.serialize() }
            )
        }
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            setRequestProperty("User-Agent", "Mudif")
        }

    private fun fetchText(url: String): String =
        open(url).inputStream.bufferedReader().use { it.readText() }
}
