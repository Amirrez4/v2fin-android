package com.smartv2ray.app.domain.probe

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeOrchestratorTest {

    @Test
    fun deduplicatesEqualOrLowerPriorityProbes() = runTest {
        val orchestrator = ProbeOrchestrator()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val firstJob = async {
            orchestrator.runCoordinated(ProbePriority.MANUAL_PROBE, ProbeSource.MANUAL) {
                started.complete(Unit)
                release.await()
                "manual-done"
            }
        }

        started.await()

        val duplicateOutcome = orchestrator.runCoordinated(
            ProbePriority.FOREGROUND_OPTIMIZATION,
            ProbeSource.FOREGROUND_PERIODIC
        ) {
            "should-not-run"
        }

        assertFalse(duplicateOutcome.executed)
        assertTrue(duplicateOutcome.skippedReason?.contains("Deduplicated") == true)

        release.complete(Unit)
        val firstOutcome = firstJob.await()
        assertTrue(firstOutcome.executed)
        assertEquals("manual-done", firstOutcome.value)
        assertFalse(orchestrator.isProbeRunning())
    }

    @Test
    fun emergencyFailoverPreemptsBackgroundTelemetry() = runTest {
        val orchestrator = ProbeOrchestrator()
        val bgStarted = CompletableDeferred<Unit>()
        var bgCancelled = false

        val bgJob = async {
            try {
                orchestrator.runCoordinated(
                    ProbePriority.BACKGROUND_TELEMETRY,
                    ProbeSource.BACKGROUND_WORKER
                ) {
                    bgStarted.complete(Unit)
                    delay(10_000L)
                    "bg-finished"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                bgCancelled = true
                throw e
            }
        }

        bgStarted.await()

        val emergencyOutcome = orchestrator.runCoordinated(
            ProbePriority.EMERGENCY_FAILOVER,
            ProbeSource.EMERGENCY
        ) {
            "emergency-recovered"
        }

        assertTrue(emergencyOutcome.executed)
        assertEquals("emergency-recovered", emergencyOutcome.value)
        try {
            bgJob.await()
        } catch (_: kotlinx.coroutines.CancellationException) {
            bgCancelled = true
        }
        assertTrue(bgCancelled)
        assertFalse(orchestrator.isProbeRunning())
    }
}
