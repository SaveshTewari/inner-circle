package com.example.firebase

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.*
import com.example.data.local.InnerCircleDatabase
import com.example.domain.model.AppSettings
import com.example.domain.model.MessageDeliveryState.*
import com.example.messaging.*
import com.example.notifications.PrivateNotificationPayload
import com.example.pairing.PairingCoordinator
import com.example.pairing.peerId
import com.example.security.FileSecretBlobStore
import com.example.security.SecurityOperationResult
import java.io.File
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class LocalFirebaseApp : InnerCircleApplication() {
    internal var service: SyncPass? = null
    override suspend fun backgroundSync() = service
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = LocalFirebaseApp::class)
class FirebaseTransportTest {
    private val app get() = ApplicationProvider.getApplicationContext<LocalFirebaseApp>()

    private inner class Endpoint {
        val device = testPair()
        val id = peerId(device.public.encoded)
        val master = JvmAesGcmTestMasterKeyProvider()
        val folder = File(app.noBackupFilesDir, id)
        val files = FileSecretBlobStore(folder)
        val online = MutableStateFlow(true)
        val alerts = mutableListOf<PrivateNotificationPayload>()
        var clock = System.currentTimeMillis()
        var calls = 0
        var signups = 0
        var refreshes = 0
        var fault: ((String, String?) -> Reply?)? = null
        var after: ((String, String?, Reply) -> Reply)? = null
        private val requests = FirebaseHttp { path, token, body ->
            calls++
            if ("signUp" in path) signups++
            if ("securetoken" in path) refreshes++
            fault?.invoke(path, body) ?: RestHttp.request(path, token, body).let {
                after?.invoke(path, body, it) ?: it
            }
        }
        fun session() = FirebaseSession(master, files, requests) { clock }
        var account = session()
        fun database() = Room.databaseBuilder(app, InnerCircleDatabase::class.java, id)
            .allowMainThreadQueries().build()
        var db = database()
        var pairing = PairingCoordinator(db, { device })
        val binding get() = DeviceBinding(db, pairing, account)
        val sync get() = FirebaseSync(db, pairing, account, online, { AppSettings(notificationSoundEnabled = false) },
            { alerts.add(it) })
        fun restart() {
            db.close()
            db = database()
            pairing = PairingCoordinator(db, { device })
            account = session()
        }
        suspend fun messages() = db.messageDao().observeMessagesForConversation(route).first()
        suspend fun box(): Mailbox {
            val all = account.routes()
            val key = all.keys().next()
            return Mailbox(key, all.getJSONObject(key))
        }
    }

    private val a by lazy { Endpoint() }
    private val b by lazy { Endpoint() }
    private lateinit var route: String
    private val sender get() = a.pairing.messaging(b.id, route)

    @After fun close() {
        app.service = null
        a.db.close()
        b.db.close()
    }

    private suspend fun bind() {
        route = pairForDelivery(a.pairing, b.pairing)
        a.account.enrol()
        b.account.enrol()
        a.binding.accept(b.id, b.binding.offer(a.id))
        b.binding.accept(a.id, a.binding.offer(b.id))
        a.sync.run()
        assertEquals("1", a.account.remoteState(a.box()))
        b.sync.run()
        assertEquals("active", b.account.remoteState(b.box()))
    }

