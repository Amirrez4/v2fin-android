package com.smartv2ray.app.domain.analytics

import com.smartv2ray.app.data.local.ProbeSampleEntity

enum class AnalyticsTimeWindow(val labelFa: String, val durationMs: Long?) {
    LAST_24H("۲۴ ساعت اخیر", 24L * 3_600_000L),
    LAST_7D("۷ روز اخیر", 7L * 24L * 3_600_000L),
    LAST_30D("۳۰ روز اخیر", 30L * 24L * 3_600_000L),
    ALL_TIME("همه زمان‌ها", null)
}

enum class ConfidenceTier(val labelFa: String) {
    LOW("داده کم"),
    MEDIUM("متوسط"),
    HIGH("اطمینان بالا")
}

data class OperatorPerformanceSummary(
    val networkType: String,
    val operatorOrIspLabel: String,
    val totalTests: Int,
    val successCount: Int,
    val avgDownloadMbps: Double,
    val medianTtfbMs: Long,
    val avgScore: Double,
    val bestProtocolKey: String,
    val confidenceTier: ConfidenceTier
) {
    val successRatePct: Int
        get() = if (totalTests > 0) ((successCount * 100.0) / totalTests).toInt() else 0
}

data class ProtocolDetailedSummary(
    val protocolKey: String,
    val protocol: String,
    val transport: String,
    val security: String,
    val totalTests: Int,
    val successCount: Int,
    val avgDownloadMbps: Double,
    val medianTtfbMs: Long,
    val avgScore: Double,
    val confidenceTier: ConfidenceTier
) {
    val successRatePct: Int
        get() = if (totalTests > 0) ((successCount * 100.0) / totalTests).toInt() else 0
}

data class HourlyTrendPoint(
    val hour: Int, // 0..23
    val sampleCount: Int,
    val avgDownloadMbps: Double,
    val successRatePct: Int
)

/**
 * Pure statistical analyzer computing per-operator/ISP, per-protocol/transport/security,
 * median latency, hourly trends, and sample-size confidence tiers.
 */
object OperatorPerformanceAnalyzer {

    fun confidenceForCount(count: Int): ConfidenceTier = when {
        count >= 20 -> ConfidenceTier.HIGH
        count >= 5 -> ConfidenceTier.MEDIUM
        else -> ConfidenceTier.LOW
    }

    fun medianLong(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
    }

    fun filterByWindow(
        samples: List<ProbeSampleEntity>,
        window: AnalyticsTimeWindow,
        nowMs: Long = System.currentTimeMillis()
    ): List<ProbeSampleEntity> {
        val dur = window.durationMs ?: return samples
        val cutoff = nowMs - dur
        return samples.filter { it.epochMs >= cutoff }
    }

