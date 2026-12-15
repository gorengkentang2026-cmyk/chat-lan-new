package com.lanchat.app.network

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import com.lanchat.app.HomeActivity
import com.lanchat.app.R
import com.lanchat.app.model.ChatMessage

object NotificationHelper {
    private const val CHANNEL_ID = "chatlan_messages_v2"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Pesan Chat LAN",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                enableLights(true)
                description = "Notifikasi pesan masuk Chat LAN"
            }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    fun showChatNotification(context: Context, msg: ChatMessage) {
        runCatching {
            ensureChannel(context)
            val body = when {
                msg.sticker.isNotBlank() -> "Mengirim stiker ${msg.sticker}"
                msg.videoUrl.isNotBlank() -> "🎥 Mengirim video"
                msg.imageUrl.isNotBlank() -> "📷 Mengirim foto"
                else -> msg.text
            }
            val pi = PendingIntent.getActivity(
                context,
                msg.roomId.hashCode(),
                Intent(context, HomeActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val largeBmp = BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher)
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setLargeIcon(largeBmp)
                .setContentTitle(msg.name.ifBlank { "Chat LAN" })
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            context.getSystemService(NotificationManager::class.java)
                ?.notify((msg.id.hashCode() and 0x7FFFFFFF), notif)
        }
    }
}
