package com.v2fin.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.v2fin.app.BuildConfig
import com.v2fin.app.R
import com.v2fin.app.SmartV2RayApp
import com.v2fin.app.data.AppRepository
import com.v2fin.app.data.AuthRepository
import com.v2fin.app.data.TelemetryRepository
import com.v2fin.app.data.remote.AppUpdateChecker
import com.v2fin.app.data.remote.AppVersionInfoDto
import com.v2fin.app.model.AuthState
import com.v2fin.app.service.SmartVpnService
import com.v2fin.app.ui.tabs.openExternalUrl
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

    private var pendingFastestProbeAfterPermission = false

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val runFastest = pendingFastestProbeAfterPermission
        pendingFastestProbeAfterPermission = false
        if (result.resultCode == Activity.RESULT_OK) {
            if (runFastest) startForceProbeService() else startVpnService()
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

        handleAutoConnectIntent(intent)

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
                var forceUpdateInfo by remember { mutableStateOf<AppVersionInfoDto?>(null) }
                LaunchedEffect(Unit) {
                    val info = runCatching {
                        AppUpdateChecker.fetchLatest(repository.loadSettings().apiBaseUrl)
                    }.getOrNull()
                    if (info != null && AppUpdateChecker.isForceUpdateRequired(BuildConfig.APP_VERSION, info.minSupportedVersion)) {
                        forceUpdateInfo = info
                    }
                }

                val fu = forceUpdateInfo
                if (fu != null) {
                    val dlUrl = fu.downloadUrl.ifBlank { fu.githubReleasesUrl }
                    AlertDialog(
                        onDismissRequest = {},
                        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                        title = { Text(stringResource(R.string.update_force_title)) },
                        text = { Text(stringResource(R.string.update_force_desc, fu.latestVersion)) },
                        confirmButton = {
                            Button(onClick = { if (dlUrl.isNotBlank()) openExternalUrl(this@MainActivity, dlUrl) }) {
                                Text(stringResource(R.string.update_download))
                            }
                        },
                    )
                }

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
                        onFindFastestClick = { requestFindFastestAndConnect() },
                        onSelectProxy = { tag ->
                            val intent = Intent(this@MainActivity, SmartVpnService::class.java).apply {
                                action = SmartVpnService.ACTION_SELECT_PROXY
                                putExtra(SmartVpnService.EXTRA_PROXY_TAG, tag)
                            }
                            startService(intent)
                        },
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
                        onStartFreeTrial = {
                            val rawAndroidId = Settings.Secure.getString(
                                contentResolver,
                                Settings.Secure.ANDROID_ID
                            ).orEmpty().ifBlank { "fallback-${Build.BOARD}-${Build.MODEL}" }
                            lifecycleScope.launch {
                                authRepository.startFreeTrial(rawAndroidId)
                            }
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutoConnectIntent(intent)
    }

    private fun handleAutoConnectIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(SmartVpnService.EXTRA_AUTO_CONNECT, false) != true) return
        intent.removeExtra(SmartVpnService.EXTRA_AUTO_CONNECT)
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

    private fun requestFindFastestAndConnect() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingFastestProbeAfterPermission = true
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            startForceProbeService()
        }
    }

    private fun startForceProbeService() {
        val intent = Intent(this, SmartVpnService::class.java).apply {
            action = SmartVpnService.ACTION_FORCE_PROBE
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
