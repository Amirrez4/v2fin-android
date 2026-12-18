package com.smartv2ray.app.ui.tabs

import androidx.compose.foundation.clickable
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
import com.smartv2ray.app.core.ConfigParser
import com.smartv2ray.app.data.local.ConfigMetadataEntity
import com.smartv2ray.app.data.local.SmartV2RayDatabase
import com.smartv2ray.app.model.ProxyConfig
import com.smartv2ray.app.model.VpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class ConfigSortMode(val labelFa: String) {
    DEFAULT("پیش‌فرض"),
    FASTEST_MBPS("سریع‌ترین"),
    LOWEST_PING("کمترین پینگ"),
    BEST_SCORE("امتیاز هوشمند")
}

@Composable
fun EnhancedConfigsTab(
    configs: List<ProxyConfig>,
    vpnStatus: VpnStatus,
    subscriptionUrl: String,
    onConfigsChanged: (List<ProxyConfig>) -> Unit,
    onSubscriptionUrlChanged: (String) -> Unit,
    onSelectProxy: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val metaDao = remember { SmartV2RayDatabase.getInstance(context).configMetadataDao() }
    val metadataList by metaDao.observeAll().collectAsState(initial = emptyList())
    val favoriteTags = remember(metadataList) {
        metadataList.filter { it.isFavorite }.map { it.configTag }.toSet()
    }

    var searchQuery by remember { mutableStateOf("") }
    var protocolFilter by remember { mutableStateOf("ALL") }
    var sortMode by remember { mutableStateOf(ConfigSortMode.DEFAULT) }
    var showImportDialog by remember { mutableStateOf(false) }
    var bulkInput by remember { mutableStateOf("") }
    var subInput by remember(subscriptionUrl) { mutableStateOf(subscriptionUrl) }
    var isFetchingSub by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var selectedDetailConfig by remember { mutableStateOf<ProxyConfig?>(null) }

    val duplicateCount = remember(configs) {
        configs.size - configs.distinctBy { "${it.protocol}:${it.server}:${it.port}:${it.name}" }.size
    }

    val filteredConfigs = remember(configs, searchQuery, protocolFilter, sortMode, favoriteTags, vpnStatus.metricsMap) {
        var list = configs.filter { cfg ->
            val matchesQuery = searchQuery.isBlank() ||
                cfg.name.contains(searchQuery, ignoreCase = true) ||
                cfg.server.contains(searchQuery, ignoreCase = true) ||
                cfg.protocol.contains(searchQuery, ignoreCase = true)
            val matchesProto = when (protocolFilter) {
                "ALL" -> true
                "FAV" -> cfg.tag in favoriteTags
                "HYSTERIA2" -> cfg.protocol.equals("hysteria2", ignoreCase = true) ||
                    cfg.protocol.equals("hy2", ignoreCase = true)
                "SS" -> cfg.protocol.equals("Shadowsocks", ignoreCase = true) ||
                    cfg.protocol.equals("SS", ignoreCase = true)
                else -> cfg.protocol.equals(protocolFilter, ignoreCase = true)
            }
            matchesQuery && matchesProto
        }

        list = when (sortMode) {
            ConfigSortMode.DEFAULT -> list.sortedByDescending { it.tag in favoriteTags }
            ConfigSortMode.FASTEST_MBPS -> list.sortedByDescending { vpnStatus.metricsMap[it.tag]?.downloadMbps ?: -1.0 }
            ConfigSortMode.LOWEST_PING -> list.sortedBy {
                val ms = vpnStatus.metricsMap[it.tag]?.ttfbMs ?: -1L
                if (ms > 0L) ms else Long.MAX_VALUE
            }
            ConfigSortMode.BEST_SCORE -> list.sortedByDescending { vpnStatus.metricsMap[it.tag]?.score ?: -1.0 }
        }
        list
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("افزودن کانفیگ یا سابسکریپشن") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = subInput,
                        onValueChange = { subInput = it },
                        label = { Text("لینک سابسکریپشن (https://...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = !isFetchingSub && subInput.isNotBlank(),
                        onClick = {
                            scope.launch {
                                isFetchingSub = true
                                try {
                                    val fetched = withContext(Dispatchers.IO) {
                                        val text = ConfigParser.fetchSubscriptionText(subInput)
                                        ConfigParser.parseBulkText(text)
                                    }
                                    if (fetched.isNotEmpty()) {
                                        onSubscriptionUrlChanged(subInput.trim())
                                        onConfigsChanged(fetched)
                                        feedback = "${fetched.size} کانفیگ از سابسکریپشن بارگذاری شد."
                                        showImportDialog = false
                                    } else {
                                        feedback = "کانفیگ معتبری در لینک سابسکریپشن یافت نشد."
                                    }
                                } catch (e: Exception) {
                                    feedback = "خطا در دریافت سابسکریپشن: ${e.message}"
                                } finally {
                                    isFetchingSub = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isFetchingSub) "در حال دریافت..." else "به‌روزرسانی از لینک سابسکریپشن")
                    }

                    OutlinedTextField(
                        value = bulkInput,
                        onValueChange = { bulkInput = it },
                        label = { Text("یا لینک‌های vless/vmess/trojan/ss/hy2 را اینجا بچسبانید") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val parsed = ConfigParser.parseBulkText(bulkInput)
                    if (parsed.isNotEmpty()) {
                        onConfigsChanged(configs + parsed)
                        feedback = "${parsed.size} کانفیگ جدید اضافه شد."
                        bulkInput = ""
                        showImportDialog = false
                    }
                }) { Text("افزودن دستی") }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("بستن") }
            }
        )
    }

    selectedDetailConfig?.let { cfg ->
        val m = vpnStatus.metricsMap[cfg.tag]
        AlertDialog(
            onDismissRequest = { selectedDetailConfig = null },
            title = { Text(cfg.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("پروتکل: ${cfg.protocol.uppercase()}")
                    Text("سرور: ${cfg.server}:${cfg.port}")
                    if (m != null && m.isAlive) {
                        Text("سرعت دانلود: ${String.format(Locale.US, "%.2f", m.downloadMbps)} Mbps")
                        Text("تأخیر (TTFB): ${m.ttfbMs} ms")
                        Text("پایداری: ${(m.stabilityRate * 100).toInt()}% • جیتر: ${String.format(Locale.US, "%.1f", m.jitterMs)} ms")
                        Text("امتیاز هوشمند: ${String.format(Locale.US, "%.2f", m.score)}")
                    } else {
                        Text("هنوز تست موفقی ثبت نشده است.")
                    }
                }
            },
            confirmButton = {
                if (vpnStatus.isConnected) {
                    TextButton(onClick = {
                        onSelectProxy(cfg.tag)
                        selectedDetailConfig = null
                    }) { Text("سوییچ دستی به این سرور") }
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedDetailConfig = null }) { Text("بستن") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("مدیریت کانفیگ‌ها (${filteredConfigs.size}/${configs.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Button(onClick = { showImportDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("افزودن")
                }
            }
        }

        if (feedback.isNotBlank()) {
            item {
                Text(feedback, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }

        // Search box
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("جستجو بر اساس نام، آدرس یا پروتکل...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "پاک کردن")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Protocol & Favorite Filter Chips
        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    "ALL" to "همه",
                    "FAV" to "علاقه‌مندی‌ها",
                    "VLESS" to "VLESS",
                    "HYSTERIA2" to "Hysteria2",
                    "TROJAN" to "Trojan",
                    "VMESS" to "VMess",
                    "SS" to "SS"
                )
                    .forEach { (key, label) ->
                        FilterChip(
                            selected = protocolFilter == key,
                            onClick = { protocolFilter = key },
                            label = { Text(label) }
                        )
                    }
            }
        }

        // Sort Chips + Duplicate Cleanup
        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ConfigSortMode.entries.forEach { mode ->
                    AssistChip(
                        onClick = { sortMode = mode },
                        label = { Text(mode.labelFa) },
                        colors = if (sortMode == mode) {
                            AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                        } else {
                            AssistChipDefaults.assistChipColors()
                        }
                    )
                }
                if (duplicateCount > 0) {
                    AssistChip(
                        onClick = {
                            val deduped = configs.distinctBy { "${it.protocol}:${it.server}:${it.port}:${it.name}" }
                            onConfigsChanged(deduped)
                            feedback = "$duplicateCount کانفیگ تکراری حذف شد."
                        },
                        label = { Text("حذف $duplicateCount تکراری") }
                    )
                }
            }
        }

        items(filteredConfigs, key = { it.id }) { cfg ->
            val isActive = vpnStatus.isConnected && vpnStatus.activeTag == cfg.tag
            val isFav = cfg.tag in favoriteTags
            val metrics = vpnStatus.metricsMap[cfg.tag]

            Card(
                modifier = Modifier.fillMaxWidth().clickable { selectedDetailConfig = cfg },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isActive) Color(0xFF153A30) else MaterialTheme.colorScheme.surface
                )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                cfg.name,
                                fontWeight = FontWeight.Bold,
                                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                            if (isActive) {
                                Spacer(Modifier.width(6.dp))
                                Text("• متصل", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text(
                            "${cfg.protocol.uppercase()} • ${cfg.server}:${cfg.port}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (metrics != null) {
                            val statusText = if (metrics.isAlive) {
                                "${String.format(Locale.US, "%.2f", metrics.downloadMbps)} Mbps • ${metrics.ttfbMs}ms • پایداری ${(metrics.stabilityRate * 100).toInt()}%"
                            } else {
                                "ناموفق در آخرین تست"
                            }
                            Text(
                                statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (metrics.isAlive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    IconButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            metaDao.upsert(
                                ConfigMetadataEntity(
                                    configTag = cfg.tag,
                                    isFavorite = !isFav,
                                    lastUsedAtMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }) {
                        Icon(
                            if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = "علاقه‌مندی",
                            tint = if (isFav) Color(0xFFFFCA28) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (vpnStatus.isConnected && !isActive) {
                        IconButton(onClick = { onSelectProxy(cfg.tag) }) {
                            Icon(Icons.Default.SwapHoriz, contentDescription = "سوییچ", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    IconButton(onClick = {
                        onConfigsChanged(configs.filterNot { it.id == cfg.id })
                    }) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