    @Test fun workerOfflineReopenExchangePrivateAlertAndReceipt() = runBlocking {
        bind()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        try {
            sender.send("private avocado").accepted()
            sender.send("second").accepted()
            b.online.value = false
            a.after = { path, data, response ->
                if (path.endsWith(":commit")) {
                    val raw = requireNotNull(data)
                    assertFalse("private avocado" in raw || a.id in raw || b.id in raw || route in raw)
                    if ("\"delete\"" in raw) assertTrue("updateTime" in raw)
                    else assertTrue("bytesValue" in raw)
                }
                response
            }
            app.service = a.sync
            suspend fun runWorker() = TestListenableWorkerBuilder<SyncWorker>(app).build().doWork()
            assertEquals(ListenableWorker.Result.success(), runWorker())
            assertEquals(listOf(SENT_TO_SERVICE, SENT_TO_SERVICE), a.messages().map { it.deliveryState })
            assertTrue(b.sync.run().interrupted)
            assertTrue(b.messages().isEmpty())
            b.restart()
            b.online.value = true
            app.service = b.sync
            assertEquals(ListenableWorker.Result.success(), runWorker())
            assertEquals(listOf("private avocado", "second"), b.messages().map { it.body })
            assertEquals(2, b.alerts.size)
            assertTrue(b.alerts.all { it == PrivateNotificationPayload(route, "Inner Circle", "New message.", false) })
            a.restart()
            app.service = a.sync
            assertEquals(ListenableWorker.Result.success(), runWorker())
            assertEquals(listOf(DELIVERED, DELIVERED), a.messages().map { it.deliveryState })
            assertTrue(a.alerts.isEmpty())
            assertEquals(1, a.signups)
            assertTrue(a.refreshes > 0 && b.refreshes > 0)
        } finally { WorkManagerTestInitHelper.closeWorkDatabase() }
    }

    @Test fun substitutionStaleClaimAndRevokedMembershipFailClosed() = runBlocking {
        bind()
        val offer = b.binding.offer(a.id)
        val stranger = Endpoint()
        try {
            val substituted = offer.replace(b.account.uid(), stranger.account.enrol())
            assertTrue(runCatching { a.binding.accept(b.id, substituted) }.isFailure)
            assertTrue(runCatching { a.binding.accept(b.id, a.binding.offer(b.id)) }.isFailure)
            assertTrue(runCatching { stranger.account.remoteState(a.box()) }.exceptionOrNull() is Denied)
        } finally { stranger.db.close() }
        sender.send("blocked").accepted()
        b.pairing.revoke(b.pairing.snapshot().contacts.single())
        b.restart()
        b.sync.run()
        assertEquals("revoked", a.account.remoteState(a.box()))
        a.sync.run()
        assertEquals("revoked", a.box().state)
        assertTrue(b.messages().isEmpty())
        assertTrue(runCatching { b.binding.offer(a.id) }.isFailure)
    }

    @Test fun rotationRetiresOldGrantAndRequiresNewProof() = runBlocking {
        bind()
        val old = b.binding.offer(a.id)
        sender.send("old").accepted()
        val first = a.pairing.encryption(b.id)
        val second = b.pairing.encryption(a.id)
        first.rotateSignedPreKey().accepted()
        second.rotateSignedPreKey().accepted()
        a.sync.run()
        assertEquals("revoked", b.account.remoteState(b.box()))
        assertTrue(sender.send("too early") is SecurityOperationResult.FailedClosed)
        val left = first.generatePreKeyBundle().accepted()
        val right = second.generatePreKeyBundle().accepted()
        second.establishSession(a.id, left).accepted()
        first.establishSession(b.id, right).accepted()
        assertTrue(runCatching { a.binding.accept(b.id, old) }.isFailure)
        a.binding.accept(b.id, b.binding.offer(a.id))
        b.binding.accept(a.id, a.binding.offer(b.id))
        a.sync.run()
        b.sync.run()
        sender.send("fresh").accepted()
        a.sync.run()
        b.sync.run()
        assertEquals("fresh", b.messages().single().body)
    }

    @Test fun tamperedResponseAndLostDeleteCannotDuplicateCommit() = runBlocking {
        bind()
        sender.send("once").accepted()
        a.sync.run()
        b.after = { path, _, response ->
            if (!path.endsWith(":runQuery")) response else {
                val rows = JSONArray(response.body)
                val payload = rows.getJSONObject(0).getJSONObject("document").getJSONObject("fields")
                    .getJSONObject("payload")
                val bytes = Base64.decode(payload.getString("bytesValue"))
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
                payload.put("bytesValue", Base64.encode(bytes))
                Reply(200, rows.toString())
            }
        }
        b.sync.run()
        assertTrue(b.messages().isEmpty() && b.alerts.isEmpty())
        b.after = null
        b.fault = { _, body ->
            if (body?.contains("\"delete\"") == true) throw IOException("offline")
            null
        }
        assertTrue(b.sync.run().interrupted)
        b.fault = null
        b.restart()
        b.sync.run()
        assertEquals(1, b.alerts.size)
        assertEquals("once", b.messages().single().body)
        a.sync.run()
        assertEquals(DELIVERED, a.messages().single().deliveryState)
    }

