package com.smartv2ray.app.domain.analytics

import com.smartv2ray.app.data.local.ProbeSampleEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class OperatorPerformanceAnalyzerTest {

    @Test
    fun groupsByOperatorAndComputesMedianTtfbAndConfidence() {
        val now = 1_760_000_000_000L
        val samples = listOf(
            ProbeSampleEntity(
                epochMs = now - 1000, hourOfDay = 10, dayOfWeek = 2, source = "foreground",
                configTag = "t1", configName = "R1", protocol = "VLESS", transport = "tcp",
                security = "reality", server = "1.1.1.1", port = 443, alive = true,
                ttfbMs = 100, downloadMbps = 20.0, stabilityPct = 100, jitterMs = 5.0, score = 0.80,
                networkType = "Cellular", operatorNormalized = "Irancell"
            ),
            ProbeSampleEntity(
                epochMs = now - 2000, hourOfDay = 10, dayOfWeek = 2, source = "foreground",
                configTag = "t1", configName = "R1", protocol = "VLESS", transport = "tcp",
                security = "reality", server = "1.1.1.1", port = 443, alive = true,
                ttfbMs = 200, downloadMbps = 30.0, stabilityPct = 100, jitterMs = 8.0, score = 0.85,
                networkType = "Cellular", operatorNormalized = "Irancell"
            ),
            ProbeSampleEntity(
                epochMs = now - 3000, hourOfDay = 10, dayOfWeek = 2, source = "foreground",
                configTag = "t1", configName = "R1", protocol = "VLESS", transport = "tcp",
                security = "reality", server = "1.1.1.1", port = 443, alive = true,
                ttfbMs = 1500, downloadMbps = 10.0, stabilityPct = 100, jitterMs = 50.0, score = 0.55,
                networkType = "Cellular", operatorNormalized = "Irancell"
            ),
            ProbeSampleEntity(
                epochMs = now - 4000, hourOfDay = 11, dayOfWeek = 2, source = "background",
                configTag = "t2", configName = "G1", protocol = "Trojan", transport = "grpc",
                security = "tls", server = "2.2.2.2", port = 443, alive = true,
                ttfbMs = 180, downloadMbps = 40.0, stabilityPct = 100, jitterMs = 6.0, score = 0.90,
                networkType = "WiFi", operatorNormalized = "WiFi", ispName = "Shatel Fiber"
            )
        )

        val byOp = OperatorPerformanceAnalyzer.analyzeByOperator(samples, AnalyticsTimeWindow.LAST_24H, now)
        assertEquals(2, byOp.size)

        val irancell = byOp.first { it.operatorOrIspLabel == "Irancell" }
        assertEquals(3, irancell.totalTests)
        assertEquals(100, irancell.successRatePct)
        // Median of [100, 200, 1500] must be 200 (not skewed to 600 by the 1500 outlier)
        assertEquals(200L, irancell.medianTtfbMs)
        assertEquals(ConfidenceTier.LOW, irancell.confidenceTier)

        val wifi = byOp.first { it.operatorOrIspLabel == "WiFi • Shatel Fiber" }
        assertEquals(1, wifi.totalTests)
        assertEquals(40.0, wifi.avgDownloadMbps, 1e-4)
    }
}
