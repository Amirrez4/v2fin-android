package com.smartv2ray.app.domain.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class SpeedMeasurementEngineTest {

    @Test
    fun bytesToMbpsComputesCanonicalMegabitsPerSecond() {
        // 1,000,000 bytes in 1.0 second = 8.0 Mbps
        assertEquals(8.0, SpeedMeasurementEngine.bytesToMbps(1_000_000L, 1_000_000_000L), 1e-6)
        // 1 MiB (1,048,576 bytes) in 1.0 second = 8.388608 Mbps
        assertEquals(8.388608, SpeedMeasurementEngine.bytesToMbps(1_048_576L, 1_000_000_000L), 1e-6)
        assertEquals(0.0, SpeedMeasurementEngine.bytesToMbps(0L, 1_000_000_000L), 1e-6)
        assertEquals(0.0, SpeedMeasurementEngine.bytesToMbps(1_000_000L, 0L), 1e-6)
    }

    @Test
    fun robustThroughputSuppressesBurstOutliers() {
        // One huge 500 Mbps burst spike shouldn't dominate 10 Mbps steady chunks
        val chunks = listOf(10.0, 10.5, 9.8, 10.2, 500.0)
        val robust = SpeedMeasurementEngine.robustThroughputMbps(overallMbps = 12.0, chunkSamplesMbps = chunks)
        assertTrue("Expected robust speed near ~10-12 Mbps, got $robust", robust in 9.5..13.5)
    }

    @Test
    fun rejectsCaptivePortalHtmlPayload() {
        assertFalse(SpeedMeasurementEngine.isValidPayloadContentType("text/html; charset=utf-8"))
        assertTrue(SpeedMeasurementEngine.isValidPayloadContentType("application/octet-stream"))
        assertTrue(SpeedMeasurementEngine.isValidPayloadContentType(null))
    }

    @Test
    fun classifiesNetworkExceptionsAccurately() {
        assertEquals(
            MeasurementErrorCategory.TIMEOUT,
            SpeedMeasurementEngine.classifyThrowable(SocketTimeoutException("read timed out"))
        )
        assertEquals(
            MeasurementErrorCategory.CONNECT_OR_DNS_ERROR,
            SpeedMeasurementEngine.classifyThrowable(UnknownHostException("no route"))
        )
    }
}
