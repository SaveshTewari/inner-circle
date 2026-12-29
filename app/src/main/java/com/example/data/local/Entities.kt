package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.example.domain.model.Conversation
import com.example.domain.model.Message
import com.example.domain.model.MessageDeliveryState

@Entity(
    tableName = "conversations",
    indices = [
        Index(value = ["lastMessageTimestampEpochMillis"]),
        Index(value = ["isSandbox"]),
        Index(value = ["peerIdentityId"]),
    ],
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val contactDisplayName: String,
    val contactInitials: String,
    val peerIdentityId: String?,
    val isSandbox: Boolean,
    val lastMessagePreview: String?,
    val lastMessageTimestampEpochMillis: Long?,
    val unreadCount: Int,
    val createdAtEpochMillis: Long,
) {
    fun toDomain(): Conversation = Conversation(
        id = id,
        contactDisplayName = contactDisplayName,
        contactInitials = contactInitials,
        peerIdentityId = peerIdentityId,
        isSandbox = isSandbox,
        lastMessagePreview = lastMessagePreview,
        lastMessageTimestampEpochMillis = lastMessageTimestampEpochMillis,
        unreadCount = unreadCount,
        createdAtEpochMillis = createdAtEpochMillis,
    )
}

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["conversationId", "timestampEpochMillis"]),
    ],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val body: String,
    val isOutgoing: Boolean,
    val timestampEpochMillis: Long,
    val deliveryState: MessageDeliveryState,
    val isTransmittedRemotely: Boolean,
) {
    fun toDomain(): Message = Message(
        id = id,
        conversationId = conversationId,
        body = body,
        isOutgoing = isOutgoing,
        timestampEpochMillis = timestampEpochMillis,
        deliveryState = deliveryState,
        isTransmittedRemotely = isTransmittedRemotely,
    )
}

class InnerCircleTypeConverters {
    @TypeConverter
    fun fromDeliveryState(state: MessageDeliveryState): String = state.name

    @TypeConverter
    fun toDeliveryState(value: String): MessageDeliveryState =
        MessageDeliveryState.entries.firstOrNull { it.name == value }
            ?: MessageDeliveryState.LOCAL_ONLY
}
