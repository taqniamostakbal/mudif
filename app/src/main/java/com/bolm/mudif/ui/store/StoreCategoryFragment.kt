package com.bolm.mudif.ui.store

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.bolm.mudif.R
import com.bolm.mudif.databinding.FragmentStoreCategoryBinding
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.InstallService
import com.bolm.mudif.ui.MudifDialog
import com.google.android.material.snackbar.Snackbar
import java.util.Locale

/**
 * Phase 1c: dedicated category page. Tapping a category card in the
 * store opens this page (slide transition) with only that category's
 * programs, a search box scoped to the category, and the same
 * verify/install/uninstall actions as the store. Back returns to
 * the store. The install logic mirrors StoreFragment exactly (same
 * progress dialog, foreground service, verify-after-install rule).
 */
class StoreCategoryFragment : Fragment() {
    private var _binding: FragmentStoreCategoryBinding? = null
    private val binding get() = _binding!!

    private var categoryKey: String = StoreCategory.ALL.key
    private var programs: List<StoreProgram> = emptyList()
    private var guestArch: String = ""
    private var query: String = ""
    private var statusesLoaded: Boolean = false
    private val states = HashMap<String, ProgramState>()
    private val evidence = HashMap<String, String>()
    private lateinit var programAdapter: ProgramAdapter
    private val uiHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        categoryKey = arguments?.getString(ARG_CATEGORY) ?: StoreCategory.ALL.key
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentStoreCategoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val category = StoreCategory.forKey(categoryKey) ?: StoreCategory.ALL
        binding.categoryHeader.background =
            ContextCompat.getDrawable(requireContext(), category.gradientRes)
        binding.categoryTitle.text = getString(category.labelRes)
        binding.backButton.setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        programAdapter = ProgramAdapter(
            onVerify = { p -> runVerify(p) },
            onInstall = { p -> runInstall(p) },
            onUninstall = { p -> runUninstall(p) }
        )
        binding.programsRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.programsRecycler.adapter = programAdapter

