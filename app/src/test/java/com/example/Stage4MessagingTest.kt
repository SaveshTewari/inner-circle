package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DatabaseTransactionRunner
import com.example.domain.model.AppSettings
import com.example.domain.model.MessageDeliveryState.*
import com.example.messaging.PeerMessaging
import com.example.networking.*
import com.example.notifications.PrivateNotificationPayload
import com.example.pairing.*
import com.example.security.SecurityOperationResult
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal fun <T> SecurityOperationResult<T>.accepted() = (this as SecurityOperationResult.Success).value

internal suspend fun pairForDelivery(a: PairingCoordinator, b: PairingCoordinator): String {
    a.invite("Alice")
    val invite = a.snapshot().sessions.single().outboundToken
    b.scan(invite, b.scan(invite), "Bob")
    val accept = b.snapshot().sessions.single().outboundToken
    a.scan(accept, a.scan(accept))
    val confirm = a.snapshot().sessions.single().outboundToken
    b.scan(confirm, b.scan(confirm))
    a.scan(requireNotNull(b.snapshot().contacts.single().cachedAckToken))
    val left = a.snapshot().contacts.single()
    val right = b.snapshot().contacts.single()
    val sender = a.encryption(left.peerIdentityId)
    val receiver = b.encryption(right.peerIdentityId)
    val first = sender.generatePreKeyBundle().accepted()
    val second = receiver.generatePreKeyBundle().accepted()
    receiver.establishSession(right.peerIdentityId, first).accepted()
    sender.establishSession(left.peerIdentityId, second).accepted()
    val number = sender.computeSafetyNumber(left.peerIdentityId).accepted()
    assertEquals(number, receiver.computeSafetyNumber(right.peerIdentityId).accepted())
    sender.markPeerVerified(left.peerIdentityId, number).accepted()
    receiver.markPeerVerified(right.peerIdentityId, number).accepted()
    return left.pairingTranscriptHash
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage4MessagingTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun open(file: String) = Room.databaseBuilder(context, InnerCircleDatabase::class.java, file)
        .addMigrations(MIGRATION_3_4, MIGRATION_4_5).allowMainThreadQueries().build()
    private val file = "ic4-${System.nanoTime()}"
    private val alice = testPair()
    private val bob = testPair()
    private val aid = peerId(alice.public.encoded)
    private val bid = peerId(bob.public.encoded)
    private var left = open("a$file")
    private var right = open("b$file")
    private var locked = false
    private val a get() = PairingCoordinator(left, { if (locked) throw HardwareUnavailable() else alice })
    private val b get() = PairingCoordinator(right, { bob })
    private lateinit var route: String
    private var now = 1_800_000_000_000L
    private val relay by lazy { SimulatedRelay(route) { now } }
    private val notices = CopyOnWriteArrayList<PrivateNotificationPayload>()
    private var prefs = AppSettings(notificationSoundEnabled = false)
    private val sender get() = PeerMessaging(left, a, bid, route, relay.left, { now })
    private val receiver get() = PeerMessaging(right, b, aid, route, relay.right, { now },
        { prefs }, notify = { notices.add(it) })

    @Before fun prepare() { runBlocking { route = pairForDelivery(a, b) } }
    @After fun close() { left.close(); right.close() }

    private suspend fun messages(db: InnerCircleDatabase) =
        db.messageDao().observeMessagesForConversation(route).first()
    private suspend fun state() = messages(left).single().deliveryState
    private suspend fun send(body: String = "Private text 🌱"): EncryptedEnvelope {
        sender.send(body).accepted()
        assertTrue(sender.requestSync() is TransportResult.AcceptedByService)
        return relay.right.observeIncomingEnvelopes(route).first()
    }

    @Test fun encryptedExchangeAcknowledgementAndNotification() = runBlocking {
        assertTrue(receiver.send("too soon") is SecurityOperationResult.FailedClosed)
        val envelope = send()
        assertFalse(envelope.toString().contains("Private text"))
        assertFalse(Base64.decode(envelope.ciphertextBase64).decodeToString().contains("Private text"))
        assertFalse(envelope.toString().contains(aid))
        assertEquals(SENT_TO_SERVICE, state())
        assertTrue(receiver.receive(envelope))
        assertEquals("Private text 🌱", messages(right).single().body)
        assertEquals(1, right.deliveryDao().thread(route)?.unreadCount)
        assertEquals(PrivateNotificationPayload(route, "Inner Circle", "New message.", false), notices.single())
        assertEquals(SENT_TO_SERVICE, state())
        receiver.requestSync()
        val receipt = relay.left.observeIncomingEnvelopes(route).first()
        assertFalse(sender.receive(receipt.copy(createdAtEpochMillis = now + 1)))
        assertEquals(SENT_TO_SERVICE, state())
        assertTrue(sender.receive(receipt))
        assertEquals(DELIVERED, state())
        assertTrue(sender.receive(receipt))
        assertEquals(0, sender.pendingCount())
        assertFalse(messages(left).single().isTransmittedRemotely)
        receiver.send("Reply").accepted()
        receiver.requestSync()
        assertTrue(sender.receive(relay.left.observeIncomingEnvelopes(route).first()))
        assertEquals(listOf("Private text 🌱", "Reply"), messages(left).map { it.body })
    }

    @Test fun offlineQueueReopenAndAutomaticReconnect() = runBlocking {
        val offline = a.messaging(bid, route)
        offline.open().accepted()
        offline.send("offline").accepted()
        assertTrue(offline.requestSync() is TransportResult.DisabledInStage1)
        assertEquals(PENDING, state())
        left.close()
        left = open("a$file")
        assertEquals(1, sender.pendingCount())
        relay.left.connected.value = false
        relay.right.connected.value = false
        val sendJob = launch(Dispatchers.IO) { sender.synchronize() }
        val receiveJob = launch(Dispatchers.IO) { receiver.synchronize() }
        try {
            relay.left.connected.value = true
            withTimeout(15000) { left.messageDao().observeMessagesForConversation(route)
                .first { it.single().deliveryState == SENT_TO_SERVICE } }
            assertTrue(messages(right).isEmpty())
            assertEquals(0, relay.reads)
            relay.right.connected.value = true
            withTimeout(15000) { left.messageDao().observeMessagesForConversation(route)
                .first { it.single().deliveryState == DELIVERED } }
            assertEquals("offline", messages(right).single().body)
            assertEquals(2, relay.writes)
            assertEquals(2, relay.reads)
        } finally {
            sendJob.cancelAndJoin()
            receiveJob.cancelAndJoin()
        }
    }

    @Test fun interruptedCommitRetriesIdenticalEnvelopeAfterRestart() = runBlocking {
        sender.send("once").accepted()
        relay.left.interruptAfterAccept = true
        assertTrue(sender.requestSync() is TransportResult.TransientFailure)
        assertEquals(RETRY_REQUIRED, state())
        left.close()
        left = open("a$file")
        now += 1999
        sender.requestSync()
        assertEquals(1, relay.left.attempts.size)
        now++
        sender.requestSync()
        assertEquals(2, relay.left.attempts.size)
        assertEquals(1, relay.left.attempts.distinct().size)
        assertEquals(1, relay.writes)
        val item = relay.right.observeIncomingEnvelopes(route).first()
        relay.deleteLimit = 0
        assertTrue(receiver.receive(item))
        right.close()
        right = open("b$file")
        relay.deleteLimit = 20_000
        assertTrue(receiver.receive(relay.right.observeIncomingEnvelopes(route).first()))
        assertEquals(1, relay.deletes)
        assertEquals(1, messages(right).size)
        assertEquals(1, notices.size)
        assertEquals(1, receiver.pendingCount())
        receiver.requestSync()
        assertTrue(sender.receive(relay.left.observeIncomingEnvelopes(route).first()))
        assertEquals(DELIVERED, state())
    }

    @Test fun boundedBackoffQuotaAndPermanentFailure() = runBlocking {
        relay.writeLimit = 0
        sender.send("retry").accepted()
        sender.requestSync()
        now += 299_999
        sender.requestSync()
        assertEquals(1, relay.left.attempts.size)
        now++
        relay.left.fail = TransportResult.TransientFailure("unavailable", 0)
        repeat(7) { i ->
            sender.requestSync()
            assertEquals(i + 2, relay.left.attempts.size)
            now += RetryPolicy().delayForAttempt(i + 1)
        }
        assertEquals(FAILED, state())
        assertEquals(0, sender.pendingCount())
        relay.left.fail = TransportResult.PermanentFailure("DENIED", "Unavailable")
        sender.send("denied").accepted()
        sender.requestSync()
        assertEquals(0, sender.pendingCount())
        assertTrue(messages(left).all { it.deliveryState == FAILED })
    }

    @Test fun outOfOrderConcurrentDuplicatesAndSilentPreference() = runBlocking {
        prefs = prefs.copy(notificationsEnabled = false)
        listOf("first", "middle", "last").forEach { sender.send(it).accepted() }
        sender.requestSync()
        val items = relay.left.attempts
        assertEquals(3, items.size)
        assertTrue(receiver.receive(items[2]))
        assertTrue(receiver.receive(items[0]))
        right.close()
        right = open("b$file")
        val endpoint = receiver
        coroutineScope { List(2) { async { assertTrue(endpoint.receive(items[1])) } }.awaitAll() }
        assertEquals(listOf("first", "middle", "last"), messages(right).map { it.body })
        assertEquals("last", right.deliveryDao().thread(route)?.lastMessagePreview)
        assertEquals(3, receiver.pendingCount())
        assertTrue(notices.isEmpty())
        receiver.requestSync()
        relay.right.attempts.reversed().forEach { assertTrue(sender.receive(it)) }
        assertTrue(messages(left).all { it.deliveryState == DELIVERED })
    }

    @Test fun tamperWrongRouteSchemaAndForgedSideCannotConsumeSession() = runBlocking {
        val item = send()
        val bad = Base64.decode(item.ciphertextBase64).apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        val changed = item.copy(ciphertextBase64 = Base64.encode(bad))
        for (invalid in listOf(changed, item.copy(protocolVersion = 2), item.copy(ciphertextBase64 = "***"),
            item.copy(conversationId = "0".repeat(64)), item.copy(senderDeviceId = "2"),
            item.copy(clientMessageId = java.util.UUID.randomUUID().toString()), item.copy(createdAtEpochMillis = now + 1))) {
            assertFalse(receiver.receive(invalid))
        }
        assertTrue(relay.right.sendEncryptedEnvelope(item) is TransportResult.PermanentFailure)
        assertTrue(relay.left.sendEncryptedEnvelope(item.copy(conversationId = "0".repeat(64))) is TransportResult.PermanentFailure)
        assertTrue(relay.left.sendEncryptedEnvelope(changed) is TransportResult.PermanentFailure)
        assertTrue(relay.left.sendEncryptedEnvelope(item.copy(ciphertextBase64 = "*")) is TransportResult.PermanentFailure)
        assertTrue(messages(right).isEmpty())
        assertTrue(notices.isEmpty())
        assertEquals(0, receiver.pendingCount())
        assertTrue(receiver.receive(item))
        assertFalse(receiver.receive(changed))
        assertEquals(1, notices.size)
    }

    @Test fun verificationHardwareRotationAndRevocationGateTheQueue() = runBlocking {
        val keys = left.signalDao().state(bid)!!
        left.signalDao().save(keys.copy(verified = false))
        assertTrue(sender.send("unverified") is SecurityOperationResult.FailedClosed)
        left.signalDao().save(keys)
        sender.send("pending").accepted()
        locked = true
        sender.requestSync()
        assertEquals(0, relay.writes)
        assertEquals(1, sender.pendingCount())
        locked = false
        a.encryption(bid).rotateSignedPreKey().accepted()
        assertEquals(0, sender.pendingCount())
        assertEquals(FAILED, state())
        assertFalse(left.deliveryDao().canCompose(route).first())
    }

    @Test fun revokedPeerRejectsPendingMessagesAndHistoryRemainsReadOnly() = runBlocking {
        val item = send()
        sender.send("unsent").accepted()
        a.revoke(a.snapshot().contacts.single())
        b.revoke(b.snapshot().contacts.single())
        assertFalse(receiver.receive(item))
        assertTrue(sender.send("blocked") is SecurityOperationResult.FailedClosed)
        assertEquals(0, sender.pendingCount())
        assertEquals(listOf(SENT_TO_SERVICE, FAILED), messages(left).map { it.deliveryState })
        assertFalse(left.deliveryDao().canCompose(route).first())
        assertTrue(notices.isEmpty())
    }

    @Test fun failedQueueWriteRollsBackRatchetHistoryAndReceipt() = runBlocking {
        fun deny(db: InnerCircleDatabase) = db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER deny BEFORE INSERT ON delivery BEGIN SELECT RAISE(ABORT, 'full'); END")
        val before = left.signalDao().state(bid)!!.session
        deny(left)
        assertTrue(sender.send("fail") is SecurityOperationResult.FailedClosed)
        assertArrayEquals(before, left.signalDao().state(bid)!!.session)
        assertTrue(messages(left).isEmpty())
        left.openHelper.writableDatabase.execSQL("DROP TRIGGER deny")
        val item = send()
        deny(right)
        assertFalse(receiver.receive(item))
        assertNull(right.signalDao().state(aid)!!.session)
        assertTrue(messages(right).isEmpty())
        assertTrue(notices.isEmpty())
        right.openHelper.writableDatabase.execSQL("DROP TRIGGER deny")
        assertTrue(receiver.receive(item))
    }

    @Test fun versionThreeMigrationPreservesSessionAndQueuesInCurrentVault() = runBlocking {
        val initial = left.signalDao().state(bid)!!.session
        val contact = left.pairingDao().contacts().single()
        left.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE receipt_replay")
            execSQL("DROP TABLE delivery")
            execSQL("DROP TABLE room_master_table")
            version = 3
        }
        left.close()
        left = open("a$file")
        assertEquals(5, left.openHelper.writableDatabase.version)
        assertEquals(contact, left.pairingDao().contacts().single())
        assertArrayEquals(initial, left.signalDao().state(bid)!!.session)
        assertTrue(receiver.receive(send()))
        sender.send("queued").accepted()
        left.conversationDao().deleteAllConversations()
        assertEquals(0, sender.pendingCount())
    }

    private fun background(onLeft: Boolean, publish: (PrivateNotificationPayload) -> Unit = { notices.add(it) }) =
        com.example.messaging.BackgroundSync(if (onLeft) left else right, if (onLeft) a else b,
            { key -> require(key == route); if (onLeft) relay.left else relay.right },
            { prefs }, publish, { now })

    private suspend fun clearLeft() = ConversationRepository(left.conversationDao(), left.messageDao(),
        false, DatabaseTransactionRunner.forRoom(left)).clearAllLocalConversations()

    @Test fun clearWithReceiptsInTransit() = runBlocking {
        val before = List(16) { "before $it" }
        before.forEach { sender.send(it).accepted() }
        background(true).run()
        background(false).run()
        assertEquals(before, messages(right).map { it.body })
        assertEquals(16, relay.right.attempts.size)
        clearLeft()
        assertTrue(messages(left).isEmpty())
        assertNull(left.deliveryDao().thread(route))
        now += 10_000
        receiver.send("after").accepted()
        background(false).run()
        assertEquals(33, relay.writes)

        val sync = background(true)
        val receipts = sync.run()
        assertFalse(receipts.interrupted)
        assertEquals(0L, receipts.nextAt)
        assertEquals(32, relay.reads)
        assertEquals(32, relay.deletes)
        assertEquals(33, relay.writes)
        assertTrue(messages(left).isEmpty())
        assertNull(left.deliveryDao().thread(route))
        assertEquals(16, notices.size)

        val reply = sync.run()
        assertFalse(reply.interrupted)
        assertNull(reply.nextAt)
        assertEquals(listOf("after"), messages(left).map { it.body })
        assertEquals(1, left.deliveryDao().thread(route)?.unreadCount)
        assertEquals("after", left.deliveryDao().thread(route)?.lastMessagePreview)
        repeat(2) { assertEquals(reply, sync.run()) }
        assertEquals(33, relay.reads)
        assertEquals(33, relay.deletes)
        assertEquals(34, relay.writes)
        assertEquals(17, notices.size)
        assertEquals(listOf("after"), messages(left).map { it.body })
        assertTrue(relay.left.pending(route, 16).isEmpty())
        background(false).run()
        assertEquals(DELIVERED, messages(right).last().deliveryState)
    }

    @Test fun obsoleteReceiptRejectsTamperingAndRetriesAfterReopen() = runBlocking {
        assertTrue(receiver.receive(send()))
        receiver.requestSync()
        val receipt = relay.right.attempts.single()
        clearLeft()
        val bytes = Base64.decode(receipt.ciphertextBase64)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        val invalid = listOf(receipt.copy(ciphertextBase64 = Base64.encode(bytes)),
            receipt.copy(createdAtEpochMillis = now + 1), receipt.copy(senderDeviceId = "1"))
        val before = left.signalDao().state(bid)!!.session
        invalid.forEach { assertFalse(sender.receive(it)) }
        left.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER deny BEFORE INSERT ON receipt_replay BEGIN SELECT RAISE(ABORT, 'full'); END")
        assertFalse(sender.receive(receipt))
        left.openHelper.writableDatabase.execSQL("DROP TRIGGER deny")
        assertArrayEquals(before, left.signalDao().state(bid)!!.session)
        assertNull(left.deliveryDao().thread(route))
        assertEquals(1, relay.deletes)

        relay.deleteLimit = 1
        assertTrue(sender.receive(receipt))
        val committed = left.signalDao().state(bid)!!.session
        assertFalse(before.contentEquals(committed))
        assertEquals(1, relay.deletes)
        left.close()
        left = open("a$file")
        relay.deleteLimit = 2
        invalid.forEach { assertFalse(sender.receive(it)) }
        locked = true
        assertFalse(sender.receive(receipt))
        locked = false
        assertEquals(1, relay.deletes)
        assertNull(background(true).run().nextAt)
        assertEquals(2, relay.deletes)
        assertArrayEquals(committed, left.signalDao().state(bid)!!.session)
        assertNull(left.deliveryDao().thread(route))
        assertTrue(messages(left).isEmpty())
    }

    @Test fun versionFourQueueSurvivesUpgradeAndReceiptAckSurvivesClear() = runBlocking {
        sender.send("queued").accepted()
        val queued = left.deliveryDao().head(route)
        left.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE receipt_replay")
            execSQL("DROP TABLE room_master_table")
            version = 4
        }
        left.close()
        left = open("a$file")
        assertEquals(5, left.openHelper.writableDatabase.version)
        assertEquals(queued, left.deliveryDao().head(route))
        background(true).run()
        background(false).run()
        relay.deleteLimit = 1
        background(true).run()
        assertEquals(DELIVERED, state())
        assertEquals(1, relay.deletes)
        clearLeft()
        relay.deleteLimit = 2
        background(true).run()
        assertEquals(2, relay.deletes)
        assertNull(left.deliveryDao().thread(route))
        assertTrue(messages(left).isEmpty())
    }

    @Test fun backgroundRetryReopenAndReceipt() = runBlocking {
        sender.send("private").accepted()
        relay.left.connected.value = false
        assertTrue(background(true).run().interrupted)
        assertTrue(relay.left.attempts.isEmpty())
        relay.left.connected.value = true
        relay.left.interruptAfterAccept = true
        assertEquals(now + 2000L, background(true).run().nextAt)
        left.close()
        left = open("a$file")
        assertEquals(now + 2000L, background(true).run().nextAt)
        assertEquals(1, relay.left.attempts.size)
        now += 2000L
        assertNull(background(true).run().nextAt)
        assertEquals(1, relay.writes)
        assertEquals(2, relay.left.attempts.size)
        relay.readLimit = 0
        assertTrue(background(false).run().interrupted)
        relay.readLimit = 5
        assertNull(background(false).run().nextAt)
        assertEquals("private", messages(right).single().body)
        assertEquals("New message.", notices.single().body)
        assertEquals(0, receiver.pendingCount())
        background(true).run()
        assertEquals(DELIVERED, state())
        assertEquals(1, notices.size)
        assertEquals(2, relay.deletes)
    }

    @Test fun backgroundBoundedPassAndNoIdleWrites() = runBlocking {
        val size = com.example.messaging.BackgroundSync.PAGE
        repeat(size + 1) { sender.send("queue $it").accepted() }
        assertEquals(0L, background(true).run().nextAt)
        assertEquals(size, relay.writes)
        assertEquals(1, sender.pendingCount())
        assertNull(background(true).run().nextAt)
        assertEquals(0L, background(false).run().nextAt)
        assertEquals(size, messages(right).size)
        assertNull(background(false).run().nextAt)
        assertEquals(size + 1, messages(right).size)
        background(true).run()
        background(true).run()
        assertTrue(messages(left).all { it.deliveryState == DELIVERED })
        assertEquals((size + 1) * 2, relay.writes)
        assertEquals(relay.writes, relay.reads)
        assertEquals(relay.writes, relay.deletes)
        assertEquals(size + 1, notices.size)
    }

    @Test fun backgroundLockedRevokedAndNotificationFailure() = runBlocking {
        sender.send("private").accepted()
        locked = true
        assertNull(background(true).run().nextAt)
        assertEquals(0, relay.writes)
        locked = false
        background(true).run()
        background(false) { throw SecurityException() }.run()
        assertEquals(1, messages(right).size)
        assertEquals(1, relay.deletes)
        a.revoke(a.snapshot().contacts.single())
        assertNull(background(true).run().nextAt)
        assertEquals(1, relay.reads)
    }

    @Test fun foregroundSubscriptionReleasesAndRecoversThroughWorker() = runBlocking {
        val sync = background(false)
        val wakes = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val listener = launch(Dispatchers.IO) { sync.listen { wakes.send(Unit) } }
        try {
            withTimeout(15000) {
                wakes.receive()
                sender.send("active").accepted()
                background(true).run()
                wakes.receive()
            }
            assertEquals(1, receiver.pendingCount())
            sync.run()
            assertEquals(0, receiver.pendingCount())
        } finally {
            listener.cancelAndJoin()
        }
        sender.send("away").accepted()
        background(true).run()
        assertEquals(1, messages(right).size)
        background(false).run()
        assertEquals(2, messages(right).size)
        assertEquals(2, notices.size)
    }
}
