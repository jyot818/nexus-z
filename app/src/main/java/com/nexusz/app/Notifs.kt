package com.nexusz.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

object Notifs {
    const val CH_MSG = "nexusz_messages"

    fun ensure(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CH_MSG) == null) {
                val ch = NotificationChannel(CH_MSG, "Messages", NotificationManager.IMPORTANCE_HIGH)
                ch.description = "New messages"
                ch.enableVibration(true)
                mgr.createNotificationChannel(ch)
            }
        }
    }
}
