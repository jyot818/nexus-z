package com.nexusz.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat

class KeepAliveService : Service() {

    companion object {
        const val CHANNEL_ID = "NexusZ_KeepAlive"
        const val NOTIFICATION_ID = 101
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        try {
            createNotificationChannel()
            acquireWakeLock()
            Log.d("KeepAliveService", "✅ Service created")
        } catch (e: Exception) {
            Log.e("KeepAliveService", "❌ onCreate failed", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("NEXUS-Z Active")
                .setContentText("Secure messaging running")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()

            startForeground(NOTIFICATION_ID, notification)
            Log.d("KeepAliveService", "✅ Foreground service started")
        } catch (e: Exception) {
            Log.e("KeepAliveService", "❌ onStartCommand failed", e)
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        try {
            releaseWakeLock()
            Log.d("KeepAliveService", "🛑 Service destroyed")
        } catch (e: Exception) {
            Log.e("KeepAliveService", "❌ onDestroy failed", e)
        }
    }

    private fun createNotificationChannel() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Background Service",
                    NotificationManager.IMPORTANCE_LOW
                )
                channel.description = "Keeps NEXUS-Z running"
                val manager = getSystemService(NotificationManager::class.java)
                manager?.createNotificationChannel(channel)
            }
        } catch (e: Exception) {
            Log.e("KeepAliveService", "Channel creation failed", e)
        }
    }

    private fun acquireWakeLock() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "NexusZ::KeepAliveWakeLock"
            )
            wakeLock?.acquire(10 * 60 * 1000L)
        } catch (e: Exception) {
            Log.e("KeepAliveService", "Wake lock failed", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.release()
        } catch (e: Exception) {}
    }
}
