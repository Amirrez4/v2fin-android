package com.smartv2ray.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.smartv2ray.app.SmartV2RayApp
import com.smartv2ray.app.data.AppRepository
import com.smartv2ray.app.data.AuthRepository
import com.smartv2ray.app.data.TelemetryRepository
import com.smartv2ray.app.data.repository.DiagnosticLogRepository
import com.smartv2ray.app.model.AuthState
import com.smartv2ray.app.service.SmartVpnService
import com.smartv2ray.app.worker.BackgroundProbeWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var repository: AppRepository
    private lateinit var telemetryRepository: TelemetryRepository
    private lateinit var diagnosticLogRepository: DiagnosticLogRepository
    private lateinit var authRepository: AuthRepository

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpnService()
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as SmartV2RayApp).container
        repository = container.appRepository
        telemetryRepository = container.telemetryRepository
        diagnosticLogRepository = container.diagnosticLogRepository
        authRepository = container.authRepository

        // Trigger idempotent legacy CSV -> Room migration off main thread on startup
        lifecycleScope.launch(Dispatchers.IO) {
            telemetryRepository.ensureLegacyCsvMigrated()
        }

        val initialSettings = repository.loadSettings()
        BackgroundProbeWorker.schedule(
            context = applicationContext,
            enabled = initialSettings.backgroundProbeEnabled,
            intervalMinutes = initialSettings.backgroundProbeIntervalMinutes
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val darkColors = darkColorScheme(
            primary = Color(0xFF56D6B0),
            onPrimary = Color(0xFF06251D),
            secondary = Color(0xFF79BFEA),
            background = Color(0xFF0B1118),
            surface = Color(0xFF151F2A),
            surfaceVariant = Color(0xFF202D3A),
            onBackground = Color(0xFFEAF1F7),
            onSurface = Color(0xFFEAF1F7),
            onSurfaceVariant = Color(0xFFA8B7C5),
            error = Color(0xFFFF7777)
        )

        setContent {
            MaterialTheme(colorScheme = darkColors) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    val authState by authRepository.authState.collectAsState()
                    var wasAuthenticated by remember {
                        mutableStateOf(authState is AuthState.Authenticated)
                    }

                    LaunchedEffect(authState) {
                        val isNowAuthenticated = authState is AuthState.Authenticated
                        if (isNowAuthenticated && !wasAuthenticated) {
                            val currentSettings = repository.loadSettings()
                            val currentStatus = SmartVpnService.status.value
                            if (currentSettings.autoConnectOnLogin &&
                                repository.loadConfigs().isNotEmpty() &&
                                !currentStatus.isConnected &&
                                !currentStatus.isConnecting
                            ) {
                                requestVpnAndStart()
                            }
                        }
                        wasAuthenticated = isNowAuthenticated
                    }

                    if (authState is AuthState.Authenticated || authState is AuthState.ManualMode) {
                        MainScreen(
                            repository = repository,
                            telemetryRepository = telemetryRepository,
                            authRepository = authRepository,
                            onConnectClick = { requestVpnAndStart() },
                            onDisconnectClick = { stopVpnService() },
                            onForceProbeClick = {
                                sendServiceAction(SmartVpnService.ACTION_FORCE_PROBE)
                            },
                            onSelectProxy = { tag ->
                                val intent = Intent(this@MainActivity, SmartVpnService::class.java).apply {
                                    action = SmartVpnService.ACTION_SELECT_PROXY
                                    putExtra(SmartVpnService.EXTRA_PROXY_TAG, tag)
                                }
                                startService(intent)
                            },
                            onClearManualOverride = {
                                sendServiceAction(SmartVpnService.ACTION_CLEAR_MANUAL_OVERRIDE)
                            },
                            onBackgroundScheduleChanged = { enabled, intervalMin ->
                                BackgroundProbeWorker.schedule(applicationContext, enabled, intervalMin)
                            },
                            onRunBackgroundProbeNow = {
                                BackgroundProbeWorker.runOnceNow(applicationContext)
                            },
                            onExportTelemetryCsv = { shareTelemetryCsv() },
                            onExportDiagnosticReport = { shareDiagnosticReport() },
                            onSyncNowClick = {
                                lifecycleScope.launch {
                                    authRepository.syncIfNeeded(force = true)
                                }
                            },
                            onLogoutClick = {
                                val currentStatus = SmartVpnService.status.value
                                if (currentStatus.isConnected || currentStatus.isConnecting) {
                                    stopVpnService()
                                }
                                authRepository.logout()
                            }
                        )
                    } else {
                        LoginScreen(
                            authState = authState,
                            onLoginWithCredentials = { username, password ->
                                lifecycleScope.launch {
                                    authRepository.loginWithCredentials(username, password)
                                }
                            },
                            onStartTelegramLogin = {
                                lifecycleScope.launch {
                                    authRepository.startTelegramLogin()
                                }
                            },
                            onCancelTelegramLogin = {
                                authRepository.cancelTelegramLogin()
                            },
                            onEnterManualMode = {
                                authRepository.enterManualMode()
                            },
                            onClearError = {
                                authRepository.clearError()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::authRepository.isInitialized) {
            lifecycleScope.launch {
                authRepository.syncIfNeeded(force = false)
            }
        }
    }

    private fun shareTelemetryCsv() {
        lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { telemetryRepository.exportCsvFromRoom() }
                val uri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "${applicationContext.packageName}.fileprovider",
                    file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "V2Fin Telemetry Logs (CSV)")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "اشتراک‌گذاری فایل لاگ CSV"))
            } catch (_: Exception) {}
        }
    }

    private fun shareDiagnosticReport() {
        lifecycleScope.launch {
            try {
                val status = SmartVpnService.status.value
                val file = withContext(Dispatchers.IO) {
                    diagnosticLogRepository.exportDiagnosticReport(
                        activeNetworkSummary = status.currentOperatorLabel,
                        configCount = repository.loadConfigs().size
                    )
                }
                val uri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "${applicationContext.packageName}.fileprovider",
                    file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "V2Fin Sanitized Diagnostic Report")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "اشتراک‌گذاری گزارش عیب‌یابی"))
            } catch (_: Exception) {}
        }
    }

    private fun requestVpnAndStart() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            startVpnService()
        }
    }

    private fun startVpnService() {
        val intent = Intent(this, SmartVpnService::class.java).apply {
            action = SmartVpnService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopVpnService() {
        sendServiceAction(SmartVpnService.ACTION_STOP)
    }

    private fun sendServiceAction(actionName: String) {
        val intent = Intent(this, SmartVpnService::class.java).apply {
            action = actionName
        }
        startService(intent)
    }
}
