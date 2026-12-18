package com.smartv2ray.app.ui

import android.content.pm.ApplicationInfo
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartv2ray.app.core.IranBypassPresets
import com.smartv2ray.app.data.AppRepository
import com.smartv2ray.app.data.AuthRepository
import com.smartv2ray.app.data.TelemetryRepository
import com.smartv2ray.app.model.AppSettings
import com.smartv2ray.app.model.AuthState
import com.smartv2ray.app.model.ClientAccount
import com.smartv2ray.app.model.InstalledAppInfo
import com.smartv2ray.app.model.VpnStatus
import com.smartv2ray.app.service.SmartVpnService
import com.smartv2ray.app.ui.tabs.EnhancedAnalyticsTab
import com.smartv2ray.app.ui.tabs.EnhancedConfigsTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    repository: AppRepository,
    telemetryRepository: TelemetryRepository,
    authRepository: AuthRepository,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onForceProbeClick: () -> Unit,
    onSelectProxy: (String) -> Unit,
    onClearManualOverride: () -> Unit = {},
    onBackgroundScheduleChanged: (Boolean, Int) -> Unit,
    onRunBackgroundProbeNow: () -> Unit,
    onExportTelemetryCsv: () -> Unit,
    onExportDiagnosticReport: () -> Unit = {},
    onSyncNowClick: () -> Unit = {},
    onLogoutClick: () -> Unit = {}
) {
    val vpnStatus by SmartVpnService.status.collectAsState()
    val configs by repository.configsFlow.collectAsState()
    val settings by repository.settingsFlow.collectAsState()
    val authState by authRepository.authState.collectAsState()
    val isSyncing by authRepository.isSyncing.collectAsState()
    val syncFeedback by authRepository.syncFeedback.collectAsState()

    val isManualMode = authState is AuthState.ManualMode
    val advancedUnlocked = settings.clientModeAdvancedUnlocked || isManualMode
    val authenticatedAccount = (authState as? AuthState.Authenticated)?.account

    var selectedTab by remember { mutableIntStateOf(0) }
    var showLogoutDialog by remember { mutableStateOf(false) }

    LaunchedEffect(advancedUnlocked) {
        if (!advancedUnlocked && selectedTab > 1) {
            selectedTab = 0
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(if (isManualMode) "بازگشت به صفحه ورود؟" else "خروج از حساب کاربری؟") },
            text = {
                Text(
                    if (vpnStatus.isConnected || vpnStatus.isConnecting) {
                        "با خروج از این بخش، اتصال VPN فعلی نیز قطع می‌شود."
                    } else if (isManualMode) {
                        "به صفحه ورود حساب کاربری بازمی‌گردید."
                    } else {
                        "نشست کاربری و سرورهای همگام‌سازی‌شده این حساب پاک می‌شوند."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    onLogoutClick()
                }) {
                    Text("تایید و خروج", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) { Text("انصراف") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("V2Fin", fontWeight = FontWeight.Bold)
                        Text(
                            text = when {
                                authenticatedAccount != null -> "حساب: ${authenticatedAccount.username}"
                                isManualMode -> "حالت دستی (ادمین)"
                                else -> "اتصال هوشمند و پایدار"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    if (authenticatedAccount != null) {
                        IconButton(onClick = onSyncNowClick, enabled = !isSyncing) {
                            if (isSyncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Icon(
                                    Icons.Default.Sync,
                                    contentDescription = "همگام‌سازی",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    IconButton(onClick = { showLogoutDialog = true }) {
                        Icon(
                            Icons.Default.Logout,
                            contentDescription = "خروج",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.PowerSettingsNew, contentDescription = null) },
                    label = { Text("اتصال") }
                )
                if (advancedUnlocked) {
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Dns, contentDescription = null) },
                        label = { Text("کانفیگ (${configs.size})") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Shield, contentDescription = null) },
                        label = { Text("بایپس") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        icon = { Icon(Icons.Default.BarChart, contentDescription = null) },
                        label = { Text("آمار") }
                    )
                } else {
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text("تنظیمات") }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            if (advancedUnlocked) {
                when (selectedTab) {
                    0 -> DashboardTab(
                        vpnStatus = vpnStatus,
                        configCount = configs.size,
                        account = authenticatedAccount,
                        isManualMode = isManualMode,
                        advancedUnlocked = true,
                        isSyncing = isSyncing,
                        syncFeedback = syncFeedback,
                        onToggleConnect = {
                            if (vpnStatus.isConnected || vpnStatus.isConnecting) {
                                onDisconnectClick()
                            } else {
                                onConnectClick()
                            }
                        },
                        onForceProbeClick = onForceProbeClick,
                        onClearManualOverride = onClearManualOverride,
                        onSyncNowClick = onSyncNowClick
                    )
                    1 -> EnhancedConfigsTab(
                        configs = configs,
                        vpnStatus = vpnStatus,
                        subscriptionUrl = settings.subscriptionUrl,
                        onConfigsChanged = { newList -> repository.saveConfigs(newList) },
                        onSubscriptionUrlChanged = { newUrl ->
                            repository.saveSettings(settings.copy(subscriptionUrl = newUrl))
                        },
                        onSelectProxy = onSelectProxy
                    )
                    2 -> IranBypassAndSettingsTab(
                        settings = settings,
                        account = authenticatedAccount,
                        isManualMode = isManualMode,
                        onSettingsChanged = { newSettings -> repository.saveSettings(newSettings) },
                        onLogoutRequest = { showLogoutDialog = true }
                    )
                    3 -> EnhancedAnalyticsTab(
                        configs = configs,
                        settings = settings,
                        vpnConnected = vpnStatus.isConnected,
                        telemetryRepository = telemetryRepository,
                        onSettingsChanged = { newSettings ->
                            repository.saveSettings(newSettings)
                            onBackgroundScheduleChanged(
                                newSettings.backgroundProbeEnabled,
                                newSettings.backgroundProbeIntervalMinutes
                            )
                        },
                        onRunBackgroundProbeNow = onRunBackgroundProbeNow,
                        onExportTelemetryCsv = onExportTelemetryCsv,
                        onExportDiagnosticReport = onExportDiagnosticReport
                    )
                }
            } else {
                when (selectedTab) {
                    0 -> DashboardTab(
                        vpnStatus = vpnStatus,
                        configCount = configs.size,
                        account = authenticatedAccount,
                        isManualMode = false,
                        advancedUnlocked = false,
                        isSyncing = isSyncing,
                        syncFeedback = syncFeedback,
                        onToggleConnect = {
                            if (vpnStatus.isConnected || vpnStatus.isConnecting) {
                                onDisconnectClick()
                            } else {
                                onConnectClick()
                            }
                        },
                        onForceProbeClick = onForceProbeClick,
                        onClearManualOverride = onClearManualOverride,
                        onSyncNowClick = onSyncNowClick
                    )
                    else -> ClientProfileAndSettingsTab(
                        account = authenticatedAccount,
                        settings = settings,
                        configCount = configs.size,
                        isSyncing = isSyncing,
                        onSettingsChanged = { newSettings -> repository.saveSettings(newSettings) },
                        onSyncNowClick = onSyncNowClick,
                        onLogoutRequest = { showLogoutDialog = true }
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardTab(
    vpnStatus: VpnStatus,
    configCount: Int,
    account: ClientAccount?,
    isManualMode: Boolean,
    advancedUnlocked: Boolean,
    isSyncing: Boolean,
    syncFeedback: String?,
    onToggleConnect: () -> Unit,
    onForceProbeClick: () -> Unit,
    onClearManualOverride: () -> Unit = {},
    onSyncNowClick: () -> Unit = {}
) {
    val connected = vpnStatus.isConnected
    val connecting = vpnStatus.isConnecting
    val accent = when {
        connected -> Color(0xFF34D399)
        connecting -> Color(0xFF79BFEA)
        else -> MaterialTheme.colorScheme.primary
    }

    val infiniteTransition = rememberInfiniteTransition(label = "connect_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(top = 16.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (account != null) {
            item {
                AccountQuotaCard(
                    account = account,
                    configCount = configCount,
                    isSyncing = isSyncing,
                    syncFeedback = syncFeedback,
                    onSyncNowClick = onSyncNowClick
                )
            }
        }

        // Animated Connect/Disconnect Hero Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp, horizontal = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(128.dp)
                            .scale(if (connecting) pulseScale else 1f)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = if (connecting) 0.20f else 0.13f))
                            .clickable { onToggleConnect() },
                        contentAlignment = Alignment.Center
                    ) {
                        if (connecting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(114.dp),
                                color = accent,
                                strokeWidth = 3.5.dp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .clip(CircleShape)
                                .background(accent),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.PowerSettingsNew,
                                contentDescription = "تغییر وضعیت اتصال",
                                tint = Color(0xFF06251D),
                                modifier = Modifier.size(44.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = when {
                            connected -> "اتصال برقرار است"
                            connecting -> "در حال اتصال..."
                            else -> "آماده اتصال"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            connected -> "ترافیک شما از تونل امن عبور می‌کند"
                            connecting -> vpnStatus.statusMessage
                            else -> "برای شروع، دکمه زیر را لمس کنید"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onToggleConnect,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when {
                                connected -> Color(0xFFB45353)
                                connecting -> Color(0xFF334E68)
                                else -> MaterialTheme.colorScheme.primary
                            },
                            contentColor = when {
                                connected || connecting -> Color.White
                                else -> MaterialTheme.colorScheme.onPrimary
                            }
                        )
                    ) {
                        if (connecting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("در حال اتصال... (لغو)", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(
                                if (connected) Icons.Default.LinkOff else Icons.Default.PowerSettingsNew,
                                contentDescription = null
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(if (connected) "قطع اتصال" else "اتصال امن", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Live Traffic Speed & Session Usage Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SwapVert, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("ترافیک زنده و مصرف نشست", fontWeight = FontWeight.SemiBold)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TrafficStatTile(
                            label = "سرعت دانلود زنده",
                            speedValue = if (connected) formatSpeedMbps(vpnStatus.rxBytesPerSec) else "0.00",
                            unit = "Mbps",
                            subLabel = "دریافتی نشست: ${formatBytes(vpnStatus.sessionRxBytes)}",
                            icon = Icons.Default.ArrowDownward,
                            accent = Color(0xFF56D6B0),
                            modifier = Modifier.weight(1f)
                        )
                        TrafficStatTile(
                            label = "سرعت آپلود زنده",
                            speedValue = if (connected) formatSpeedMbps(vpnStatus.txBytesPerSec) else "0.00",
                            unit = "Mbps",
                            subLabel = "ارسالی نشست: ${formatBytes(vpnStatus.sessionTxBytes)}",
                            icon = Icons.Default.ArrowUpward,
                            accent = Color(0xFF79BFEA),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Active Server & Smart Auto-Switch Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Dns, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("سرور فعال و سوییچ هوشمند", fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Surface(shape = RoundedCornerShape(50), color = accent.copy(alpha = .14f)) {
                            Text(
                                text = when {
                                    connected -> "متصل"
                                    connecting -> "در حال اتصال"
                                    else -> "آماده"
                                },
                                color = accent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(vpnStatus.activeName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        vpnStatus.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (vpnStatus.currentOperatorLabel.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "شبکه فعال: ${vpnStatus.currentOperatorLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    if (vpnStatus.predictionExplanation.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            vpnStatus.predictionExplanation,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (vpnStatus.manualOverrideActive && connected) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "قفل انتخاب دستی فعال است",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFFCA28)
                            )
                            TextButton(
                                onClick = onClearManualOverride,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("آزادسازی خودکار", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (vpnStatus.isProbing && vpnStatus.probeStageMessage.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            vpnStatus.probeStageMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Probe Performance Summary Row
        item {
            val m = vpnStatus.activeMetrics
            Text(
                "کیفیت سرور فعال",
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                MetricCard(
                    "سرعت تست",
                    if (m?.isAlive == true) String.format(Locale.US, "%.2f", m.downloadMbps) else "—",
                    "Mbps",
                    Icons.Default.Download,
                    Modifier.weight(1f)
                )
                MetricCard(
                    "پایداری",
                    if (m?.isAlive == true) "${(m.stabilityRate * 100).toInt()}" else "—",
                    "%",
                    Icons.Default.Shield,
                    Modifier.weight(1f)
                )
                MetricCard(
                    "تأخیر",
                    if (m?.isAlive == true) "${m.ttfbMs}" else "—",
                    "ms",
                    Icons.Default.Bolt,
                    Modifier.weight(1f)
                )
            }
        }

        if (connected) {
            item {
                OutlinedButton(
                    onClick = onForceProbeClick,
                    enabled = !vpnStatus.isProbing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (vpnStatus.isProbing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Speed, null)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (vpnStatus.isProbing) "در حال بررسی سرورها…" else "بررسی کیفیت و انتخاب هوشمند")
                }
            }
        }

        if (!connected && !connecting && configCount == 0) {
            item {
                Surface(
                    color = Color(0xFF5B431D).copy(alpha = .25f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, null, tint = Color(0xFFFFC46B))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = if (isManualMode || advancedUnlocked) {
                                    "هنوز کانفیگی اضافه نشده است. از بخش «کانفیگ» یک لینک یا ساب‌اسکریپشن وارد کنید."
                                } else {
                                    "هنوز سروری همگام‌سازی نشده است. دکمه همگام‌سازی را بزنید."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (account != null) {
                            Button(
                                onClick = onSyncNowClick,
                                enabled = !isSyncing,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (isSyncing) "در حال همگام‌سازی..." else "دریافت سرورها")
                            }
                        }
                    }
                }
            }
        }

        // Clean Activity Summary
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Terminal, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("گزارش فعالیت", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text(
                    "${vpnStatus.recentLogs.size} رویداد",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF101923))
            ) {
                if (vpnStatus.recentLogs.isEmpty()) {
                    Text(
                        "گزارشی برای نمایش وجود ندارد.",
                        Modifier.padding(16.dp),
                        color = Color(0xFF9AAAB8),
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Column(Modifier.padding(12.dp)) {
                        vpnStatus.recentLogs.take(25).forEach { log ->
                            Text(
                                "›  $log",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFB7C7D5),
                                modifier = Modifier.padding(vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountQuotaCard(
    account: ClientAccount,
    configCount: Int,
    isSyncing: Boolean,
    syncFeedback: String?,
    onSyncNowClick: () -> Unit
) {
    val isActive = account.enabled && !account.isExpired
    val statusColor = if (isActive) Color(0xFF56D6B0) else Color(0xFFFF7777)
    val statusText = when {
        !account.enabled -> "غیرفعال"
        account.isExpired -> "منقضی شده"
        else -> "فعال"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF102A24))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AccountCircle, contentDescription = null, tint = Color(0xFF56D6B0))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = account.username.ifBlank { "کاربر" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "$configCount سرور همگام‌سازی‌شده",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF9ED7C6)
                    )
                }
                Surface(shape = RoundedCornerShape(50), color = statusColor.copy(alpha = 0.16f)) {
                    Text(
                        text = statusText,
                        color = statusColor,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (!account.isUnlimited && account.totalBytes > 0L) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "مصرف: ${formatBytes(account.usedBytes)} از ${formatBytes(account.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "باقیمانده: ${formatBytes(account.remainingBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF9ED7C6)
                        )
                    }
                    LinearProgressIndicator(
                        progress = { account.usageFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = if (account.usageFraction > 0.9f) Color(0xFFFF7777) else Color(0xFF56D6B0),
                        trackColor = Color(0xFF1D4037)
                    )
                }
            } else {
                Text(
                    text = "مصرف حجم: ${formatBytes(account.usedBytes)} (حجم نامحدود)",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9ED7C6)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = formatExpiryRemaining(account.expiryEpochMs, account.isExpired),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (account.isExpired) Color(0xFFFF8A8A) else Color(0xFFEAF1F7)
                    )
                    if (account.lastSyncedAtMs > 0L) {
                        val timeStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(account.lastSyncedAtMs))
                        Text(
                            text = "آخرین همگام‌سازی: $timeStr",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF9ED7C6)
                        )
                    }
                }

                FilledTonalButton(
                    onClick = onSyncNowClick,
                    enabled = !isSyncing,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("همگام‌سازی...")
                    } else {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("همگام‌سازی")
                    }
                }
            }

            if (!syncFeedback.isNullOrBlank()) {
                Text(
                    text = syncFeedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
private fun TrafficStatTile(
    label: String,
    speedValue: String,
    unit: String,
    subLabel: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF101923)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(speedValue, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = accent)
                Spacer(Modifier.width(4.dp))
                Text(unit, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(subLabel, style = MaterialTheme.typography.labelSmall, color = Color(0xFF9AAAB8), maxLines = 1)
        }
    }
}

@Composable
private fun MetricCard(
    label: String,
    value: String,
    unit: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 13.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (value != "—") {
                    Text(
                        " $unit",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ClientProfileAndSettingsTab(
    account: ClientAccount?,
    settings: AppSettings,
    configCount: Int,
    isSyncing: Boolean,
    onSettingsChanged: (AppSettings) -> Unit,
    onSyncNowClick: () -> Unit,
    onLogoutRequest: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("حساب کاربری و تنظیمات", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "تنظیمات ساده برای اتصال پایدار و بدون دردسر",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (account != null) {
            item {
                AccountQuotaCard(
                    account = account,
                    configCount = configCount,
                    isSyncing = isSyncing,
                    syncFeedback = null,
                    onSyncNowClick = onSyncNowClick
                )
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("تنظیمات عمومی", fontWeight = FontWeight.Bold)

                    SettingToggleRow(
                        title = "خروج مستقیم سایت‌ها و اپ‌های ایرانی",
                        subtitle = "بانک‌ها، پیام‌رسان‌ها و سایت‌های .ir بدون VPN باز می‌شوند",
                        checked = settings.iranGeoBypassEnabled,
                        onCheckedChange = { onSettingsChanged(settings.copy(iranGeoBypassEnabled = it)) }
                    )

                    SettingToggleRow(
                        title = "اتصال خودکار پس از ورود",
                        subtitle = "بلافاصله پس از لاگین، تونل هوشمند فعال شود",
                        checked = settings.autoConnectOnLogin,
                        onCheckedChange = { onSettingsChanged(settings.copy(autoConnectOnLogin = it)) }
                    )

                    SettingToggleRow(
                        title = "اعلان بازیابی اضطراری اتصال",
                        subtitle = "اطلاع‌رسانی هنگام تعویض خودکار سرور در زمان اختلال",
                        checked = settings.notifyOnEmergencyFailover,
                        onCheckedChange = { onSettingsChanged(settings.copy(notifyOnEmergencyFailover = it)) }
                    )
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingToggleRow(
                        title = "حالت پیشرفته (ادمین)",
                        subtitle = "باز کردن تب‌های مدیریت دستی کانفیگ، لیست اپ‌های بایپس و آمار دقیق پروتکل‌ها",
                        checked = settings.clientModeAdvancedUnlocked,
                        onCheckedChange = { onSettingsChanged(settings.copy(clientModeAdvancedUnlocked = it)) }
                    )
                }
            }
        }

        item {
            OutlinedButton(
                onClick = onLogoutRequest,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Icon(Icons.Default.Logout, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("خروج از حساب کاربری", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun IranBypassAndSettingsTab(
    settings: AppSettings,
    account: ClientAccount?,
    isManualMode: Boolean,
    onSettingsChanged: (AppSettings) -> Unit,
    onLogoutRequest: () -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var installedApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val apps = pm.getInstalledApplications(0)
                .filter {
                    (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                        IranBypassPresets.DEFAULT_IRANIAN_PACKAGES.contains(it.packageName)
                }
                .filter { it.packageName != context.packageName }
                .map {
                    val label = pm.getApplicationLabel(it).toString()
                    InstalledAppInfo(
                        packageName = it.packageName,
                        label = label,
                        isIranianPreset = IranBypassPresets.isLikelyIranianApp(it.packageName, label)
                    )
                }
                .sortedWith(compareByDescending<InstalledAppInfo> { it.isIranianPreset }.thenBy { it.label })
            installedApps = apps
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("بایپس و تنظیمات پیشرفته", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "مدیریت رفتار اتصال و اپلیکیشن‌های خارج از VPN",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onLogoutRequest) {
                Text(if (isManualMode) "ورود با حساب" else "خروج", color = MaterialTheme.colorScheme.error)
            }
        }
        Spacer(Modifier.height(10.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("تنظیمات تست و سوییچ هوشمند", fontWeight = FontWeight.Bold)

                Text("بازه زمانی بررسی خودکار: هر ${settings.probeIntervalMinutes} دقیقه", fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(3, 5, 10, 15).forEach { min ->
                        FilterChip(
                            selected = settings.probeIntervalMinutes == min,
                            onClick = { onSettingsChanged(settings.copy(probeIntervalMinutes = min)) },
                            label = { Text("$min دق") }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("جلوگیری از تست سنگین هنگام دانلود کاربر", fontSize = 13.sp)
                    Switch(
                        checked = settings.trafficAwareEnabled,
                        onCheckedChange = { onSettingsChanged(settings.copy(trafficAwareEnabled = it)) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("خروج مستقیم دامنه‌های .ir و GeoIP/GeoSite ایران", fontSize = 13.sp)
                    Switch(
                        checked = settings.iranGeoBypassEnabled,
                        onCheckedChange = { onSettingsChanged(settings.copy(iranGeoBypassEnabled = it)) }
                    )
                }

                if (account != null && !isManualMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("حالت پیشرفته (ادمین)", fontSize = 13.sp)
                        Switch(
                            checked = settings.clientModeAdvancedUnlocked,
                            onCheckedChange = { onSettingsChanged(settings.copy(clientModeAdvancedUnlocked = it)) }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text("اپلیکیشن‌های مستثنی از VPN", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text(
            "اپ‌های انتخاب‌شده مستقیماً از اینترنت استفاده می‌کنند.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("جستجوی اپلیکیشن...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(6.dp))

        val filtered = installedApps.filter {
            searchQuery.isBlank() ||
                it.label.contains(searchQuery, ignoreCase = true) ||
                it.packageName.contains(searchQuery, ignoreCase = true)
        }

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(filtered, key = { it.packageName }) { app ->
                val isBypassed = settings.bypassedPackages.contains(app.packageName)
                fun setBypass(checked: Boolean) {
                    val nextBypassed = settings.bypassedPackages.toMutableSet()
                    val nextUnbypassed = settings.explicitlyUnbypassedPackages.toMutableSet()
                    if (checked) {
                        nextBypassed.add(app.packageName)
                        nextUnbypassed.remove(app.packageName)
                    } else {
                        nextBypassed.remove(app.packageName)
                        nextUnbypassed.add(app.packageName)
                    }
                    onSettingsChanged(
                        settings.copy(
                            bypassedPackages = nextBypassed,
                            explicitlyUnbypassedPackages = nextUnbypassed
                        )
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { setBypass(!isBypassed) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isBypassed,
                        onCheckedChange = { checked -> setBypass(checked) }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = app.label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (app.isIranianPreset) "${app.packageName} (پیشنهاد ایرانی)" else app.packageName,
                            fontSize = 11.sp,
                            color = if (app.isIranianPreset) MaterialTheme.colorScheme.primary else Color(0xFF90A4AE)
                        )
                    }
                }
            }
        }
    }
}

private fun formatSpeedMbps(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0.00"
    val mbps = (bytesPerSec * 8.0) / 1_000_000.0
    return String.format(Locale.US, "%.2f", mbps)
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

private fun formatExpiryRemaining(expiryEpochMs: Long, isExpired: Boolean): String {
    if (expiryEpochMs <= 0L) return "مدت اعتبار: نامحدود"
    if (isExpired) return "اعتبار حساب به پایان رسیده است"
    val remainingMs = (expiryEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
    val days = remainingMs / 86_400_000L
    val hours = (remainingMs % 86_400_000L) / 3_600_000L
    return when {
        days > 0L -> "$days روز باقی‌مانده"
        hours > 0L -> "$hours ساعت باقی‌مانده"
        else -> "کمتر از ۱ ساعت باقی‌مانده"
    }
}
