package com.smartv2ray.app.domain.probe

import com.smartv2ray.app.core.ClashApiClient
import com.smartv2ray.app.core.SingBoxConfigGenerator
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

enum class MeasurementErrorCategory {
    NONE,
    SELECTOR_FAILED,
    TIMEOUT,
    CONNECT_OR_DNS_ERROR,
    HTTP_ERROR,
    CAPTIVE_PORTAL_OR_INVALID_PAYLOAD,
    INSUFFICIENT_BYTES,
    IO_ERROR
}

data class SpeedMeasurementResult(
    val downloadMbps: Double,
    val totalBytes: Long,
    val elapsedMs: Long,
    val payloadValidated: Boolean,
    val errorCategory: MeasurementErrorCategory = MeasurementErrorCategory.NONE,
    val chunkSamplesMbps: List<Double> = emptyList()
)

/**
 * Accurate throughput measurement engine using canonical Mbps (bytes * 8 / sec / 1_000_000),
 * monotonic System.nanoTime() timing, payload validation, outlier-resistant trimmed median
 * chunk estimation, and structured error classification.
 */
class SpeedMeasurementEngine(
    private val speedEndpointBaseUrl: String = "https://speed.cloudflare.com/__down?bytes=",
    private val minValidBytes: Long = 16_384L,
    private val chunkWindowBytes: Long = 65_536L
) {
    companion object {
        const val PAYLOAD_256KB = 262_144
        const val PAYLOAD_512KB = 524_288
        const val PAYLOAD_1MB = 1_048_576
        const val PAYLOAD_2MB = 2_097_152

        /**
         * Pure canonical throughput calculation: Megabits per second (Mbps).
         */
        fun bytesToMbps(bytes: Long, elapsedNs: Long): Double {
            if (bytes <= 0L || elapsedNs <= 0L) return 0.0
            val elapsedSec = elapsedNs / 1_000_000_000.0
            if (elapsedSec <= 1e-6) return 0.0
            return (bytes * 8.0) / elapsedSec / 1_000_000.0
        }

        /**
         * Computes an outlier-resistant median estimator from time-sliced chunk throughput samples.
         * Falls back to overall average Mbps when fewer than 3 chunks are observed.
         */
        fun robustThroughputMbps(overallMbps: Double, chunkSamplesMbps: List<Double>): Double {
            val valid = chunkSamplesMbps.filter { it.isFinite() && it > 0.0 }.sorted()
            if (valid.size < 3) return overallMbps.coerceAtLeast(0.0)
            // Trim single highest & lowest spike when >= 5 chunks, then blend median with overall
            val trimmed = if (valid.size >= 5) valid.subList(1, valid.size - 1) else valid
            val median = if (trimmed.size % 2 == 1) {
                trimmed[trimmed.size / 2]
            } else {
                (trimmed[trimmed.size / 2 - 1] + trimmed[trimmed.size / 2]) / 2.0
            }
            return (0.65 * median + 0.35 * overallMbps).coerceAtLeast(0.0)
        }

        fun classifyThrowable(t: Throwable): MeasurementErrorCategory = when (t) {
            is SocketTimeoutException, is InterruptedIOException -> MeasurementErrorCategory.TIMEOUT
            is UnknownHostException, is ConnectException -> MeasurementErrorCategory.CONNECT_OR_DNS_ERROR
            else -> MeasurementErrorCategory.IO_ERROR
        }

        fun isValidPayloadContentType(contentType: String?): Boolean {
            if (contentType.isNullOrBlank()) return true
            return !contentType.contains("text/html", ignoreCase = true)
        }
    }

    fun measureThroughProxy(
        client: OkHttpClient,
        proxyTag: String,
        targetBytes: Int = PAYLOAD_1MB,
        selectorTag: String = SingBoxConfigGenerator.PROBE_SELECTOR_TAG,
        clashApiPort: Int = SingBoxConfigGenerator.CLASH_API_PORT
    ): SpeedMeasurementResult {
        if (!ClashApiClient.selectProxy(selectorTag, proxyTag, apiPort = clashApiPort)) {
            return SpeedMeasurementResult(
                downloadMbps = 0.0,
                totalBytes = 0L,
                elapsedMs = 0L,
                payloadValidated = false,
                errorCategory = MeasurementErrorCategory.SELECTOR_FAILED
            )
        }
        client.connectionPool.evictAll()

        val clampedBytes = targetBytes.coerceIn(PAYLOAD_256KB, PAYLOAD_2MB * 2)
        val req = Request.Builder()
            .url("$speedEndpointBaseUrl$clampedBytes")
            .header("Connection", "close")
            .get()
            .build()

        val startNs = System.nanoTime()
        var totalBytes = 0L
        val chunkSamples = mutableListOf<Double>()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return SpeedMeasurementResult(
                        downloadMbps = 0.0,
                        totalBytes = 0L,
                        elapsedMs = (System.nanoTime() - startNs) / 1_000_000L,
                        payloadValidated = false,
                        errorCategory = MeasurementErrorCategory.HTTP_ERROR
                    )
                }
                if (!isValidPayloadContentType(resp.header("Content-Type"))) {
                    return SpeedMeasurementResult(
                        downloadMbps = 0.0,
                        totalBytes = 0L,
                        elapsedMs = (System.nanoTime() - startNs) / 1_000_000L,
                        payloadValidated = false,
                        errorCategory = MeasurementErrorCategory.CAPTIVE_PORTAL_OR_INVALID_PAYLOAD
                    )
                }

                val stream = resp.body?.byteStream() ?: return SpeedMeasurementResult(
                    downloadMbps = 0.0,
                    totalBytes = 0L,
                    elapsedMs = (System.nanoTime() - startNs) / 1_000_000L,
                    payloadValidated = false,
                    errorCategory = MeasurementErrorCategory.INSUFFICIENT_BYTES
                )

                val buffer = ByteArray(16 * 1024)
                var chunkBytes = 0L
                var chunkStartNs = System.nanoTime()

                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    totalBytes += read
                    chunkBytes += read
                    if (chunkBytes >= chunkWindowBytes) {
                        val nowNs = System.nanoTime()
                        val chunkMbps = bytesToMbps(chunkBytes, nowNs - chunkStartNs)
                        if (chunkMbps > 0.0) chunkSamples.add(chunkMbps)
                        chunkBytes = 0L
                        chunkStartNs = nowNs
                    }
                }
            }

            val elapsedNs = System.nanoTime() - startNs
            val elapsedMs = elapsedNs / 1_000_000L
            if (totalBytes < minValidBytes || elapsedNs <= 10_000_000L) {
                return SpeedMeasurementResult(
                    downloadMbps = 0.0,
                    totalBytes = totalBytes,
                    elapsedMs = elapsedMs,
                    payloadValidated = false,
                    errorCategory = MeasurementErrorCategory.INSUFFICIENT_BYTES
                )
            }

            val overallMbps = bytesToMbps(totalBytes, elapsedNs)
            val robustMbps = robustThroughputMbps(overallMbps, chunkSamples)
            SpeedMeasurementResult(
                downloadMbps = robustMbps,
                totalBytes = totalBytes,
                elapsedMs = elapsedMs,
                payloadValidated = true,
                errorCategory = MeasurementErrorCategory.NONE,
                chunkSamplesMbps = chunkSamples
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SpeedMeasurementResult(
                downloadMbps = 0.0,
                totalBytes = totalBytes,
                elapsedMs = (System.nanoTime() - startNs) / 1_000_000L,
                payloadValidated = false,
                errorCategory = classifyThrowable(t)
            )
        }
    }
}
