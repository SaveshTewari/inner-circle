package com.example.notifications

import com.example.domain.model.NotificationPreviewMode

/**
 * Local formatting result. Never serialize it to WorkManager, a push sender or Android.
 * Never carries plaintext message contents.
 */
data class PrivateNotificationPayload(
    val conversationId: String,
    val title: String,
    val body: String,
    val soundEnabled: Boolean,
)

/**
 * Replaceable notification bridge prepared for an approved trusted push sender.
 * No Firebase Admin credentials or server keys are ever embedded in the Android client.
 */
interface NotificationBridge {
    val isPushEnabled: Boolean

    fun formatPrivateNotification(
        conversationId: String,
        senderDisplayName: String?,
        previewMode: NotificationPreviewMode,
        soundEnabled: Boolean,
    ): PrivateNotificationPayload

    fun post(payload: PrivateNotificationPayload) {}

    suspend fun registerPushToken(): Result<Unit>
    suspend fun unregisterPushToken(): Result<Unit>
}

class Stage1DisabledNotificationBridge : NotificationBridge {
    override val isPushEnabled: Boolean = false

    override fun formatPrivateNotification(
        conversationId: String,
        senderDisplayName: String?,
        previewMode: NotificationPreviewMode,
        soundEnabled: Boolean,
    ): PrivateNotificationPayload {
        // Ignore legacy sender-only settings, including those read from older previews.
        return PrivateNotificationPayload(
            conversationId = conversationId,
            title = GENERIC_TITLE,
            body = DEFAULT_PRIVATE_PREVIEW,
            soundEnabled = soundEnabled,
        )
    }

    override suspend fun registerPushToken(): Result<Unit> =
        Result.failure(UnsupportedOperationException("Push delivery is disabled."))

    override suspend fun unregisterPushToken(): Result<Unit> =
        Result.failure(UnsupportedOperationException("Push delivery is disabled."))

    companion object {
        const val GENERIC_TITLE = "Inner Circle"
        const val PUBLIC_PREVIEW = "New message"
        const val DEFAULT_PRIVATE_PREVIEW = "$PUBLIC_PREVIEW."
    }
}
