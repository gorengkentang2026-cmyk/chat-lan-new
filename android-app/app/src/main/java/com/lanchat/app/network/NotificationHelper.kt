package com.lanchat.app.network

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.lanchat.app.HomeActivity
import com.lanchat.app.R
import com.lanchat.app.model.ChatMessage

object NotificationHelper {

    private const val CALL_NOTIF_ID = 9901
    private var activeCallRingtone: Ringtone? = null
    private var activeCallPlayer: MediaPlayer? = null

    fun getSelectedRingtoneUri(context: Context, isCall: Boolean = false): Uri {
        val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
        val saved = prefs.getString("notif_ringtone_uri", "") ?: ""
        if (saved.isNotBlank()) {
            return Uri.parse(saved)
        }
        return RingtoneManager.getDefaultUri(
            if (isCall) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION
        ) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
    }

    private fun getChannelId(context: Context, sound: Boolean, vibrate: Boolean): String {
        val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
        val ringTag = (prefs.getString("notif_ringtone_uri", "") ?: "").hashCode()
        return "chatlan_v4_${if (sound) "s" else "ns"}_${if (vibrate) "v" else "nv"}_$ringTag"
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
            val sound = prefs.getBoolean("notif_sound", true)
            val vibrate = prefs.getBoolean("notif_vibrate", true)
            ensureSpecificChannel(context, sound, vibrate)
        }
    }

    private fun ensureSpecificChannel(context: Context, sound: Boolean, vibrate: Boolean): String {
        val chId = getChannelId(context, sound, vibrate)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return chId
            if (nm.getNotificationChannel(chId) == null) {
                val ch = NotificationChannel(
                    chId,
                    "Pesan RDA Messenger",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    enableLights(true)
                    enableVibration(vibrate)
                    if (vibrate) {
                        vibrationPattern = longArrayOf(0, 180, 90, 180)
                    }
                    if (sound) {
                        val uri = getSelectedRingtoneUri(context, isCall = false)
                        val attrs = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                        setSound(uri, attrs)
                    } else {
                        setSound(null, null)
                    }
                    description = "Notifikasi pesan masuk RDA Messenger"
                }
                nm.createNotificationChannel(ch)
            }
        }
        return chId
    }

    private fun ensureCallChannel(context: Context): String {
        val chId = "chatlan_call_v4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return chId
            if (nm.getNotificationChannel(chId) == null) {
                val ch = NotificationChannel(
                    chId,
                    "Panggilan Masuk RDA Messenger",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    enableLights(true)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 400, 250, 400, 250, 400)
                    val uri = getSelectedRingtoneUri(context, isCall = true)
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    setSound(uri, attrs)
                    description = "Notifikasi panggilan masuk real-time"
                }
                nm.createNotificationChannel(ch)
            }
        }
        return chId
    }

    fun showIncomingCallNotification(context: Context, fromName: String, fromUid: String, roomId: String) {
        runCatching {
            val chId = ensureCallChannel(context)
            val pi = PendingIntent.getActivity(
                context,
                CALL_NOTIF_ID,
                Intent(context, HomeActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val acceptPi = PendingIntent.getActivity(
                context,
                CALL_NOTIF_ID + 1,
                Intent(context, HomeActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("call_notif_action", "accept")
                    putExtra("call_from_uid", fromUid)
                    putExtra("call_from_name", fromName)
                    putExtra("call_room_id", roomId)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val rejectPi = PendingIntent.getActivity(
                context,
                CALL_NOTIF_ID + 2,
                Intent(context, HomeActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("call_notif_action", "reject")
                    putExtra("call_from_uid", fromUid)
                    putExtra("call_from_name", fromName)
                    putExtra("call_room_id", roomId)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val largeBmp = BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher)
            val builder = NotificationCompat.Builder(context, chId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setLargeIcon(largeBmp)
                .setContentTitle("📞 Panggilan Masuk")
                .setContentText("$fromName sedang menelepon Anda...")
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setAutoCancel(false)
                .setVibrate(longArrayOf(0, 400, 250, 400, 250, 400))
                .addAction(0, "✅ Terima", acceptPi)
                .addAction(0, "❌ Tolak", rejectPi)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)

            context.getSystemService(NotificationManager::class.java)?.notify(CALL_NOTIF_ID, builder.build())

            val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
            if (prefs.getBoolean("notif_sound", true)) {
                stopCallRingtone()
                val ringUri = getSelectedRingtoneUri(context, isCall = true)
                val startedPlayer = runCatching {
                    MediaPlayer().apply {
                        setDataSource(context.applicationContext, ringUri)
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        isLooping = true
                        prepare()
                        start()
                    }.also { activeCallPlayer = it }
                }.isSuccess
                if (!startedPlayer) {
                    activeCallRingtone = RingtoneManager.getRingtone(context.applicationContext, ringUri)?.apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            isLooping = true
                        }
                        play()
                    }
                }
            }
        }
    }

    fun cancelIncomingCallNotification(context: Context) {
        runCatching {
            stopCallRingtone()
            context.getSystemService(NotificationManager::class.java)?.cancel(CALL_NOTIF_ID)
        }
    }

    private fun stopCallRingtone() {
        runCatching {
            activeCallPlayer?.stop()
            activeCallPlayer?.release()
            activeCallPlayer = null
        }
        runCatching {
            activeCallRingtone?.stop()
            activeCallRingtone = null
        }
    }

    fun showChatNotification(context: Context, msg: ChatMessage) {
        runCatching {
            val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
            val sound = prefs.getBoolean("notif_sound", true)
            val vibrate = prefs.getBoolean("notif_vibrate", true)
            val chId = ensureSpecificChannel(context, sound, vibrate)

            val body = when {
                msg.sticker.isNotBlank() -> "Mengirim stiker ${msg.sticker}"
                msg.videoUrl.isNotBlank() -> "🎥 Mengirim video"
                msg.fileUrl.isNotBlank() -> "📄 ${msg.fileName.ifBlank { "Mengirim dokumen" }}"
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
            val builder = NotificationCompat.Builder(context, chId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setLargeIcon(largeBmp)
                .setContentTitle(msg.name.ifBlank { "RDA Messenger" })
                .setContentText(body)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOnlyAlertOnce(false)
                .setAutoCancel(true)
                .setContentIntent(pi)

            if (sound) {
                builder.setSound(getSelectedRingtoneUri(context, isCall = false))
            }
            if (vibrate) {
                builder.setVibrate(longArrayOf(0, 180, 90, 180))
            }

            context.getSystemService(NotificationManager::class.java)
                ?.notify((msg.id.hashCode() and 0x7FFFFFFF), builder.build())
        }
    }
}
