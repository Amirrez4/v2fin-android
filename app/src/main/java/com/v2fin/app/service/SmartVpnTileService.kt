package com.v2fin.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.v2fin.app.R
import com.v2fin.app.data.AppRepository
import com.v2fin.app.model.VpnStatus
import com.v2fin.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SmartVpnTileService : TileService() {

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var statusJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        updateTile(SmartVpnService.status.value)
        statusJob?.cancel()
        statusJob = tileScope.launch {
            SmartVpnService.status.collect { status ->
                updateTile(status)
            }
        }
    }

    override fun onStopListening() {
        statusJob?.cancel()
        statusJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val status = SmartVpnService.status.value
        if (status.isConnected || status.isConnecting) {
            sendStopAction()
            return
        }

        val prepareIntent = VpnService.prepare(this)
        val hasConfigs = AppRepository(applicationContext).loadConfigs().isNotEmpty()
        if (prepareIntent != null || !hasConfigs) {
            val launchAction = { openMainActivity() }
            if (isLocked) {
                unlockAndRun(launchAction)
            } else {
                launchAction()
            }
            return
        }

        val startIntent = Intent(this, SmartVpnService::class.java).apply {
            action = SmartVpnService.ACTION_START
        }
        ContextCompat.startForegroundService(this, startIntent)
        updateTile(
            status.copy(
                isConnecting = true,
                statusMessage = "در حال اتصال..."
            )
        )
    }

    private fun sendStopAction() {
        val stopIntent = Intent(this, SmartVpnService::class.java).apply {
            action = SmartVpnService.ACTION_STOP
        }
        try {
            startService(stopIntent)
        } catch (_: Exception) {
            ContextCompat.startForegroundService(this, stopIntent)
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(SmartVpnService.EXTRA_AUTO_CONNECT, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    internal fun updateTile(status: VpnStatus) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_vpn)
        tile.label = "V2Fin"
        tile.state = if (status.isConnected || status.isConnecting) {
            Tile.STATE_ACTIVE
        } else {
            Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                status.isConnected -> status.activeName.ifBlank { "متصل" }
                status.isConnecting -> "در حال اتصال..."
                else -> "قطع"
            }
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        statusJob?.cancel()
        tileScope.cancel()
        super.onDestroy()
    }
}
