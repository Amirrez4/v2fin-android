package com.smartv2ray.app.domain.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeScoreCalculatorTest {

    @Test
    fun convertsLegacyMibPerSecToCanonicalMbpsAccurately() {
        // 1 MiB/s = 1,048,576 * 8 / 1,000,000 = 8.388608 Mbps
        assertEquals(8.388608, ProbeScoreCalculator.legacyMibPerSecToMbps(1.0), 1e-6)
        assertEquals(0.0, ProbeScoreCalculator.legacyMibPerSecToMbps(0.0), 1e-6)
    }

    @Test
    fun returnsZeroForZeroSpeedOrZeroStability() {
        assertEquals(0.0, ProbeScoreCalculator.computeScore(0.0, 1.0, 100L, 10.0), 1e-9)
        assertEquals(0.0, ProbeScoreCalculator.computeScore(25.0, 0.0, 100L, 10.0), 1e-9)
    }

    @Test
    fun higherSpeedAndLowerLatencyProduceHigherScore() {
        val fastStable = ProbeScoreCalculator.computeScore(40.0, 1.0, 120L, 15.0)
        val slowLaggy = ProbeScoreCalculator.computeScore(5.0, 0.66, 950L, 180.0)
        assertTrue(fastStable > slowLaggy)
        assertTrue(fastStable in 0.0..1.0)
        assertTrue(slowLaggy in 0.0..1.0)
    }

    @Test
    fun confidenceRequiresPayloadValidationAndPositiveSamples() {
        assertEquals(0.0, ProbeScoreCalculator.computeConfidence(3, payloadValidated = false, stabilityRate = 1.0), 1e-9)
        assertEquals(0.0, ProbeScoreCalculator.computeConfidence(0, payloadValidated = true, stabilityRate = 1.0), 1e-9)
        assertEquals(1.0, ProbeScoreCalculator.computeConfidence(3, payloadValidated = true, stabilityRate = 1.0), 1e-9)
    }
}
