package com.smartv2ray.app.domain.probe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HysteresisPolicyTest {

    private val policy = HysteresisPolicy(
        minDwellTimeMs = 90_000L,
        minConfidence = 0.45,
        minValidSamples = 1,
        maxRecentFailures = 3
    )

    @Test
    fun emergencyFailoverSwitchesImmediatelyWhenActiveDead() {
        val current = SwitchCandidate(tag = "srv1", score = 0.0, isAlive = false)
        val candidate = SwitchCandidate(tag = "srv2", score = 0.50, isAlive = true, confidence = 0.8)

        val decision = policy.evaluate(
            current = current,
            candidate = candidate,
            hysteresisMargin = 0.25,
            activeServerSinceMs = 1_000L,
            nowMs = 2_000L, // dwell time not elapsed, but emergency bypasses dwell
            manualOverrideActive = true // emergency also bypasses manual lock when active is dead
        )

        assertTrue(decision.shouldSwitch)
        assertTrue(decision.isEmergency)
    }

    @Test
    fun optimizationBlocksSwitchWhenBelowConfiguredHysteresisMargin() {
        val current = SwitchCandidate(tag = "srv1", score = 0.60, isAlive = true)
        // +15% gain, below configured 20% margin
        val candidate = SwitchCandidate(tag = "srv2", score = 0.69, isAlive = true, confidence = 0.9)

        val decision = policy.evaluate(
            current = current,
            candidate = candidate,
            hysteresisMargin = 0.20,
            activeServerSinceMs = 1_000L,
            nowMs = 200_000L
        )

        assertFalse(decision.shouldSwitch)
        assertFalse(decision.isEmergency)
    }

    @Test
    fun optimizationSwitchesWhenAboveConfiguredHysteresisMarginAndDwellElapsed() {
        val current = SwitchCandidate(tag = "srv1", score = 0.50, isAlive = true)
        // +25% gain, above configured 20% margin
        val candidate = SwitchCandidate(tag = "srv2", score = 0.63, isAlive = true, confidence = 0.9)

        val decision = policy.evaluate(
            current = current,
            candidate = candidate,
            hysteresisMargin = 0.20,
            activeServerSinceMs = 1_000L,
            nowMs = 200_000L
        )

        assertTrue(decision.shouldSwitch)
        assertFalse(decision.isEmergency)
    }

    @Test
    fun blocksOptimizationDuringMinimumDwellTime() {
        val current = SwitchCandidate(tag = "srv1", score = 0.40, isAlive = true)
        val candidate = SwitchCandidate(tag = "srv2", score = 0.95, isAlive = true, confidence = 1.0)

        val decision = policy.evaluate(
            current = current,
            candidate = candidate,
            hysteresisMargin = 0.10,
            activeServerSinceMs = 100_000L,
            nowMs = 130_000L // only 30s elapsed < 90s minDwellTimeMs
        )

        assertFalse(decision.shouldSwitch)
    }

    @Test
    fun respectsManualOverrideUnlessAllowed() {
        val current = SwitchCandidate(tag = "srv1", score = 0.40, isAlive = true)
        val candidate = SwitchCandidate(tag = "srv2", score = 0.95, isAlive = true, confidence = 1.0)

        val blocked = policy.evaluate(
            current = current,
            candidate = candidate,
            hysteresisMargin = 0.10,
            activeServerSinceMs = 1_000L,
            nowMs = 200_000L,
            manualOverrideActive = true,
            allowAutoOptimizeOnManual = false
        )
        assertFalse(blocked.shouldSwitch)

        val allowed = policy.evaluate(
            current = current,
            candidate = candidate,
            hysteresisMargin = 0.10,
            activeServerSinceMs = 1_000L,
            nowMs = 200_000L,
            manualOverrideActive = true,
            allowAutoOptimizeOnManual = true
        )
        assertTrue(allowed.shouldSwitch)
    }

    @Test
    fun blocksFlakyCandidateWithRepeatedRecentFailures() {
        val current = SwitchCandidate(tag = "srv1", score = 0.40, isAlive = true)
        val flaky = SwitchCandidate(tag = "srv2", score = 0.95, isAlive = true, confidence = 1.0, recentFailures = 3)

        val decision = policy.evaluate(
            current = current,
            candidate = flaky,
            hysteresisMargin = 0.10,
            activeServerSinceMs = 1_000L,
            nowMs = 200_000L
        )

        assertFalse(decision.shouldSwitch)
    }

    @Test
    fun blocksLowConfidenceCandidate() {
        val current = SwitchCandidate(tag = "srv1", score = 0.40, isAlive = true)
        val uncertain = SwitchCandidate(tag = "srv2", score = 0.95, isAlive = true, confidence = 0.25)

        val decision = policy.evaluate(
            current = current,
            candidate = uncertain,
            hysteresisMargin = 0.10,
            activeServerSinceMs = 1_000L,
            nowMs = 200_000L
        )

        assertFalse(decision.shouldSwitch)
    }
}
