package com.bolm.mudif.engine

import android.content.Context

/**
 * F-Droid flavor stub: Google Cast (proprietary Play Services) is not
 * included in this build. Same API as the full flavor's CastManager,
 * always unavailable, so callers show their existing
 * "cast_unavailable" path instead of crashing.
 */
object CastManager {

    @Volatile
    var available: Boolean = false
        private set

    @Volatile
    var lastError: String? = "Google Cast is not included in the F-Droid build."
        private set

    fun init(context: Context) {
        // No-op: no Cast SDK in this flavor.
    }

    fun setPendingHlsUrl(url: String) {
        // No-op.
    }

    fun loadNow(hlsUrl: String): Boolean = false

    fun stopCast() {
        // No-op.
    }
}
