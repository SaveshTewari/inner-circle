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
        assertEquals(Notification.VISIBILITY_SECRET, alert.visibility)
        assertTrue(alert.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertTrue(alert.contentIntent.isImmutable)
        val intent = shadowOf(alert.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(AndroidNotifications.OPEN_INBOX, intent.action)
        assertNull(intent.data)
        assertNull(intent.extras)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertNull(manager.getNotificationChannel(alert.channelId).sound)
        alerts.post(legacy.copy(soundEnabled = true))
        assertNotEquals(alert.channelId, manager.activeNotifications.single().notification.channelId)
        alerts.dismiss()
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
