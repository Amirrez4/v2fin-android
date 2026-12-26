package com.v2fin.app.domain.smart

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class StaggeredRacingCoordinatorTest {

    @Test
    fun firstSuccessfulCandidateWinsAndCancelsLosersWithBoundedConcurrency() = runBlocking {
        val activeConcurrency = AtomicInteger(0)
        val peakConcurrency = AtomicInteger(0)

        val coordinator = StaggeredRacingCoordinator(
            StaggeredRaceConfig(
                launchDelayMs = 40L,
                maxConcurrent = 2,
                maxTotalAttempts = 5,
                perAttemptTimeoutMs = 1_500L,
                overallDeadlineMs = 3_000L
            )
        )

        val candidates = listOf("slow_1", "fast_winner", "slow_3", "slow_4", "slow_5")
        val result = coordinator.race(candidates) { tag ->
            val current = activeConcurrency.incrementAndGet()
            peakConcurrency.updateAndGet { maxOf(it, current) }
            try {
                when (tag) {
                    "fast_winner" -> {
                        delay(60L)
                        RaceAttemptOutcome(tag, success = true, latencyMs = 60L, durationMs = 60L)
                    }
                    else -> {
                        delay(800L)
                        RaceAttemptOutcome(tag, success = false, latencyMs = -1L, durationMs = 800L, errorCategory = "SLOW")
                    }
                }
            } finally {
                activeConcurrency.decrementAndGet()
            }
        }

        assertNotNull(result.winner)
        assertEquals("fast_winner", result.winner!!.candidate)
        assertTrue("Peak concurrency (${peakConcurrency.get()}) must not exceed maxConcurrent (2)", peakConcurrency.get() <= 2)
        assertTrue("Should finish well before slow attempts complete", result.totalDurationMs < 500L)
    }

    @Test
    fun returnsNullWinnerWhenAllCandidatesFail() = runBlocking {
        val coordinator = StaggeredRacingCoordinator(
            StaggeredRaceConfig(
                launchDelayMs = 15L,
                maxConcurrent = 2,
                maxTotalAttempts = 3,
                perAttemptTimeoutMs = 300L,
                overallDeadlineMs = 1_000L
            )
        )

        val result = coordinator.race(listOf("a", "b", "c")) { tag ->
            delay(25L)
            RaceAttemptOutcome(tag, success = false, errorCategory = "CONNECT_ERROR")
        }

        assertNull(result.winner)
        assertEquals(3, result.attemptsStarted)
    }
}