        binding.searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString() ?: ""
                applyFilter()
            }
        })
        // Extract-mode safety: some keyboards buffer text in the IME's
        // fullscreen extract view and only commit it on the action key,
        // so afterTextChanged may never fire for the typed text. Read
        // the EditText's current text on the action and filter from
        // that, so a search typed in extract mode still filters.
        binding.searchBox.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE
            ) {
                query = binding.searchBox.text?.toString() ?: ""
                applyFilter()
                true
            } else {
                false
            }
        }

        loadCatalog()
    }

    /** Loads the catalog, keeps only this category, then batch-checks status.
     *  The Windows page keeps win32 programs only; every Linux page
     *  keeps Linux programs only, so a Windows program never leaks
     *  into a Linux list. */
    private fun loadCatalog() {
        val appCtx = requireContext().applicationContext
        Thread {
            val arch0 = if (DebianSystem.isReady(appCtx)) ProgramStore.guestArch(appCtx) else ""
            val loaded = try {
                val all = LiveCatalog.load(appCtx, arch0)
                if (categoryKey == StoreCategory.WINDOWS.key) {
                    all.filter { it.method == "win32" }
                } else {
                    all.filter { it.category == categoryKey && it.method != "win32" }
                }
            } catch (e: Exception) {
                emptyList()
            }
            val arch = if (DebianSystem.isReady(appCtx)) ProgramStore.guestArch(appCtx) else ""
            uiHandler.post {
                if (!isAdded) return@post
                programs = loaded
                guestArch = arch
                val category = StoreCategory.forKey(categoryKey) ?: StoreCategory.ALL
                binding.categorySubtitle.text = getString(
                    R.string.store_section_count, getString(category.labelRes), loaded.size
                )
                if (loaded.isEmpty()) {
                    Snackbar.make(
                        binding.root,
                        getString(R.string.store_catalog_failed),
                        Snackbar.LENGTH_LONG
                    ).show()
                }
                for (p in loaded) states[p.id] = ProgramState.UNKNOWN
                applyFilter()
                if (DebianSystem.isReady(appCtx)) {
                    refreshAllStatuses()
                } else {
                    statusesLoaded = true
                    Snackbar.make(
                        binding.root,
                        getString(R.string.store_system_not_ready),
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    /** One guest call for all programs; missing entries keep UNKNOWN.
     *  A null map means the check itself failed: leave every state
     *  UNKNOWN (never show a failed check as "not installed"). */
    private fun refreshAllStatuses() {
        val appCtx = requireContext().applicationContext
        Thread {
            val map = ProgramStore.batchStatus(appCtx, programs) ?: return@Thread
            val broken = ProgramStore.brokenIds(appCtx)
            uiHandler.post {
                if (!isAdded) return@post
                for ((id, installed) in map) {
                    states[id] = when {
                        !installed -> ProgramState.NOT_INSTALLED
                        id in broken -> ProgramState.BROKEN
                        else -> ProgramState.INSTALLED
                    }
                }
                statusesLoaded = true
                programAdapter.refreshStates(states, evidence)
            }
        }.start()
    }

    /** Search (Arabic name, English name, description) within this category. */
    private fun applyFilter() {
        val q = query.trim()
        val filtered = programs.filter { p ->
            q.isEmpty() || p.name.contains(q, ignoreCase = true) ||
                p.nameEn.contains(q, ignoreCase = true) ||
                p.desc.contains(q, ignoreCase = true)
        }
        val items = ArrayList<StoreListItem>()
        for (p in filtered) items.add(StoreListItem.Program(p))
        val empty = items.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.programsRecycler.visibility = if (empty) View.GONE else View.VISIBLE
        programAdapter.submitListAnimated(items)
    }

    private fun setState(id: String, state: ProgramState) {
        states[id] = state
        programAdapter.refreshStates(states, evidence)
    }

    private fun systemReady(): Boolean {
        if (DebianSystem.isReady(requireContext())) return true
        Snackbar.make(
            binding.root,
            getString(R.string.store_system_not_ready),
            Snackbar.LENGTH_LONG
        ).show()
        return false
    }

    private fun runVerify(program: StoreProgram) {
        if (!systemReady()) return
        setState(program.id, ProgramState.CHECKING)
        val appCtx = requireContext().applicationContext
        Thread {
            val (installed, ev) = ProgramStore.verify(appCtx, program)
            uiHandler.post {
                if (!isAdded) return@post
                states[program.id] =
                    if (installed) ProgramState.INSTALLED else ProgramState.NOT_INSTALLED
                evidence[program.id] = ev
                programAdapter.refreshStates(states, evidence)
                Snackbar.make(
                    binding.root,
                    getString(
                        if (installed) R.string.store_verified_installed
                        else R.string.store_verified_not_installed,
                        program.name
                    ),
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    /** Win32 tap: runs the real guest preflight, then reports the
     *  findings honestly in a dialog. The AOT binary ships with
     *  the store now, so Install proceeds to the normal install
     *  when the user confirms; Cancel leaves the card
     *  NOT_INSTALLED. Launch runs only on arm64 and is unproven
     *  on a real device, and the dialog says so. */
    private fun runWin32Info(program: StoreProgram, onConfirm: () -> Unit) {
        if (!systemReady()) return
        setState(program.id, ProgramState.CHECKING)
        val appCtx = requireContext().applicationContext
        Thread {
            val preflight = ProgramStore.win32Preflight(appCtx, program)
            val message = ProgramStore.win32InfoMessage(appCtx, preflight)
            uiHandler.post {
                if (!isAdded) return@post
                MudifDialog.info(
                    requireContext(),
                    program.name,
                    message,
                    getString(R.string.install),
                    onPositive = { onConfirm() },
                    negative = getString(R.string.cancel),
                    onNegative = {
                        setState(program.id, ProgramState.NOT_INSTALLED)
                    }
                )
            }
        }.start()
    }

    private fun runInstall(program: StoreProgram) {
        if (!systemReady()) return
        if (program.method == "win32") {
            runWin32Info(program) { runInstallConfirmed(program) }
            return
        }
        runInstallConfirmed(program)
    }

    private fun runInstallConfirmed(program: StoreProgram) {
        if (program.method == "deb") {
            if (guestArch.isEmpty()) {
                Snackbar.make(
                    binding.root,
                    getString(R.string.store_arch_unknown),
                    Snackbar.LENGTH_LONG
                ).show()
                return
            }
            if (ProgramStore.isArm64(guestArch) && program.debArm64 == null) {
                MudifDialog.info(
                    requireContext(),
                    getString(R.string.store_no_arm64_title),
                    getString(R.string.store_no_arm64),
                    getString(R.string.ok)
                )
                return
            }
        }
        setState(program.id, ProgramState.INSTALLING)
        val appCtx = requireContext().applicationContext
        val progress = MudifDialog.progress(requireContext(), program.name)
        progress.setStatus(getString(R.string.store_status_installing))
        progress.setIndeterminate(true)
        // p68: Pause button; a pause kills the guest command, the
        // partial file stays, and the next Install resumes it (or the
        // cached copy).
        val control = ProgramStore.DownloadControl()
        progress.setInstallControls({ control.paused }, { control.pause() }, { control.resume() }, { control.cancel() })
        InstallService.start(appCtx, getString(R.string.ui_service_install_program, program.name))
        Thread {
            // p68: the status line composes the last stage + percent +
            // speed + ETA, whichever the library has reported so far.
            // appCtx strings here: the fragment may be detached
            // mid-download, the application context never is.
            var lastStage = appCtx.getString(R.string.store_status_installing)
            var lastPercent: Int? = null
            var lastSpeed: String? = null
            fun refreshStatus() {
                val base = if (lastPercent != null) "$lastStage $lastPercent%" else lastStage
                val line = if (lastSpeed != null) "$base · $lastSpeed" else base
                val pct = lastPercent
                uiHandler.post {
                    if (pct != null) progress.setProgress(pct * 10) else progress.setIndeterminate(true)
                    progress.setStatus(line)
                }
            }
            val result = ProgramStore.install(
                appCtx, program, guestArch,
                onProgress = { stage, percent ->
                    lastStage = stage
                    lastPercent = percent
                    InstallService.updateProgress(
                        if (percent != null) "$stage $percent%" else stage, percent
                    )
                    refreshStatus()
                },
                onSpeed = { mbps, etaSec ->
                    val speed = appCtx.getString(
                        R.string.store_dl_speed,
                        String.format(Locale.US, "%.1f", mbps)
                    )
                    lastSpeed = if (etaSec != null) {
                        "$speed · " + appCtx.getString(
                            R.string.store_dl_eta,
                            String.format(Locale.US, "%d", etaSec)
                        )
                    } else {
                        speed
                    }
                    refreshStatus()
                },
                control = control
            )
            uiHandler.post {
                if (!control.cancelled) {
                    progress.setIndeterminate(true)
                    progress.setStatus(getString(R.string.store_status_checking))
                }
            }
            // p142 absolute logic: state comes from dpkg verify
            // after EVERY operation, success or failure. A failed
            // install can leave a half-configured package that IS
            // present; forcing NOT_INSTALLED hid it and disabled
            // its uninstall cleanup.
            val (verified, ev) = ProgramStore.verify(appCtx, program)
            val detail = ProgramStore.classifyFailure(result.output) +
                "\n\n" + ProgramStore.lastLines(appCtx, result.output)
            uiHandler.post {
                progress.dismiss()
                InstallService.stop(appCtx)
                if (!isAdded) return@post
                if (control.cancelled) {
                    // p68: not a failure. The partial file stays, the
                    // next Install resumes it (or the cached copy).
                    states[program.id] = when {
                        result.exitCode == -4 -> ProgramState.BROKEN
                        verified -> ProgramState.INSTALLED
                        else -> ProgramState.NOT_INSTALLED
                    }
                    if (verified) evidence[program.id] = ev else evidence.remove(program.id)
                    programAdapter.refreshStates(states, evidence)
                    Snackbar.make(
                        binding.root,
                        getString(R.string.store_dl_paused_resume, lastPercent ?: 0),
                        Snackbar.LENGTH_LONG
                    ).show()
                } else if (result.exitCode == 0 && verified) {
                    states[program.id] = ProgramState.INSTALLED
                    evidence[program.id] = ev
                    programAdapter.refreshStates(states, evidence)
                    Snackbar.make(
                        binding.root,
                        getString(R.string.store_install_success, program.name),
                        Snackbar.LENGTH_LONG
                    ).show()
                } else {
                    states[program.id] = if (verified) ProgramState.INSTALLED
                        else ProgramState.NOT_INSTALLED
                    if (verified) evidence[program.id] = ev else evidence.remove(program.id)
                    programAdapter.refreshStates(states, evidence)
                    MudifDialog.info(
                        requireContext(),
                        getString(R.string.store_install_failed_title),
                        getString(R.string.store_install_failed, program.name) +
                            "\n\n" + detail,
                        getString(R.string.ok)
                    )
                }
            }
        }.start()
    }

    private fun runUninstall(program: StoreProgram) {
        if (!systemReady()) return
        setState(program.id, ProgramState.UNINSTALLING)
        val appCtx = requireContext().applicationContext
        Thread {
            val result = ProgramStore.uninstall(appCtx, program)
            // p142: state from dpkg verify after every outcome;
            // exit -3 is the not-installed guard (no removal ran).
            val (stillInstalled, ev) = ProgramStore.verify(appCtx, program)
            uiHandler.post {
                if (!isAdded) return@post
                if (result.exitCode == -3) {
                    states[program.id] = ProgramState.NOT_INSTALLED
                    evidence.remove(program.id)
                    programAdapter.refreshStates(states, evidence)
                    Snackbar.make(
                        binding.root,
                        result.output,
                        Snackbar.LENGTH_LONG
                    ).show()
                } else if (result.exitCode == 0 && !stillInstalled) {
                    states[program.id] = ProgramState.NOT_INSTALLED
                    programAdapter.refreshStates(states, evidence)
                    Snackbar.make(
                        binding.root,
                        getString(R.string.store_uninstall_success, program.name),
                        Snackbar.LENGTH_LONG
                    ).show()
                } else {
                    states[program.id] = if (stillInstalled) ProgramState.INSTALLED
                        else ProgramState.NOT_INSTALLED
                    if (stillInstalled) evidence[program.id] = ev
                    else evidence.remove(program.id)
                    programAdapter.refreshStates(states, evidence)
                    MudifDialog.info(
                        requireContext(),
                        getString(R.string.store_uninstall_failed_title),
                        getString(R.string.store_uninstall_failed, program.name) +
                            "\n\n" + ProgramStore.classifyFailure(result.output) +
                            "\n\n" + ProgramStore.lastLines(appCtx, result.output),
                        getString(R.string.ok)
                    )
                }
            }
        }.start()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_CATEGORY = "category"
        fun newInstance(categoryKey: String): StoreCategoryFragment {
            return StoreCategoryFragment().apply {
                arguments = Bundle().apply { putString(ARG_CATEGORY, categoryKey) }
            }
        }
    }
}
