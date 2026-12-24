package com.v2fin.app.ui.tabs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.v2fin.app.R
import com.v2fin.app.data.local.VpnSessionEntity
import com.v2fin.app.data.remote.UsageResponseDto
import com.v2fin.app.model.ClientAccount
import com.v2fin.app.model.ProxyConfig
import com.v2fin.app.model.VpnConnectionState
import com.v2fin.app.model.VpnStatus
import com.v2fin.app.ui.theme.V2FinColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(Locale.US, "%.0f KB", safe / 1024.0)
        else -> "$safe B"
    }
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) String.format(Locale.US, "%02d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

@Composable
fun UsageTab(
    usage: UsageResponseDto?,
    account: ClientAccount?,
    vpnStatus: VpnStatus,
    configs: List<ProxyConfig>,
    recentSessions: List<VpnSessionEntity>,
    isLoading: Boolean = false,
    isSubImporting: Boolean = false,
    errorMessage: String? = null,
    subImportMessage: String? = null,
    savedSubUrls: List<String> = emptyList(),
    onSelectRangeDays: (Int) -> Unit,
    onRefresh: () -> Unit,
    onSelectProxy: (String) -> Unit,
    onImportSubscriptions: (List<String>) -> Unit,
) {
    var subTab by remember { mutableIntStateOf(0) } // 0 = Subscription Quota, 1 = Live Stats & Configs
    var selectedRange by remember { mutableIntStateOf(30) }
    var subUrlsInput by remember(savedSubUrls) {
        mutableStateOf(savedSubUrls.joinToString("\n"))
    }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(vpnStatus.isConnected, vpnStatus.activeServerSinceMs) {
        while (vpnStatus.isConnected && vpnStatus.activeServerSinceMs > 0L) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val used = usage?.usedBytes ?: account?.usedBytes ?: 0L
    val limit = usage?.limitBytes ?: account?.totalBytes ?: 0L
    val isUnlimited = usage?.isUnlimited ?: account?.isUnlimited ?: (limit <= 0L)
    val remaining = if (isUnlimited || limit <= 0L) 0L else (limit - used).coerceAtLeast(0L)
    val usedPct = when {
        isUnlimited || limit <= 0L -> 0.0
        usage != null && usage.usedPercent > 0.0 -> usage.usedPercent
        else -> ((used.toDouble() / limit.toDouble()) * 100.0).coerceIn(0.0, 100.0)
    }
    val expiryMs = usage?.expiryEpochMs?.takeIf { it > 0L } ?: account?.expiryEpochMs ?: 0L
    val daysLeft = when {
        usage != null && usage.daysRemaining > 0 -> usage.daysRemaining
        expiryMs > System.currentTimeMillis() -> ((expiryMs - System.currentTimeMillis()) / 86_400_000L).toInt()
        else -> 0
    }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.usage_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        TabRow(selectedTabIndex = subTab) {
            Tab(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                text = { Text(stringResource(R.string.usage_tab_quota)) },
            )
            Tab(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                text = { Text(stringResource(R.string.usage_tab_stats)) },
            )
        }

        if (!errorMessage.isNullOrBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        if (subTab == 0) {
            // === SUBSCRIPTION QUOTA & EXPIRY ===
            val progress = if (isUnlimited || limit <= 0L) 0.2f else (usedPct.toFloat() / 100f).coerceIn(0f, 1f)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Box(modifier = Modifier.size(106.dp), contentAlignment = Alignment.Center) {
                        val trackColor = MaterialTheme.colorScheme.surfaceVariant
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawArc(
                                color = trackColor,
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = 14f, cap = StrokeCap.Round),
                            )
                            drawArc(
                                color = V2FinColors.Cyan,
                                startAngle = -90f,
                                sweepAngle = 360f * progress,
                                useCenter = false,
                                style = Stroke(width = 14f, cap = StrokeCap.Round),
                            )
                        }
                        Text(
                            text = if (isUnlimited) "∞" else String.format(Locale.US, "%.0f%%", usedPct),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = if (isUnlimited) {
                                stringResource(R.string.usage_unlimited)
                            } else {
                                "${stringResource(R.string.usage_remaining)}: ${formatBytes(remaining)}"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        if (!isUnlimited && limit > 0L) {
                            Text(
                                text = "${stringResource(R.string.usage_total_limit)}: ${formatBytes(limit)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "${stringResource(R.string.usage_used)}: ${formatBytes(used)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (expiryMs > 0L) {
                                "${stringResource(R.string.usage_expiry)}: ${dateFmt.format(Date(expiryMs))} ($daysLeft ${stringResource(R.string.usage_days_left)})"
                            } else {
                                "${stringResource(R.string.usage_expiry)}: ${stringResource(R.string.usage_no_expiry)}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = V2FinColors.Cyan,
                        )
                        val updatedAt = usage?.lastUpdatedEpochMs ?: account?.lastSyncedAtMs ?: 0L
                        if (updatedAt > 0L) {
                            Text(
                                text = "${stringResource(R.string.usage_last_updated)}: ${dateFmt.format(Date(updatedAt))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = selectedRange == 7,
                    onClick = {
                        selectedRange = 7
                        onSelectRangeDays(7)
                    },
                    label = { Text(stringResource(R.string.usage_range_7d)) },
                )
                FilterChip(
                    selected = selectedRange == 30,
                    onClick = {
                        selectedRange = 30
                        onSelectRangeDays(30)
                    },
                    label = { Text(stringResource(R.string.usage_range_30d)) },
                )
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    val days = usage?.days.orEmpty()
                    val maxVal = (days.maxOfOrNull { it.totalBytes } ?: 1L).coerceAtLeast(1L)
                    if (days.isEmpty()) {
                        Text(
                            text = stringResource(R.string.usage_no_snapshots),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    } else {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp),
                        ) {
                            val barCount = days.size.coerceAtLeast(1)
                            val gap = 4f
                            val barWidth = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(4f)
                            days.forEachIndexed { idx, item ->
                                val frac = (item.totalBytes.toFloat() / maxVal.toFloat()).coerceIn(0.05f, 1f)
                                val h = size.height * frac
                                drawRoundRect(
                                    color = V2FinColors.Cyan,
                                    topLeft = Offset(idx * (barWidth + gap), size.height - h),
                                    size = Size(barWidth, h),
                                    cornerRadius = CornerRadius(6f, 6f),
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = onRefresh,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(stringResource(R.string.usage_loading))
                } else {
                    Text(stringResource(R.string.usage_refresh))
                }
            }
        } else {
            // === STATISTICS & CONFIGS + SUBSCRIPTION UPDATE WITHOUT VPN ===
            val activeCfg = configs.find { it.tag == vpnStatus.activeTag }
            val activeDuration = if (vpnStatus.isConnected && vpnStatus.activeServerSinceMs > 0L) {
                formatDuration(nowMs - vpnStatus.activeServerSinceMs)
            } else "00:00"

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.stats_active_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${stringResource(R.string.stats_state)}: ${vpnStatus.connectionState.name}", color = if (vpnStatus.connectionState == VpnConnectionState.CONNECTED) V2FinColors.Emerald else V2FinColors.Amber)
                    if (activeCfg != null) {
                        Text("${activeCfg.name} (${activeCfg.protocol})", fontWeight = FontWeight.SemiBold)
                        Text("${activeCfg.server}:${activeCfg.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text(vpnStatus.activeName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val realDelay = vpnStatus.activeMetrics?.ttfbMs?.takeIf { it > 0L }
                    Text(
                        text = "Real Delay: ${realDelay?.let { "$it ms" } ?: "—"} · ${stringResource(R.string.stats_duration)}: $activeDuration",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = "↓ ${formatBytes(vpnStatus.sessionRxBytes)} (${formatBytes(vpnStatus.rxBytesPerSec)}/s) · ↑ ${formatBytes(vpnStatus.sessionTxBytes)} (${formatBytes(vpnStatus.txBytesPerSec)}/s)",
                        style = MaterialTheme.typography.labelMedium,
                        color = V2FinColors.Cyan,
                    )
                }
            }

            // Resilient Subscription Import / Update (multi-endpoint, works without VPN on reachable mirrors)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.sub_import_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.sub_import_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = subUrlsInput,
                        onValueChange = { subUrlsInput = it },
                        label = { Text(stringResource(R.string.sub_urls_label)) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!subImportMessage.isNullOrBlank()) {
                        Text(subImportMessage, style = MaterialTheme.typography.bodySmall, color = V2FinColors.Cyan)
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isSubImporting,
                        onClick = {
                            val list = subUrlsInput.lines().map { it.trim() }.filter { it.isNotBlank() }
                            onImportSubscriptions(list)
                        },
                    ) {
                        if (isSubImporting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(stringResource(R.string.sub_import_btn))
                    }
                }
            }

            if (recentSessions.isNotEmpty()) {
                Text(stringResource(R.string.stats_history_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                recentSessions.take(8).forEach { sess ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("${sess.configName} (${sess.protocol})", fontWeight = FontWeight.SemiBold)
                            Text(
                                "${sess.server}:${sess.port} · ${sess.avgDelayMs}ms · ↓${formatBytes(sess.rxBytes)} ↑${formatBytes(sess.txBytes)} · ${sess.finalState}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (configs.isNotEmpty()) {
                Text(stringResource(R.string.stats_configs_title, configs.size), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                configs.take(25).forEach { cfg ->
                    val m = vpnStatus.metricsMap[cfg.tag]
                    val isActiveCfg = cfg.tag == vpnStatus.activeTag
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isActiveCfg) "● ${cfg.name}" else cfg.name,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isActiveCfg) V2FinColors.Emerald else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${cfg.protocol} · ${cfg.server}:${cfg.port}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (m != null) {
                                    Text(
                                        text = if (m.isAlive) {
                                            "Delay: ${m.ttfbMs}ms · ${String.format(Locale.US, "%.1f", m.downloadMbps)} Mbps · ${(m.stabilityRate * 100).toInt()}%"
                                        } else {
                                            "Failed (${m.errorCategory})"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (m.isAlive) V2FinColors.Cyan else V2FinColors.Rose,
                                    )
                                }
                            }
                            if (vpnStatus.isConnected && !isActiveCfg) {
                                OutlinedButton(onClick = { onSelectProxy(cfg.tag) }) {
                                    Text(stringResource(R.string.stats_use_btn))
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
