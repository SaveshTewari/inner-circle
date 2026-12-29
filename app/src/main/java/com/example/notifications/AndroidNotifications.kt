package com.example.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R

/** One private inbox alert. Never put a message, contact, thread ID or count in Android metadata. */
internal class AndroidNotifications(private val context: Context) :
    NotificationBridge by Stage1DisabledNotificationBridge() {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun allowed() = (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        manager.areNotificationsEnabled()

    fun dismiss() = manager.cancel(ID)

    override fun post(payload: PrivateNotificationPayload) {
        if (!allowed()) return
        val sound = payload.soundEnabled
        val channel = if (sound) "messages" else "quiet_messages"
        if (Build.VERSION.SDK_INT >= 26) {
            val name = context.getString(if (sound) R.string.channel_messages else R.string.channel_silent)
            val importance = if (sound) NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_LOW
            manager.createNotificationChannel(NotificationChannel(channel, name, importance).apply {
                lockscreenVisibility = Notification.VISIBILITY_SECRET
                setShowBadge(false)
                if (!sound) setSound(null, null)
            })
            if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return
        }
        val inbox = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).setAction(OPEN_INBOX)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = NotificationCompat.Builder(context, channel)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(Stage1DisabledNotificationBridge.DEFAULT_PRIVATE_PREVIEW)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(inbox)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setLocalOnly(true)
            .setShowWhen(false)
        if (!sound) builder.setSilent(true)
        else if (Build.VERSION.SDK_INT < 26) builder.setDefaults(Notification.DEFAULT_SOUND)
        try {
            manager.notify(ID, builder.build())
        } catch (_: SecurityException) {
            // Permission may change between the check and posting.
        }
    }

    companion object {
        const val OPEN_INBOX = "com.example.innercircle.OPEN_INBOX"
        private const val ID = 1
    }
}
