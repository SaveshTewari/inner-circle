package com.example.domain.model

enum class MessageDeliveryState {
    /** Stored strictly on this device; never queued for network transmission (Stage 1). */
    LOCAL_ONLY,

    /** awaiting send. */
    PENDING,

    /** accepted by relay service. */
    SENT_TO_SERVICE,

    /** An authenticated peer receipt confirms storage, never read status. */
    DELIVERED,

    /** send failed permanently. */
    FAILED,

    /** transient failure awaiting backoff retry. */
    RETRY_REQUIRED,
}

data class Conversation(
    val id: String,
    val contactDisplayName: String,
    val contactInitials: String,
    val peerIdentityId: String?,
    val isSandbox: Boolean,
    val lastMessagePreview: String?,
    val lastMessageTimestampEpochMillis: Long?,
    val unreadCount: Int,
    val createdAtEpochMillis: Long,
)

data class Message(
    val id: String,
    val conversationId: String,
    val body: String,
    val isOutgoing: Boolean,
    val timestampEpochMillis: Long,
    val deliveryState: MessageDeliveryState,
    val isTransmittedRemotely: Boolean,
)