    @Test fun durableQuotaPauseAndRecoveryWithoutNewAccount() = runBlocking {
        bind()
        sender.send("later").accepted()
        a.fault = { path, _ -> if (path.endsWith(":commit")) Reply(429, "") else null }
        val due = a.sync.run().nextAt
        assertEquals(a.clock + 86_400_000L, due)
        val count = a.calls
        a.restart()
        assertEquals(due, a.sync.run().nextAt)
        assertEquals(count, a.calls)
        assertEquals(PENDING, a.messages().single().deliveryState)
        a.clock = requireNotNull(due)
        a.fault = null
        a.sync.run()
        b.sync.run()
        assertEquals("later", b.messages().single().body)
        assertEquals(1, a.signups)
    }

    @Test fun refreshOnceRejectUidSwitchAndMissingWrappedState() = runBlocking {
        bind()
        val uid = a.account.uid()
        val before = a.refreshes
        var expired = true
        a.fault = { path, _ ->
            if (expired && path.startsWith("/v1/")) { expired = false; Reply(401, "") } else null
        }
        assertEquals("active", a.account.remoteState(a.box()))
        assertEquals(before + 1, a.refreshes)
        a.restart()
        a.fault = { path, _ ->
            if (path.startsWith("/securetoken")) Reply(200, json("user_id" to "wrong").toString()) else null
        }
        assertTrue(runCatching { a.account.remoteState(a.box()) }.exceptionOrNull() is Denied)
        assertEquals(uid, a.account.uid())
        val blob = a.folder.listFiles()!!.single()
        assertFalse(uid in blob.readBytes().decodeToString())
        assertTrue(blob.delete())
        assertTrue(runCatching { a.session().enrol() }.isFailure)
        assertEquals(1, a.signups)
    }

    @Test fun exhaustedQuotaStopsAutomaticProbesAndPreservesQueue() = runBlocking {
        bind()
        sender.send("retain").accepted()
        a.fault = { path, _ -> if (path.endsWith(":runQuery")) Reply(429, "") else null }
        repeat(8) { index ->
            val outcome = a.sync.run()
            assertFalse(outcome.interrupted)
            if (index < 7) assertEquals(a.clock + 86_400_000L, outcome.nextAt)
            else assertNull(outcome.nextAt)
            a.clock += 86_400_000L
        }
        assertEquals(PENDING, a.messages().single().deliveryState)
        a.fault = null
        a.sync.run()
        assertEquals(SENT_TO_SERVICE, a.messages().single().deliveryState)
    }

    @Test fun lostCommitReplaysIdenticalCiphertextAfterReconnection() = runBlocking {
        bind()
        sender.send("lost response").accepted()
        var write: String? = null
        a.after = { path, body, response ->
            if (path.endsWith(":commit") && body?.contains("bytesValue") == true) {
                if (write == null) {
                    write = body
                    throw IOException("lost response")
                }
                assertEquals(write, body)
            }
            response
        }
        val due = requireNotNull(a.sync.run().nextAt)
        assertEquals(RETRY_REQUIRED, a.messages().single().deliveryState)
        a.restart()
        a.online.value = false
        val count = a.calls
        assertTrue(a.sync.run().interrupted)
        assertEquals(count, a.calls)
        delay((due - System.currentTimeMillis()).coerceAtLeast(0) + 20)
        a.online.value = true
        a.sync.run()
        assertEquals(SENT_TO_SERVICE, a.messages().single().deliveryState)
        b.sync.run()
        assertEquals("lost response", b.messages().single().body)
        a.sync.run()
        assertEquals(DELIVERED, a.messages().single().deliveryState)
    }
}