    fun analyzeByOperator(
        samples: List<ProbeSampleEntity>,
        window: AnalyticsTimeWindow = AnalyticsTimeWindow.ALL_TIME,
        nowMs: Long = System.currentTimeMillis()
    ): List<OperatorPerformanceSummary> {
        val filtered = filterByWindow(samples, window, nowMs)
        if (filtered.isEmpty()) return emptyList()

        val grouped = filtered.groupBy { s ->
            val label = when {
                s.networkType.equals("WiFi", ignoreCase = true) -> {
                    if (s.ispName.isNotBlank()) "WiFi • ${s.ispName}" else "WiFi (برچسب‌گذاری نشده)"
                }
                s.operatorNormalized.isNotBlank() && s.operatorNormalized != "Unknown" -> s.operatorNormalized
                s.networkType.isNotBlank() -> s.networkType
                else -> "نامشخص"
            }
            s.networkType to label
        }

        return grouped.map { (key, rows) ->
            val (netType, label) = key
            val aliveRows = rows.filter { it.alive }
            val speeds = aliveRows.map { it.downloadMbps }.filter { it > 0.0 }
            val ttfbs = aliveRows.map { it.ttfbMs }.filter { it > 0L }
            val avgSpeed = if (speeds.isNotEmpty()) speeds.average() else 0.0
            val avgScore = if (aliveRows.isNotEmpty()) aliveRows.map { it.score }.average() else 0.0

            val bestProto = rows.groupBy { "${it.protocol} • ${it.transport} • ${it.security}" }
                .entries
                .maxByOrNull { (_, pRows) ->
                    val pAlive = pRows.filter { it.alive }
                    val rate = pAlive.size.toDouble() / pRows.size.coerceAtLeast(1)
                    val score = if (pAlive.isNotEmpty()) pAlive.map { it.score }.average() else 0.0
                    score * rate
                }?.key ?: "—"

            OperatorPerformanceSummary(
                networkType = netType,
                operatorOrIspLabel = label,
                totalTests = rows.size,
                successCount = aliveRows.size,
                avgDownloadMbps = avgSpeed,
                medianTtfbMs = medianLong(ttfbs),
                avgScore = avgScore,
                bestProtocolKey = bestProto,
                confidenceTier = confidenceForCount(rows.size)
            )
        }.sortedByDescending { it.totalTests }
    }

    fun analyzeByProtocol(
        samples: List<ProbeSampleEntity>,
        window: AnalyticsTimeWindow = AnalyticsTimeWindow.ALL_TIME,
        operatorFilter: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<ProtocolDetailedSummary> {
        var filtered = filterByWindow(samples, window, nowMs)
        if (!operatorFilter.isNullOrBlank()) {
            filtered = filtered.filter {
                it.operatorNormalized.equals(operatorFilter, ignoreCase = true) ||
                    it.ispName.equals(operatorFilter, ignoreCase = true) ||
                    it.networkType.equals(operatorFilter, ignoreCase = true)
            }
        }
        if (filtered.isEmpty()) return emptyList()

        return filtered.groupBy { Triple(it.protocol, it.transport, it.security) }
            .map { (triple, rows) ->
                val (proto, transport, sec) = triple
                val aliveRows = rows.filter { it.alive }
                val speeds = aliveRows.map { it.downloadMbps }.filter { it > 0.0 }
                val ttfbs = aliveRows.map { it.ttfbMs }.filter { it > 0L }
                ProtocolDetailedSummary(
                    protocolKey = "$proto • $transport • $sec",
                    protocol = proto,
                    transport = transport,
                    security = sec,
                    totalTests = rows.size,
                    successCount = aliveRows.size,
                    avgDownloadMbps = if (speeds.isNotEmpty()) speeds.average() else 0.0,
                    medianTtfbMs = medianLong(ttfbs),
                    avgScore = if (aliveRows.isNotEmpty()) aliveRows.map { it.score }.average() else 0.0,
                    confidenceTier = confidenceForCount(rows.size)
                )
            }
            .sortedByDescending { it.avgScore * (it.successRatePct / 100.0) }
    }

    fun computeHourlyTrends(
        samples: List<ProbeSampleEntity>,
        window: AnalyticsTimeWindow = AnalyticsTimeWindow.LAST_7D,
        nowMs: Long = System.currentTimeMillis()
    ): List<HourlyTrendPoint> {
        val filtered = filterByWindow(samples, window, nowMs)
        val byHour = filtered.groupBy { it.hourOfDay }
        return (0..23).map { hour ->
            val rows = byHour[hour].orEmpty()
            val alive = rows.filter { it.alive }
            val speeds = alive.map { it.downloadMbps }.filter { it > 0.0 }
            HourlyTrendPoint(
                hour = hour,
                sampleCount = rows.size,
                avgDownloadMbps = if (speeds.isNotEmpty()) speeds.average() else 0.0,
                successRatePct = if (rows.isNotEmpty()) ((alive.size * 100.0) / rows.size).toInt() else 0
            )
        }
    }
}
