package com.smartv2ray.app.core

import com.smartv2ray.app.model.AppSettings
import com.smartv2ray.app.model.ProxyConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartProbeManagerTest {

    @Test
    fun fastClientTimeoutsAndFallbackUrlAreTunedForCfCdn() {
        assertEquals(4000L, SmartProbeManager.FAST_CONNECT_TIMEOUT_MS)
        assertEquals(4000L, SmartProbeManager.FAST_READ_TIMEOUT_MS)
        assertEquals(5500L, SmartProbeManager.FAST_CALL_TIMEOUT_MS)
        assertEquals("https://www.gstatic.com/generate_204", SmartProbeManager.URL_204_FALLBACK)
    }

    @Test
    fun skipsProbingAndTelemetryWhenNetworkIsOffline() = runTest {
        val logs = mutableListOf<String>()
        var telemetryCalls = 0
        val manager = SmartProbeManager(
            onLog = { logs.add(it) },
            onMetricsUpdated = {},
            onSwitchProxy = { _, _, _ -> },
            onRecordTelemetry = { _, _ -> telemetryCalls++ },
            isNetworkOnline = { false }
        )
        val cfg = ProxyConfig(
            id = "1",
            tag = "proxy_vless_test",
            name = "TestNode",
            protocol = "VLESS",
            server = "1.2.3.4",
            port = 443,
            rawUri = "vless://uuid@1.2.3.4:443#Test",
            singBoxOutboundJson = mapOf("type" to "vless", "tag" to "proxy_vless_test")
        )

        manager.runFullSmartCycle(
            configs = listOf(cfg),
            currentActiveTag = "",
            settings = AppSettings()
        )

        assertEquals(0, telemetryCalls)
        assertTrue(logs.any { it.contains("آفلاین") })
    }
}
