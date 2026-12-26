package com.v2fin.app.model

data class ProxyConfig(
    val id: String,
    val tag: String,
    val name: String,
    val protocol: String,
    val server: String,
    val port: Int,
    val rawUri: String,
    val singBoxOutboundJson: Map<String, Any>
)

data class ProxyMetrics(
    val tag: String,
    val ttfbMs: Long = -1L,
    val downloadMbps: Double = 0.0, // Canonical unit: Megabits per second (Mbps)
    val stabilityRate: Double = 0.0, // 0.0 to 1.0
    val jitterMs: Double = 0.0,
    val score: Double = 0.0,
    val isAlive: Boolean = false,
    val lastTestedAt: Long = 0L,
    val confidence: Double = 0.0,
    val errorCategory: String = ""
)

data class AppSettings(
    val probeIntervalMinutes: Int = 5,
    val trafficAwareEnabled: Boolean = true,
    val trafficThresholdKBps: Long = 400L,
    val hysteresisMargin: Double = 0.20,
    val iranGeoBypassEnabled: Boolean = true,
    val bypassedPackages: Set<String> = emptySet(),
    val subscriptionUrl: String = "",
    val backgroundProbeEnabled: Boolean = true,
    val backgroundProbeIntervalMinutes: Int = 60,
    val minDwellTimeSeconds: Int = 90,
    val allowAutoOptimizeOnManual: Boolean = false,
    val speedTestPayloadBytes: Int = 1_048_576,
    val optInPublicIpIspLookup: Boolean = true,
    val backupSubUrls: List<String> = emptyList(),
    val notifyOnEmergencyFailover: Boolean = true,
    val notifyOnSmartSwitch: Boolean = false,
    val notifyOnBetterServerFound: Boolean = false,
    val notifyOnRepeatedFailure: Boolean = true,
    val notifyOnBackgroundProbeDone: Boolean = false,
    val explicitlyUnbypassedPackages: Set<String> = emptySet(),
    val clientModeAdvancedUnlocked: Boolean = false,
    val apiBaseUrl: String = "https://tarazyar.top",
    val autoConnectOnLogin: Boolean = true,
    val showQuickToggleNotification: Boolean = true
)

enum class VpnConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DEGRADED,
    CONNECTION_LOST,
    CONNECTION_FAILED
}

data class VpnStatus(
    val connectionState: VpnConnectionState = VpnConnectionState.DISCONNECTED,
    val isConnected: Boolean = false,
    val isConnecting: Boolean = false,
    val isProbing: Boolean = false,
    val activeTag: String = "",
    val activeName: String = "متصل نیست",
    val activeMetrics: ProxyMetrics? = null,
    val statusMessage: String = "آماده اتصال",
    val errorReason: String = "",
    val metricsMap: Map<String, ProxyMetrics> = emptyMap(),
    val recentLogs: List<String> = emptyList(),
    val manualOverrideActive: Boolean = false,
    val activeServerSinceMs: Long = 0L,
    val lastUpdatedEpochMs: Long = 0L,
    val probeStageMessage: String = "",
    val currentNetworkLabel: String = "",
    val currentOperatorLabel: String = "",
    val predictionExplanation: String = "",
    val rxBytesPerSec: Long = 0L,
    val txBytesPerSec: Long = 0L,
    val sessionRxBytes: Long = 0L,
    val sessionTxBytes: Long = 0L
)

enum class ClientTier {
    FREE,
    STANDARD,
    PRO,
    UNLIMITED
}

data class ClientAccount(
    val username: String = "",
    val email: String = "",
    val subId: String = "",
    val enabled: Boolean = true,
    val usedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expiryEpochMs: Long = 0L,
    val isUnlimited: Boolean = false,
    val tier: ClientTier = ClientTier.STANDARD,
    val lastSyncedAtMs: Long = 0L
) {
    val remainingBytes: Long
        get() = if (isUnlimited) Long.MAX_VALUE else (totalBytes - usedBytes).coerceAtLeast(0L)

    val usageFraction: Float
        get() = if (isUnlimited || totalBytes <= 0L) 0f else (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

    val isExpired: Boolean
        get() = expiryEpochMs > 0L && System.currentTimeMillis() > expiryEpochMs
}

sealed class AuthState {
    data object Unauthenticated : AuthState()
    data object Loading : AuthState()
    data class TelegramPending(
        val nonce: String,
        val botUrl: String,
        val botUsername: String = "v2Fin_bot",
        val expiresInSec: Int = 300
    ) : AuthState()
    data class Authenticated(
        val account: ClientAccount,
        val accessToken: String,
        val lastSyncAtMs: Long = 0L
    ) : AuthState()
    data class Error(val message: String) : AuthState()
}

data class SyncBundle(
    val account: ClientAccount,
    val configUris: List<String> = emptyList(),
    val iranBypassPackages: Set<String> = emptySet(),
    val iranBypassDomains: Set<String> = emptySet(),
    val cleanCfIps: List<String> = emptyList(),
    val syncIntervalMinutes: Int = 15,
    val syncedAtMs: Long = System.currentTimeMillis()
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isIranianPreset: Boolean
)

data class ProtocolSummary(
    val protocolKey: String,
    val totalTests: Int,
    val successCount: Int,
    val avgDownloadMbps: Double,
    val avgTtfbMs: Long,
    val avgScore: Double
) {
    val successRatePct: Int
        get() = if (totalTests > 0) ((successCount * 100.0) / totalTests).toInt() else 0
}

data class TelemetrySnapshot(
    val totalRecords: Int = 0,
    val bestPredictedTag: String? = null,
    val bestPredictedName: String = "هنوز داده‌ای ثبت نشده",
    val bestPredictedSpeedMbps: Double = 0.0,
    val lastBackgroundProbeAt: Long = 0L,
    val protocolSummaries: List<ProtocolSummary> = emptyList(),
    val predictionExplanation: String = "",
    val predictionConfidence: Double = 0.0
)
