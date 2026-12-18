package com.smartv2ray.app.ui.tabs

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smartv2ray.app.data.TelemetryRepository
import com.smartv2ray.app.data.local.NetworkProfileEntity
import com.smartv2ray.app.data.local.ProbeSampleEntity
import com.smartv2ray.app.data.local.SmartV2RayDatabase
import com.smartv2ray.app.domain.analytics.AnalyticsTimeWindow
import com.smartv2ray.app.domain.analytics.OperatorPerformanceAnalyzer
import com.smartv2ray.app.domain.analytics.OperatorPerformanceSummary
import com.smartv2ray.app.domain.analytics.ProtocolDetailedSummary
import com.smartv2ray.app.domain.network.NetworkContextProvider
import com.smartv2ray.app.domain.smart.RankedServerPrediction
import com.smartv2ray.app.domain.smart.ServerPredictionEngine
import com.smartv2ray.app.model.AppSettings
import com.smartv2ray.app.model.NetworkContext
import com.smartv2ray.app.model.ProxyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun EnhancedAnalyticsTab(
    configs: List<ProxyConfig>,
    settings: AppSettings,
    vpnConnected: Boolean,
    telemetryRepository: TelemetryRepository,
    onSettingsChanged: (AppSettings) -> Unit,
    onRunBackgroundProbeNow: () -> Unit,
    onExportTelemetryCsv: () -> Unit,
    onExportDiagnosticReport: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val predictionEngine = remember { ServerPredictionEngine() }

    var selectedWindow by remember { mutableStateOf(AnalyticsTimeWindow.LAST_7D) }
    var allSamples by remember { mutableStateOf<List<ProbeSampleEntity>>(emptyList()) }
    var operatorSummaries by remember { mutableStateOf<List<OperatorPerformanceSummary>>(emptyList()) }
    var protocolSummaries by remember { mutableStateOf<List<ProtocolDetailedSummary>>(emptyList()) }
    var bestPrediction by remember { mutableStateOf<RankedServerPrediction?>(null) }
    var currentNetCtx by remember { mutableStateOf(NetworkContext()) }
    var lastBgProbeAt by remember { mutableLongStateOf(0L) }
    var feedback by remember { mutableStateOf("") }
    var showClearDialog by remember { mutableStateOf(false) }
    var showWifiLabelDialog by remember { mutableStateOf(false) }
    var wifiLabelInput by remember { mutableStateOf("") }

    fun reloadAll(window: AnalyticsTimeWindow = selectedWindow) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val netCtx = NetworkContextProvider(context).getCurrentContext(
                    optInPublicIpLookup = settings.optInPublicIpIspLookup,
                    isVpnActive = vpnConnected
                )
                val samples = telemetryRepository.getSamplesSince(0L)
                val opStats = OperatorPerformanceAnalyzer.analyzeByOperator(samples, window)
                val protoStats = OperatorPerformanceAnalyzer.analyzeByProtocol(samples, window)
                val pred = predictionEngine.predictBest(configs, samples, netCtx)
                val bgAt = telemetryRepository.getLastBackgroundProbeAt()
                val savedWifi = SmartV2RayDatabase.getInstance(context)
                    .networkProfileDao()
                    .getById(NetworkContextProvider.DEFAULT_WIFI_PROFILE_ID)

                withContext(Dispatchers.Main) {
                    currentNetCtx = netCtx
                    allSamples = samples
                    operatorSummaries = opStats
                    protocolSummaries = protoStats
                    bestPrediction = pred
                    lastBgProbeAt = bgAt
                    wifiLabelInput = savedWifi?.userAssignedIsp.orEmpty()
                }
            }
        }
    }

    LaunchedEffect(configs, selectedWindow) {
        reloadAll(selectedWindow)
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("پاک کردن تاریخچه آمار؟") },
            text = { Text("تمام رکوردهای ذخیره‌شده در دیتابیس Room پاک می‌شوند و قابل بازگشت نیستند.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { telemetryRepository.clearHistory() }
                        reloadAll()
                        feedback = "تاریخچه آمار پاک شد."
                        showClearDialog = false
                    }
                }) { Text("پاک کردن", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("انصراف") }
            }
        )
    }

    if (showWifiLabelDialog) {
        AlertDialog(
            onDismissRequest = { showWifiLabelDialog = false },
            title = { Text("نام‌گذاری ISP شبکه Wi-Fi") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "برای تفکیک دقیق عملکرد پروتکل‌ها روی اینترنت ثابت (بدون ارسال هیچ داده مکانی یا SSID)، نام ارائه‌دهنده Wi-Fi فعلی خود را وارد کنید (مثلاً: Shatel، مخابرات، ایرانسل TD-LTE):",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = wifiLabelInput,
                        onValueChange = { wifiLabelInput = it },
                        label = { Text("نام ISP یا پروفایل Wi-Fi") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val dao = SmartV2RayDatabase.getInstance(context).networkProfileDao()
                            val now = System.currentTimeMillis()
                            dao.upsert(
                                NetworkProfileEntity(
                                    profileId = NetworkContextProvider.DEFAULT_WIFI_PROFILE_ID,
                                    displayLabel = wifiLabelInput.trim(),
                                    networkType = "WiFi",
                                    userAssignedIsp = wifiLabelInput.trim(),
                                    createdAtMs = now,
                                    updatedAtMs = now
                                )
                            )
                        }
                        reloadAll()
                        feedback = "برچسب Wi-Fi ذخیره شد."
                        showWifiLabelDialog = false
                    }
                }) { Text("ذخیره") }
            },
            dismissButton = {
                TextButton(onClick = { showWifiLabelDialog = false }) { Text("انصراف") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("آمار هوشمند و تحلیل اپراتور", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "شبکه فعلی: ${currentNetCtx.displayLabel()} • کل نمونه‌ها: ${allSamples.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { reloadAll(); feedback = "آمار به‌روزرسانی شد." }) {
                    Icon(Icons.Default.Refresh, contentDescription = "به‌روزرسانی", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        if (feedback.isNotBlank()) {
            item {
                Text(feedback, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }

        // Time window filter chips
        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AnalyticsTimeWindow.entries.forEach { win ->
                    FilterChip(
                        selected = selectedWindow == win,
                        onClick = { selectedWindow = win },
                        label = { Text(win.labelFa) }
                    )
                }
            }
        }

        // 1. Smart Predicted Best Config Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF13382E))
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color(0xFF56D6B0))
                        Spacer(Modifier.width(8.dp))
                        Text("بهترین سرور پیش‌بینی‌شده برای شبکه فعلی", fontWeight = FontWeight.Bold)
                    }
                    val pred = bestPrediction
                    if (pred != null) {
                        Text(
                            pred.configName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF56D6B0)
                        )
                        Text(pred.explanation, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "اطمینان مدل: ${(pred.confidence * 100).toInt()}% • سرعت مورد انتظار: ${String.format(Locale.US, "%.1f", pred.expectedMbps)} Mbps",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text("در انتظار جمع‌آوری داده کافی برای پیش‌بینی دقیق...", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // 2. Operator & ISP Intelligence Section
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("عملکرد به تفکیک اپراتور و ISP", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = { showWifiLabelDialog = true }) {
                    Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("برچسب Wi-Fi")
                }
            }
        }

        if (operatorSummaries.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Text(
                        "هنوز داده‌ای در این بازه زمانی ثبت نشده است.",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else {
            items(operatorSummaries) { op ->
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(op.operatorOrIspLabel, fontWeight = FontWeight.Bold)
                            AssistChip(
                                onClick = {},
                                label = { Text("${op.confidenceTier.labelFa} (${op.totalTests})") }
                            )
                        }
                        Text(
                            "میانگین سرعت: ${String.format(Locale.US, "%.2f", op.avgDownloadMbps)} Mbps • میانه پینگ: ${op.medianTtfbMs}ms • موفقیت: ${op.successRatePct}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "بهترین پروتکل: ${op.bestProtocolKey}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // 3. Protocol / Transport / Security Comparison
        item {
            Text("مقایسه پروتکل‌ها (Mbps و میانه پینگ)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }

        items(protocolSummaries) { p ->
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(p.protocolKey, fontWeight = FontWeight.Bold)
                        Text("${p.successRatePct}% موفق", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                    }
                    Text(
                        "سرعت: ${String.format(Locale.US, "%.2f", p.avgDownloadMbps)} Mbps • میانه تأخیر: ${p.medianTtfbMs}ms • تعداد تست: ${p.totalTests}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 4. Background Probe & Smart Settings Card
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("تنظیمات تست پس‌زمینه، هیسترزیس و اعلان‌ها", fontWeight = FontWeight.Bold)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("تست سبک پس‌زمینه (WorkManager)")
                            val lastStr = if (lastBgProbeAt > 0L) {
                                SimpleDateFormat("HH:mm - MM/dd", Locale.US).format(Date(lastBgProbeAt))
                            } else "هنوز اجرا نشده"
                            Text("آخرین اجرا: $lastStr", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = settings.backgroundProbeEnabled,
                            onCheckedChange = { onSettingsChanged(settings.copy(backgroundProbeEnabled = it)) }
                        )
                    }

                    // Hysteresis margin selector
                    Text(
                        "حاشیه هیسترزیس سوییچ خودکار: ${(settings.hysteresisMargin * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.10, 0.20, 0.30).forEach { margin ->
                            FilterChip(
                                selected = kotlin.math.abs(settings.hysteresisMargin - margin) < 0.01,
                                onClick = { onSettingsChanged(settings.copy(hysteresisMargin = margin)) },
                                label = { Text("${(margin * 100).toInt()}%") }
                            )
                        }
                    }

                    // Opt-in public IP ISP lookup
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("تشخیص اختیاری ISP روی Wi-Fi")
                            Text(
                                "فقط زمانی که VPN خاموش است (هرگز آی‌پی خروجی VPN ثبت نمی‌شود)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.optInPublicIpIspLookup,
                            onCheckedChange = { onSettingsChanged(settings.copy(optInPublicIpIspLookup = it)) }
                        )
                    }

                    // Smart notifications toggles
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("اعلان بازیابی اضطراری", style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = settings.notifyOnEmergencyFailover,
                            onCheckedChange = { onSettingsChanged(settings.copy(notifyOnEmergencyFailover = it)) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("اعلان ارتقای هوشمند سرور", style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = settings.notifyOnSmartSwitch,
                            onCheckedChange = { onSettingsChanged(settings.copy(notifyOnSmartSwitch = it)) }
                        )
                    }

                    // Action buttons
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (vpnConnected) {
                                    feedback = "وقتی VPN روشن است تست پس‌زمینه اجرا نمی‌شود."
                                } else {
                                    onRunBackgroundProbeNow()
                                    feedback = "تست سبک پس‌زمینه در صف اجرا قرار گرفت."
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("اجرای تست الان")
                        }
                        Button(
                            onClick = onExportTelemetryCsv,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("خروجی CSV")
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onExportDiagnosticReport,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("گزارش عیب‌یابی")
                        }
                        TextButton(
                            onClick = { showClearDialog = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("پاک کردن آمار", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
