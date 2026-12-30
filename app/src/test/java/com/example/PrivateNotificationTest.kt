package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.NotificationPreviewMode
import com.example.notifications.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PrivateNotificationTest {
    private val app get() = ApplicationProvider.getApplicationContext<InnerCircleApplication>()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val legacy = PrivateNotificationPayload("private-route", "private-name", "private-text", false)

    @Test fun deniedPermissionAndOfflineBuildStaySilent() {
        shadowOf(app as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val alerts = AndroidNotifications(app)
        assertFalse(alerts.allowed())
        alerts.post(legacy)
        assertTrue(manager.activeNotifications.isEmpty())
        assertNull(runBlocking { app.backgroundSync() })
    }

    @Test fun genericLocalOnlyImmutableInboxAndSilentChannel() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val alerts = AndroidNotifications(app)
        val generic = Stage1DisabledNotificationBridge().formatPrivateNotification(
            legacy.conversationId, legacy.title, NotificationPreviewMode.SENDER_ONLY, false)
        assertEquals("Inner Circle", generic.title)
        alerts.post(legacy)
        val alert = manager.activeNotifications.single().notification
        assertEquals("Inner Circle", alert.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("New message.", alert.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
        assertTrue(alert.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertTrue(alert.contentIntent.isImmutable)
        val intent = shadowOf(alert.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(AndroidNotifications.OPEN_INBOX, intent.action)
        assertNull(intent.data)
        assertNull(intent.extras)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertEquals("quiet_messages", alert.channelId)
        val quiet = manager.getNotificationChannel(alert.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, quiet.importance)
        assertNull(quiet.sound)
        assertFalse(quiet.shouldVibrate())
        alerts.post(legacy.copy(soundEnabled = true))
        val posted = manager.activeNotifications.single()
        assertEquals(1, posted.id)
        val loud = posted.notification
        assertEquals("messages_v2", loud.channelId)
        val channel = manager.getNotificationChannel(loud.channelId)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertTrue(channel.shouldVibrate())
        assertEquals(android.provider.Settings.System.DEFAULT_NOTIFICATION_URI, channel.sound)
        assertEquals(Notification.CATEGORY_MESSAGE, loud.category)
        assertEquals(Notification.PRIORITY_HIGH, loud.priority)
        assertEquals(0, loud.flags and Notification.FLAG_ONGOING_EVENT)
        for (message in listOf(alert, loud)) {
            assertEquals(Notification.VISIBILITY_PRIVATE, message.visibility)
            val public = requireNotNull(message.publicVersion)
            assertEquals("Inner Circle", public.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("New message", public.extras.getString(Notification.EXTRA_TEXT))
            assertNull(public.contentIntent)
            for (version in listOf(message, public)) {
                val values = version.extras.keySet().map { version.extras.get(it).toString() }
                for (field in listOf(legacy.conversationId, legacy.title, legacy.body)) {
                    assertFalse(values.any { field in it })
                }
            }
        }
        alerts.dismiss()
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun syncStatusIsSeparateOngoingAndSilent() {
        val status = AndroidNotifications(app).syncStatus()
        assertEquals(2, AndroidNotifications.ONGOING_ID)
        assertEquals("sync_status", status.channelId)
        assertEquals(Notification.VISIBILITY_SECRET, status.visibility)
        assertTrue(status.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val channel = manager.getNotificationChannel(status.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertFalse(channel.shouldVibrate())
        assertNull(channel.sound)
    }
}
