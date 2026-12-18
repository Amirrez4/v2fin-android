package com.smartv2ray.app.worker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.smartv2ray.app.core.ClashApiClient
import com.smartv2ray.app.core.SingBoxConfigGenerator
import com.smartv2ray.app.data.AppRepository
import com.smartv2ray.app.data.TelemetryRepository
import com.smartv2ray.app.domain.network.NetworkContextProvider
import com.smartv2ray.app.domain.probe.ProbeOrchestrator
import com.smartv2ray.app.domain.probe.ProbePriority
import com.smartv2ray.app.domain.probe.ProbeScoreCalculator
import com.smartv2ray.app.domain.probe.ProbeSource
import com.smartv2ray.app.model.NetworkType as AppNetworkType
import com.smartv2ray.app.model.ProxyConfig
import com.smartv2ray.app.model.ProxyMetrics
import com.smartv2ray.app.notification.SmartAlertType
import com.smartv2ray.app.notification.SmartNotificationManager
import com.smartv2ray.app.service.SingBoxProcessManager
import com.smartv2ray.app.service.SmartVpnService
import com.smartv2ray.app.service.XraySidecarManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Reliable, single-flight, battery-friendly background probe worker.
 * Coordinated through ProbeOrchestrator and SingBoxProcessManager on isolated ports (10819/9099)
 * so it NEVER interferes with or terminates the primary VPN process.
 */
class BackgroundProbeWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val UNIQUE_PERIODIC_WORK = "smart_v2ray_bg_probe_periodic"
        private const val UNIQUE_MANUAL_WORK = "smart_v2ray_bg_probe_manual"
        private const val URL_204 = "https://cp.cloudflare.com/generate_204"
        private const val URL_204_FALLBACK = "https://www.gstatic.com/generate_204"
        private const val URL_SPEED_256KB = "https://speed.cloudflare.com/__down?bytes=262144"
        private const val TOP_BG_CANDIDATES = 4
        private const val MAX_RETRY_ATTEMPTS = 2
        const val BG_CONNECT_TIMEOUT_MS = 3500L
        const val BG_READ_TIMEOUT_MS = 3500L
        const val BG_CALL_TIMEOUT_MS = 4500L

        fun schedule(context: Context, enabled: Boolean, intervalMinutes: Int) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
                return
            }
            val safeMinutes = intervalMinutes.coerceAtLeast(15).toLong()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<BackgroundProbeWorker>(
                safeMinutes, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun runOnceNow(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<BackgroundProbeWorker>()
                .setConstraints(constraints)
                .build()
            // Single-flight unique work prevents multiple manual requests from spawning concurrent processes
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_MANUAL_WORK,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancelPendingWhenVpnStarts(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(UNIQUE_MANUAL_WORK)
            ProbeOrchestrator.shared.cancelLowerPriorityProbes(ProbePriority.FOREGROUND_OPTIMIZATION)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (isPrimaryVpnActive()) {
            return@withContext Result.success()
        }

        val repo = AppRepository(applicationContext)
        val configs = repo.loadConfigs()
        if (configs.isEmpty()) return@withContext Result.success()

        val singBoxBin = File(applicationContext.applicationInfo.nativeLibraryDir, "libsingbox.so")
        if (!singBoxBin.exists()) {
            // Permanent binary missing error: do not retry indefinitely
            return@withContext Result.failure()
        }

        val outcome = try {
            ProbeOrchestrator.shared.runCoordinated(
                priority = ProbePriority.BACKGROUND_TELEMETRY,
                source = ProbeSource.BACKGROUND_WORKER
            ) { _ ->
                executeIsolatedBackgroundProbe(configs, singBoxBin)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return@withContext if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }

        outcome.value ?: Result.success()
    }

    private fun isPrimaryVpnActive(): Boolean {
        val state = SmartVpnService.status.value
        return state.isConnected || state.isConnecting
    }

    private fun isUnderlyingNetworkOnline(): Boolean {
        return try {
            val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val hasNonVpnInternet = cm.allNetworks.any { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@any false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
            if (hasNonVpnInternet) return true
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
            activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun executeIsolatedBackgroundProbe(
        configs: List<ProxyConfig>,
        singBoxBin: File
    ): Result = withContext(Dispatchers.IO) {
        if (isPrimaryVpnActive()) return@withContext Result.success()

        val telemetry = TelemetryRepository(applicationContext)
        val settings = AppRepository(applicationContext).loadSettings()
        val netCtx = NetworkContextProvider(applicationContext).getCurrentContext(
            optInPublicIpLookup = settings.optInPublicIpIspLookup,
            isVpnActive = false
        )
        if (netCtx.networkType == AppNetworkType.OFFLINE || !isUnderlyingNetworkOnline()) {
            return@withContext Result.success()
        }

        val xraySidecar = XraySidecarManager(instanceName = "bg-xray")
        val xrayBin = File(applicationContext.applicationInfo.nativeLibraryDir, "libxray.so")
        val xrayConfigFile = File(applicationContext.filesDir, "xray_bg_sidecar.json")

        val processManager = SingBoxProcessManager(
            instanceName = "bg-probe",
            clashApiPort = SingBoxConfigGenerator.BG_CLASH_API_PORT
        )

        try {
            val xrayResult = xraySidecar.startIfNeeded(
                binaryFile = xrayBin,
                workingDir = applicationContext.filesDir,
                configFile = xrayConfigFile,
                configs = configs,
                basePort = XraySidecarManager.BG_BASE_PORT,
                startupTimeoutMs = 5_000L
            )
            // Graceful fallback when libxray.so is absent: omit xhttp from sing-box if other protocols exist
            val resolvedXhttpPorts = if (xrayResult.success) xrayResult.portMap else emptyMap()
            val configsToProbe = if (resolvedXhttpPorts.isEmpty()) {
                configs.filterNot { XraySidecarManager.isXhttpConfig(it) }
            } else {
                configs
            }
            if (configsToProbe.isEmpty()) {
                return@withContext Result.success()
            }

            val configFile = File(applicationContext.filesDir, "singbox_bg_probe.json")
            val configJson = SingBoxConfigGenerator.generateProbeOnlyConfigJson(
                configs = configsToProbe,
                probePort = SingBoxConfigGenerator.BG_PROBE_SOCKS_PORT,
                clashApiPort = SingBoxConfigGenerator.BG_CLASH_API_PORT,
                xhttpBasePort = XraySidecarManager.BG_BASE_PORT,
                xhttpPortMap = resolvedXhttpPorts
            )

            val startResult = processManager.start(
                binaryFile = singBoxBin,
                workingDir = applicationContext.filesDir,
                configFile = configFile,
                configJson = configJson,
                startupTimeoutMs = 5_000L
            )

            if (!startResult.success) {
                return@withContext if (startResult.isPermanentConfigError || runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                    Result.failure()
                } else {
                    Result.retry()
                }
            }

            val bgProxy = Proxy(
                Proxy.Type.SOCKS,
                InetSocketAddress("127.0.0.1", SingBoxConfigGenerator.BG_PROBE_SOCKS_PORT)
            )
            val fastClient = OkHttpClient.Builder()
                .proxy(bgProxy)
                .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                .connectTimeout(BG_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(BG_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(BG_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()

            val dlClient = OkHttpClient.Builder()
                .proxy(bgProxy)
                .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                .connectTimeout(BG_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(4500, TimeUnit.MILLISECONDS)
                .callTimeout(6000, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()

            val survivors = mutableListOf<Pair<ProxyConfig, Long>>()
            for (cfg in configsToProbe) {
                ensureActive()
                if (isPrimaryVpnActive() || !processManager.isRunning() || !isUnderlyingNetworkOnline()) {
                    return@withContext Result.success()
                }
                val ms = test204(fastClient, cfg.tag)
                if (ms > 0) {
                    survivors.add(cfg to ms)
                } else if (isUnderlyingNetworkOnline()) {
                    telemetry.recordSample(
                        config = cfg,
                        metrics = ProxyMetrics(
                            tag = cfg.tag,
                            isAlive = false,
                            lastTestedAt = System.currentTimeMillis(),
                            errorCategory = "HEALTH_204_FAILED"
                        ),
                        source = "background",
                        networkTypeOverride = netCtx.networkType.label,
                        operatorName = netCtx.operatorName,
                        operatorNormalized = netCtx.operatorNormalized,
                        mccMnc = netCtx.mccMnc,
                        ispName = netCtx.ispName,
                        ispAsn = netCtx.ispAsn,
                        networkProfileId = netCtx.networkProfileId,
                        isMetered = netCtx.isMetered,
                        isRoaming = netCtx.isRoaming
                    )
                }
            }

            val top = survivors.sortedBy { it.second }.take(TOP_BG_CANDIDATES)
            for ((cfg, initialMs) in top) {
                ensureActive()
                if (isPrimaryVpnActive() || !processManager.isRunning() || !isUnderlyingNetworkOnline()) {
                    return@withContext Result.success()
                }
                val speedMbps = testDownload256KBMbps(dlClient, cfg.tag)
                val secondMs = test204(fastClient, cfg.tag)
                val delays = listOf(initialMs, secondMs).filter { it > 0 }
                val stability = delays.size / 2.0
                val avgTtfb = if (delays.isNotEmpty()) delays.average().toLong() else 9999L
                val jitter = if (delays.size >= 2) {
                    val avg = delays.average()
                    sqrt(delays.map { (it - avg) * (it - avg) }.average())
                } else 0.0

                val alive = stability > 0.0 && speedMbps > 0.08
                val score = if (alive) {
                    ProbeScoreCalculator.computeScore(speedMbps, stability, avgTtfb, jitter)
                } else 0.0

                if (alive || isUnderlyingNetworkOnline()) {
                    telemetry.recordSample(
                        config = cfg,
                        metrics = ProxyMetrics(
                            tag = cfg.tag,
                            ttfbMs = avgTtfb,
                            downloadMbps = speedMbps,
                            stabilityRate = stability,
                            jitterMs = jitter,
                            score = score,
                            isAlive = alive,
                            lastTestedAt = System.currentTimeMillis(),
                            errorCategory = if (alive) "" else "DOWNLOAD_OR_STABILITY_FAILED"
                        ),
                        source = "background",
                        networkTypeOverride = netCtx.networkType.label,
                        operatorName = netCtx.operatorName,
                        operatorNormalized = netCtx.operatorNormalized,
                        mccMnc = netCtx.mccMnc,
                        ispName = netCtx.ispName,
                        ispAsn = netCtx.ispAsn,
                        networkProfileId = netCtx.networkProfileId,
                        isMetered = netCtx.isMetered,
                        isRoaming = netCtx.isRoaming
                    )
                }
            }

            telemetry.markBackgroundProbeCompleted()
            SmartNotificationManager(applicationContext).notifyEvent(
                type = SmartAlertType.BACKGROUND_PROBE_DONE,
                title = "تست پس‌زمینه تکمیل شد",
                body = "تست سبک روی ${netCtx.displayLabel()} انجام و ثبت شد.",
                settings = settings
            )
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        } finally {
            processManager.stopBlocking(gracefulTimeoutMs = 1_000L)
            xraySidecar.stopBlocking(gracefulTimeoutMs = 800L)
        }
    }

    private fun test204(client: OkHttpClient, proxyTag: String): Long {
        if (!ClashApiClient.selectProxy(
                SingBoxConfigGenerator.PROBE_SELECTOR_TAG,
                proxyTag,
                SingBoxConfigGenerator.BG_CLASH_API_PORT
            )
        ) return -1L
        client.connectionPool.evictAll()
        val (primaryMs, localRefused) = execute204(client, URL_204)
        if (primaryMs > 0) return primaryMs
        if (localRefused) return -1L
        return execute204(client, URL_204_FALLBACK).first
    }

    private fun execute204(client: OkHttpClient, url: String): Pair<Long, Boolean> {
        return try {
            val start = System.nanoTime()
            val req = Request.Builder().url(url).header("Connection", "close").get().build()
            client.newCall(req).execute().use { resp ->
                if (resp.code in 200..299) {
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start).coerceAtLeast(1L) to false
                } else -1L to false
            }
        } catch (ce: ConnectException) {
            val refused = ce.message?.contains("Connection refused", ignoreCase = true) == true
            -1L to refused
        } catch (_: Exception) {
            -1L to false
        }
    }

    /**
     * Canonical Mbps = bytes * 8 / elapsedSeconds / 1_000_000.
     */
    private fun testDownload256KBMbps(client: OkHttpClient, proxyTag: String): Double {
        if (!ClashApiClient.selectProxy(
                SingBoxConfigGenerator.PROBE_SELECTOR_TAG,
                proxyTag,
                SingBoxConfigGenerator.BG_CLASH_API_PORT
            )
        ) return 0.0
        client.connectionPool.evictAll()
        return try {
            val req = Request.Builder().url(URL_SPEED_256KB).header("Connection", "close").get().build()
            val start = System.nanoTime()
            var total = 0L
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return 0.0
                val stream = resp.body?.byteStream() ?: return 0.0
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val r = stream.read(buf)
                    if (r == -1) break
                    total += r
                }
            }
            val sec = (System.nanoTime() - start) / 1_000_000_000.0
            if (sec <= 0.02 || total < 16_384) return 0.0
            (total * 8.0) / sec / 1_000_000.0
        } catch (_: Exception) {
            0.0
        }
    }
}
