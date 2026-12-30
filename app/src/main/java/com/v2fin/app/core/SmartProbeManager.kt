package com.v2fin.app.core

import android.net.TrafficStats
import com.v2fin.app.domain.probe.CdnHealthTracker
import com.v2fin.app.domain.probe.HysteresisPolicy
import com.v2fin.app.domain.probe.ProbeScoreCalculator
import com.v2fin.app.domain.probe.SpeedMeasurementEngine
import com.v2fin.app.domain.probe.SwitchCandidate
import com.v2fin.app.model.AppSettings
import com.v2fin.app.model.ProxyConfig
import com.v2fin.app.model.ProxyMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class SmartProbeManager(
    private val onLog: (String) -> Unit,
    private val onMetricsUpdated: (Map<String, ProxyMetrics>) -> Unit,
    private val onSwitchProxy: (newConfig: ProxyConfig, metrics: ProxyMetrics, emergency: Boolean) -> Unit,
    private val onRecordTelemetry: (config: ProxyConfig, metrics: ProxyMetrics) -> Unit = { _, _ -> },
    private val onProgress: (stage: String, completed: Int, total: Int) -> Unit = { _, _, _ -> },
    private val isNetworkOnline: () -> Boolean = { true }
) {
    companion object {
        const val URL_204 = "https://cp.cloudflare.com/generate_204"
        const val URL_204_FALLBACK = "https://www.gstatic.com/generate_204"
        const val URL_204_BACKUP = "https://detectportal.firefox.com/canonical.txt"
        private const val URL_SPEED_BASE = "https://speed.cloudflare.com/__down?bytes="
        private const val TOP_CANDIDATES_FOR_SPEED = 6
        const val FAST_CONNECT_TIMEOUT_MS = 4000L
        const val FAST_READ_TIMEOUT_MS = 4000L
        const val FAST_CALL_TIMEOUT_MS = 5500L
    }

    private val probeProxy = Proxy(
        Proxy.Type.SOCKS,
        InetSocketAddress("127.0.0.1", SingBoxConfigGenerator.PROBE_SOCKS_PORT)
    )

    private val fastClient = OkHttpClient.Builder()
        .proxy(probeProxy)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
        .connectTimeout(FAST_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(FAST_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(FAST_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .proxy(probeProxy)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
        .connectTimeout(4000, TimeUnit.MILLISECONDS)
        .readTimeout(5000, TimeUnit.MILLISECONDS)
        .callTimeout(7000, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val speedEngine = SpeedMeasurementEngine()
    private val latestMetrics = ConcurrentHashMap<String, ProxyMetrics>()
    private val recentFailures = ConcurrentHashMap<String, Int>()
    val cdnHealthTracker = CdnHealthTracker()

    suspend fun isActiveServerHealthy(activeTag: String): Boolean = withContext(Dispatchers.IO) {
        if (activeTag.isBlank() || !isNetworkOnline()) return@withContext false
        testSingle204(activeTag) > 0
    }

    suspend fun measureActiveServerDelayMs(activeTag: String): Long = withContext(Dispatchers.IO) {
        if (activeTag.isBlank() || !isNetworkOnline()) return@withContext -1L
        testSingle204(activeTag)
    }

    /**
     * Verifies real end-to-end tunnel connectivity (TCP + TLS + HTTP 204, zero ICMP dependency)
     * before the VPN service may transition from CONNECTING to CONNECTED.
     */
    suspend fun verifyTunnelConnectivity(
        configs: List<ProxyConfig>,
        preferredTag: String,
    ): Pair<ProxyConfig, Long>? = withContext(Dispatchers.IO) {
        if (configs.isEmpty() || !isNetworkOnline()) return@withContext null
        val preferred = configs.find { it.tag == preferredTag }
        val others = configs.filterNot { it.tag == preferredTag }
        val (retiredOthers, activeOthers) = others.partition { isRetiredHttpUpgrade(it) }
        val orderedOthers = cdnHealthTracker.prioritizeConfigs(activeOthers) +
            cdnHealthTracker.prioritizeConfigs(retiredOthers)
        val candidates = (listOfNotNull(preferred) + orderedOthers).take(6)

        for (cfg in candidates) {
            if (!isNetworkOnline()) return@withContext null
            val delayMs = testSingle204(cfg.tag)
            if (delayMs > 0) {
                cdnHealthTracker.recordSuccess(cfg, delayMs)
                clearFailure(cfg.tag)
                val initialMetrics = ProxyMetrics(
                    tag = cfg.tag,
                    ttfbMs = delayMs,
                    stabilityRate = 1.0,
                    score = ProbeScoreCalculator.computeScore(
                        downloadMbps = 1.0,
                        stabilityRate = 1.0,
                        ttfbMs = delayMs,
                        jitterMs = 0.0
                    ),
                    isAlive = true,
                    lastTestedAt = System.currentTimeMillis(),
                    confidence = 0.5
                )
                latestMetrics[cfg.tag] = initialMetrics
                onMetricsUpdated(latestMetrics.toMap())
                return@withContext cfg to delayMs
            } else {
                cdnHealthTracker.recordFailure(cfg)
                recordFailure(cfg.tag)
            }
        }
        null
    }

    private suspend fun measureCurrentDeviceRxKBps(): Long = withContext(Dispatchers.IO) {
        val rx1 = TrafficStats.getTotalRxBytes()
        if (rx1 == TrafficStats.UNSUPPORTED.toLong()) return@withContext 0L
        delay(1500)
        val rx2 = TrafficStats.getTotalRxBytes()
        ((rx2 - rx1).coerceAtLeast(0L) / 1024L) * 1000L / 1500L
    }

    suspend fun runFullSmartCycle(
        configs: List<ProxyConfig>,
        currentActiveTag: String,
        settings: AppSettings,
        forceFullTest: Boolean = false,
        activeServerSinceMs: Long = 0L,
        manualOverrideActive: Boolean = false
    ) = withContext(Dispatchers.IO) {
        if (configs.isEmpty()) return@withContext
        if (!isNetworkOnline()) {
            onLog("شبکه آفلاین است؛ تست سرورها و ثبت تله‌متری انجام نشد.")
            return@withContext
        }

        val dwellMs = (settings.minDwellTimeSeconds.coerceIn(0, 600)) * 1000L
        val hysteresisPolicy = HysteresisPolicy(minDwellTimeMs = dwellMs)
        val payloadBytes = settings.speedTestPayloadBytes.coerceIn(262_144, 4_194_304)

        try {
            var activeTagNow = currentActiveTag
            var activeSinceNow = activeServerSinceMs
            val currentConfig = configs.find { it.tag == activeTagNow }
            var currentAlive = false
            if (currentConfig != null) {
                val curTtfb = testSingle204(currentConfig.tag)
                currentAlive = curTtfb > 0
                if (!currentAlive) {
                    recordFailure(currentConfig.tag)
                    onLog("کانفیگ فعلی (${currentConfig.name}) پاسخ نداد؛ شروع جستجوی اضطراری...")
                } else {
                    clearFailure(currentConfig.tag)
                }
            }

            if (!forceFullTest && currentAlive && settings.trafficAwareEnabled) {
                val currentTrafficKBps = measureCurrentDeviceRxKBps()
                if (currentTrafficKBps > settings.trafficThresholdKBps) {
                    onLog("ترافیک فعال کاربر (${currentTrafficKBps} KB/s) تشخیص داده شد؛ تست دانلود به تعویق افتاد.")
                    return@withContext
                }
            }

            onLog("مرحله ۱: بررسی سلامت و تأخیر واقعی ${configs.size} کانفیگ...")
            onProgress("بررسی سلامت ${configs.size} کانفیگ...", 0, configs.size)
            val stage1Survivors = mutableListOf<Pair<ProxyConfig, Long>>()

            val prioritized = cdnHealthTracker.prioritizeConfigs(configs)
            for ((index, cfg) in prioritized.withIndex()) {
                if (!isNetworkOnline()) {
                    onLog("اتصال شبکه در حین تست قطع شد؛ ادامه تست متوقف شد.")
                    return@withContext
                }
                val ttfb = testSingle204(cfg.tag)
                if (ttfb > 0) {
                    cdnHealthTracker.recordSuccess(cfg, ttfb)
                    stage1Survivors.add(cfg to ttfb)
                } else if (isNetworkOnline()) {
                    cdnHealthTracker.recordFailure(cfg)
                    recordFailure(cfg.tag)
                    val deadMetrics = ProxyMetrics(
                        tag = cfg.tag,
                        isAlive = false,
                        lastTestedAt = System.currentTimeMillis(),
                        confidence = 0.0,
                        errorCategory = "HEALTH_204_FAILED"
                    )
                    latestMetrics[cfg.tag] = deadMetrics
                    onRecordTelemetry(cfg, deadMetrics)
                }
                onProgress("بررسی سلامت (${index + 1}/${configs.size})", index + 1, configs.size)
            }

            if (stage1Survivors.isEmpty()) {
                onLog("هیچ کانفیگ فعالی در این دور پاسخ نداد.")
                onMetricsUpdated(latestMetrics.toMap())
                return@withContext
            }

            val sortedSurvivors = stage1Survivors.sortedBy { it.second }
            val topCandidates = mutableListOf<ProxyConfig>()
            if (currentConfig != null && currentAlive) {
                topCandidates.add(currentConfig)
            }
            val speedTestLimit = if (forceFullTest) 20 else TOP_CANDIDATES_FOR_SPEED
            for ((cfg, _) in sortedSurvivors) {
                if (topCandidates.size >= speedTestLimit) break
                if (topCandidates.none { it.tag == cfg.tag }) {
                    topCandidates.add(cfg)
                }
            }

            onLog("مرحله ۲ و ۳: تست سرعت دانلود (Mbps) و پایداری روی ${topCandidates.size} کانفیگ برتر (از ${stage1Survivors.size} سالم)...")
            onProgress("تست سرعت روی ${topCandidates.size} سرور برتر...", 0, topCandidates.size)

            var currentBestMetrics: ProxyMetrics? = if (currentAlive) latestMetrics[activeTagNow] else null
            var switchedCount = 0
            var anyWorkingInStage2 = false

            for ((idx, cfg) in topCandidates.withIndex()) {
                val (speedMbps, payloadValid) = testRealDownloadMbps(cfg.tag, payloadBytes)
                val (stability, avgTtfb, jitter, validStabilitySamples) = testStabilityAndJitter(cfg.tag)

                val score = ProbeScoreCalculator.computeScore(
                    downloadMbps = speedMbps,
                    stabilityRate = stability,
                    ttfbMs = avgTtfb,
                    jitterMs = jitter
                )
                val confidence = ProbeScoreCalculator.computeConfidence(
                    validSampleCount = validStabilitySamples,
                    payloadValidated = payloadValid,
                    stabilityRate = stability
                )

                val isAlive = payloadValid && stability > 0.0 && speedMbps > 0.05
                if (isAlive) clearFailure(cfg.tag) else recordFailure(cfg.tag)

                val metrics = ProxyMetrics(
                    tag = cfg.tag,
                    ttfbMs = avgTtfb,
                    downloadMbps = speedMbps,
                    stabilityRate = stability,
                    jitterMs = jitter,
                    score = score,
                    isAlive = isAlive,
                    lastTestedAt = System.currentTimeMillis(),
                    confidence = confidence,
                    errorCategory = if (isAlive) "" else "DOWNLOAD_OR_STABILITY_FAILED"
                )
                latestMetrics[cfg.tag] = metrics
                if (isAlive || isNetworkOnline()) {
                    onRecordTelemetry(cfg, metrics)
                }
                onMetricsUpdated(latestMetrics.toMap())
                onProgress("تست سرعت (${idx + 1}/${topCandidates.size}): ${cfg.name}", idx + 1, topCandidates.size)

                if (!metrics.isAlive) {
                    onLog("نتیجه ${cfg.name}: ناموفق در دانلود واقعی")
                    if (cfg.tag == activeTagNow) {
                        currentAlive = false
                        currentBestMetrics = null
                    }
                    delay(120)
                    continue
                }

                anyWorkingInStage2 = true
                val sStr = String.format(Locale.US, "%.2f", speedMbps)
                val stStr = (stability * 100).toInt()
                onLog("نتیجه ${cfg.name}: $sStr Mbps | پایداری $stStr% | ${avgTtfb}ms")

                if (cfg.tag == activeTagNow && currentAlive) {
                    currentBestMetrics = metrics
                } else {
                    val currentCandidate = if (currentAlive && currentBestMetrics != null) {
                        SwitchCandidate(
                            tag = activeTagNow,
                            score = currentBestMetrics.score,
                            isAlive = true,
                            confidence = currentBestMetrics.confidence.coerceAtLeast(0.5),
                            validSamples = 3,
                            recentFailures = recentFailures[activeTagNow] ?: 0
                        )
                    } else null

                    val newCandidate = SwitchCandidate(
                        tag = cfg.tag,
                        score = score,
                        isAlive = true,
                        confidence = confidence,
                        validSamples = validStabilitySamples,
                        recentFailures = recentFailures[cfg.tag] ?: 0
                    )

                    val forceBetter = forceFullTest && (
                        !currentAlive || currentBestMetrics == null || score > currentBestMetrics.score
                    )
                    val decision = if (forceBetter) {
                        null
                    } else {
                        hysteresisPolicy.evaluate(
                            current = currentCandidate,
                            candidate = newCandidate,
                            hysteresisMargin = settings.hysteresisMargin,
                            activeServerSinceMs = activeSinceNow,
                            nowMs = System.currentTimeMillis(),
                            manualOverrideActive = manualOverrideActive,
                            allowAutoOptimizeOnManual = settings.allowAutoOptimizeOnManual
                        )
                    }

                    if (forceBetter || decision?.shouldSwitch == true) {
                        currentAlive = true
                        activeTagNow = cfg.tag
                        activeSinceNow = System.currentTimeMillis()
                        currentBestMetrics = metrics
                        switchedCount++
                        val isEmergency = decision?.isEmergency == true || !currentAlive
                        if (forceBetter) {
                            onLog("انتخاب سریع‌ترین سرور در تست دستی: ${cfg.name} ($sStr Mbps | پایداری $stStr% | ${avgTtfb}ms)")
                        } else if (decision?.isEmergency == true) {
                            onLog("اتصال اضطراری به سرور سالم تاییدشده: ${cfg.name} ($sStr Mbps | پایداری $stStr%)")
                        } else {
                            onLog("ارتقای هوشمند به ${cfg.name} ($sStr Mbps | پایداری $stStr%) — ${decision?.reason.orEmpty()}")
                        }
                        onSwitchProxy(cfg, metrics, isEmergency)
                    }
                }

                delay(120)
            }

            if (!anyWorkingInStage2) {
                onLog("تست سرعت دانلود روی کاندیداها ناموفق بود.")
            } else if (switchedCount == 0) {
                val activeCfgName = configs.find { it.tag == activeTagNow }?.name ?: activeTagNow
                val curSpeed = String.format(Locale.US, "%.2f", latestMetrics[activeTagNow]?.downloadMbps ?: 0.0)
                onLog("پایان تست: سرور فعلی ($activeCfgName با سرعت $curSpeed Mbps) حفظ شد.")
            } else {
                val activeCfgName = configs.find { it.tag == activeTagNow }?.name ?: activeTagNow
                val curSpeed = String.format(Locale.US, "%.2f", latestMetrics[activeTagNow]?.downloadMbps ?: 0.0)
                onLog("پایان تست: سرور نهایی انتخاب‌شده $activeCfgName ($curSpeed Mbps).")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onLog("خطا در چرخه تست هوشمند: ${LogRedactor.redact(e.message.orEmpty())}")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun isRetiredHttpUpgrade(cfg: ProxyConfig): Boolean {
        val transport = cfg.singBoxOutboundJson["transport"] as? Map<String, Any>
        val type = (transport?.get("type") as? String)?.lowercase().orEmpty()
        return type == "httpupgrade" || cfg.name.contains("httpupgrade", ignoreCase = true)
    }

    private fun recordFailure(tag: String) {
        recentFailures[tag] = ((recentFailures[tag] ?: 0) + 1).coerceAtMost(10)
    }

    private fun clearFailure(tag: String) {
        recentFailures[tag] = 0
    }

    private fun testSingle204(proxyTag: String): Long {
        if (!ClashApiClient.selectProxy(SingBoxConfigGenerator.PROBE_SELECTOR_TAG, proxyTag)) {
            return -1L
        }
        fastClient.connectionPool.evictAll()
        val primary = execute204Request(URL_204)
        if (primary.latencyMs > 0) return primary.latencyMs
        if (primary.localRefused) return -1L
        val fallback = execute204Request(URL_204_FALLBACK)
        if (fallback.latencyMs > 0) return fallback.latencyMs
        if (fallback.localRefused) return -1L
        return execute204Request(URL_204_BACKUP).latencyMs
    }

    private data class Probe204Result(val latencyMs: Long, val localRefused: Boolean = false)

    private fun execute204Request(url: String): Probe204Result {
        return try {
            val startNs = System.nanoTime()
            val req = Request.Builder()
                .url(url)
                .header("Connection", "close")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (resp.code in 200..299) {
                    Probe204Result(
                        latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)
                    )
                } else {
                    Probe204Result(latencyMs = -1L)
                }
            }
        } catch (ce: ConnectException) {
            val refused = ce.message?.contains("Connection refused", ignoreCase = true) == true
            Probe204Result(latencyMs = -1L, localRefused = refused)
        } catch (_: Exception) {
            Probe204Result(latencyMs = -1L)
        }
    }

    /**
     * Measures real download throughput in canonical Mbps (bytes * 8 / sec / 1_000_000)
     * using monotonic System.nanoTime() and payload validation.
     */
    private fun testRealDownloadMbps(proxyTag: String, targetBytes: Int): Pair<Double, Boolean> {
        val result = speedEngine.measureThroughProxy(
            client = downloadClient,
            proxyTag = proxyTag,
            targetBytes = targetBytes
        )
        return result.downloadMbps to result.payloadValidated
    }

    private data class StabilityResult(
        val stability: Double,
        val avgTtfbMs: Long,
        val jitterMs: Double,
        val validSamples: Int
    )

    private suspend fun testStabilityAndJitter(proxyTag: String): StabilityResult {
        val attempts = 3
        val delays = mutableListOf<Long>()
        repeat(attempts) { i ->
            val ms = testSingle204(proxyTag)
            if (ms > 0) delays.add(ms)
            if (i < attempts - 1) delay(160)
        }
        if (delays.isEmpty()) return StabilityResult(0.0, 9999L, 999.0, 0)

        val stability = delays.size.toDouble() / attempts.toDouble()
        val avg = delays.average()
        val variance = delays.map { (it - avg) * (it - avg) }.average()
        val jitter = sqrt(variance)
        return StabilityResult(stability, avg.toLong(), jitter, delays.size)
    }
}
