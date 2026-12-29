package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {

    @Query(
        """
        SELECT * FROM conversations
        ORDER BY COALESCE(lastMessageTimestampEpochMillis, createdAtEpochMillis) DESC
        """,
    )
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM conversations WHERE isSandbox = 1)")
    fun observeSandbox(): Flow<Boolean>

    @Query("SELECT * FROM conversations WHERE id = :conversationId LIMIT 1")
    fun observeConversation(conversationId: String): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversations WHERE id = :conversationId LIMIT 1")
    suspend fun getConversationById(conversationId: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertConversation(conversation: ConversationEntity)

    @Query(
        """
        UPDATE conversations
        SET lastMessagePreview = :preview,
            lastMessageTimestampEpochMillis = :timestampEpochMillis
        WHERE id = :conversationId
        """,
    )
    suspend fun updateConversationSummary(
        conversationId: String,
        preview: String?,
        timestampEpochMillis: Long?,
    )

    @Query("UPDATE conversations SET unreadCount = 0 WHERE id = :conversationId")
    suspend fun clearUnreadCount(conversationId: String)

    @Query("DELETE FROM conversations WHERE isSandbox = 1")
    suspend fun deleteSandboxConversations()

    @Query("DELETE FROM conversations")
    suspend fun deleteAllConversations()

    @Query("SELECT COUNT(*) FROM conversations WHERE isSandbox = 1")
    suspend fun countSandboxConversations(): Int
}

@Dao
interface MessageDao {

    @Query(
        """
        SELECT * FROM messages
        WHERE conversationId = :conversationId
        ORDER BY timestampEpochMillis ASC, id ASC
        """,
    )
    fun observeMessagesForConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT * FROM messages
        WHERE conversationId = :conversationId
        ORDER BY timestampEpochMillis DESC, id DESC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun getMessagesPage(
        conversationId: String,
        limit: Int,
        offset: Int,
    ): List<MessageEntity>

    @Query(
        """
        SELECT * FROM messages
        WHERE conversationId = :conversationId
        ORDER BY timestampEpochMillis DESC, id DESC
        LIMIT 1
        """,
    )
    suspend fun getLatestMessage(conversationId: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :messageId AND conversationId = :conversationId")
    suspend fun deleteMessageById(conversationId: String, messageId: String): Int

    @Query("DELETE FROM messages")
    suspend fun deleteAllMessages()

    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId")
    suspend fun countMessages(conversationId: String): Int
}
