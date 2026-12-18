package com.smartv2ray.app.data.local

import com.smartv2ray.app.domain.probe.ProbeScoreCalculator
import java.io.File
import java.security.MessageDigest
import java.util.Calendar

/**
 * Idempotent migration helper from legacy CSV telemetry (`smartv2ray_telemetry.csv`) to Room.
 *
 * Important unit conversion:
 * Legacy CSV stored MiB/s (`totalBytes / 1048576 / elapsedSec`) inside the column named
 * `download_mbps`. During import, values are converted to canonical Mbps (`* 8.388608`).
 * The original legacy CSV file is kept intact on disk for user safety and auditability.
 */
object LegacyCsvImporter {

    data class ImportReport(
        val rowsParsed: Int,
        val rowsInserted: Int,
        val rowsSkippedDuplicate: Int,
        val rowsMalformed: Int
    )

    suspend fun importFromCsv(
        csvFile: File,
        dao: ProbeSampleDao,
        convertLegacyMibToMbps: Boolean = true
    ): ImportReport {
        if (!csvFile.exists() || csvFile.length() == 0L) {
            return ImportReport(0, 0, 0, 0)
        }

        val lines = try {
            csvFile.readLines()
        } catch (_: Exception) {
            return ImportReport(0, 0, 0, 0)
        }

        if (lines.size <= 1) return ImportReport(0, 0, 0, 0)

        var parsed = 0
        var malformed = 0
        val batch = mutableListOf<ProbeSampleEntity>()
        val cal = Calendar.getInstance()

        for (rawLine in lines.drop(1)) {
            if (rawLine.isBlank()) continue
            val cols = parseCsvLine(rawLine)
            if (cols.size < 18) {
                malformed++
                continue
            }
            val epochMs = cols[1].toLongOrNull()
            if (epochMs == null || epochMs <= 0L) {
                malformed++
                continue
            }

            cal.timeInMillis = epochMs
            val hour = cols[2].toIntOrNull()?.coerceIn(0, 23) ?: cal.get(Calendar.HOUR_OF_DAY)
            val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
            val rawSpeed = cols[14].toDoubleOrNull() ?: 0.0
            val canonicalMbps = if (convertLegacyMibToMbps) {
                ProbeScoreCalculator.legacyMibPerSecToMbps(rawSpeed)
            } else {
                rawSpeed
            }
            val alive = cols[12] == "1" || cols[12].equals("true", ignoreCase = true)
            val ttfbMs = cols[13].toLongOrNull() ?: -1L
            val stabilityPct = cols[15].toIntOrNull()?.coerceIn(0, 100) ?: 0
            val jitterMs = cols[16].toDoubleOrNull() ?: 0.0
            val score = ProbeScoreCalculator.computeScore(
                downloadMbps = canonicalMbps,
                stabilityRate = stabilityPct / 100.0,
                ttfbMs = ttfbMs,
                jitterMs = jitterMs
            ).let { computed ->
                if (computed > 0.0) computed else (cols[17].toDoubleOrNull() ?: 0.0)
            }

            val rowHash = sha256Short("$epochMs|${cols[5]}|${cols[3]}|$ttfbMs|${cols[14]}")
            batch.add(
                ProbeSampleEntity(
                    epochMs = epochMs,
                    hourOfDay = hour,
                    dayOfWeek = dayOfWeek,
                    source = cols[3].ifBlank { "legacy" },
                    configTag = cols[5],
                    configName = cols[6],
                    protocol = cols[7].ifBlank { "Unknown" },
                    transport = cols[8].ifBlank { "tcp" },
                    security = cols[9].ifBlank { "none" },
                    server = cols[10],
                    port = cols[11].toIntOrNull() ?: 0,
                    alive = alive,
                    ttfbMs = ttfbMs,
                    downloadMbps = canonicalMbps,
                    stabilityPct = stabilityPct,
                    jitterMs = jitterMs,
                    score = score,
                    confidence = if (alive) 0.75 else 0.0,
                    networkType = cols[4].ifBlank { "Unknown" },
                    operatorNormalized = "Unknown",
                    legacyRowHash = rowHash
                )
            )
            parsed++
        }

        if (batch.isEmpty()) {
            return ImportReport(parsed, 0, 0, malformed)
        }

        val insertResults = dao.insertAll(batch)
        val inserted = insertResults.count { it != -1L }
        val skipped = insertResults.count { it == -1L }
        return ImportReport(parsed, inserted, skipped, malformed)
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    internal fun parseCsvLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == ',' && !inQuotes -> {
                    out.add(sb.toString())
                    sb.clear()
                }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString())
        return out
    }
}
