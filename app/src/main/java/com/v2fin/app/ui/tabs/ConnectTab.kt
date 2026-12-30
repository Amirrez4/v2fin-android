package com.v2fin.app.ui.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.v2fin.app.R
import com.v2fin.app.model.VpnConnectionState
import com.v2fin.app.ui.theme.V2FinColors

enum class ConnectionUiState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DEGRADED,
    CONNECTION_LOST,
    CONNECTION_FAILED
}

fun VpnConnectionState.toUiState(): ConnectionUiState = when (this) {
    VpnConnectionState.DISCONNECTED -> ConnectionUiState.DISCONNECTED
    VpnConnectionState.CONNECTING -> ConnectionUiState.CONNECTING
    VpnConnectionState.CONNECTED -> ConnectionUiState.CONNECTED
    VpnConnectionState.DEGRADED -> ConnectionUiState.DEGRADED
    VpnConnectionState.CONNECTION_LOST -> ConnectionUiState.CONNECTION_LOST
    VpnConnectionState.CONNECTION_FAILED -> ConnectionUiState.CONNECTION_FAILED
}

@Composable
fun ConnectTab(
    state: ConnectionUiState,
    carrierName: String,
    activeRouteName: String,
    latencyMs: Int,
    accountUsername: String,
    statusMessage: String = "",
    errorReason: String = "",
    isSyncing: Boolean = false,
    isProbing: Boolean = false,
    probeStageMessage: String = "",
    onToggleConnection: () -> Unit,
    onFindFastestClick: () -> Unit = {},
    onSyncClick: () -> Unit,
) {
    val ringBrush = when (state) {
        ConnectionUiState.CONNECTED -> Brush.linearGradient(listOf(V2FinColors.Emerald, V2FinColors.Cyan))
        ConnectionUiState.CONNECTING,
        ConnectionUiState.DEGRADED -> Brush.linearGradient(listOf(V2FinColors.Amber, V2FinColors.Cyan))
        ConnectionUiState.CONNECTION_LOST,
        ConnectionUiState.CONNECTION_FAILED -> Brush.linearGradient(listOf(V2FinColors.Rose, V2FinColors.Amber))
        ConnectionUiState.DISCONNECTED -> Brush.linearGradient(listOf(V2FinColors.Cyan, V2FinColors.Purple))
    }

    val stateLabel = when (state) {
        ConnectionUiState.CONNECTED -> stringResource(R.string.status_connected)
        ConnectionUiState.CONNECTING -> stringResource(R.string.status_connecting)
        ConnectionUiState.DEGRADED -> stringResource(R.string.status_degraded)
        ConnectionUiState.CONNECTION_LOST -> stringResource(R.string.status_connection_lost)
        ConnectionUiState.CONNECTION_FAILED -> stringResource(R.string.status_connection_failed)
        ConnectionUiState.DISCONNECTED -> stringResource(R.string.status_disconnected)
    }

    val stateColor = when (state) {
        ConnectionUiState.CONNECTED -> V2FinColors.Emerald
        ConnectionUiState.CONNECTING, ConnectionUiState.DEGRADED -> V2FinColors.Amber
        ConnectionUiState.CONNECTION_LOST, ConnectionUiState.CONNECTION_FAILED -> V2FinColors.Rose
        ConnectionUiState.DISCONNECTED -> MaterialTheme.colorScheme.onBackground
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "V2Fin",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                )
                Text(
                    text = accountUsername.ifBlank { stringResource(R.string.app_name) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Card(
                shape = RoundedCornerShape(999.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Public,
                        contentDescription = null,
                        tint = V2FinColors.Cyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.location_finland),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))

        Box(
            modifier = Modifier
                .size(188.dp)
                .clip(CircleShape)
                .background(ringBrush)
                .padding(5.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface)
                .clickable(onClick = onToggleConnection),
            contentAlignment = Alignment.Center,
        ) {
            if (state == ConnectionUiState.CONNECTING) {
                CircularProgressIndicator(
                    color = V2FinColors.Cyan,
                    strokeWidth = 4.dp,
                    modifier = Modifier.size(56.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.PowerSettingsNew,
                    contentDescription = null,
                    tint = stateColor,
                    modifier = Modifier.size(68.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stateLabel,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = stateColor,
        )
        Text(
            text = statusMessage.ifBlank {
                if (state == ConnectionUiState.CONNECTED || state == ConnectionUiState.DEGRADED) {
                    stringResource(R.string.tap_to_disconnect)
                } else {
                    stringResource(R.string.tap_to_connect)
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (errorReason.isNotBlank()) {
            Spacer(modifier = Modifier.height(12.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = errorReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MetricCard(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.carrier_label),
                value = carrierName.ifBlank { "Auto" },
                iconColor = V2FinColors.Cyan,
            )
            MetricCard(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.best_route_label),
                value = if (latencyMs > 0) "${activeRouteName.ifBlank { "FI" }} · $latencyMs ms" else activeRouteName.ifBlank { "FI Auto" },
                iconColor = V2FinColors.Emerald,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !isProbing, onClick = onFindFastestClick),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isProbing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = V2FinColors.Emerald,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = null,
                        tint = V2FinColors.Emerald,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isProbing) {
                            probeStageMessage.ifBlank { "در حال تست دقیق همه کانفیگ‌ها..." }
                        } else {
                            "تست دقیق همه کانفیگ‌ها و اتصال به سریع‌ترین"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = V2FinColors.Emerald,
                    )
                    Text(
                        text = "بررسی سرعت و پینگ تمام سرورها و اتصال خودکار به بهترین سرور",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onSyncClick),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = V2FinColors.Cyan,
                        )
                    } else {
                        Icon(Icons.Default.Sync, contentDescription = null, tint = V2FinColors.Cyan)
                    }
                    Text(
                        text = stringResource(R.string.auto_sync_active),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricCard(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    iconColor: Color,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Default.Bolt, contentDescription = null, tint = iconColor, modifier = Modifier.size(16.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}
