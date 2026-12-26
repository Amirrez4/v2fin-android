package com.v2fin.app.ui.tabs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.v2fin.app.BuildConfig
import com.v2fin.app.R
import com.v2fin.app.core.BypassRegion
import com.v2fin.app.data.remote.AppUpdateChecker
import com.v2fin.app.data.remote.AppVersionInfoDto
import com.v2fin.app.ui.theme.AppLanguage
import com.v2fin.app.ui.theme.ThemeMode
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTab(
    themeMode: ThemeMode,
    appLanguage: AppLanguage,
    bypassRegion: BypassRegion,
    diagnosticsEnabled: Boolean,
    isSyncing: Boolean = false,
    syncStatusMessage: String? = null,
    syncIsError: Boolean = false,
    onThemeChange: (ThemeMode) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onBypassRegionChange: (BypassRegion) -> Unit,
    onDiagnosticsToggle: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_language), fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = appLanguage == AppLanguage.SYSTEM,
                        onClick = { onLanguageChange(AppLanguage.SYSTEM) },
                        label = { Text(stringResource(R.string.settings_system)) },
                    )
                    FilterChip(
                        selected = appLanguage == AppLanguage.EN,
                        onClick = { onLanguageChange(AppLanguage.EN) },
                        label = { Text(stringResource(R.string.settings_english)) },
                    )
                    FilterChip(
                        selected = appLanguage == AppLanguage.FA,
                        onClick = { onLanguageChange(AppLanguage.FA) },
                        label = { Text(stringResource(R.string.settings_persian)) },
                    )
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_theme), fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = themeMode == ThemeMode.SYSTEM,
                        onClick = { onThemeChange(ThemeMode.SYSTEM) },
                        label = { Text(stringResource(R.string.settings_system)) },
                    )
                    FilterChip(
                        selected = themeMode == ThemeMode.LIGHT,
                        onClick = { onThemeChange(ThemeMode.LIGHT) },
                        label = { Text(stringResource(R.string.settings_light)) },
                    )
                    FilterChip(
                        selected = themeMode == ThemeMode.DARK,
                        onClick = { onThemeChange(ThemeMode.DARK) },
                        label = { Text(stringResource(R.string.settings_dark)) },
                    )
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_bypass_title), fontWeight = FontWeight.Bold)
                Text(
                    text = stringResource(R.string.settings_bypass_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BypassRegion.entries.forEach { region ->
                        FilterChip(
                            selected = bypassRegion == region,
                            onClick = { onBypassRegionChange(region) },
                            label = {
                                Text(
                                    if (appLanguage == AppLanguage.FA) region.labelFa else region.code,
                                )
                            },
                        )
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_diagnostics), fontWeight = FontWeight.Bold)
                    Text(
                        text = stringResource(R.string.settings_diagnostics_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = diagnosticsEnabled, onCheckedChange = onDiagnosticsToggle)
            }
        }

        Button(
            onClick = onSyncNow,
            enabled = !isSyncing,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isSyncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text("در حال همگام‌سازی کانفیگ‌ها...")
            } else {
                Text(stringResource(R.string.settings_sync_now))
            }
        }
        if (!syncStatusMessage.isNullOrBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (syncIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                ),
            ) {
                Text(
                    text = syncStatusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (syncIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // App update checker card
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var isCheckingUpdate by remember { mutableStateOf(false) }
        var updateInfo by remember { mutableStateOf<AppVersionInfoDto?>(null) }
        var updateStatusMsg by remember { mutableStateOf<String?>(null) }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.update_title), fontWeight = FontWeight.Bold)
                Text(
                    text = stringResource(R.string.settings_version, BuildConfig.APP_VERSION),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!updateStatusMsg.isNullOrBlank()) {
                    Text(updateStatusMsg.orEmpty(), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isCheckingUpdate,
                    onClick = {
                        isCheckingUpdate = true
                        updateStatusMsg = null
                        scope.launch {
                            runCatching { AppUpdateChecker.fetchLatest(BuildConfig.DEFAULT_API_BASE_URL) }
                                .onSuccess { info ->
                                    updateInfo = info
                                    updateStatusMsg = if (AppUpdateChecker.isUpdateAvailable(BuildConfig.APP_VERSION, info.latestVersion)) {
                                        context.getString(R.string.update_available, info.latestVersion)
                                    } else {
                                        context.getString(R.string.update_up_to_date)
                                    }
                                }
                                .onFailure { err ->
                                    updateStatusMsg = err.message ?: "Update check failed"
                                }
                            isCheckingUpdate = false
                        }
                    },
                ) {
                    if (isCheckingUpdate) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.update_checking))
                    } else {
                        Text(stringResource(R.string.update_check))
                    }
                }
                val latest = updateInfo
                if (latest != null && AppUpdateChecker.isUpdateAvailable(BuildConfig.APP_VERSION, latest.latestVersion)) {
                    val dlUrl = latest.downloadUrl.ifBlank { latest.githubReleasesUrl }
                    if (dlUrl.isNotBlank()) {
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { openExternalUrl(context, dlUrl) },
                        ) {
                            Text(stringResource(R.string.update_download))
                        }
                    }
                }
            }
        }

        OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.settings_sign_out))
        }

        Text(
            text = "${stringResource(R.string.settings_license)} · ${stringResource(R.string.settings_version, BuildConfig.APP_VERSION)} (${BuildConfig.FLAVOR_NAME})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}
