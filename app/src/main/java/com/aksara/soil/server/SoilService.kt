package com.aksara.soil.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aksara.soil.R

/**
 * Keeps the process alive (with an ongoing notification) while any LAN server is
 * running. Started / stopped only through [sync].
 */
class SoilService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ServerManager.anyRunning()) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val lines = buildList {
            if (ServerManager.httpRunning) {
                val ip = LanAddress.ipv4() ?: "device"
                add("HTTP + WebDAV · http://$ip:${ServerManager.httpConfig.port}/")
            }
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Soil servers running")
            .setContentText(lines.firstOrNull() ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Soil servers", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "soil_servers"
        private const val NOTIFICATION_ID = 42

        /** Bring the foreground service in line with whether any server is running. */
        fun sync(ctx: Context) {
            val intent = Intent(ctx.applicationContext, SoilService::class.java)
            if (ServerManager.anyRunning()) {
                ContextCompat.startForegroundService(ctx.applicationContext, intent)
            } else {
                ctx.applicationContext.stopService(intent)
            }
        }
    }
}
