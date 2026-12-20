package com.v2fin.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.v2fin.app.SmartV2RayApp
import com.v2fin.app.data.AppRepository
import com.v2fin.app.data.AuthRepository
import com.v2fin.app.data.TelemetryRepository
import com.v2fin.app.model.AuthState
import com.v2fin.app.service.SmartVpnService
import com.v2fin.app.ui.theme.AppLanguage
import com.v2fin.app.ui.theme.ThemeMode
import com.v2fin.app.ui.theme.V2FinTheme
import com.v2fin.app.worker.BackgroundProbeWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var repository: AppRepository
    private lateinit var telemetryRepository: TelemetryRepository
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
        authRepository = container.authRepository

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

        val uiPrefs = getSharedPreferences("v2fin_ui_prefs", Context.MODE_PRIVATE)

        setContent {
            var themeMode by remember {
                mutableStateOf(
                    runCatching { ThemeMode.valueOf(uiPrefs.getString("theme_mode", "SYSTEM") ?: "SYSTEM") }
                        .getOrDefault(ThemeMode.SYSTEM)
                )
            }
            var appLanguage by remember {
                mutableStateOf(
                    runCatching { AppLanguage.valueOf(uiPrefs.getString("app_lang", "SYSTEM") ?: "SYSTEM") }
                        .getOrDefault(AppLanguage.SYSTEM)
                )
            }

            V2FinTheme(themeMode = themeMode, language = appLanguage) {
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

                if (authState is AuthState.Authenticated) {
                    MainScreen(
                        repository = repository,
                        authRepository = authRepository,
                        themeMode = themeMode,
                        appLanguage = appLanguage,
                        onThemeChange = { next ->
                            themeMode = next
                            uiPrefs.edit().putString("theme_mode", next.name).apply()
                        },
                        onLanguageChange = { next ->
                            appLanguage = next
                            uiPrefs.edit().putString("app_lang", next.name).apply()
                        },
                        onConnectClick = { requestVpnAndStart() },
                        onDisconnectClick = { stopVpnService() },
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
                        onClearError = {
                            authRepository.clearError()
                        }
                    )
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
