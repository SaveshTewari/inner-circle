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
import android.provider.Settings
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
        val channel = if (sound) "messages_v2" else "quiet_messages"
        if (Build.VERSION.SDK_INT >= 26) {
            val name = context.getString(if (sound) R.string.channel_messages else R.string.channel_silent)
            val importance = if (sound) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW
            manager.createNotificationChannel(NotificationChannel(channel, name, importance).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                enableVibration(sound)
                setShowBadge(false)
                if (sound) setSound(Settings.System.DEFAULT_NOTIFICATION_URI, audioAttributes)
                else setSound(null, null)
            })
            if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return
        }
        val inbox = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).setAction(OPEN_INBOX)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Neither representation may copy fields from a legacy payload.
        fun generic() = NotificationCompat.Builder(context, channel)
            .setContentTitle(Stage1DisabledNotificationBridge.GENERIC_TITLE)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(if (sound) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setLocalOnly(true)
            .setShowWhen(false)
        val redacted = generic()
            .setContentText(Stage1DisabledNotificationBridge.PUBLIC_PREVIEW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        val builder = generic()
            .setContentText(Stage1DisabledNotificationBridge.DEFAULT_PRIVATE_PREVIEW)
            .setPublicVersion(redacted)
            .setContentIntent(inbox)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (!sound) builder.setSilent(true)
        else if (Build.VERSION.SDK_INT < 26) builder.setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
        try {
            manager.notify(ID, builder.build())
        } catch (_: SecurityException) {
            // Permission may change between the check and posting.
        }
    }

    fun syncStatus(): Notification {
        val id = "sync_status"
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(id, context.getString(R.string.channel_sync),
                NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            })
        }
        return NotificationCompat.Builder(context, id)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(Stage1DisabledNotificationBridge.GENERIC_TITLE)
            .setContentText(context.getString(R.string.sync_status))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSilent(true)
            .setLocalOnly(true)
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    companion object {
        const val ONGOING_ID = 2
        const val OPEN_INBOX = "com.example.innercircle.OPEN_INBOX"
        private const val ID = 1
    }
}
