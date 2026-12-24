package com.v2fin.app.data.remote

import com.v2fin.app.domain.probe.CdnHealthTracker
import com.v2fin.app.model.ProxyConfig
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CdnHealthTrackerAndSubscriptionTest {

    private fun sampleCfg(tag: String, server: String, port: Int = 2053) = ProxyConfig(
        id = tag,
        tag = tag,
        name = tag,
        protocol = "VLESS",
        server = server,
        port = port,
        rawUri = "vless://550e8400-e29b-41d4-a716-446655440000@$server:$port?security=tls&type=ws&path=%2Fws&sni=edge.tarazyar.top#$tag",
        singBoxOutboundJson = emptyMap()
    )

    @Test
    fun cdnHealthTrackerQuarantinesRepeatedFailuresAndRecoversAfterCooldown() {
        val tracker = CdnHealthTracker(quarantineThreshold = 3, quarantineDurationMs = 60_000L)
        val badCfg = sampleCfg("cf_bad", "188.114.99.224", 2053)
        val goodCfg = sampleCfg("cf_good", "172.64.229.10", 2053)
        val t0 = 1_000_000L

        tracker.recordSuccess(goodCfg, realDelayMs = 420L, nowMs = t0)
        tracker.recordFailure(badCfg, nowMs = t0)
        tracker.recordFailure(badCfg, nowMs = t0 + 1000L)
        assertEquals(2, tracker.snapshot().size)

        // 3rd consecutive failure quarantines cf_bad for 60s
        tracker.recordFailure(badCfg, nowMs = t0 + 2000L)
        val orderedDuringQuarantine = tracker.prioritizeConfigs(listOf(badCfg, goodCfg), nowMs = t0 + 5000L)
        assertEquals("cf_good", orderedDuringQuarantine.first().tag)
        assertEquals("cf_bad", orderedDuringQuarantine.last().tag)

        // Still keeps cf_bad in list if it's the only option rather than losing configs
        assertEquals(1, tracker.prioritizeConfigs(listOf(badCfg), nowMs = t0 + 5000L).size)

        // After cooldown expires + a success, it is un-quarantined and actively usable again
        tracker.recordSuccess(badCfg, realDelayMs = 200L, nowMs = t0 + 70_000L)
        val badHealth = tracker.snapshot().first { it.ip == "188.114.99.224" }
        assertFalse(badHealth.isQuarantined(t0 + 70_500L))
        assertEquals(0, badHealth.consecutiveFailures)
        val orderedAfterRecovery = tracker.prioritizeConfigs(listOf(goodCfg, badCfg), nowMs = t0 + 70_500L)
        assertEquals(2, orderedAfterRecovery.size)
    }

    @Test
    fun subscriptionSyncManagerFailsOverAcrossEndpointsAndPreservesFallbackOnTotalFailure() = runTest {
        val validUri = "vless://550e8400-e29b-41d4-a716-446655440000@188.114.99.224:2053?security=tls&type=ws&path=%2Fws&sni=edge.tarazyar.top&host=edge.tarazyar.top#CF-Backup"
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.startsWith("https://primary-blocked.example") -> throw IOException("Reset by peer")
                    url.startsWith("https://corrupt.example") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("not a valid vless config".toResponseBody("text/plain".toMediaType()))
                        .build()
                    url.startsWith("https://mirror-cdn.example") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(validUri.toResponseBody("text/plain".toMediaType()))
                        .build()
                    else -> throw IOException("Unknown host")
                }
            })
            .build()

        val manager = SubscriptionSyncManager(httpClient = mockClient, backoffDelaysMs = listOf(1L))
        val prevCfg = sampleCfg("prev_valid", "104.16.213.74")

        val okResult = manager.fetchAndParse(
            endpoints = listOf(
                "https://primary-blocked.example/sub",
                "https://corrupt.example/sub",
                "https://mirror-cdn.example/sub"
            ),
            fallbackConfigs = listOf(prevCfg)
        )
        assertTrue(okResult.success)
        assertFalse(okResult.keptPreviousConfigs)
        assertEquals("https://mirror-cdn.example/sub", okResult.usedEndpoint)
        assertEquals(1, okResult.configs.size)

        // When all endpoints fail or return corrupt payloads, previous configs MUST be preserved untouched
        val failedResult = manager.fetchAndParse(
            endpoints = listOf("https://primary-blocked.example/sub", "https://corrupt.example/sub"),
            fallbackConfigs = listOf(prevCfg)
        )
        assertFalse(failedResult.success)
        assertTrue(failedResult.keptPreviousConfigs)
        assertEquals(listOf(prevCfg), failedResult.configs)
    }
}
