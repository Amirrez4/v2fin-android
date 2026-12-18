package com.smartv2ray.app.data.repository

import android.content.Context
import android.os.Build
import com.smartv2ray.app.core.LogRedactor
import com.smartv2ray.app.data.local.DiagnosticLogEntity
import com.smartv2ray.app.data.local.SmartV2RayDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DiagLevel { DEBUG, INFO, WARN, ERROR }
enum class DiagCategory { VPN, SINGBOX, PROBE, NETWORK, STORAGE, SECURITY, WORKER }

/**
 * Structured, redacted, bounded diagnostic logging persisted in Room.
 * Generates sanitized shareable diagnostic reports with zero credential leakage.
 */
class DiagnosticLogRepository(
    private val context: Context,
    private val db: SmartV2RayDatabase = SmartV2RayDatabase.getInstance(context)
) {
    private val dao = db.diagnosticLogDao()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val MAX_LOG_ROWS = 2000
    }

    fun logAsync(
        level: DiagLevel,
        category: DiagCategory,
        message: String,
        correlationId: String = ""
    ) {
        val redacted = LogRedactor.redact(message)
        if (redacted.isBlank()) return
        ioScope.launch {
            try {
                dao.insert(
                    DiagnosticLogEntity(
                        timestampMs = System.currentTimeMillis(),
                        level = level.name,
                        category = category.name,
                        correlationId = correlationId,
                        message = redacted
                    )
                )
                // Periodic lightweight prune
                if ((System.currentTimeMillis() % 20L) == 0L) {
                    dao.pruneToLatest(MAX_LOG_ROWS)
                }
            } catch (_: Exception) {
            }
        }
    }

    suspend fun logBlocking(
        level: DiagLevel,
        category: DiagCategory,
        message: String,
        correlationId: String = ""
    ) = withContext(Dispatchers.IO) {
        val redacted = LogRedactor.redact(message)
        if (redacted.isBlank()) return@withContext
        dao.insert(
            DiagnosticLogEntity(
                timestampMs = System.currentTimeMillis(),
                level = level.name,
                category = category.name,
                correlationId = correlationId,
                message = redacted
            )
        )
    }

    fun observeRecent(limit: Int = 100): Flow<List<DiagnosticLogEntity>> = dao.observeRecent(limit)

    suspend fun getRecent(limit: Int = 200): List<DiagnosticLogEntity> = withContext(Dispatchers.IO) {
        dao.getRecent(limit)
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        dao.deleteAll()
    }

    suspend fun exportDiagnosticReport(
        activeNetworkSummary: String = "",
        configCount: Int = 0
    ): File = withContext(Dispatchers.IO) {
        val telemetryDir = File(context.filesDir, "telemetry").apply { mkdirs() }
        val reportFile = File(telemetryDir, "v2fin_diagnostics.txt")
        val logs = dao.getRecent(500).reversed()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

        val sb = StringBuilder()
        sb.appendLine("=== V2Fin Diagnostic Report (Sanitized) ===")
        sb.appendLine("Generated: ${fmt.format(Date())}")
        sb.appendLine("Android SDK: ${Build.VERSION.SDK_INT} (${Build.MODEL})")
        sb.appendLine("Configured Proxies: $configCount")
        if (activeNetworkSummary.isNotBlank()) {
            sb.appendLine("Network Context: ${LogRedactor.redact(activeNetworkSummary)}")
        }
        sb.appendLine("Log Entries: ${logs.size}")
        sb.appendLine("------------------------------------------------")
        for (entry in logs) {
            val corr = if (entry.correlationId.isNotBlank()) " [${entry.correlationId}]" else ""
            sb.appendLine("${fmt.format(Date(entry.timestampMs))} ${entry.level}/${entry.category}$corr: ${LogRedactor.redact(entry.message)}")
        }
        reportFile.writeText(sb.toString())
        reportFile
    }
}
