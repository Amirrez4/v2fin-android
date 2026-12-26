package com.v2fin.app.domain.smart

import com.v2fin.app.data.local.ProbeSampleEntity
import com.v2fin.app.model.NetworkContext
import com.v2fin.app.model.NetworkType
import com.v2fin.app.model.ProxyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerPredictionEngineTest {

    private val engine = ServerPredictionEngine()

    private fun sampleCfg(tag: String, name: String) = ProxyConfig(
        id = tag, tag = tag, name = name, protocol = "VLESS",
        server = "1.2.3.4", port = 443, rawUri = "", singBoxOutboundJson = emptyMap()
    )

    @Test
    fun prefersServerWithStrongerPerformanceOnCurrentOperator() {
        val now = 1_760_000_000_000L
        val configs = listOf(sampleCfg("srv_a", "Reality-A"), sampleCfg("srv_b", "gRPC-B"))
        val samples = listOf(
            // srv_a is strong on WiFi, weak on Irancell
            ProbeSampleEntity(
                epochMs = now - 600_000, hourOfDay = 14, dayOfWeek = 2, source = "foreground",
                configTag = "srv_a", configName = "Reality-A", protocol = "VLESS", transport = "tcp",
                security = "reality", server = "1.1.1.1", port = 443, alive = true,
                ttfbMs = 150, downloadMbps = 45.0, stabilityPct = 100, jitterMs = 8.0, score = 0.90,
                networkType = "WiFi", operatorNormalized = "WiFi"
            ),
            ProbeSampleEntity(
                epochMs = now - 600_000, hourOfDay = 14, dayOfWeek = 2, source = "foreground",
                configTag = "srv_a", configName = "Reality-A", protocol = "VLESS", transport = "tcp",
                security = "reality", server = "1.1.1.1", port = 443, alive = false,
                ttfbMs = -1, downloadMbps = 0.0, stabilityPct = 0, jitterMs = 0.0, score = 0.0,
                networkType = "Cellular", operatorNormalized = "Irancell"
            ),
            // srv_b is consistently strong on Irancell
            ProbeSampleEntity(
                epochMs = now - 300_000, hourOfDay = 14, dayOfWeek = 2, source = "background",
                configTag = "srv_b", configName = "gRPC-B", protocol = "Trojan", transport = "grpc",
                security = "tls", server = "2.2.2.2", port = 443, alive = true,
                ttfbMs = 220, downloadMbps = 22.0, stabilityPct = 100, jitterMs = 12.0, score = 0.80,
                networkType = "Cellular", operatorNormalized = "Irancell"
            )
        )

        val irancellCtx = NetworkContext(
            networkType = NetworkType.CELLULAR,
            operatorNormalized = "Irancell"
        )
        val best = engine.predictBest(configs, samples, irancellCtx, nowMs = now)
        assertNotNull(best)
        assertEquals("srv_b", best!!.configTag)
        assertTrue(best.explanation.contains("Irancell"))
    }

    @Test
    fun respectsManualOverrideTag() {
        val now = 1_760_000_000_000L
        val configs = listOf(sampleCfg("srv_a", "Reality-A"), sampleCfg("srv_b", "gRPC-B"))
        val samples = listOf(
            ProbeSampleEntity(
                epochMs = now - 300_000, hourOfDay = 14, dayOfWeek = 2, source = "foreground",
                configTag = "srv_a", configName = "Reality-A", protocol = "VLESS", transport = "tcp",
                security = "reality", server = "1.1.1.1", port = 443, alive = true,
                ttfbMs = 200, downloadMbps = 10.0, stabilityPct = 100, jitterMs = 10.0, score = 0.50,
                networkType = "WiFi", operatorNormalized = "WiFi"
            ),
            ProbeSampleEntity(
                epochMs = now - 300_000, hourOfDay = 14, dayOfWeek = 2, source = "foreground",
                configTag = "srv_b", configName = "gRPC-B", protocol = "Trojan", transport = "grpc",
                security = "tls", server = "2.2.2.2", port = 443, alive = true,
                ttfbMs = 100, downloadMbps = 60.0, stabilityPct = 100, jitterMs = 5.0, score = 0.95,
                networkType = "WiFi", operatorNormalized = "WiFi"
            )
        )

        val ctx = NetworkContext(networkType = NetworkType.WIFI)
        val ranked = engine.rankCandidates(configs, samples, ctx, nowMs = now, manualOverrideTag = "srv_a")
        assertEquals("srv_a", ranked.first().configTag)
    }

    @Test
    fun prefersConfigMatchingDetectedWifiIspAndAsn() {
        val now = 1_760_000_000_000L
        val configs = listOf(sampleCfg("srv_a", "Node-A"), sampleCfg("srv_b", "Node-B"))
        val samples = listOf(
            // srv_a performed slightly better globally on another ISP, poorly on Shatel AS44244
            ProbeSampleEntity(
                epochMs = now - 300_000, hourOfDay = 14, dayOfWeek = 2, source = "foreground",
                configTag = "srv_a", configName = "Node-A", protocol = "VLESS", transport = "tcp",
                security = "reality", server = "1.1.1.1", port = 443, alive = true,
                ttfbMs = 180, downloadMbps = 35.0, stabilityPct = 100, jitterMs = 8.0, score = 0.85,
                networkType = "WiFi", operatorNormalized = "WiFi", ispName = "TCI", ispAsn = "AS58224"
            ),
            ProbeSampleEntity(
                epochMs = now - 300_000, hourOfDay = 14, dayOfWeek = 2, source = "foreground",
                configTag = "srv_b", configName = "Node-B", protocol = "VLESS", transport = "ws",
                security = "tls", server = "2.2.2.2", port = 443, alive = true,
                ttfbMs = 210, downloadMbps = 30.0, stabilityPct = 100, jitterMs = 10.0, score = 0.82,
                networkType = "WiFi", operatorNormalized = "WiFi", ispName = "Aria Shatel", ispAsn = "AS44244"
            )
        )
        val shatelCtx = NetworkContext(
            networkType = NetworkType.WIFI,
            operatorNormalized = "WiFi",
            ispName = "Aria Shatel",
            ispAsn = "AS44244"
        )
        val best = engine.predictBest(configs, samples, shatelCtx, nowMs = now)
        assertNotNull(best)
        assertEquals("srv_b", best!!.configTag)
    }

    @Test
    fun coldStartRanksPhase2ProtocolsByOperatorHintsAndDeprioritizesHttpUpgrade() {
        val configs = listOf(
            ProxyConfig(
                id = "hu", tag = "hu", name = "VLESS-HTTPUpgrade", protocol = "VLESS",
                server = "13.140.95.158", port = 3443, rawUri = "",
                singBoxOutboundJson = mapOf("type" to "vless", "transport" to mapOf("type" to "httpupgrade"))
            ),
            ProxyConfig(
                id = "tr", tag = "tr", name = "Trojan-gRPC", protocol = "Trojan",
                server = "13.140.95.158", port = 443, rawUri = "", singBoxOutboundJson = mapOf("type" to "trojan")
            ),
            ProxyConfig(
                id = "hy2", tag = "hy2", name = "Hysteria2", protocol = "Hysteria2",
                server = "13.140.95.158", port = 9443, rawUri = "", singBoxOutboundJson = mapOf("type" to "hysteria2")
            ),
            ProxyConfig(
                id = "xh", tag = "xh", name = "XHTTP", protocol = "VLESS",
                server = "13.140.95.158", port = 6443, rawUri = "",
                singBoxOutboundJson = mapOf("type" to "vless", "transport" to mapOf("type" to "xhttp"))
            ),
            ProxyConfig(
                id = "r443", tag = "r443", name = "REALITY-443", protocol = "VLESS",
                server = "13.140.95.158", port = 443, rawUri = "", singBoxOutboundJson = mapOf("type" to "vless")
            )
        )

        val mciCtx = NetworkContext(networkType = NetworkType.CELLULAR, operatorNormalized = "MCI (Hamrah-e-Aval)")
        val mciOrdered = engine.orderForInitialConnect(configs, emptyList(), mciCtx)
        assertEquals("r443", mciOrdered.first().tag)
        assertEquals("xh", mciOrdered[1].tag)
        assertEquals("hu", mciOrdered.last().tag)

        val wifiCtx = NetworkContext(networkType = NetworkType.WIFI, operatorNormalized = "WiFi")
        val wifiOrdered = engine.orderForInitialConnect(configs, emptyList(), wifiCtx)
        assertEquals("hy2", wifiOrdered.first().tag)
        assertEquals("r443", wifiOrdered[1].tag)
        assertEquals("hu", wifiOrdered.last().tag)
    }
}
