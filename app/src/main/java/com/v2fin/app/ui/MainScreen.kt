package com.v2fin.app.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.v2fin.app.R
import com.v2fin.app.core.BypassRegion
import com.v2fin.app.core.RegionalBypassManager
import com.v2fin.app.data.AppRepository
import com.v2fin.app.data.AuthRepository
import com.v2fin.app.data.local.SmartV2RayDatabase
import com.v2fin.app.data.local.VpnSessionEntity
import com.v2fin.app.data.remote.CrashAndDiagnosticUploader
import com.v2fin.app.data.remote.CryptoAssetDto
import com.v2fin.app.data.remote.CryptoInvoiceDto
import com.v2fin.app.data.remote.PlanDto
import com.v2fin.app.data.remote.ReferralSummaryDto
import com.v2fin.app.data.remote.RialPlanDto
import com.v2fin.app.data.remote.SubscriptionSyncManager
import com.v2fin.app.data.remote.UsageResponseDto
import com.v2fin.app.data.remote.WalletApiClient
import com.v2fin.app.data.remote.WalletSummaryDto
import com.v2fin.app.model.AuthState
import com.v2fin.app.service.SmartVpnService
import com.v2fin.app.ui.tabs.ConnectTab
import com.v2fin.app.ui.tabs.ConnectionUiState
import com.v2fin.app.ui.tabs.SettingsTab
import com.v2fin.app.ui.tabs.UsageTab
import com.v2fin.app.ui.tabs.WalletTab
import com.v2fin.app.ui.tabs.toUiState
import com.v2fin.app.ui.tabs.openPortalInCustomTab
import com.v2fin.app.ui.theme.AppLanguage
import com.v2fin.app.ui.theme.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private const val PREF_UI = "v2fin_ui_prefs"
private const val KEY_BYPASS_REGION = "bypass_region"

