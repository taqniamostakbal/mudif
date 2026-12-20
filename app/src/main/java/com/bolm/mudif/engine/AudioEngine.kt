package com.bolm.mudif.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Low-latency game audio path (p241 audio addendum).
 *
 * Guest PCM is resampled to the device rate with a windowed-sinc
 * kernel, soft-limited so peaks never clip, scaled by the
 * per-game volume, and measured: buffer latency, underruns and
 * clipped samples are counted, never guessed. No superiority
 * claim without the same game, device and settings measured.
 */
object AudioEngine {

    enum class Output(val labelAr: String) {
        AUTO("تلقائي"),
        SPEAKER("مكبر الصوت"),
        WIRED("سماعات سلكية"),
        BLUETOOTH("بلوتوث")
    }

    data class Settings(
        val gameId: String,
        /** 0.0..1.0, per game. */
        val volume: Double = 0.85,
        val output: Output = Output.AUTO,
        /** AV sync trim in ms, -200..200. Positive delays audio. */
        val avSyncMs: Int = 0,
        val lowLatency: Boolean = true
    ) {
        fun serialize(): String = listOf(
            gameId, volume, output.name, avSyncMs, lowLatency
        ).joinToString("|")

        companion object {
            fun parse(line: String): Settings? {
                val p = line.split("|")
                if (p.size != 5) return null
                return Settings(
                    gameId = p[0],
                    volume = (p[1].toDoubleOrNull() ?: return null)
                        .coerceIn(0.0, 1.0),
                    output = runCatching { Output.valueOf(p[2]) }
                        .getOrNull() ?: return null,
                    avSyncMs = (p[3].toIntOrNull() ?: return null)
                        .coerceIn(-200, 200),
                    lowLatency = p[4].toBooleanStrictOrNull()
                        ?: return null
                )
            }
        }
    }

    data class Metrics(
        val latencyMs: Double,
        val underruns: Long,
        val clippedSamples: Long,
        val peak: Double
    ) {
        fun labelAr(): String =
            "الصوت: تأخير ${"%.0f".format(latencyMs)}ms · " +
                "underruns $underruns · clipping $clippedSamples"
    }

    /** Buffer latency from frames actually queued. */
    fun latencyMs(bufferFrames: Int, sampleRate: Int): Double =
        if (sampleRate <= 0) 0.0 else bufferFrames * 1000.0 / sampleRate

    /**
     * Soft limiter: linear below 0.8, tanh knee above, so the
     * output never reaches clipping even at full volume.
     */
    fun softLimit(sample: Double): Double {
        val a = abs(sample)
        if (a <= 0.8) return sample
        val sign = if (sample < 0) -1.0 else 1.0
        return sign * (0.8 + 0.19 * tanh((a - 0.8) / 0.19))
    }

    fun applyVolumeAndLimit(
        samples: DoubleArray,
        volume: Double
    ): Pair<DoubleArray, Long> {
        var clipped = 0L
        val v = volume.coerceIn(0.0, 1.0)
        val out = DoubleArray(samples.size)
        for (i in samples.indices) {
            val scaled = samples[i] * v
            if (abs(scaled) >= 1.0) clipped++
            out[i] = softLimit(scaled)
        }
        return out to clipped
    }

    /**
     * Windowed-sinc resample (Blackman window, 16 taps). Stereo
     * interleaved input stays interleaved. Same rate = copy.
     */
    fun resample(
        input: DoubleArray,
        channels: Int,
        fromRate: Int,
        toRate: Int
    ): DoubleArray {
        if (fromRate == toRate || input.isEmpty() || channels <= 0) {
            return input.copyOf()
        }
        val inFrames = input.size / channels
        val outFrames = (inFrames.toLong() * toRate / fromRate).toInt()
        val out = DoubleArray(outFrames * channels)
        val ratio = fromRate.toDouble() / toRate
        val taps = 16
        for (frame in 0 until outFrames) {
            val center = frame * ratio
            for (ch in 0 until channels) {
                var sum = 0.0
                var norm = 0.0
                val start = (center - taps).toInt().coerceAtLeast(0)
                val end = (center + taps).toInt()
                    .coerceAtMost(inFrames - 1)
                for (i in start..end) {
                    val x = center - i
                    val sinc = if (abs(x) < 1e-9) {
                        1.0
                    } else {
                        sin(PI * x) / (PI * x)
                    }
                    val w = blackman(x / taps)
                    val weight = sinc * w
                    sum += input[i * channels + ch] * weight
                    norm += weight
                }
                out[frame * channels + ch] =
                    if (norm != 0.0) sum / norm else 0.0
            }
        }
        return out
    }

    private fun blackman(x: Double): Double {
        if (abs(x) >= 1.0) return 0.0
        val t = PI * (x + 1.0)
        return 0.42 - 0.5 * kotlin.math.cos(t) +
            0.08 * kotlin.math.cos(2 * t)
    }

    /** Underrun = a gap longer than the queued audio duration. */
    fun isUnderrun(gapMs: Long, queuedMs: Double): Boolean =
        gapMs > queuedMs + 20

    /** AV sync: frames to delay audio by, negative = drop frames. */
    fun syncDelayFrames(avSyncMs: Int, sampleRate: Int): Int =
        avSyncMs * sampleRate / 1000

    fun judge(metrics: Metrics): String = when {
        metrics.underruns > 10 -> "الصوت كيتقطع، كبر buffer أو نقص الحمل"
        metrics.latencyMs > 150 -> "التأخير عالي، فعل low latency"
        metrics.clippedSamples > 0 ->
            "كاين clipping، نقص volume ديال اللعبة"
        else -> "الصوت ثابت في هاد القياس"
    }
}
