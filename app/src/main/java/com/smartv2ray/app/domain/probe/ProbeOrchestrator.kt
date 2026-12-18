package com.smartv2ray.app.domain.probe

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Single authority coordinating all probe operations across foreground VPN,
 * emergency health recovery, manual user triggers, and WorkManager background probes.
 *
 * Enforces priority ordering, single-flight locking, preemption of lower-priority
 * probes by higher-priority emergency recovery, and request deduplication.
 */
enum class ProbePriority(val rank: Int) {
    EMERGENCY_FAILOVER(1),
    ACTIVE_HEALTH_CHECK(2),
    MANUAL_PROBE(3),
    FOREGROUND_OPTIMIZATION(4),
    BACKGROUND_TELEMETRY(5)
}

enum class ProbeSource {
    EMERGENCY,
    WATCHDOG,
    MANUAL,
    FOREGROUND_PERIODIC,
    BACKGROUND_WORKER,
    INITIAL_EVALUATION
}

data class ProbeProgress(
    val isRunning: Boolean = false,
    val correlationId: String? = null,
    val source: ProbeSource? = null,
    val priority: ProbePriority? = null,
    val stageMessage: String = "",
    val completedSteps: Int = 0,
    val totalSteps: Int = 0
)

data class ProbeExecutionOutcome<T>(
    val executed: Boolean,
    val skippedReason: String? = null,
    val correlationId: String,
    val value: T? = null
)

class ProbeOrchestrator {

    private val stateLock = Any()
    private val executionMutex = Mutex()

    private var activePriority: ProbePriority? = null
    private var activeSource: ProbeSource? = null
    private var activeJob: Job? = null

    private val _progress = MutableStateFlow(ProbeProgress())
    val progress: StateFlow<ProbeProgress> = _progress.asStateFlow()

    fun isProbeRunning(): Boolean = _progress.value.isRunning

    fun cancelLowerPriorityProbes(minPriority: ProbePriority) {
        synchronized(stateLock) {
            val current = activePriority
            if (current != null && current.rank > minPriority.rank) {
                activeJob?.cancel()
            }
        }
    }

    fun cancelAll() {
        synchronized(stateLock) {
            activeJob?.cancel()
            activeJob = null
            activePriority = null
            activeSource = null
        }
        _progress.value = ProbeProgress(isRunning = false)
    }

    fun updateProgress(stageMessage: String, completed: Int = 0, total: Int = 0) {
        val current = _progress.value
        if (current.isRunning) {
            _progress.value = current.copy(
                stageMessage = stageMessage,
                completedSteps = completed,
                totalSteps = total
            )
        }
    }

    /**
     * Submits a probe task under single-flight orchestration.
     * - If an equal or higher-priority probe is already running, deduplicates (skips).
     * - If a lower-priority probe is running (e.g. background telemetry when emergency failover arrives),
     *   cancels the lower-priority probe cleanly and acquires the lock.
     */
    suspend fun <T> runCoordinated(
        priority: ProbePriority,
        source: ProbeSource,
        block: suspend (correlationId: String) -> T
    ): ProbeExecutionOutcome<T> {
        val correlationId = UUID.randomUUID().toString().take(8)

        val (shouldSkip, runningSourceSnapshot) = synchronized(stateLock) {
            val runningPrio = activePriority
            val runningSrc = activeSource
            if (runningPrio != null) {
                if (priority.rank >= runningPrio.rank) {
                    true to runningSrc
                } else {
                    activeJob?.cancel()
                    false to runningSrc
                }
            } else {
                false to null
            }
        }

        if (shouldSkip) {
            return ProbeExecutionOutcome(
                executed = false,
                skippedReason = "Deduplicated: higher or equal priority probe ($runningSourceSnapshot) is already running",
                correlationId = correlationId
            )
        }

        return executionMutex.withLock {
            var result: T? = null
            try {
                coroutineScope {
                    // Use LAZY start so activePriority & activeJob are registered before block runs
                    val job = launch(start = CoroutineStart.LAZY) {
                        result = block(correlationId)
                    }
                    synchronized(stateLock) {
                        activePriority = priority
                        activeSource = source
                        activeJob = job
                    }
                    _progress.value = ProbeProgress(
                        isRunning = true,
                        correlationId = correlationId,
                        source = source,
                        priority = priority,
                        stageMessage = "در حال اجرای تست..."
                    )
                    job.start()
                    job.join()
                    if (job.isCancelled) {
                        throw CancellationException("Probe preempted or cancelled")
                    }
                }
                ProbeExecutionOutcome(
                    executed = true,
                    correlationId = correlationId,
                    value = result
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                synchronized(stateLock) {
                    activeJob = null
                    activePriority = null
                    activeSource = null
                }
                _progress.value = ProbeProgress(isRunning = false)
            }
        }
    }

    companion object {
        val shared: ProbeOrchestrator by lazy { ProbeOrchestrator() }
    }
}