@Composable
fun MainScreen(
    repository: AppRepository,
    authRepository: AuthRepository,
    themeMode: ThemeMode,
    appLanguage: AppLanguage,
    onThemeChange: (ThemeMode) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onSelectProxy: (String) -> Unit = {},
    onSyncNowClick: () -> Unit,
    onLogoutClick: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vpnStatus by SmartVpnService.status.collectAsState()
    val authState by authRepository.authState.collectAsState()
    val walletApi = remember { WalletApiClient() }
    val db = remember { SmartV2RayDatabase.getInstance(context) }
    val subSyncManager = remember { SubscriptionSyncManager() }

    val token = (authState as? AuthState.Authenticated)?.accessToken.orEmpty()
    val account = (authState as? AuthState.Authenticated)?.account ?: repository.loadClientAccount()
    val username = account?.username.orEmpty()
    val baseUrl: String = remember { repository.loadSettings().apiBaseUrl }

    val configs by repository.configsFlow.collectAsState()
    val settingsState by repository.settingsFlow.collectAsState()
    val savedSubUrls = remember(settingsState.subscriptionUrl, settingsState.backupSubUrls) {
        (listOf(settingsState.subscriptionUrl) + settingsState.backupSubUrls)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    var currentTab by remember { mutableIntStateOf(0) }
    var usage by remember { mutableStateOf<UsageResponseDto?>(null) }
    var isUsageLoading by remember { mutableStateOf(false) }
    var usageError by remember { mutableStateOf<String?>(null) }
    var recentSessions by remember { mutableStateOf<List<VpnSessionEntity>>(emptyList()) }
    var isSubImporting by remember { mutableStateOf(false) }
    var subImportMessage by remember { mutableStateOf<String?>(null) }
    val isSyncing by authRepository.isSyncing.collectAsState()
    var wallet by remember { mutableStateOf<WalletSummaryDto?>(null) }
    var walletError by remember { mutableStateOf<String?>(null) }
    var plans by remember { mutableStateOf<List<PlanDto>>(emptyList()) }
    var rialPlans by remember { mutableStateOf<List<RialPlanDto>>(emptyList()) }
    var cryptoAssets by remember { mutableStateOf<List<CryptoAssetDto>>(emptyList()) }
    var activeInvoice by remember { mutableStateOf<CryptoInvoiceDto?>(null) }
    var referral by remember { mutableStateOf<ReferralSummaryDto?>(null) }

    val uiPrefs = remember { context.getSharedPreferences(PREF_UI, Context.MODE_PRIVATE) }
    var bypassRegion by remember {
        mutableStateOf(BypassRegion.fromCode(uiPrefs.getString(KEY_BYPASS_REGION, "AUTO")))
    }
    var diagnosticsEnabled by remember { mutableStateOf(CrashAndDiagnosticUploader.isEnabled(context)) }

    fun loadUsageDays(days: Int, showToast: Boolean = false) {
        if (token.isBlank()) return
        isUsageLoading = true
        usageError = null
        scope.launch {
            runCatching {
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val end = Calendar.getInstance()
                val start = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -(days - 1)) }
                walletApi.getUsage(baseUrl, token, fmt.format(start.time), fmt.format(end.time))
            }.onSuccess {
                usage = it
                isUsageLoading = false
                if (showToast) {
                    Toast.makeText(context, context.getString(R.string.usage_updated), Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                isUsageLoading = false
                val msg = err.message ?: "Usage refresh failed (check connection)"
                usageError = msg
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun loadWalletAll() {
        if (token.isBlank()) return
        walletError = null
        scope.launch {
            runCatching { walletApi.getWallet(baseUrl, token) }
                .onSuccess { wallet = it }
                .onFailure { walletError = it.message ?: "Failed to load wallet" }
            runCatching { walletApi.getRialPlans(baseUrl) }
                .onSuccess { rialPlans = it }
            runCatching { walletApi.getPlans(baseUrl) }
                .onSuccess { plans = it }
                .onFailure { if (walletError == null) walletError = it.message }
            runCatching { walletApi.getCryptoAssets(baseUrl) }
                .onSuccess { cryptoAssets = it }
            runCatching { walletApi.getReferral(baseUrl, token) }
                .onSuccess { referral = it }
                .onFailure { if (walletError == null) walletError = it.message }
        }
    }

    LaunchedEffect(token) {
        if (token.isNotBlank()) {
            loadUsageDays(30)
            loadWalletAll()
            CrashAndDiagnosticUploader.flushPendingCrash(context, baseUrl, token)
        }
    }

    LaunchedEffect(activeInvoice?.id, activeInvoice?.status) {
        val inv = activeInvoice ?: return@LaunchedEffect
        if (inv.status != "pending" || token.isBlank()) return@LaunchedEffect
        while (true) {
            delay(8_000L)
            val refreshed = runCatching { walletApi.getCryptoInvoice(baseUrl, token, inv.id) }.getOrNull() ?: continue
            activeInvoice = refreshed
            if (refreshed.status == "paid") {
                loadWalletAll()
                Toast.makeText(context, "Payment confirmed!", Toast.LENGTH_LONG).show()
                break
            }
            if (refreshed.status == "expired") break
        }
    }

    LaunchedEffect(currentTab, vpnStatus.connectionState, vpnStatus.activeTag) {
        recentSessions = runCatching { db.vpnSessionDao().getRecent(20) }.getOrDefault(emptyList())
    }

    val connState = vpnStatus.connectionState.toUiState()

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == 0,
                    onClick = { currentTab = 0 },
                    icon = { Icon(Icons.Default.PowerSettingsNew, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_connect)) },
                )
                NavigationBarItem(
                    selected = currentTab == 1,
                    onClick = {
                        currentTab = 1
                        loadUsageDays(30)
                    },
                    icon = { Icon(Icons.Default.BarChart, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_usage)) },
                )
                NavigationBarItem(
                    selected = currentTab == 2,
                    onClick = {
                        currentTab = 2
                        loadWalletAll()
                    },
                    icon = { Icon(Icons.Default.AccountBalanceWallet, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_wallet)) },
                )
                NavigationBarItem(
                    selected = currentTab == 3,
                    onClick = { currentTab = 3 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_settings)) },
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentTab) {
                0 -> ConnectTab(
                    state = connState,
                    carrierName = vpnStatus.currentOperatorLabel,
                    activeRouteName = vpnStatus.activeTag,
                    latencyMs = (vpnStatus.activeMetrics?.ttfbMs ?: 0L).toInt().coerceAtLeast(0),
                    accountUsername = username,
                    statusMessage = vpnStatus.statusMessage,
                    errorReason = vpnStatus.errorReason,
                    isSyncing = isSyncing,
                    onToggleConnection = {
                        if (connState == ConnectionUiState.CONNECTED ||
                            connState == ConnectionUiState.CONNECTING ||
                            connState == ConnectionUiState.DEGRADED
                        ) {
                            onDisconnectClick()
                        } else if (repository.loadConfigs().isEmpty()) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.connect_no_configs),
                                Toast.LENGTH_LONG,
                            ).show()
                            onSyncNowClick()
                        } else {
                            onConnectClick()
                        }
                    },
                    onSyncClick = onSyncNowClick,
                )

                1 -> UsageTab(
                    usage = usage,
                    account = account,
                    vpnStatus = vpnStatus,
                    configs = configs,
                    recentSessions = recentSessions,
                    isLoading = isUsageLoading,
                    isSubImporting = isSubImporting,
                    errorMessage = usageError,
                    subImportMessage = subImportMessage,
                    savedSubUrls = savedSubUrls,
                    onSelectRangeDays = { loadUsageDays(it, showToast = false) },
                    onRefresh = { loadUsageDays(30, showToast = true) },
                    onSelectProxy = onSelectProxy,
                    onImportSubscriptions = { urls ->
                        val cleaned = urls.map { it.trim() }.filter { it.isNotBlank() }.distinct()
                        val cur = repository.loadSettings()
                        repository.saveSettings(
                            cur.copy(
                                subscriptionUrl = cleaned.firstOrNull().orEmpty(),
                                backupSubUrls = cleaned.drop(1)
                            )
                        )
                        isSubImporting = true
                        subImportMessage = null
                        scope.launch {
                            val result = subSyncManager.fetchAndParse(cleaned, repository.loadConfigs())
                            if (result.success && result.configs.isNotEmpty()) {
                                repository.saveConfigs(result.configs)
                                repository.saveLastSyncAtMs(result.fetchedAtMs)
                                subImportMessage = "Synced ${result.configs.size} configs from ${result.usedEndpoint}"
                            } else {
                                subImportMessage = result.errorSummary.ifBlank { "Subscription update failed" }
                            }
                            isSubImporting = false
                        }
                    },
                )

                2 -> WalletTab(
                    wallet = wallet,
                    plans = plans,
                    rialPlans = rialPlans,
                    cryptoAssets = cryptoAssets,
                    activeInvoice = activeInvoice,
                    referral = referral,
                    errorMessage = walletError,
                    onOpenWebPortal = {
                        scope.launch {
                            val fallbackUrl = "${baseUrl.trimEnd('/')}/portal/wallet"
                            val url = runCatching {
                                walletApi.createWebSso(baseUrl, token).portalUrl
                            }.getOrDefault(fallbackUrl)
                            openPortalInCustomTab(context, url)
                        }
                    },
                    onCreateCryptoInvoice = { asset, cents ->
                        scope.launch {
                            runCatching {
                                walletApi.createCryptoInvoice(baseUrl, token, asset, cents)
                            }.onSuccess { activeInvoice = it }
                                .onFailure { Toast.makeText(context, it.message ?: "Error", Toast.LENGTH_SHORT).show() }
                        }
                    },
                    onBuyPlan = { planCode ->
                        scope.launch {
                            runCatching { walletApi.purchasePlan(baseUrl, token, planCode) }
                                .onSuccess { ok ->
                                    val msg = if (ok) {
                                        "Plan activated!"
                                    } else {
                                        context.getString(R.string.wallet_insufficient)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    if (ok) {
                                        loadWalletAll()
                                        onSyncNowClick()
                                    }
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Error", Toast.LENGTH_LONG).show()
                                }
                        }
                    },
                )

                3 -> SettingsTab(
                    themeMode = themeMode,
                    appLanguage = appLanguage,
                    bypassRegion = bypassRegion,
                    diagnosticsEnabled = diagnosticsEnabled,
                    onThemeChange = onThemeChange,
                    onLanguageChange = onLanguageChange,
                    onBypassRegionChange = { region ->
                        bypassRegion = region
                        uiPrefs.edit().putString(KEY_BYPASS_REGION, region.code).apply()
                        val effective = RegionalBypassManager.resolveEffectiveRegion(region, context)
                        val settings = repository.loadSettings()
                        val pkgs = RegionalBypassManager.defaultBypassPackagesFor(effective)
                        repository.saveSettings(
                            settings.copy(
                                bypassedPackages = pkgs,
                                iranGeoBypassEnabled = effective == BypassRegion.IR,
                            )
                        )
                    },
                    onDiagnosticsToggle = { enabled ->
                        diagnosticsEnabled = enabled
                        CrashAndDiagnosticUploader.setEnabled(context, enabled)
                    },
                    onSyncNow = onSyncNowClick,
                    onSignOut = onLogoutClick,
                )
            }
        }
    }
}
