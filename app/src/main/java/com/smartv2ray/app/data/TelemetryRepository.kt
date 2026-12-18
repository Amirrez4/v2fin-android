package com.smartv2ray.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.smartv2ray.app.data.local.LegacyCsvImporter
import com.smartv2ray.app.data.local.ProbeSampleEntity
import com.smartv2ray.app.data.local.SmartV2RayDatabase
import com.smartv2ray.app.domain.network.NetworkContextProvider
import com.smartv2ray.app.model.ProtocolSummary
import com.smartv2ray.app.model.ProxyConfig
import com.smartv2ray.app.model.ProxyMetrics
import com.smartv2ray.app.model.TelemetrySnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.exp

/**
 * Room-backed persistent telemetry repository & historical predictor.
 *
 * - Stores all probe samples in SQLite via Room (`probe_samples`) in canonical Mbps.
 * - Automatically performs one-time idempotent migration from legacy CSV (converting MiB/s -> Mbps)
 *   while preserving the original legacy CSV file on disk.
 * - Preserves full CSV export compatibility (`getCsvFile()` / `exportCsvFromRoom()`).
 */
class TelemetryRepository(
    private val context: Context,
    private val db: SmartV2RayDatabase = SmartV2RayDatabase.getInstance(context)
) {

    companion object {
        private const val CSV_HEADER =
            "timestamp_iso,epoch_ms,hour,source,network_type,operator,isp,config_tag,config_name,protocol,transport,security,server,port,alive,ttfb_ms,download_mbps,stability_pct,jitter_ms,score,confidence"
        private const val MAX_DB_ROWS = 15_000
        private const val RETENTION_DAYS = 90L
        private const val PREF_CSV_MIGRATED = "legacy_csv_migrated_v1"
        private val migrationLock = Any()
    }

    private val prefs = context.getSharedPreferences("smart_v2ray_telemetry", Context.MODE_PRIVATE)
    private val telemetryDir: File = File(context.filesDir, "telemetry").apply { mkdirs() }
    private val legacyCsvFile: File = File(telemetryDir, "smartv2ray_telemetry.csv")
    private val exportCsvFile: File = File(telemetryDir, "smartv2ray_telemetry_export.csv")
    private val dao = db.probeSampleDao()

    suspend fun ensureLegacyCsvMigrated(): LegacyCsvImporter.ImportReport = withContext(Dispatchers.IO) {
        if (prefs.getBoolean(PREF_CSV_MIGRATED, false)) {
            return@withContext LegacyCsvImporter.ImportReport(0, 0, 0, 0)
        }
        val report = LegacyCsvImporter.importFromCsv(legacyCsvFile, dao, convertLegacyMibToMbps = true)
        prefs.edit().putBoolean(PREF_CSV_MIGRATED, true).apply()
        report
    }

    /**
     * Generates a fresh canonical-Mbps CSV export from Room for sharing/analysis.
     * Kept compatible with existing UI Share button (`getCsvFile()`).
     */
    fun getCsvFile(): File {
        return runBlocking(Dispatchers.IO) {
            exportCsvFromRoom()
        }
    }

    suspend fun exportCsvFromRoom(): File = withContext(Dispatchers.IO) {
        ensureLegacyCsvMigrated()
        val samples = dao.getAllAscending()
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.appendLine(CSV_HEADER)
        for (s in samples) {
            val row = listOf(
                fmt.format(Date(s.epochMs)),
                s.epochMs.toString(),
                s.hourOfDay.toString(),
                csvEscape(s.source),
                csvEscape(s.networkType),
                csvEscape(s.operatorNormalized),
                csvEscape(s.ispName),
                csvEscape(s.configTag),
                csvEscape(s.configName),
                csvEscape(s.protocol),
                csvEscape(s.transport),
                csvEscape(s.security),
                csvEscape(s.server),
                s.port.toString(),
                if (s.alive) "1" else "0",
                s.ttfbMs.toString(),
                String.format(Locale.US, "%.3f", s.downloadMbps),
                s.stabilityPct.toString(),
                String.format(Locale.US, "%.1f", s.jitterMs),
                String.format(Locale.US, "%.4f", s.score),
                String.format(Locale.US, "%.2f", s.confidence)
            ).joinToString(",")
            sb.appendLine(row)
        }
        exportCsvFile.writeText(sb.toString())
        exportCsvFile
    }

    fun markBackgroundProbeCompleted(timestampMs: Long = System.currentTimeMillis()) {
        prefs.edit().putLong("last_bg_probe_at", timestampMs).apply()
    }

    fun getLastBackgroundProbeAt(): Long = prefs.getLong("last_bg_probe_at", 0L)

    fun recordSample(
        config: ProxyConfig,
        metrics: ProxyMetrics,
        source: String,
        networkTypeOverride: String? = null,
        operatorName: String = "",
        operatorNormalized: String = "Unknown",
        mccMnc: String = "",
        ispName: String = "",
        ispAsn: String = "",
        networkProfileId: String = "",
        isMetered: Boolean = false,
        isRoaming: Boolean = false,
        correlationId: String = ""
    ) {
        runBlocking(Dispatchers.IO) {
            recordSampleSuspend(
                config = config,
                metrics = metrics,
                source = source,
                networkTypeOverride = networkTypeOverride,
                operatorName = operatorName,
                operatorNormalized = operatorNormalized,
                mccMnc = mccMnc,
                ispName = ispName,
                ispAsn = ispAsn,
                networkProfileId = networkProfileId,
                isMetered = isMetered,
                isRoaming = isRoaming,
                correlationId = correlationId
            )
        }
    }

    suspend fun recordSampleSuspend(
        config: ProxyConfig,
        metrics: ProxyMetrics,
        source: String,
        networkTypeOverride: String? = null,
        operatorName: String = "",
        operatorNormalized: String = "Unknown",
        mccMnc: String = "",
        ispName: String = "",
        ispAsn: String = "",
        networkProfileId: String = "",
        isMetered: Boolean = false,
        isRoaming: Boolean = false,
        correlationId: String = ""
    ) = withContext(Dispatchers.IO) {
        ensureLegacyCsvMigrated()
        val now = if (metrics.lastTestedAt > 0L) metrics.lastTestedAt else System.currentTimeMillis()
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val netType = networkTypeOverride ?: detectNetworkType()
        val (transport, security) = extractTransportAndSecurity(config)

        dao.insert(
            ProbeSampleEntity(
                epochMs = now,
                hourOfDay = hour,
                dayOfWeek = dayOfWeek,
                source = source,
                configTag = config.tag,
                configName = config.name,
                protocol = config.protocol,
                transport = transport,
                security = security,
                server = config.server,
                port = config.port,
                alive = metrics.isAlive,
                ttfbMs = metrics.ttfbMs,
                downloadMbps = metrics.downloadMbps,
                stabilityPct = (metrics.stabilityRate * 100.0).toInt().coerceIn(0, 100),
                jitterMs = metrics.jitterMs,
                score = metrics.score,
                confidence = metrics.confidence,
                errorCategory = metrics.errorCategory,
                networkType = netType,
                operatorName = operatorName,
                operatorNormalized = operatorNormalized.ifBlank { "Unknown" },
                mccMnc = mccMnc,
                ispName = ispName,
                ispAsn = ispAsn,
                networkProfileId = networkProfileId,
                isMetered = isMetered,
                isRoaming = isRoaming,
                correlationId = correlationId
            )
        )

        // Bounded retention policy (every ~50 inserts)
        if ((now % 50L) == 0L) {
            pruneRetention()
        }
    }

    suspend fun pruneRetention() = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - (RETENTION_DAYS * 24L * 60L * 60L * 1000L)
        dao.deleteOlderThan(cutoff)
        val total = dao.countAll()
        if (total > MAX_DB_ROWS) {
            dao.pruneToLatest(MAX_DB_ROWS)
        }
    }

    fun predictBestTag(
        configs: List<ProxyConfig>,
        currentNetworkType: String? = null,
        currentOperatorNormalized: String? = null
    ): String? {
        return runBlocking(Dispatchers.IO) {
            predictBestTagSuspend(configs, currentNetworkType, currentOperatorNormalized)
        }
    }

    suspend fun predictBestTagSuspend(
        configs: List<ProxyConfig>,
        currentNetworkType: String? = null,
        currentOperatorNormalized: String? = null
    ): String? = withContext(Dispatchers.IO) {
        if (configs.isEmpty()) return@withContext null
        ensureLegacyCsvMigrated()
        val validTags = configs.map { it.tag }.toSet()
        val currentNet = currentNetworkType ?: detectNetworkType()
        val now = System.currentTimeMillis()
        val cutoff = now - 72L * 60L * 60L * 1000L // 72h window with exponential decay
        val currentHour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)

        val samples = dao.getSamplesSince(cutoff)
        val weightedSum = mutableMapOf<String, Double>()
        val weightTotal = mutableMapOf<String, Double>()

        for (s in samples) {
            if (s.configTag !in validTags) continue
            val ageHours = ((now - s.epochMs).coerceAtLeast(0L)) / 3_600_000.0
            var w = exp(-ageHours / 6.0)
            if (s.networkType.equals(currentNet, ignoreCase = true)) w *= 1.6
            if (!currentOperatorNormalized.isNullOrBlank() &&
                currentOperatorNormalized != "Unknown" &&
                s.operatorNormalized.equals(currentOperatorNormalized, ignoreCase = true)
            ) {
                w *= 1.5
            }
            val hourDiff = kotlin.math.abs(s.hourOfDay - currentHour).let { kotlin.math.min(it, 24 - it) }
            if (hourDiff <= 2) w *= 1.25

            val effectiveScore = if (s.alive) s.score else 0.0
            weightedSum[s.configTag] = (weightedSum[s.configTag] ?: 0.0) + (effectiveScore * w)
            weightTotal[s.configTag] = (weightTotal[s.configTag] ?: 0.0) + w
        }

        weightedSum.entries
            .mapNotNull { (tag, sum) ->
                val wt = weightTotal[tag] ?: 0.0
                if (wt > 0.0) tag to (sum / wt) else null
            }
            .filter { it.second > 0.05 }
            .maxByOrNull { it.second }
            ?.first
    }

    fun getSnapshot(configs: List<ProxyConfig>): TelemetrySnapshot {
        return runBlocking(Dispatchers.IO) {
            getSnapshotSuspend(configs)
        }
    }

    suspend fun getSnapshotSuspend(configs: List<ProxyConfig>): TelemetrySnapshot = withContext(Dispatchers.IO) {
        ensureLegacyCsvMigrated()
        val total = dao.countAll()
        if (total == 0) {
            return@withContext TelemetrySnapshot(lastBackgroundProbeAt = getLastBackgroundProbeAt())
        }

        val aggRows = dao.getProtocolAggregations(sinceEpochMs = 0L)
        val summaries = aggRows.map { row ->
            ProtocolSummary(
                protocolKey = "${row.protocol} • ${row.transport} • ${row.security}",
                totalTests = row.totalTests,
                successCount = row.successCount,
                avgDownloadMbps = row.avgDownloadMbps,
                avgTtfbMs = row.avgTtfbMs.toLong(),
                avgScore = row.avgScore
            )
        }.sortedByDescending { it.avgScore * (it.successRatePct / 100.0) }

        val predictedTag = predictBestTagSuspend(configs)
        val predictedCfg = configs.find { it.tag == predictedTag }
        val recentForPredicted = if (predictedTag != null) {
            dao.getRecent(200)
                .filter { it.configTag == predictedTag && it.alive && it.downloadMbps > 0.0 }
                .take(5)
        } else emptyList()
        val predictedSpeed = if (recentForPredicted.isNotEmpty()) {
            recentForPredicted.map { it.downloadMbps }.average()
        } else 0.0

        TelemetrySnapshot(
            totalRecords = total,
            bestPredictedTag = predictedTag,
            bestPredictedName = predictedCfg?.name ?: "در انتظار جمع‌آوری داده کافی",
            bestPredictedSpeedMbps = predictedSpeed,
            lastBackgroundProbeAt = getLastBackgroundProbeAt(),
            protocolSummaries = summaries
        )
    }

    fun clearHistory() {
        runBlocking(Dispatchers.IO) {
            dao.deleteAll()
        }
    }

    suspend fun getSamplesSince(sinceEpochMs: Long): List<ProbeSampleEntity> = withContext(Dispatchers.IO) {
        ensureLegacyCsvMigrated()
        dao.getSamplesSince(sinceEpochMs)
    }

    internal fun detectNetworkType(): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return "Unknown"
            val caps = NetworkContextProvider.resolveUnderlyingNetworkCapabilities(cm)
                ?: return "Offline"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Other"
            }
        } catch (_: Exception) {
            "Unknown"
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractTransportAndSecurity(config: ProxyConfig): Pair<String, String> {
        val out = config.singBoxOutboundJson
        val transportMap = out["transport"] as? Map<String, Any>
        val transport = (transportMap?.get("type") as? String)?.ifBlank { "tcp" } ?: "tcp"

        val tlsMap = out["tls"] as? Map<String, Any>
        val security = when {
            tlsMap == null -> "none"
            tlsMap["reality"] != null -> "reality"
            tlsMap["enabled"] == true -> "tls"
            else -> "none"
        }
        return transport to security
    }

    private fun csvEscape(value: String): String {
        val clean = value.replace("\n", " ").replace("\r", " ")
        return if (clean.contains(",") || clean.contains("\"")) {
            "\"${clean.replace("\"", "\"\"")}\""
        } else {
            clean
        }
    }
}
