package com.v2fin.app.domain.smart

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger

data class StaggeredRaceConfig(
    val launchDelayMs: Long = 450L,
    val maxConcurrent: Int = 3,
    val maxTotalAttempts: Int = 6,
    val perAttemptTimeoutMs: Long = 4_000L,
    val overallDeadlineMs: Long = 9_500L
)

data class RaceAttemptOutcome<T>(
    val candidate: T,
    val success: Boolean,
    val latencyMs: Long = -1L,
    val durationMs: Long = 0L,
    val errorCategory: String = ""
)

data class StaggeredRaceResult<T>(
    val winner: RaceAttemptOutcome<T>?,
    val attemptsStarted: Int,
    val totalDurationMs: Long,
    val outcomes: List<RaceAttemptOutcome<T>>
)

/**
 * Controlled staggered racing coordinator for Fast Connect.
 *
 * Launches the top-ranked candidate immediately; if no winner is confirmed within
 * [StaggeredRaceConfig.launchDelayMs], launches the next candidate while bounding
 * concurrency via [Semaphore]. Cancels all losing attempts immediately when a winner
 * is verified. Callers must keep [probeCandidate] isolated from the active selector
 * and commit the winner atomically only after [race] returns.
 */
class StaggeredRacingCoordinator(
    private val config: StaggeredRaceConfig = StaggeredRaceConfig()
) {

    suspend fun <T> race(
        candidates: List<T>,
        probeCandidate: suspend (T) -> RaceAttemptOutcome<T>
    ): StaggeredRaceResult<T> {
        val startedAt = System.currentTimeMillis()
        val limited = candidates.take(config.maxTotalAttempts.coerceAtLeast(1))
        if (limited.isEmpty()) {
            return StaggeredRaceResult(
                winner = null,
                attemptsStarted = 0,
                totalDurationMs = 0L,
                outcomes = emptyList()
            )
        }

        val semaphore = Semaphore(config.maxConcurrent.coerceAtLeast(1))
        val winnerDeferred = CompletableDeferred<RaceAttemptOutcome<T>?>()
        val outcomes = java.util.Collections.synchronizedList(mutableListOf<RaceAttemptOutcome<T>>())
        val attemptsStarted = AtomicInteger(0)
        val completedCount = AtomicInteger(0)

        try {
            withTimeout(config.overallDeadlineMs.coerceAtLeast(500L)) {
                supervisorScope {
                    val launcher = launch {
                        for ((index, candidate) in limited.withIndex()) {
                            if (winnerDeferred.isCompleted) break
                            if (index > 0 && config.launchDelayMs > 0L) {
                                delay(config.launchDelayMs)
                            }
                            if (winnerDeferred.isCompleted) break

                            launch {
                                semaphore.withPermit {
                                    if (winnerDeferred.isCompleted) return@withPermit
                                    attemptsStarted.incrementAndGet()
                                    val attemptStart = System.currentTimeMillis()
                                    val outcome = try {
                                        withTimeout(config.perAttemptTimeoutMs.coerceAtLeast(300L)) {
                                            probeCandidate(candidate)
                                        }
                                    } catch (_: TimeoutCancellationException) {
                                        RaceAttemptOutcome(
                                            candidate = candidate,
                                            success = false,
                                            latencyMs = -1L,
                                            durationMs = System.currentTimeMillis() - attemptStart,
                                            errorCategory = "TIMEOUT"
                                        )
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (e: Exception) {
                                        RaceAttemptOutcome(
                                            candidate = candidate,
                                            success = false,
                                            latencyMs = -1L,
                                            durationMs = System.currentTimeMillis() - attemptStart,
                                            errorCategory = e.javaClass.simpleName
                                        )
                                    }

                                    outcomes.add(outcome)
                                    if (outcome.success) {
                                        winnerDeferred.complete(outcome)
                                    } else if (completedCount.incrementAndGet() >= limited.size) {
                                        winnerDeferred.complete(null)
                                    }
                                }
                            }
                        }
                    }

                    winnerDeferred.await()
                    launcher.cancel()
                    coroutineContext.cancelChildren()
                }
            }
        } catch (_: TimeoutCancellationException) {
            if (!winnerDeferred.isCompleted) {
                winnerDeferred.complete(null)
            }
        }

        val winner = if (winnerDeferred.isCompleted) winnerDeferred.getCompleted() else null
        return StaggeredRaceResult(
            winner = winner,
            attemptsStarted = attemptsStarted.get(),
            totalDurationMs = System.currentTimeMillis() - startedAt,
            outcomes = outcomes.toList()
        )
    }
}
