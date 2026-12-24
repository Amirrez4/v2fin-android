package com.v2fin.app.domain.smart

import com.v2fin.app.data.local.ProbeSampleEntity
import com.v2fin.app.model.NetworkContext
import com.v2fin.app.model.ProxyConfig
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

data class RankedServerPrediction(
    val configTag: String,
    val configName: String,
    val predictedScore: Double,
    val expectedMbps: Double,
    val expectedSuccessRatePct: Int,
    val confidence: Double,
    val matchingSamples: Int,
    val explanation: String
)

/**
 * Transparent, statistically grounded server prediction engine.
 *
 * Combines exponential time decay, network-type/operator/ISP context matching,
 * time-of-day/day-of-week similarity, and sample-count confidence without black-box heuristics.
 */
class ServerPredictionEngine(
    private val halfLifeHours: Double = 6.0,
    private val lookbackWindowHours: Long = 168L // 7 days
) {

    fun rankCandidates(
        configs: List<ProxyConfig>,
        samples: List<ProbeSampleEntity>,
        currentContext: NetworkContext,
        nowMs: Long = System.currentTimeMillis(),
        manualOverrideTag: String? = null
    ): List<RankedServerPrediction> {
        if (configs.isEmpty()) return emptyList()

        val configByTag = configs.associateBy { it.tag }
        val cutoffMs = nowMs - (lookbackWindowHours * 3_600_000L)
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val currentHour = cal.get(Calendar.HOUR_OF_DAY)
        val currentDow = cal.get(Calendar.DAY_OF_WEEK)

        val currentNetLabel = currentContext.networkType.label
        val currentOp = currentContext.operatorNormalized
        val currentIsp = currentContext.ispName
        val currentAsn = currentContext.ispAsn

        data class Acc(
            var weightedScore: Double = 0.0,
            var totalWeight: Double = 0.0,
            var weightedMbps: Double = 0.0,
            var mbpsWeight: Double = 0.0,
            var totalSamples: Int = 0,
            var aliveSamples: Int = 0,
            var exactContextMatches: Int = 0,
            var ispMatches: Int = 0
        )

        val accMap = mutableMapOf<String, Acc>()

        for (s in samples) {
            if (s.epochMs < cutoffMs) continue
            if (s.configTag !in configByTag) continue

            val ageHours = ((nowMs - s.epochMs).coerceAtLeast(0L)) / 3_600_000.0
            var weight = exp(-ageHours / halfLifeHours)

            var exactContext = false
            var matchedIsp = false
            if (s.networkType.equals(currentNetLabel, ignoreCase = true)) {
                weight *= 1.5
                if (currentOp.isNotBlank() && currentOp != "Unknown" &&
                    s.operatorNormalized.equals(currentOp, ignoreCase = true)
                ) {
                    weight *= 1.6
                    exactContext = true
                }
                if (currentAsn.isNotBlank() && s.ispAsn.equals(currentAsn, ignoreCase = true)) {
                    weight *= 1.65
                    exactContext = true
                    matchedIsp = true
                } else if (currentIsp.isNotBlank() && s.ispName.equals(currentIsp, ignoreCase = true)) {
                    weight *= 1.5
                    exactContext = true
                    matchedIsp = true
                }
            }

            // Time-of-day proximity (circular 24h distance)
            val hourDiff = abs(s.hourOfDay - currentHour).let { min(it, 24 - it) }
            if (hourDiff <= 2) weight *= 1.25
            if (s.dayOfWeek == currentDow) weight *= 1.10

            // Weight by measurement confidence
            weight *= s.confidence.coerceIn(0.25, 1.0)

            val acc = accMap.getOrPut(s.configTag) { Acc() }
            acc.totalSamples++
            if (exactContext) acc.exactContextMatches++
            if (matchedIsp) acc.ispMatches++
            val effectiveScore = if (s.alive) s.score else 0.0
            acc.weightedScore += effectiveScore * weight
            acc.totalWeight += weight
            if (s.alive) {
                acc.aliveSamples++
                if (s.downloadMbps > 0.0) {
                    acc.weightedMbps += s.downloadMbps * weight
                    acc.mbpsWeight += weight
                }
            }
        }

        val ranked = accMap.entries.mapNotNull { (tag, acc) ->
            val cfg = configByTag[tag] ?: return@mapNotNull null
            if (acc.totalWeight <= 0.0) return@mapNotNull null
            val ispAffinityBoost = if (acc.ispMatches > 0 && acc.aliveSamples > 0) {
                0.12 * (acc.aliveSamples.toDouble() / acc.totalSamples.toDouble())
            } else {
                0.0
            }
            val predScore = ((acc.weightedScore / acc.totalWeight) + ispAffinityBoost).coerceIn(0.0, 1.0)
            val expMbps = if (acc.mbpsWeight > 0.0) acc.weightedMbps / acc.mbpsWeight else 0.0
            val successPct = ((acc.aliveSamples * 100.0) / acc.totalSamples).toInt()
            val sampleConfidence = min(acc.totalSamples / 8.0, 1.0)
            val contextBoost = if (acc.exactContextMatches > 0) 0.15 else 0.0
            val confidence = (0.85 * sampleConfidence + contextBoost).coerceIn(0.0, 1.0)

            val contextText = currentContext.displayLabel()
            val speedStr = String.format(Locale.US, "%.1f", expMbps)
            val explanation = if (acc.exactContextMatches > 0) {
                "بر اساس ${acc.totalSamples} تست (${acc.exactContextMatches} روی $contextText): میانگین $speedStr Mbps و پایداری $successPct%"
            } else {
                "بر اساس ${acc.totalSamples} تست اخیر: میانگین $speedStr Mbps و پایداری $successPct%"
            }

            RankedServerPrediction(
                configTag = tag,
                configName = cfg.name,
                predictedScore = predScore,
                expectedMbps = expMbps,
                expectedSuccessRatePct = successPct,
                confidence = confidence,
                matchingSamples = acc.totalSamples,
                explanation = explanation
            )
        }.sortedByDescending { it.predictedScore * (0.65 + 0.35 * it.confidence) }

        // Respect manual override by placing user's locked server first when present
        if (!manualOverrideTag.isNullOrBlank()) {
            val manual = ranked.find { it.configTag == manualOverrideTag }
            if (manual != null) {
                return listOf(manual.copy(explanation = "انتخاب دستی کاربر — ${manual.explanation}")) +
                    ranked.filterNot { it.configTag == manualOverrideTag }
            }
        }
        return ranked
    }

    fun predictBest(
        configs: List<ProxyConfig>,
        samples: List<ProbeSampleEntity>,
        currentContext: NetworkContext,
        nowMs: Long = System.currentTimeMillis(),
        manualOverrideTag: String? = null
    ): RankedServerPrediction? {
        return rankCandidates(configs, samples, currentContext, nowMs, manualOverrideTag)
            .firstOrNull { it.predictedScore > 0.05 }
    }
}
