package com.bolm.mudif.engine

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Persisted realtime install state, readable after leaving/re-entering. */
object InstallState {
    data class Snapshot(
        val programId: String, val programName: String, val method: String,
        val state: String, val stage: String, val percent: Int?,
        val downloadedBytes: Long, val totalBytes: Long,
        val speedMbps: Double, val etaSec: Long?, val updatedAtMs: Long
    )

    private fun file(context: Context) = File(context.filesDir, "install-state.json")

    @Synchronized
    fun write(context: Context, s: Snapshot) {
        try {
            val o = JSONObject().apply {
                put("programId", s.programId); put("programName", s.programName)
                put("method", s.method); put("state", s.state); put("stage", s.stage)
                put("percent", s.percent ?: -1); put("downloadedBytes", s.downloadedBytes)
                put("totalBytes", s.totalBytes); put("speedMbps", s.speedMbps)
                put("etaSec", s.etaSec ?: -1L); put("updatedAtMs", s.updatedAtMs)
            }
            val tmp = File(context.filesDir, "install-state.json.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(file(context))) { tmp.copyTo(file(context), true); tmp.delete() }
        } catch (_: Exception) {}
    }

    fun read(context: Context): Snapshot? = try {
        val f = file(context); if (!f.isFile) null else {
            val o = JSONObject(f.readText())
            Snapshot(
                o.optString("programId"), o.optString("programName"), o.optString("method"),
                o.optString("state"), o.optString("stage"),
                o.optInt("percent", -1).takeIf { it >= 0 },
                o.optLong("downloadedBytes"), o.optLong("totalBytes"),
                o.optDouble("speedMbps"), o.optLong("etaSec", -1).takeIf { it >= 0 },
                o.optLong("updatedAtMs")
            )
        }
    } catch (_: Exception) { null }

    fun summary(context: Context): String? {
        val s = read(context) ?: return null
        if (s.state !in setOf("running", "paused", "interrupted")) return null
        val pct = s.percent?.let { " $it%" } ?: ""
        val bytes = if (s.totalBytes > 0) " ${s.downloadedBytes / 1048576}/${s.totalBytes / 1048576} MB" else ""
        val speed = if (s.speedMbps > 0) " ${"%.1f".format(s.speedMbps)} MB/s" else ""
        val eta = s.etaSec?.let { " ETA ${it}s" } ?: ""
        val label = when (s.state) {
            "paused" -> "متوقف مؤقتا"
            "interrupted" -> "توقف ويمكن الاستئناف بتثبيت"
            else -> "جار التثبيت"
        }
        return "$label: ${s.programName}$pct$bytes$speed$eta"
    }
}
