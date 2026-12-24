package com.v2fin.app.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "probe_samples",
    indices = [
        Index(value = ["epochMs"]),
        Index(value = ["configTag", "epochMs"]),
        Index(value = ["networkType", "operatorNormalized", "epochMs"]),
        Index(value = ["protocol", "transport", "security"]),
        Index(value = ["legacyRowHash"], unique = true)
    ]
)
data class ProbeSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val epochMs: Long,
    val hourOfDay: Int,
    val dayOfWeek: Int,
    val source: String, // foreground | background | manual | emergency
    val configTag: String,
    val configName: String,
    val protocol: String,
    val transport: String,
    val security: String,
    val server: String,
    val port: Int,
    val alive: Boolean,
    val ttfbMs: Long,
    val downloadMbps: Double, // Canonical unit: Megabits per second (Mbps)
    val stabilityPct: Int,
    val jitterMs: Double,
    val score: Double,
    val confidence: Double = 1.0,
    val errorCategory: String = "",
    val networkType: String = "Unknown",
    val operatorName: String = "",
    val operatorNormalized: String = "Unknown",
    val mccMnc: String = "",
    val ispName: String = "",
    val ispAsn: String = "",
    val networkProfileId: String = "",
    val isMetered: Boolean = false,
    val isRoaming: Boolean = false,
    val correlationId: String = "",
    val legacyRowHash: String? = null
)

@Entity(
    tableName = "network_contexts",
    indices = [Index(value = ["capturedAtMs"])]
)
data class NetworkContextEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val capturedAtMs: Long,
    val networkType: String,
    val operatorName: String,
    val operatorNormalized: String,
    val mccMnc: String,
    val ispName: String,
    val ispAsn: String,
    val ispSource: String, // NONE | USER_PROFILE | OPT_IN_PUBLIC_IP
    val networkProfileId: String,
    val isMetered: Boolean,
    val isRoaming: Boolean,
    val isValidated: Boolean
)

@Entity(tableName = "config_metadata")
data class ConfigMetadataEntity(
    @PrimaryKey val configTag: String,
    val isFavorite: Boolean = false,
    val groupTag: String = "",
    val notes: String = "",
    val addedAtMs: Long = 0L,
    val lastUsedAtMs: Long = 0L
)

@Entity(
    tableName = "diagnostic_logs",
    indices = [
        Index(value = ["timestampMs"]),
        Index(value = ["level", "category"])
    ]
)
data class DiagnosticLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long,
    val level: String, // DEBUG | INFO | WARN | ERROR
    val category: String, // VPN | SINGBOX | PROBE | NETWORK | STORAGE | SECURITY | WORKER
    val correlationId: String = "",
    val message: String
)

@Entity(tableName = "network_profiles")
data class NetworkProfileEntity(
    @PrimaryKey val profileId: String,
    val displayLabel: String,
    val networkType: String, // WiFi | Cellular | Ethernet
    val userAssignedIsp: String = "",
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

@Entity(
    tableName = "vpn_sessions",
    indices = [
        Index(value = ["startedAtMs"]),
        Index(value = ["configTag", "startedAtMs"])
    ]
)
data class VpnSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val configTag: String,
    val configName: String,
    val protocol: String,
    val server: String,
    val port: Int,
    val startedAtMs: Long,
    val endedAtMs: Long = 0L,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val avgDelayMs: Long = 0L,
    val finalState: String = "CONNECTED",
    val networkLabel: String = ""
)
