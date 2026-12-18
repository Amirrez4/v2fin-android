package com.smartv2ray.app.di

import android.content.Context
import com.smartv2ray.app.data.AppRepository
import com.smartv2ray.app.data.AuthRepository
import com.smartv2ray.app.data.TelemetryRepository
import com.smartv2ray.app.data.local.SmartV2RayDatabase
import com.smartv2ray.app.data.remote.AuthApiClient
import com.smartv2ray.app.data.repository.DiagnosticLogRepository
import com.smartv2ray.app.domain.network.NetworkContextProvider
import com.smartv2ray.app.domain.probe.ProbeOrchestrator
import com.smartv2ray.app.domain.smart.ServerPredictionEngine
import com.smartv2ray.app.notification.SmartNotificationManager

/**
 * Lightweight, zero-overhead manual DI container providing shared singletons
 * across MainActivity, SmartVpnService, and BackgroundProbeWorker.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: SmartV2RayDatabase by lazy { SmartV2RayDatabase.getInstance(appContext) }
    val appRepository: AppRepository by lazy { AppRepository(appContext) }
    val authApiClient: AuthApiClient by lazy { AuthApiClient() }
    val authRepository: AuthRepository by lazy { AuthRepository(appRepository, authApiClient) }
    val telemetryRepository: TelemetryRepository by lazy { TelemetryRepository(appContext, database) }
    val diagnosticLogRepository: DiagnosticLogRepository by lazy { DiagnosticLogRepository(appContext, database) }
    val networkContextProvider: NetworkContextProvider by lazy { NetworkContextProvider(appContext) }
    val notificationManager: SmartNotificationManager by lazy { SmartNotificationManager(appContext) }
    val probeOrchestrator: ProbeOrchestrator get() = ProbeOrchestrator.shared
    val predictionEngine: ServerPredictionEngine by lazy { ServerPredictionEngine() }
}
