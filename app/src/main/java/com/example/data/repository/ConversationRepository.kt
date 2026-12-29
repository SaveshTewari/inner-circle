package com.example.data.repository

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageDao
import com.example.data.local.MessageEntity
import com.example.domain.model.Conversation
import com.example.domain.model.Message
import com.example.domain.model.MessageDeliveryState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Abstraction for executing multi-step DAO mutations atomically inside a Room database transaction.
 */
interface DatabaseTransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T

    companion object {
        fun forRoom(database: RoomDatabase): DatabaseTransactionRunner =
            object : DatabaseTransactionRunner {
                override suspend fun <T> runInTransaction(block: suspend () -> T): T =
                    database.withTransaction { block() }
            }

        val Direct: DatabaseTransactionRunner = object : DatabaseTransactionRunner {
            override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()
        }
    }
}

class ConversationRepository(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val allowLocalSandboxFeature: Boolean,
    private val transactionRunner: DatabaseTransactionRunner = DatabaseTransactionRunner.Direct,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val sandboxAndClearMutex = Mutex()

    internal val sandboxActive: Flow<Boolean> = if (allowLocalSandboxFeature) {
        conversationDao.observeSandbox()
    } else kotlinx.coroutines.flow.flowOf(false)

    val conversationsFlow: Flow<List<Conversation>> =
        conversationDao.observeConversations().map { list -> list.filter { allowLocalSandboxFeature || !it.isSandbox }.map { it.toDomain() } }

    fun observeConversation(conversationId: String): Flow<Conversation?> =
        conversationDao.observeConversation(conversationId).map { it?.toDomain() }

    fun observeMessages(conversationId: String): Flow<List<Message>> =
        messageDao.observeMessagesForConversation(conversationId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getMessagesPage(
        conversationId: String,
        limit: Int,
        offset: Int,
    ): List<Message> = withContext(ioDispatcher) {
        messageDao.getMessagesPage(conversationId, limit, offset).map { it.toDomain() }
    }

    suspend fun createLocalConversation(
        contactDisplayName: String,
        peerIdentityId: String? = null,
        isSandbox: Boolean = false,
        initialUnreadCount: Int = 0,
        fixedId: String? = null,
    ): Result<Conversation> = withContext(ioDispatcher) {
        val cleaned = contactDisplayName.trim()
        if (cleaned.isEmpty() || cleaned.length > MAX_CONTACT_NAME_LENGTH) {
            return@withContext Result.failure(
                IllegalArgumentException("Contact display name is invalid."),
            )
        }
        val now = clock()
        val entity = ConversationEntity(
            id = fixedId ?: UUID.randomUUID().toString(),
            contactDisplayName = cleaned,
            contactInitials = computeInitials(cleaned),
            peerIdentityId = peerIdentityId,
            isSandbox = isSandbox,
            lastMessagePreview = null,
            lastMessageTimestampEpochMillis = null,
            unreadCount = initialUnreadCount,
            createdAtEpochMillis = now,
        )
        runSafeDatabaseResult(USER_SAFE_CONVERSATION_CREATE_ERROR) {
            transactionRunner.runInTransaction {
                conversationDao.insertConversation(entity)
                entity.toDomain()
            }
        }
    }

    /**
     * Stores a local message in Stage 1 atomically alongside its conversation preview/timestamp.
     * Enforces [MessageDeliveryState.LOCAL_ONLY] and `isTransmittedRemotely = false`
     * so no Stage 1 message is ever falsely presented as remotely transmitted.
     */
    suspend fun sendLocalMessage(
        conversationId: String,
        rawBody: String,
        isOutgoing: Boolean = true,
        timestampOverrideEpochMillis: Long? = null,
    ): Result<Message> = withContext(ioDispatcher) {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Message cannot be blank."))
        }
        if (trimmed.length > MAX_MESSAGE_LENGTH) {
            return@withContext Result.failure(
                IllegalArgumentException("Message exceeds maximum length of $MAX_MESSAGE_LENGTH characters."),
            )
        }
        runSafeDatabaseResult(USER_SAFE_SEND_ERROR) {
            transactionRunner.runInTransaction {
                val conversation = conversationDao.getConversationById(conversationId)
                    ?: throw ConversationNotFoundException()

                check(!conversation.isSandbox || allowLocalSandboxFeature)
                check(conversation.peerIdentityId == null) { "Peer history is read-only." }
                val timestamp = timestampOverrideEpochMillis ?: clock()
                val entity = MessageEntity(
                    id = UUID.randomUUID().toString(),
                    conversationId = conversation.id,
                    body = trimmed,
                    isOutgoing = isOutgoing,
                    timestampEpochMillis = timestamp,
                    deliveryState = MessageDeliveryState.LOCAL_ONLY,
                    isTransmittedRemotely = false,
                )
                messageDao.insertMessage(entity)
                conversationDao.updateConversationSummary(
                    conversationId = conversation.id,
                    preview = formatPreview(trimmed),
                    timestampEpochMillis = timestamp,
                )
                entity.toDomain()
            }
        }
    }

    suspend fun deleteLocalMessage(conversationId: String, messageId: String) =
        withContext(ioDispatcher) {
            transactionRunner.runInTransaction {
                check(conversationDao.getConversationById(conversationId)?.peerIdentityId == null)
                check(messageDao.deleteMessageById(conversationId, messageId) == 1)
                val latest = messageDao.getLatestMessage(conversationId)
                conversationDao.updateConversationSummary(
                    conversationId = conversationId,
                    preview = latest?.body?.let(::formatPreview),
                    timestampEpochMillis = latest?.timestampEpochMillis,
                )
            }
        }

    suspend fun markConversationRead(conversationId: String) = withContext(ioDispatcher) {
        conversationDao.clearUnreadCount(conversationId)
    }

    suspend fun clearAllLocalConversations() = withContext(ioDispatcher) {
        sandboxAndClearMutex.withLock {
            transactionRunner.runInTransaction {
                messageDao.deleteAllMessages()
                conversationDao.deleteAllConversations()
            }
        }
    }

    /**
     * Manages the opt-in Stage 1 Local Testing Sandbox conversation.
     * Isolated via `isSandbox = true`, disabled in release builds via BuildConfig,
     * serialized with [sandboxAndClearMutex], and executed atomically inside a Room transaction
     * so rapid overlapping toggles cannot create duplicate threads or throw constraint exceptions.
     */
    suspend fun setLocalSandboxActive(enabled: Boolean) = withContext(ioDispatcher) {
        sandboxAndClearMutex.withLock {
            transactionRunner.runInTransaction {
                if (!allowLocalSandboxFeature) return@runInTransaction
                if (!enabled) {
                    conversationDao.deleteSandboxConversations()
                    return@runInTransaction
                }
                if (conversationDao.countSandboxConversations() > 0 ||
                    conversationDao.getConversationById(SANDBOX_CONVERSATION_ID) != null
                ) {
                    return@runInTransaction
                }

                val now = clock()
                val yesterday = now - ONE_DAY_MILLIS
                val sandboxId = SANDBOX_CONVERSATION_ID
                val conversation = ConversationEntity(
                    id = sandboxId,
                    contactDisplayName = "Local Sandbox",
                    contactInitials = "LS",
                    peerIdentityId = null,
                    isSandbox = true,
                    lastMessagePreview = null,
                    lastMessageTimestampEpochMillis = null,
                    unreadCount = 1,
                    createdAtEpochMillis = yesterday,
                )
                conversationDao.insertConversation(conversation)

                val introMessages = listOf(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = sandboxId,
                        body = "This is an isolated Stage 1 local sandbox thread. Nothing typed here leaves this device.",
                        isOutgoing = false,
                        timestampEpochMillis = yesterday,
                        deliveryState = MessageDeliveryState.LOCAL_ONLY,
                        isTransmittedRemotely = false,
                    ),
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = sandboxId,
                        body = "You can test sending long messages, Unicode or emojis, sensitive clipboard copy, and local deletion here.",
                        isOutgoing = false,
                        timestampEpochMillis = now - 60_000L,
                        deliveryState = MessageDeliveryState.LOCAL_ONLY,
                        isTransmittedRemotely = false,
                    ),
                )
                introMessages.forEach { messageDao.insertMessage(it) }
                val last = introMessages.last()
                conversationDao.updateConversationSummary(
                    conversationId = sandboxId,
                    preview = formatPreview(last.body),
                    timestampEpochMillis = last.timestampEpochMillis,
                )
            }
        }
    }

    private suspend inline fun <T> runSafeDatabaseResult(
        fallbackUserSafeMessage: String,
        block: suspend () -> T,
    ): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ConversationNotFoundException) {
            Result.failure(IllegalStateException(e.message ?: "Conversation not found."))
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (_: Exception) {
            Result.failure(IllegalStateException(fallbackUserSafeMessage))
        }
    }

    private class ConversationNotFoundException : IllegalStateException("Conversation not found.")

    companion object {
        const val MAX_CONTACT_NAME_LENGTH = 60
        const val MAX_MESSAGE_LENGTH = 10_000
        const val SANDBOX_CONVERSATION_ID = "stage1-local-sandbox-thread"
        const val USER_SAFE_SEND_ERROR = "Unable to save message locally. Your draft has been kept."
        const val USER_SAFE_CONVERSATION_CREATE_ERROR = "Unable to create local conversation."
        private const val PREVIEW_MAX_CHARS = 90
        private const val ONE_DAY_MILLIS = 86_400_000L

        fun computeInitials(displayName: String): String {
            val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return when {
                parts.isEmpty() -> "?"
                parts.size == 1 -> parts[0].take(2).uppercase()
                else -> "${parts.first().first()}${parts.last().first()}".uppercase()
            }
        }

        internal fun formatPreview(body: String): String {
            val singleLine = body.replace('\n', ' ').trim()
            return if (singleLine.length <= PREVIEW_MAX_CHARS) {
                singleLine
            } else {
                singleLine.take(PREVIEW_MAX_CHARS - 1) + "…"
            }
        }
    }
}
