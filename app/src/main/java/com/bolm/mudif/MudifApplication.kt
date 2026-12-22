package com.bolm.mudif

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.Log
import com.bolm.mudif.engine.AppDeathDetector
import com.bolm.mudif.engine.MudifLog
import com.bolm.mudif.engine.RootfsManager
import java.util.concurrent.Executors

/**
 * p74: the app had no Application class and no response to memory
 * pressure at all. The spontaneous deaths (11 across the p44-p53
 * rig rounds, no crash line, clean restart) are a SIGKILL from
 * outside the process, most likely Android's lowmemorykiller
 * under device-wide memory pressure; an app that never sheds
 * when the system warns stays a prime kill candidate.
 *
 * This class does two things on top of the default Application:
 * it starts the death detector (previous-process check) once per
 * process start, and it forwards every memory-pressure signal
 * to the detector, which sheds the rebuildable caches and
 * records the trim level. Nothing else changes: no service
 * starts here, no guest work, no UI.
 *
 * p284 adds one more: a default-network callback that refreshes
 * the guest resolv.conf (RootfsManager.refreshDns) whenever the
 * phone's network appears or its link properties (DNS servers)
 * change, so Wi-Fi <-> mobile-data switches mid-session reach
 * the guest immediately instead of at the next proot invocation.
 * Needs ACCESS_NETWORK_STATE, already declared in the manifest.
 */
class MudifApplication : Application(), ComponentCallbacks2 {

    // DNS refresh does small file IO; keep it off the callback
    // thread and serialised, so a burst of link-property events
    // can never race two resolv.conf writes.
    private val dnsExecutor = Executors.newSingleThreadExecutor()

    // Held in a field: an unreferenced callback can be GC'd and
    // the registration silently dropped with it.
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshGuestDns()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            refreshGuestDns()
        }
    }

    private fun refreshGuestDns() {
        dnsExecutor.execute {
            try {
                RootfsManager.refreshDns(this)
            } catch (e: Exception) {
                Log.e("MudifDns", "guest DNS refresh failed", e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // p79 R7: init the log gate FIRST, before the detector
        // (recordStart logs through MudifLog).
        MudifLog.init(this)
        AppDeathDetector.recordStart(this)
        // p284: registerDefaultNetworkCallback is API 24+ (minSdk
        // is 28). It fires onAvailable immediately when a network
        // is already up, which also covers process start. A failed
        // registration only loses live refresh — ensureDns still
        // runs on every proot invocation — but it is logged, never
        // swallowed.
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE)
                as ConnectivityManager
            cm.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            Log.e("MudifDns", "network callback registration failed", e)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        AppDeathDetector.onMemoryPressure(this, level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        AppDeathDetector.onMemoryPressure(this, ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
    }
}
