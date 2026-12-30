package com.example.messaging

import androidx.room.withTransaction
import com.example.data.local.*
import com.example.data.repository.ConversationRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.MessageDeliveryState.*
import com.example.networking.*
import com.example.notifications.*
import com.example.pairing.PairingCoordinator
import com.example.security.SecurityOperationResult.Success
import com.example.security.SignalEngine
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One local endpoint. A null relay is the offline APK. Only tests supply a simulated link. */
internal class PeerMessaging(
    private val db: InnerCircleDatabase,
    pairing: PairingCoordinator,
    private val peer: String,
    private val route: String,
    private val relay: RelayConnection? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val settings: suspend () -> AppSettings = { AppSettings() },
    private val notifications: NotificationBridge = Stage1DisabledNotificationBridge(),
    private val notify: (PrivateNotificationPayload) -> Unit = {},
) : SyncCoordinator {
    private val engine = pairing.encryption(peer)
    private val dao = db.deliveryDao()
    private val retry = RetryPolicy()
    private val flushLock = Mutex()
    private val queue = Queue()

    private fun existingThread() = dao.thread(route)?.also {
        check(!it.isSandbox && it.peerIdentityId == peer)
    }

    private fun SignalEngine.Channel.newThread() =
        ConversationEntity(route, name, ConversationRepository.computeInitials(name),
            peer, false, null, null, 0, clock()).also(dao::insert)

    private fun SignalEngine.Channel.thread() = existingThread() ?: newThread()

    suspend fun open() = engine.withDelivery(route) { thread().id }

    private fun SignalEngine.Channel.seal(body: String, time: Long, receipt: Boolean): String {
        val id = UUID.randomUUID().toString()
        val clear = EnvelopeCodec.frame(id, time, body, receipt)
        val payload = try { encrypt(clear) } finally { clear.fill(0) }
        check(queue.enqueue(EnvelopeCodec.pack(route, sender, id, time, payload)) == TransportResult.Queued)
        return id
    }

    private fun store(id: String, body: String, time: Long, outgoing: Boolean) {
        dao.insert(MessageEntity(id, route, body, outgoing, time, if (outgoing) PENDING else DELIVERED, false))
        dao.summarize(route, ConversationRepository.formatPreview(body), time)
        if (!outgoing) dao.incrementUnread(route)
    }

    suspend fun send(raw: String) = engine.withDelivery(route) {
        val body = raw.trim()
        require(body.isNotEmpty() && body.length <= ConversationRepository.MAX_MESSAGE_LENGTH)
        val history = thread()
        // Preserve strict send order even when multiple taps share a millisecond.
        val time = maxOf(clock(), Math.addExact(history.lastMessageTimestampEpochMillis ?: 0L, 1L))
        val id = seal(body, time, false)
        store(id, body, time, true)
        id
    }.also { if (it is Success) MessageActivity.record() }

    suspend fun receive(envelope: EncryptedEnvelope): Boolean {
        val received = engine.withDelivery(route) {
            require(envelope.conversationId == route && envelope.senderDeviceId != sender)
            EnvelopeCodec.validate(envelope)
            val existing = existingThread()
            val id = envelope.clientMessageId
            val side = envelope.senderDeviceId
            val time = envelope.createdAtEpochMillis
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(envelope.ciphertextBase64.encodeToByteArray()).toHexString()
            val previous = dao.record(route, side, id)
            if (previous != null) {
                require(previous.receivedHash == digest && previous.created == time)
                return@withDelivery false
            }

            // Bind the replay proof to the exact authenticated envelope, including its
            // outer metadata. An interrupted relay delete can then retry without decryption.
            val receiptDigest = MessageDigest.getInstance("SHA-256")
                .digest("$route/$side/$id/$time/$digest".encodeToByteArray()).toHexString()
            dao.receiptDigest(peer, id)?.let {
                require(it == receiptDigest)
                return@withDelivery false
            }
            val history = existing ?: newThread()
            val clear = decrypt(EnvelopeCodec.payload(envelope, peer))
            var textReceived = false
            try {
                EnvelopeCodec.read(envelope, clear, text = { body ->
                    store("$route/$side/$id", body, time, false)
                    // A receipt cannot leave the vault before the incoming text commits.
                    seal(id, clock(), true)
                    textReceived = true
                }, receipt = { original ->
                    val queued = dao.record(route, sender, original)
                    if (dao.status(route, original, DELIVERED) == 1) {
                        // The relay may have accepted a send just before the sender lost its connection.
                        queued?.let(dao::remove)
                    } else {
                        // A clear removes both the message and its queue entry. Never consume
                        // an ineligible message or remove an unrelated queued control frame.
                        check(!dao.messageExists(original) && queued == null)
                    }
                    dao.insert(ReceiptReplay(peer, id, receiptDigest))
                    // Signal requires a matching thread during decrypt. Do not publish a
                    // newly created empty thread for a receipt when this transaction commits.
                    if (existing == null) dao.remove(history)
                })
            } finally {
                clear.fill(0)
            }
            if (textReceived) dao.insert(DeliveryRecord(route, side, id, time, null, digest))
            textReceived
        }
        if (received !is Success) return false
        if (received.value) {
            MessageActivity.record()
            try {
                val prefs = settings()
                if (prefs.notificationsEnabled) notify(notifications.formatPrivateNotification(
                    route, null, com.example.domain.model.NotificationPreviewMode.GENERIC_PRIVATE,
                    prefs.notificationSoundEnabled))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Missing preferences or a blocked OS notification cannot undo a committed message.
            }
        }
        relay?.consumed(envelope)
        return true
    }

    // Only seal() can enqueue. Raw transport input cannot inject a new outgoing row.
    private inner class Queue : OfflineOutboxQueue {
        override fun enqueue(envelope: EncryptedEnvelope): TransportResult {
            check(db.inTransaction() && envelope.conversationId == route)
            EnvelopeCodec.validate(envelope)
            dao.insert(DeliveryRecord(route, envelope.senderDeviceId, envelope.clientMessageId,
                envelope.createdAtEpochMillis, envelope.ciphertextBase64, null))
            return TransportResult.Queued
        }

        override suspend fun pendingCount() = dao.count(route)

        override suspend fun flushPending() = flush(Int.MAX_VALUE)

        suspend fun flush(limit: Int): TransportResult = flushLock.withLock {
            val link = relay ?: return TransportResult.DisabledInStage1("Offline preview")
            var result: TransportResult = TransportResult.Idle
            var remaining = limit
            while (remaining-- > 0 && link.isTransmissionEnabled && link.connected.value) {
                val ready = engine.withDelivery(route) {
                    dao.head(route)?.takeIf { it.nextAt <= clock() }?.also { check(it.sender == sender) }
                }
                if (ready !is Success) return TransportResult.PermanentFailure("LOCKED", "Delivery unavailable")
                val row = ready.value ?: break
                val outcome = try {
                    link.sendEncryptedEnvelope(row.envelope())
                } catch (_: IOException) {
                    TransportResult.TransientFailure("Interrupted", 0)
                }
                db.withTransaction {
                    if (dao.record(route, row.sender, row.id) != row) return@withTransaction
                    val state = when (outcome) {
                        is TransportResult.AcceptedByService -> SENT_TO_SERVICE
                        is TransportResult.PermanentFailure -> FAILED
                        is TransportResult.TransientFailure -> {
                            if (retry.shouldRetry(row.attempts + 1)) {
                                val wait = maxOf(retry.delayForAttempt(row.attempts), outcome.retryAfterMillis)
                                dao.update(row.copy(attempts = row.attempts + 1, nextAt = Math.addExact(clock(), wait)))
                                RETRY_REQUIRED
                            } else FAILED
                        }
                        else -> return@withTransaction
                    }
                    if (state != RETRY_REQUIRED) dao.remove(row)
                    dao.status(route, row.id, state)
                }
                result = outcome
                if (outcome !is TransportResult.AcceptedByService) break
            }
            result
        }
    }

    suspend fun flushBatch(limit: Int) = queue.flush(limit)
    suspend fun authorized() = engine.withDelivery(route) { Unit } is Success
    suspend fun pendingCount() = queue.pendingCount()
    override val isSyncActive get() = relay?.isTransmissionEnabled == true && relay.connected.value
    override suspend fun requestSync() = queue.flushPending()

    /** Event-driven foreground sync. A new collection also recovers the queue after process restart. */
    suspend fun synchronize() {
        val link = relay ?: return
        link.connected.collectLatest { online ->
            if (online && link.isTransmissionEnabled) coroutineScope {
                launch { link.observeIncomingEnvelopes(route).collect { receive(it) } }
                launch {
                    dao.nextDue(route).conflate().collectLatest { next ->
                        if (next != null) {
                            delay((next - clock()).coerceAtLeast(0))
                            requestSync()
                        }
                    }
                }
            }
        }
    }
}
