package com.smartv2ray.app.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.smartv2ray.app.model.AppSettings
import com.smartv2ray.app.ui.MainActivity
import java.util.concurrent.ConcurrentHashMap

enum class SmartAlertType(val notifId: Int, val cooldownMs: Long) {
    EMERGENCY_FAILOVER(2001, 30_000L),
    SMART_SWITCH(2002, 120_000L),
    BETTER_SERVER_FOUND(2003, 300_000L),
    REPEATED_FAILURE(2004, 180_000L),
    BACKGROUND_PROBE_DONE(2005, 600_000L)
}

/**
 * Dedicated smart event notification manager (completely separate from the ongoing
 * foreground VPN service notification).
 *
 * Respects Android 13+ POST_NOTIFICATIONS permission, user per-event toggles,
 * and anti-spam deduplication cooldowns.
 */
class SmartNotificationManager(private val context: Context) {

    companion object {
        const val ALERT_CHANNEL_ID = "smart_v2ray_alerts_channel"
        private val lastSentAt = ConcurrentHashMap<SmartAlertType, Long>()
    }

    init {
        ensureAlertChannel()
    }

    private fun ensureAlertChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "V2Fin رویدادهای هوشمند",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "اعلان‌های بازیابی اضطراری، سوییچ هوشمند و بررسی پس‌زمینه"
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun notifyEvent(
        type: SmartAlertType,
        title: String,
        body: String,
        settings: AppSettings,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isEnabledForType(type, settings)) return false
        if (!hasNotificationPermission()) return false

        val prev = lastSentAt[type] ?: 0L
        if (nowMs - prev < type.cooldownMs) return false
        lastSentAt[type] = nowMs

        return try {
            val openIntent = PendingIntent.getActivity(
                context,
                type.notifId,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notif = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()

            val nm = context.getSystemService(NotificationManager::class.java) ?: return false
            nm.notify(type.notifId, notif)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isEnabledForType(type: SmartAlertType, settings: AppSettings): Boolean = when (type) {
        SmartAlertType.EMERGENCY_FAILOVER -> settings.notifyOnEmergencyFailover
        SmartAlertType.SMART_SWITCH -> settings.notifyOnSmartSwitch
        SmartAlertType.BETTER_SERVER_FOUND -> settings.notifyOnBetterServerFound
        SmartAlertType.REPEATED_FAILURE -> settings.notifyOnRepeatedFailure
        SmartAlertType.BACKGROUND_PROBE_DONE -> settings.notifyOnBackgroundProbeDone
    }
}
