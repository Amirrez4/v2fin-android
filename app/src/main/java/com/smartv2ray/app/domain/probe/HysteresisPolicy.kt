package com.smartv2ray.app.domain.probe

import java.util.Locale

/**
 * Decision policy separating emergency failover from ordinary optimization.
 * Uses user-configured hysteresisMargin, minimum active-server dwell time,
 * measurement confidence, recent failure history, and manual override respect.
 */
data class SwitchCandidate(
    val tag: String,
    val score: Double,
    val isAlive: Boolean,
    val confidence: Double = 1.0,
    val validSamples: Int = 1,
    val recentFailures: Int = 0
)

data class SwitchDecision(
    val shouldSwitch: Boolean,
    val isEmergency: Boolean,
    val reason: String
)

class HysteresisPolicy(
    private val minDwellTimeMs: Long = 90_000L,
    private val minConfidence: Double = 0.45,
    private val minValidSamples: Int = 1,
    private val maxRecentFailures: Int = 3
) {

    fun evaluate(
        current: SwitchCandidate?,
        candidate: SwitchCandidate,
        hysteresisMargin: Double,
        activeServerSinceMs: Long,
        nowMs: Long,
        manualOverrideActive: Boolean = false,
        allowAutoOptimizeOnManual: Boolean = false
    ): SwitchDecision {
        if (!candidate.isAlive || candidate.score <= 0.0) {
            return SwitchDecision(false, false, "Candidate is not alive or has zero score")
        }

        // Same server — no switch needed
        if (current != null && current.tag == candidate.tag && current.isAlive) {
            return SwitchDecision(false, false, "Candidate is already the active server")
        }

        // 1. Emergency failover: active server is missing or dead -> recover fast
        val activeDead = current == null || !current.isAlive || current.score <= 0.0
        if (activeDead) {
            return SwitchDecision(
                shouldSwitch = true,
                isEmergency = true,
                reason = "Emergency failover: active server is unresponsive"
            )
        }

        // 2. Respect manual user selection unless auto-optimization is explicitly enabled
        if (manualOverrideActive && !allowAutoOptimizeOnManual) {
            return SwitchDecision(
                shouldSwitch = false,
                isEmergency = false,
                reason = "Manual server selection is locked by user"
            )
        }

        // 3. Guard against insufficient sample confidence or flaky candidate history
        if (candidate.validSamples < minValidSamples || candidate.confidence < minConfidence) {
            return SwitchDecision(
                shouldSwitch = false,
                isEmergency = false,
                reason = "Candidate confidence (${String.format(Locale.US, "%.2f", candidate.confidence)}) below threshold"
            )
        }
        if (candidate.recentFailures >= maxRecentFailures) {
            return SwitchDecision(
                shouldSwitch = false,
                isEmergency = false,
                reason = "Candidate penalized due to ${candidate.recentFailures} recent failures"
            )
        }

        // 4. Enforce minimum active-server dwell time to prevent oscillation
        val dwellElapsed = (nowMs - activeServerSinceMs).coerceAtLeast(0L)
        if (activeServerSinceMs > 0L && dwellElapsed < minDwellTimeMs) {
            return SwitchDecision(
                shouldSwitch = false,
                isEmergency = false,
                reason = "Minimum dwell time not elapsed (${dwellElapsed / 1000}s / ${minDwellTimeMs / 1000}s)"
            )
        }

        // 5. Apply actual user-configured hysteresisMargin (e.g. 0.20 = 20% improvement required)
        val safeMargin = hysteresisMargin.coerceIn(0.0, 2.0)
        val effectiveCandidateScore = candidate.score * (1.0 - (candidate.recentFailures * 0.05)).coerceAtLeast(0.5)
        val requiredScore = current!!.score * (1.0 + safeMargin)

        return if (effectiveCandidateScore >= requiredScore) {
            val pctGain = (((effectiveCandidateScore / current.score) - 1.0) * 100.0).toInt()
            SwitchDecision(
                shouldSwitch = true,
                isEmergency = false,
                reason = "Candidate outperforms active server by $pctGain% (threshold ${(safeMargin * 100).toInt()}%)"
            )
        } else {
            SwitchDecision(
                shouldSwitch = false,
                isEmergency = false,
                reason = "Improvement below configured ${(safeMargin * 100).toInt()}% hysteresis threshold"
            )
        }
    }
}
