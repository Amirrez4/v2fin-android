package com.smartv2ray.app.domain.probe

import kotlin.math.min

/**
 * Pure, deterministic composite quality scorer for proxy measurements.
 * Canonical throughput unit: Megabits per second (Mbps).
 */
object ProbeScoreCalculator {

    // 80 Mbps (10 MB/s) saturates the normalized speed component at 1.0
    private const val SPEED_SATURATION_MBPS = 80.0
    private const val TTFB_PENALTY_CAP_MS = 1500.0
    private const val JITTER_PENALTY_CAP_MS = 300.0

    /**
     * Converts legacy MiB/s (bytes / 1048576 / sec) to canonical Mbps (bytes * 8 / 1_000_000 / sec).
     * 1 MiB/s = 1,048,576 * 8 / 1,000,000 = 8.388608 Mbps.
     */
    fun legacyMibPerSecToMbps(mibPerSec: Double): Double = mibPerSec * 8.388608

    /**
     * Computes composite score in [0.0, 1.0]:
     * 55% Download Throughput (Mbps) + 27% Stability + 11% Low TTFB + 7% Low Jitter.
     */
    fun computeScore(
        downloadMbps: Double,
        stabilityRate: Double,
        ttfbMs: Long,
        jitterMs: Double
    ): Double {
        if (stabilityRate <= 0.0 || downloadMbps <= 0.0) return 0.0
        val clampedStability = stabilityRate.coerceIn(0.0, 1.0)
        val normSpeed = min(downloadMbps / SPEED_SATURATION_MBPS, 1.0)
        val normTtfbPenalty = if (ttfbMs <= 0L) 1.0 else min(ttfbMs.toDouble() / TTFB_PENALTY_CAP_MS, 1.0)
        val normJitterPenalty = min(jitterMs.coerceAtLeast(0.0) / JITTER_PENALTY_CAP_MS, 1.0)
        val raw = (0.55 * normSpeed) +
            (0.27 * clampedStability) +
            (0.11 * (1.0 - normTtfbPenalty)) +
            (0.07 * (1.0 - normJitterPenalty))
        return raw.coerceIn(0.0, 1.0)
    }

    /**
     * Computes measurement confidence in [0.0, 1.0] from sample count, stability, and payload validity.
     */
    fun computeConfidence(
        validSampleCount: Int,
        payloadValidated: Boolean,
        stabilityRate: Double
    ): Double {
        if (validSampleCount <= 0 || !payloadValidated) return 0.0
        val sampleFactor = min(validSampleCount / 3.0, 1.0)
        val stabilityFactor = stabilityRate.coerceIn(0.0, 1.0)
        return (0.65 * sampleFactor + 0.35 * stabilityFactor).coerceIn(0.0, 1.0)
    }
}
