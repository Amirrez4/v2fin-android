package com.v2fin.app.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import com.v2fin.app.ui.tabs.openExternalUrl
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.v2fin.app.data.TrialStatusOutcome
import com.v2fin.app.data.local.SmartV2RayDatabase
import com.v2fin.app.data.local.VpnSessionEntity
import com.v2fin.app.data.remote.CrashAndDiagnosticUploader
import com.v2fin.app.data.remote.CardInfoDto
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
    onFindFastestClick: () -> Unit = {},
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

    var currentTab by rememberSaveable { mutableIntStateOf(0) }
    var usage by remember { mutableStateOf<UsageResponseDto?>(null) }
    var isUsageLoading by remember { mutableStateOf(false) }
    var usageError by remember { mutableStateOf<String?>(null) }
    var recentSessions by remember { mutableStateOf<List<VpnSessionEntity>>(emptyList()) }
    var isSubImporting by remember { mutableStateOf(false) }
    var subImportMessage by remember { mutableStateOf<String?>(null) }
    val isSyncing by authRepository.isSyncing.collectAsState()
    var syncStatusMessage by remember { mutableStateOf<String?>(null) }
    var syncIsError by remember { mutableStateOf(false) }
    var wallet by remember { mutableStateOf<WalletSummaryDto?>(null) }
    var walletError by remember { mutableStateOf<String?>(null) }
    var cardInfo by remember { mutableStateOf<CardInfoDto?>(null) }
    var receiptBusy by remember { mutableStateOf(false) }
    var receiptFeedback by remember { mutableStateOf<String?>(null) }
    var receiptIsError by remember { mutableStateOf(false) }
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
            runCatching { walletApi.getCardInfo(baseUrl, token) }
                .onSuccess { cardInfo = it }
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
        var trialDeadlineMs by remember(authState) { mutableStateOf(repository.loadTrialVerifyDeadlineMs()) }
        val trialBotUrl = remember(authState) { repository.loadTrialBotUrl() }
        var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(trialDeadlineMs) {
            if (trialDeadlineMs > 0L) {
                var ticks = 0
                while (trialDeadlineMs > 0L && System.currentTimeMillis() < trialDeadlineMs + 5_000L) {
                    nowMs = System.currentTimeMillis()
                    if (ticks % 3 == 0) {
                        when (val outcome = authRepository.checkTrialStatus()) {
                            is TrialStatusOutcome.Verified -> {
                                trialDeadlineMs = 0L
                                Toast.makeText(context, outcome.messageFa, Toast.LENGTH_LONG).show()
                                break
                            }
                            is TrialStatusOutcome.SwitchedToExisting -> {
                                trialDeadlineMs = 0L
                                Toast.makeText(context, outcome.messageFa, Toast.LENGTH_LONG).show()
                                // Reconnect VPN so sing-box switches from disabled trial to user's real subscription
                                onDisconnectClick()
                                delay(600L)
                                onConnectClick()
                                break
                            }
                            is TrialStatusOutcome.Revoked -> {
                                trialDeadlineMs = 0L
                                onDisconnectClick()
                                Toast.makeText(context, outcome.messageFa, Toast.LENGTH_LONG).show()
                                break
                            }
                            TrialStatusOutcome.Pending -> Unit
                        }
                    }
                    ticks += 1
                    delay(1000L)
                }
                nowMs = System.currentTimeMillis()
            }
        }
        val trialRemainingSec = ((trialDeadlineMs - nowMs) / 1000L).coerceAtLeast(0L)

        Column(modifier = Modifier.padding(innerPadding)) {
            if (trialDeadlineMs > 0L && trialBotUrl.isNotBlank() && trialRemainingSec > 0L) {
                val mins = trialRemainingSec / 60L
                val secs = trialRemainingSec % 60L
                val countdown = String.format(Locale.US, "%02d:%02d", mins, secs)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2B210B))
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "تایید تست رایگان تا $countdown دیگر",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFD54F),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "برای جلوگیری از ابطال اکانت تست، ربات تلگرام را استارت کنید و شماره ایران خود را به اشتراک بگذارید.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFFECB3)
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { openExternalUrl(context, trialBotUrl) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("تایید شماره در ربات تلگرام", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            Box(modifier = Modifier.weight(1f)) {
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
                    isProbing = vpnStatus.isProbing,
                    probeStageMessage = vpnStatus.probeStageMessage,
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
                    onFindFastestClick = {
                        if (repository.loadConfigs().isEmpty()) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.connect_no_configs),
                                Toast.LENGTH_LONG,
                            ).show()
                            onSyncNowClick()
                        } else {
                            onFindFastestClick()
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
                    cardInfo = cardInfo,
                    receiptBusy = receiptBusy,
                    receiptFeedback = receiptFeedback,
                    receiptIsError = receiptIsError,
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
                    onSubmitReceipt = { amountToman, trackingCode, imgBytes, imgName, imgMime ->
                        if (token.isBlank()) return@WalletTab
                        receiptBusy = true
                        receiptFeedback = null
                        receiptIsError = false
                        scope.launch {
                            runCatching {
                                walletApi.submitReceiptWithImage(
                                    baseUrl = baseUrl,
                                    token = token,
                                    amountToman = amountToman,
                                    trackingCode = trackingCode,
                                    imageBytes = imgBytes,
                                    imageFilename = imgName,
                                    imageMime = imgMime,
                                )
                            }.onSuccess { res ->
                                receiptIsError = false
                                receiptFeedback = if (res.ocrStatus == "MATCHED") {
                                    "رسید #${res.id} با موفقیت تایید اولیه شد و برای تایید نهایی به ادمین ارسال گردید."
                                } else {
                                    "رسید #${res.id} ثبت شد و جهت بررسی و تایید نهایی به ادمین ارسال گردید."
                                }
                            }.onFailure { err ->
                                receiptIsError = true
                                receiptFeedback = err.message ?: "خطا در ارسال یا بررسی رسید"
                            }
                            receiptBusy = false
                        }
                    }
                )

                3 -> SettingsTab(
                    themeMode = themeMode,
                    appLanguage = appLanguage,
                    bypassRegion = bypassRegion,
                    diagnosticsEnabled = diagnosticsEnabled,
                    isSyncing = isSyncing,
                    syncStatusMessage = syncStatusMessage,
                    syncIsError = syncIsError,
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
                    onSyncNow = {
                        syncStatusMessage = null
                        syncIsError = false
                        scope.launch {
                            val result = authRepository.syncIfNeeded(force = true)
                            result.onSuccess { bundle ->
                                syncIsError = false
                                val count = bundle?.configUris?.size ?: repository.loadConfigs().size
                                syncStatusMessage = "همگام‌سازی با موفقیت انجام شد ($count کانفیگ دریافت شد)."
                            }.onFailure { err ->
                                syncIsError = true
                                syncStatusMessage = "خطا در همگام‌سازی: ${err.message ?: "اتصال به سرور ناموفق بود"}"
                            }
                        }
                    },
                    onSignOut = onLogoutClick,
                )
            }
            }
        }
    }
}
