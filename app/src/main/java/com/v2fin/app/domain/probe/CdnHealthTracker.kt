package com.v2fin.app.domain.probe

import com.v2fin.app.model.ProxyConfig
import java.util.concurrent.ConcurrentHashMap

data class CdnEndpointHealth(
    val endpointKey: String, // e.g. "188.114.99.224:2053"
    val ip: String,
    val port: Int,
    val isIpv6: Boolean,
    val ewmaDelayMs: Double = 0.0,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val quarantinedUntilMs: Long = 0L,
    val lastCheckedAtMs: Long = 0L
) {
    fun isQuarantined(nowMs: Long = System.currentTimeMillis()): Boolean {
        return quarantinedUntilMs > nowMs
    }

    val successRate: Double
        get() {
            val total = successCount + failureCount
            return if (total > 0) successCount.toDouble() / total.toDouble() else 1.0
        }
}

/**
 * Tracks per-Cloudflare CDN IP/port health across IPv4 and IPv6 endpoints,
 * separating ICMP-free real service latency from transient drops and placing
 * repeatedly failing CDN IPs on temporary cooldown quarantine instead of wiping all CDN configs.
 */
class CdnHealthTracker(
    private val quarantineThreshold: Int = 3,
    private val quarantineDurationMs: Long = 10 * 60_000L
) {
    private val map = ConcurrentHashMap<String, CdnEndpointHealth>()

    fun endpointKeyFor(config: ProxyConfig): String = "${config.server}:${config.port}"

    fun recordSuccess(config: ProxyConfig, realDelayMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val key = endpointKeyFor(config)
        val isV6 = config.server.contains(":")
        map.compute(key) { _, prev ->
            val oldEwma = prev?.ewmaDelayMs ?: realDelayMs.toDouble()
            val newEwma = if (prev == null || prev.successCount == 0) {
                realDelayMs.toDouble()
            } else {
                0.35 * realDelayMs.toDouble() + 0.65 * oldEwma
            }
            CdnEndpointHealth(
                endpointKey = key,
                ip = config.server,
                port = config.port,
                isIpv6 = isV6,
                ewmaDelayMs = newEwma,
                successCount = (prev?.successCount ?: 0) + 1,
                failureCount = prev?.failureCount ?: 0,
                consecutiveFailures = 0,
                quarantinedUntilMs = 0L,
                lastCheckedAtMs = nowMs
            )
        }
    }

    fun recordFailure(config: ProxyConfig, nowMs: Long = System.currentTimeMillis()) {
        val key = endpointKeyFor(config)
        val isV6 = config.server.contains(":")
        map.compute(key) { _, prev ->
            val nextConsec = (prev?.consecutiveFailures ?: 0) + 1
            val qUntil = if (nextConsec >= quarantineThreshold) nowMs + quarantineDurationMs else (prev?.quarantinedUntilMs ?: 0L)
            CdnEndpointHealth(
                endpointKey = key,
                ip = config.server,
                port = config.port,
                isIpv6 = isV6,
                ewmaDelayMs = prev?.ewmaDelayMs ?: 0.0,
                successCount = prev?.successCount ?: 0,
                failureCount = (prev?.failureCount ?: 0) + 1,
                consecutiveFailures = nextConsec,
                quarantinedUntilMs = qUntil,
                lastCheckedAtMs = nowMs
            )
        }
    }

    /** Returns configs ordered with non-quarantined, healthiest endpoints first. */
    fun prioritizeConfigs(configs: List<ProxyConfig>, nowMs: Long = System.currentTimeMillis()): List<ProxyConfig> {
        val active = mutableListOf<ProxyConfig>()
        val quarantined = mutableListOf<ProxyConfig>()
        for (c in configs) {
            val h = map[endpointKeyFor(c)]
            if (h != null && h.isQuarantined(nowMs)) {
                quarantined.add(c)
            } else {
                active.add(c)
            }
        }
        val comparator = compareByDescending<ProxyConfig> { cfg ->
            val h = map[endpointKeyFor(cfg)] ?: return@compareByDescending 0.5
            h.successRate
        }.thenBy { cfg ->
            val h = map[endpointKeyFor(cfg)] ?: return@thenBy 9999.0
            if (h.ewmaDelayMs > 0.0) h.ewmaDelayMs else 9999.0
        }
        return active.sortedWith(comparator) + quarantined
    }

    fun snapshot(): List<CdnEndpointHealth> = map.values.sortedByDescending { it.successRate }
}
