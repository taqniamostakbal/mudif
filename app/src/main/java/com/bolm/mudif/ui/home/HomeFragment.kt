package com.bolm.mudif.ui.home

import android.content.Intent
import android.os.Bundle
import android.os.StatFs
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.bolm.mudif.R
import com.bolm.mudif.databinding.FragmentHomeBinding
import com.bolm.mudif.engine.DebianSystem
import com.bolm.mudif.engine.InstallFlow
import com.bolm.mudif.engine.MudifUpdater
import com.bolm.mudif.ui.MudifDialog
import com.bolm.mudif.ui.store.LiveCatalog
import com.bolm.mudif.ui.store.ProgramStore
import com.bolm.mudif.ui.vnc.VncActivity
import java.util.Locale

/**
 * P16: the home is no longer an empty welcome screen. It shows the ONE
 * system (نظام مضيف) with its real status and a button that opens the
 * desktop (or installs the system first), so the app feels like a real
 * computer from the first screen.
 */
class HomeFragment : Fragment() {
    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // Take 4: the version card shows the real installed version,
        // not the hardcoded string the layout used to carry.
        binding.textAppVersion.text = getString(
            R.string.about_version_chip,
            MudifUpdater.currentVersion(requireContext()).first
        )
        binding.btnStore.setOnClickListener {
            parentFragmentManager.beginTransaction()
                .replace(R.id.nav_host, com.bolm.mudif.ui.store.StoreFragment())
                .commit()
            // p48: the bottom nav is the custom BottomNavView now, not
            // a Material BottomNavigationView (the old cast would
            // throw ClassCastException at runtime).
            activity?.findViewById<com.bolm.mudif.ui.nav.BottomNavView>(
                R.id.bottom_nav
            )?.selectedItemId = R.id.nav_store
        }
        binding.btnOpenDesktop.setOnClickListener {
            if (DebianSystem.isReady(requireContext())) {
                openDesktop()
            } else {
                InstallFlow.runDebianInstall(this) { ok, message ->
                    if (ok) {
                        refreshSystemCard()
                        openDesktop()
                    } else {
                        MudifDialog.info(
                            requireContext(),
                            getString(R.string.system_install_title),
                            message,
                            getString(R.string.ok)
                        )
                    }
                }
            }
        }
        refreshSystemCard()
        // p56: card entrance on first view (fade + slide, staggered).
        if (savedInstanceState == null) {
            listOf(
                binding.cardHero, binding.cardStatSystem, binding.cardStatPrograms,
                binding.cardStatStorage, binding.cardWelcome, binding.cardVersion
            ).forEachIndexed { index, card ->
                com.bolm.mudif.ui.CardEntrance.play(card, com.bolm.mudif.ui.CardEntrance.staggerDelay(index))
            }
        }
        // P19 Phase 2: the two stats that need I/O (catalog size, free
        // storage) load off the main thread; the system stat is in
        // refreshSystemCard.
        val appCtx = requireContext().applicationContext
        Thread {
            val freeGb = try {
                val stat = StatFs(appCtx.filesDir.path)
                stat.availableBytes / 1_073_741_824.0
            } catch (e: Exception) {
                -1.0
            }
            activity?.runOnUiThread {
                if (_binding == null) return@runOnUiThread
                binding.statStorage.text = if (freeGb >= 0) "%.1f GB".format(Locale.US, freeGb) else "…"
            }
            // Same live catalog and same ALL-card rule as the Store:
            // Linux programs only, fonts and Windows counted on
            // their own cards. Counting the bundled catalog here
            // left Home at the curated total while Store and Games
            // showed the live Debian + Flathub total.
            val count = try {
                val arch = if (DebianSystem.isReady(appCtx)) {
                    try {
                        ProgramStore.guestArch(appCtx)
                    } catch (e: Exception) {
                        ""
                    }
                } else ""
                LiveCatalog.load(appCtx, arch)
                    .count { it.method != "win32" && it.category != "fonts" }
            } catch (e: Exception) {
                0
            }
            activity?.runOnUiThread {
                if (_binding == null) return@runOnUiThread
                binding.statPrograms.text = if (count > 0) "$count" else "…"
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        // e.g. the system was installed from the Store tab -> status moves.
        if (_binding != null) refreshSystemCard()
    }

    private fun refreshSystemCard() {
        val ready = DebianSystem.isReady(requireContext())
        binding.systemStatus.text = getString(
            if (ready) R.string.home_system_installed
            else R.string.home_system_not_installed
        )
        binding.btnOpenDesktop.text = getString(
            if (ready) R.string.home_open_desktop
            else R.string.home_install_system
        )
        // P19 Phase 2: system stat mirrors the hero status.
        // p54: the value is one line only ("مثبت ✓"). The image
        // version used to be appended to the value ("مثبت ✓ · p23"),
        // which wrapped to two lines, made this card the tallest
        // in the row, and exposed the pale card surface under the
        // other two cards' gradients. The version still shows, on
        // the label line, so a screenshot always tells which image
        // is installed (p17-v1 vs p19-v2 vs p20).
        val v = if (ready) DebianSystem.installedImageVersion(requireContext()) else null
        binding.statSystem.text = if (ready) {
            getString(R.string.ui_home_stat_installed)
        } else getString(R.string.ui_home_stat_not_installed)
        binding.statSystemLabel.text = if (v != null) {
            getString(R.string.ui_home_system) + " · $v"
        } else getString(R.string.ui_home_system)
    }

    private fun openDesktop() {
        // P16.2: bring the existing VncActivity forward instead of
        // stacking a second one (singleTop + CLEAR_TOP). A second
        // instance would run a second startDesktop thread racing the
        // first on the PTY and the X server (the P16.1 second-launch
        // stall). onNewIntent re-runs the flow if nothing is running.
        startActivity(
            Intent(requireContext(), VncActivity::class.java).apply {
                putExtra(VncActivity.EXTRA_DESKTOP, VncActivity.DESKTOP_MUDIF)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
