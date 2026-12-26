package com.v2fin.app.domain.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ConnectionRecoveryPolicyTest {

    @Test
    fun classifiesFailuresAndEnforcesBoundedBackoffAndCooldown() {
        val policy = ConnectionRecoveryPolicy(
            baseDelayMs = 1_000L,
            maxDelayMs = 8_000L,
            maxConsecutiveRetries = 3,
            cooldownWindowMs = 30_000L,
            jitterFraction = 0.0,
            random = Random(42)
        )

        assertEquals(
            RecoveryFailureCause.UNDERLYING_NETWORK_OFFLINE,
            policy.classifyFailure(networkOnline = false, processAlive = true)
        )
        assertEquals(
            RecoveryFailureCause.PROCESS_TERMINATED,
            policy.classifyFailure(networkOnline = true, processAlive = false)
        )

        val offlineDecision = policy.nextDecision(RecoveryFailureCause.UNDERLYING_NETWORK_OFFLINE, nowMs = 1_000L)
        assertFalse(offlineDecision.shouldRetry)

        val d1 = policy.nextDecision(RecoveryFailureCause.ACTIVE_OUTBOUND_DEAD, nowMs = 2_000L)
        val d2 = policy.nextDecision(RecoveryFailureCause.ACTIVE_OUTBOUND_DEAD, nowMs = 3_000L)
        val d3 = policy.nextDecision(RecoveryFailureCause.ACTIVE_OUTBOUND_DEAD, nowMs = 4_000L)
        val d4 = policy.nextDecision(RecoveryFailureCause.ACTIVE_OUTBOUND_DEAD, nowMs = 5_000L)

        assertTrue(d1.shouldRetry && d1.delayMs == 1_000L)
        assertTrue(d2.shouldRetry && d2.delayMs == 2_000L)
        assertTrue(d3.shouldRetry && d3.delayMs == 4_000L)
        assertFalse("4th attempt must trigger cooldown", d4.shouldRetry)

        val genBefore = policy.currentGeneration()
        val genAfter = policy.invalidateInFlight()
        assertTrue(genAfter > genBefore)
    }
}
