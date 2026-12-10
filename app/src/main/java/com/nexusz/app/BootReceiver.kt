package com.nexusz.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Intent.ACTION_BOOT_COMPLETED == intent.action) {
            Log.d("BootReceiver", "🔄 Boot completed, starting service")
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(Intent(context, KeepAliveService::class.java))
                } else {
                    context.startService(Intent(context, KeepAliveService::class.java))
                }
            } catch (e: Exception) {
                Log.e("BootReceiver", "Failed to start service", e)
            }
        }
    }
}
