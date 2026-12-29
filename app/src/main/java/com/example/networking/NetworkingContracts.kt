package com.example.networking

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.math.min

/**
 * Minimal-metadata encrypted envelope for an authorised transport.
 *
 * Security invariants:
 * - Contains ONLY ciphertext bytes — never plaintext message content or private keys.
 * - `clientMessageId` provides idempotent deduplication across retries and reconnects.
 */
data class EncryptedEnvelope(
    val clientMessageId: String,
    val conversationId: String,
    val senderDeviceId: String,
    val protocolVersion: Int,
    val ciphertextBase64: String,
    val createdAtEpochMillis: Long,
)

sealed interface TransportResult {
    data object Idle : TransportResult
    data object Queued : TransportResult
    data class AcceptedByService(val serverTimestampEpochMillis: Long) : TransportResult
    data class TransientFailure(val reason: String, val retryAfterMillis: Long) : TransportResult
    data class PermanentFailure(val code: String, val reason: String) : TransportResult
    data class DisabledInStage1(val reason: String) : TransportResult
}

/**
 * Bounded exponential backoff policy for Stage 4 offline outbox retries.
 */
data class RetryPolicy(
    val initialDelayMillis: Long = 2_000L,
    val maxDelayMillis: Long = 300_000L,
    val maxAttempts: Int = 8,
) {
    fun delayForAttempt(attemptIndex: Int): Long {
        if (attemptIndex <= 0) return initialDelayMillis
        val multiplier = 1L shl min(attemptIndex, 10)
        val raw = initialDelayMillis * multiplier
        return min(raw, maxDelayMillis)
    }

    fun shouldRetry(attemptCount: Int): Boolean = attemptCount < maxAttempts
}

/**
 * Replaceable encrypted transport contract for Stage 4 real-time delivery.
 */
interface EncryptedMessageTransport {
    val isTransmissionEnabled: Boolean

    suspend fun sendEncryptedEnvelope(envelope: EncryptedEnvelope): TransportResult

    fun observeIncomingEnvelopes(conversationId: String): Flow<EncryptedEnvelope>
}

/**
 * Offline outgoing message queue contract prepared for Stage 4/5 reconnection sync.
 */
interface OfflineOutboxQueue {
    fun enqueue(envelope: EncryptedEnvelope): TransportResult
    suspend fun flushPending(): TransportResult
    suspend fun pendingCount(): Int
}

/**
 * Coordinates automatic reconnection synchronisation and free-tier quota pacing in Stage 4+.
 */
interface SyncCoordinator {
    val isSyncActive: Boolean
    suspend fun requestSync(): TransportResult
}

/**
 * Stage 1 Fail-Closed Networking Stub.
 * Guarantees that zero remote network operations can occur before Stage 3 E2EE verification
 * and Stage 4 transport activation.
 */
class Stage1DisabledTransport :
    EncryptedMessageTransport,
    OfflineOutboxQueue,
    SyncCoordinator {

    override val isTransmissionEnabled: Boolean = false
    override val isSyncActive: Boolean = false

    override suspend fun sendEncryptedEnvelope(envelope: EncryptedEnvelope): TransportResult =
        TransportResult.DisabledInStage1(
            "Network transmission is strictly disabled in Stage 1 until Stage 3 E2EE passes verification.",
        )

    override fun observeIncomingEnvelopes(conversationId: String): Flow<EncryptedEnvelope> =
        emptyFlow()

    override fun enqueue(envelope: EncryptedEnvelope): TransportResult =
        TransportResult.DisabledInStage1(
            "Offline remote outbox is inactive in Stage 1.",
        )

    override suspend fun flushPending(): TransportResult =
        TransportResult.DisabledInStage1(
            "Remote outbox flush is disabled in Stage 1.",
        )

    override suspend fun pendingCount(): Int = 0

    override suspend fun requestSync(): TransportResult =
        TransportResult.DisabledInStage1(
            "Remote synchronisation is disabled in Stage 1.",
        )
}

/** Each instance is authorised for one side of one pairing. No network implementation in this build. */
internal interface RelayConnection : EncryptedMessageTransport {
    val connected: kotlinx.coroutines.flow.StateFlow<Boolean>

    /** Finite snapshot for a deferred job. Never wait for a future arrival.
     * A transient read or consume failure must throw IOException, never imply success. */
    suspend fun pending(conversationId: String, limit: Int): List<EncryptedEnvelope>

    /** Remove only this exact incoming item after the recipient's vault transaction committed. */
    suspend fun consumed(envelope: EncryptedEnvelope)
}
