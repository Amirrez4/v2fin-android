package com.v2fin.app.domain.smart

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

enum class RecoveryFailureCause {
    UNDERLYING_NETWORK_OFFLINE,
    PROCESS_TERMINATED,
    TUNNEL_VERIFICATION_FAILED,
    DNS_FAILURE,
    ACTIVE_OUTBOUND_DEAD
}

data class RecoveryDecision(
    val shouldRetry: Boolean,
    val delayMs: Long,
    val attemptNumber: Int,
    val reason: String
)

/**
 * Bounded exponential backoff + jitter policy with duplicate-job and cooldown protection
 * for the Connection Recovery Engine.
 */
class ConnectionRecoveryPolicy(
    private val baseDelayMs: Long = 1_500L,
    private val maxDelayMs: Long = 30_000L,
    private val maxConsecutiveRetries: Int = 5,
    private val cooldownWindowMs: Long = 60_000L,
    private val jitterFraction: Double = 0.25,
    private val random: Random = Random.Default
) {
    private val consecutiveAttempts = AtomicInteger(0)
    private val cooldownUntilMs = AtomicLong(0L)
    private val generation = AtomicInteger(0)

    fun currentGeneration(): Int = generation.get()

    /**
     * Invalidates any in-flight recovery attempt (e.g. on user disconnect or manual proxy switch).
     */
    fun invalidateInFlight(): Int {
        consecutiveAttempts.set(0)
        return generation.incrementAndGet()
    }

    fun onRecovered() {
        consecutiveAttempts.set(0)
        cooldownUntilMs.set(0L)
    }

    fun classifyFailure(
        networkOnline: Boolean,
        processAlive: Boolean,
        dnsFailed: Boolean = false
    ): RecoveryFailureCause = when {
        !networkOnline -> RecoveryFailureCause.UNDERLYING_NETWORK_OFFLINE
        !processAlive -> RecoveryFailureCause.PROCESS_TERMINATED
        dnsFailed -> RecoveryFailureCause.DNS_FAILURE
        else -> RecoveryFailureCause.ACTIVE_OUTBOUND_DEAD
    }

    fun nextDecision(
        cause: RecoveryFailureCause,
        nowMs: Long = System.currentTimeMillis()
    ): RecoveryDecision {
        if (cause == RecoveryFailureCause.UNDERLYING_NETWORK_OFFLINE) {
            return RecoveryDecision(
                shouldRetry = false,
                delayMs = 0L,
                attemptNumber = consecutiveAttempts.get(),
                reason = "Underlying network is offline; wait for connectivity callback"
            )
        }

        val until = cooldownUntilMs.get()
        if (until > nowMs) {
            return RecoveryDecision(
                shouldRetry = false,
                delayMs = until - nowMs,
                attemptNumber = consecutiveAttempts.get(),
                reason = "Recovery cooldown active"
            )
        }

        val attempt = consecutiveAttempts.incrementAndGet()
        if (attempt > maxConsecutiveRetries) {
            cooldownUntilMs.set(nowMs + cooldownWindowMs)
            return RecoveryDecision(
                shouldRetry = false,
                delayMs = cooldownWindowMs,
                attemptNumber = attempt,
                reason = "Max recovery retries ($maxConsecutiveRetries) reached; entering cooldown"
            )
        }

        val rawBackoff = (baseDelayMs * 2.0.pow((attempt - 1).toDouble())).toLong()
        val bounded = min(rawBackoff, maxDelayMs)
        val jitterRange = if (jitterFraction > 0.0) (bounded * jitterFraction).toLong() else 0L
        val jitterOffset = if (jitterRange > 0L) random.nextLong(-jitterRange, jitterRange + 1L) else 0L
        val finalDelay = (bounded + jitterOffset).coerceIn(min(500L, maxDelayMs), maxDelayMs)

        return RecoveryDecision(
            shouldRetry = true,
            delayMs = finalDelay,
            attemptNumber = attempt,
            reason = "Scheduled recovery attempt #$attempt (${cause.name})"
        )
    }
}
