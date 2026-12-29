package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.repository.ConversationRepository
import com.example.pairing.*
import com.example.security.*
import com.example.ui.connections.KeyQr
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SignalEngineTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val alice = testPair()
    private val bob = testPair()
    private val aid = peerId(alice.public.encoded)
    private val bid = peerId(bob.public.encoded)
    private val file = "signal-${System.nanoTime()}"
    private fun open(name: String) = Room.databaseBuilder(context, InnerCircleDatabase::class.java, name)
        .allowMainThreadQueries().build()
    private var left = open("a$file")
    private var right = open("b$file")
    private val a get() = PairingCoordinator(left, { alice })
    private val b get() = PairingCoordinator(right, { bob })
    private val sender get() = a.encryption(bid)
    private val receiver get() = b.encryption(aid)
    private val plain = "Private message 🌱".encodeToByteArray()

    @After fun close() { left.close(); right.close() }

    private fun <T> SecurityOperationResult<T>.ok() = (this as SecurityOperationResult.Success).value
    private fun SecurityOperationResult<*>.reject() = assertTrue(this is SecurityOperationResult.FailedClosed)

    private suspend fun pair() {
        a.invite("Alice")
        val invite = a.snapshot().sessions.single().outboundToken
        b.scan(invite, b.scan(invite), "Bob")
        val accept = b.snapshot().sessions.single().outboundToken
        a.scan(accept, a.scan(accept))
        val confirm = a.snapshot().sessions.single().outboundToken
        b.scan(confirm, b.scan(confirm))
        a.scan(requireNotNull(b.snapshot().contacts.single().cachedAckToken))
    }

    private suspend fun setupPeers() {
        pair()
        ConversationRepository(left.conversationDao(), left.messageDao(), false)
            .createLocalConversation("Bob", bid, fixedId = "ab").getOrThrow()
        ConversationRepository(right.conversationDao(), right.messageDao(), false)
            .createLocalConversation("Alice", aid, fixedId = "ba").getOrThrow()
    }

    private suspend fun exchange() {
        val first = sender.generatePreKeyBundle().ok()
        val second = receiver.generatePreKeyBundle().ok()
        receiver.establishSession(aid, first).ok()
        sender.establishSession(bid, second).ok()
    }

    private suspend fun send() = sender.encryptMessage("ab", plain).ok()
    private suspend fun read(message: EncryptedPayload) = receiver.decryptMessage("ba", message)
    private suspend fun reply() {
        val message = receiver.encryptMessage("ba", plain).ok()
        assertArrayEquals(plain, sender.decryptMessage("ab", message).ok())
    }

    @Test fun upstreamNumericFingerprintAndRfc7748Section61() {
        // Signal v0.110.0 rust/protocol/src/fingerprint.rs, fingerprint_test_v2.
        val number = NumericFingerprintGenerator(5200).createFor(2, "+14152222222".encodeToByteArray(),
            IdentityKey("0506863bc66d02b40d27b8d49ca7c09e9239236f9d7d25d6fcca5ce13c7064d868".hexToByteArray()),
            "+14153333333".encodeToByteArray(),
            IdentityKey("05f781b6fb32fed9ba1cf2de978d4d5da28dc34046ae814402b5c0dbd96fda907b".hexToByteArray()))
        assertEquals("300354477692869396892869876765458257569162576843440918079131",
            number.displayableFingerprint.displayText)
        val privateKey = ECPrivateKey("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a".hexToByteArray())
        val other = ECPublicKey.fromPublicKeyBytes("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f".hexToByteArray())
        assertEquals("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742",
            privateKey.calculateAgreement(other).toHexString())
    }

    @Test fun scanFirstOnEitherSideVerifiesBeforePersistingAndRejectsReplay() = runBlocking {
        setupPeers()
        val reader = KeyQr.Reader()
        val frames = KeyQr.frames(receiver.generatePreKeyBundle().ok())
        assertTrue(frames.size > 1)
        val response = frames.reversed().mapNotNull(reader::add).single()
        sender.establishSession(bid, response.copyOf().apply { this[100]++ }).reject()
        assertNull(left.signalDao().state(bid))
        sender.establishSession(bid, response).ok()
        sender.establishSession(bid, response).reject()
        receiver.establishSession(aid, sender.generatePreKeyBundle().ok()).ok()
        val number = sender.computeSafetyNumber(bid).ok()
        assertEquals(12, number.split(" ").size)
        assertEquals(number, receiver.computeSafetyNumber(aid).ok())
        assertFalse(left.signalDao().state(bid)!!.verified)
        assertArrayEquals(plain, read(send()).ok())
        reply()
    }

    @Test fun responderCanScanBeforePublishingPreKeys() = runBlocking {
        setupPeers()
        receiver.establishSession(aid, sender.generatePreKeyBundle().ok()).ok()
        sender.establishSession(bid, receiver.generatePreKeyBundle().ok()).ok()
        assertArrayEquals(plain, read(send()).ok())
    }

    @Test fun pairedDevicesRatchetRestartAndRejectDuplicates() = runBlocking {
        setupPeers()
        exchange()
        assertTrue(sender.hasActiveSession("ab"))
        assertFalse(receiver.hasActiveSession("ba"))
        val first = send()
        assertFalse(first.ciphertext.toHexString().contains(plain.toHexString()))
        right.close()
        right = open("b$file")
        assertArrayEquals(plain, read(first).ok())
        assertNull(right.signalDao().state(aid)!!.oneTime)
        assertNull(right.signalDao().state(aid)!!.kyber)
        assertNull(right.signalDao().state(aid)!!.signed)
        reply()
        val earlier = send()
        val later = send()
        assertFalse(earlier.ciphertext.contentEquals(later.ciphertext))
        assertArrayEquals(plain, read(later).ok())
        left.close()
        right.close()
        left = open("a$file")
        right = open("b$file")
        read(first).reject()
        read(later).reject()
        assertArrayEquals(plain, read(earlier).ok())
        read(earlier).reject()
        reply()
    }

    @Test fun rejectTamperingAndWrongContextWithoutConsumingState() = runBlocking {
        setupPeers()
        val ours = sender.generatePreKeyBundle().ok()
        val theirs = receiver.generatePreKeyBundle().ok()
        fun corrupt(bytes: ByteArray) = bytes.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        sender.establishSession(bid, corrupt(theirs)).reject()
        sender.establishSession(bid, ours).reject()
        receiver.establishSession(aid, ours).ok()
        sender.establishSession(bid, theirs).ok()
        sender.establishSession(bid, theirs).reject()
        sender.encryptMessage("ba", plain).reject()
        repeat(2) {
            val valid = send()
            read(valid.copy(protocolVersion = 2)).reject()
            read(valid.copy(protocolSuite = E2eeProtocolSuite.UNASSIGNED_STAGE_1)).reject()
            read(valid.copy(senderKeyId = bid)).reject()
            read(valid.copy(epochOrRatchetHeader = byteArrayOf(7))).reject()
            read(valid.copy(ciphertext = byteArrayOf(1))).reject()
            read(valid.copy(ciphertext = corrupt(valid.ciphertext))).reject()
            assertArrayEquals(plain, read(valid).ok())
            reply()
        }
    }

    @Test fun outOfBandComparisonAndRekeyDiscardOldChains() = runBlocking {
        setupPeers()
        exchange()
        val number = sender.computeSafetyNumber(bid).ok()
        assertEquals(receiver.computeSafetyNumber(aid).ok(), number)
        sender.markPeerVerified(bid, number + "0").reject()
        sender.markPeerVerified(bid, number).ok()
        assertTrue(left.signalDao().state(bid)!!.verified)
        val readout = a.peerReadouts(a.snapshot().contacts).getValue(bid)
        assertEquals(number, readout.number)
        assertTrue(readout.verified)
        read(send()).ok()
        reply()
        val pending = send()
        sender.triggerPostCompromiseRekey("ab").ok()
        receiver.rotateSignedPreKey().ok()
        assertFalse(sender.hasActiveSession("ab"))
        read(pending).reject()
        exchange()
        assertArrayEquals(plain, read(send()).ok())
        reply()
        read(pending).reject()
        assertEquals(number, sender.computeSafetyNumber(bid).ok())
        sender.destroySessionKeys("ab").ok()
        assertNull(left.signalDao().state(bid))
        sender.generatePreKeyBundle().reject()
        sender.encryptMessage("ab", plain).reject()
    }

    @Test fun revokeAndRepairCannotResurrectOldState() = runBlocking {
        sender.generatePreKeyBundle().reject()
        setupPeers()
        val old = receiver.generatePreKeyBundle().ok()
        exchange()
        val pending = send()
        receiver.revokeDeviceIdentity().ok()
        assertNull(right.signalDao().state(aid))
        read(pending).reject()
        receiver.generatePreKeyBundle().reject()
        a.revoke(a.snapshot().contacts.single())
        pair()
        sender.generatePreKeyBundle().ok()
        sender.establishSession(bid, old).reject()
        exchange()
        read(pending).reject()
        assertArrayEquals(plain, read(send()).ok())
    }

    @Test fun stageTwoUpgradeKeepsTrustAndSupportsSessionRecovery() = runBlocking {
        setupPeers()
        val contact = left.pairingDao().contacts().single()
        val database = left.openHelper.writableDatabase
        // The exported v2 schema differs only by the new tables and Room identity hash.
        database.execSQL("DROP TABLE receipt_replay")
        database.execSQL("DROP TABLE delivery")
        database.execSQL("DROP TABLE signal_state")
        database.execSQL("DROP TABLE room_master_table")
        database.version = 2
        left.close()
        left = Room.databaseBuilder(context, InnerCircleDatabase::class.java, "a$file")
            .allowMainThreadQueries().addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build()
        assertEquals(contact, left.pairingDao().contacts().single())
        assertEquals(5, left.openHelper.writableDatabase.version)
        exchange()
        val first = send()
        val second = send()
        assertArrayEquals(plain, read(second).ok())
        assertArrayEquals(plain, read(first).ok())
        reply()
        val old = right.signalDao().state(aid)!!
        read(send()).ok()
        reply()
        val next = send()
        val current = right.signalDao().state(aid)!!
        assertFalse(old.session!!.contentEquals(current.session!!))
        right.signalDao().save(old)
        read(next).reject()
        right.signalDao().save(current)
        assertArrayEquals(plain, read(next).ok())
    }

    @Test fun missingKeysAndInterruptedCommitFailClosed() = runBlocking {
        setupPeers()
        exchange()
        val first = send()
        val db = right.openHelper.writableDatabase
        db.execSQL("CREATE TRIGGER interrupt BEFORE UPDATE ON signal_state BEGIN SELECT RAISE(ABORT,'interrupted'); END")
        read(first).reject()
        db.execSQL("DROP TRIGGER interrupt")
        val outcomes = coroutineScope { List(3) { async { read(first) } }.awaitAll() }
        assertEquals(1, outcomes.count { it is SecurityOperationResult.Success })
        val broken = PairingCoordinator(right, { throw IdentityInvalid() }).encryption(aid)
        broken.encryptMessage("ba", plain).reject()
        val previous = right.signalDao().state(aid)!!
        right.signalDao().save(previous.copy(session = byteArrayOf(0)))
        receiver.encryptMessage("ba", plain).reject()
        right.signalDao().remove(aid)
        receiver.generatePreKeyBundle().reject()
        assertNull(right.signalDao().state(aid))
    }
}
