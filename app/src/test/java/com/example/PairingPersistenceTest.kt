package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.repository.ConversationRepository
import com.example.pairing.*
import com.example.security.FileSecretBlobStore
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PairingPersistenceTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val alice = testPair()
    private val bob = testPair()
    private var time = 1700000000000L
    private val file = "pair-${System.nanoTime()}.db"
    private fun open(name: String) = Room.databaseBuilder(context, InnerCircleDatabase::class.java, name)
        .allowMainThreadQueries().addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build()
    private lateinit var left: InnerCircleDatabase
    private lateinit var right: InnerCircleDatabase
    private val a get() = PairingCoordinator(left, { alice }) { time }
    private val b get() = PairingCoordinator(right, { bob }) { time }
    @Before fun setup() {
        left = open("a$file")
        right = open("b$file")
    }
    @After fun close() { left.close(); right.close() }

    private suspend fun reject(block: suspend () -> Unit) {
        try { block(); fail("Unexpected success") }
        catch (e: CancellationException) { throw e }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun restartFourStepsConcurrentRescansAndRevocation() = runBlocking {
        a.invite("Alice")
        left.close()
        left = open("a$file")
        val m1 = a.snapshot().sessions.single().outboundToken
        reject { a.scan(m1) }
        val review = requireNotNull(b.scan(m1))
        assertTrue(b.snapshot().sessions.isEmpty())
        b.scan(m1, review, "Bob")
        right.close()
        right = open("b$file")
        b.scan(m1)
        val m2 = b.snapshot().sessions.single().outboundToken
        val compare = requireNotNull(a.scan(m2))
        assertEquals(compare.fingerprint, b.snapshot().sessions.single().safetyFingerprint)
        reject { a.scan(m2, review) }
        assertTrue(a.snapshot().contacts.isEmpty())
        a.scan(m2, compare)
        left.close()
        left = open("a$file")
        a.scan(m2)
        val m3 = a.snapshot().sessions.single().outboundToken
        assertTrue(a.snapshot().contacts.isEmpty())
        val check = requireNotNull(b.scan(m3))
        assertEquals(compare.fingerprint, check.fingerprint)
        assertTrue(b.snapshot().contacts.isEmpty())
        b.scan(m3, check)
        right.close()
        right = open("b$file")
        b.scan(m3)
        val local = b.snapshot().contacts.single()
        val m4 = requireNotNull(local.cachedAckToken)
        assertEquals("TRUSTED_M3_VERIFIED", local.trustState)
        val coordinator = a
        coroutineScope { repeat(6) { launch { coordinator.scan(m4) } } }
        val confirmed = a.snapshot().contacts.single()
        assertEquals("TRUSTED_M4_ACK_VERIFIED", confirmed.trustState)
        assertEquals(local.pairingTranscriptHash, confirmed.pairingTranscriptHash)
        assertTrue(a.snapshot().sessions.isEmpty())
        val repo = ConversationRepository(left.conversationDao(), left.messageDao(), false)
        val history = repo.createLocalConversation("Bob", confirmed.peerIdentityId).getOrThrow()
        a.revoke(confirmed)
        b.revoke(local)
        assertNotNull(left.conversationDao().getConversationById(history.id))
        assertTrue(repo.sendLocalMessage(history.id, "blocked").isFailure)
        reject { b.scan(m1) }
        reject { a.scan(m4) }
        val revoked = a.snapshot().contacts.single()
        assertEquals("REVOKED", revoked.trustState)
        a.deleteHistory(revoked)
        assertNull(left.conversationDao().getConversationById(history.id))
        a.invite("Alice")
        val next = a.snapshot().sessions.single().outboundToken
        assertNotNull(b.scan(next))
        assertNull(b.snapshot().contacts.single().cachedAckToken)
    }

    @Test fun expiryClockRollbackAndCancellationAreDurable() = runBlocking {
        a.invite("Alice")
        val old = a.snapshot().sessions.single()
        val review = requireNotNull(b.scan(old.outboundToken))
        b.scan(review.token, review, "Bob")
        b.cancel(b.snapshot().sessions.single())
        reject { b.scan(old.outboundToken) }
        time = old.invitationExpiresAtEpochMillis + 1
        assertTrue(a.snapshot().sessions.isEmpty())
        time -= 1000
        assertTrue(a.snapshot().sessions.isEmpty())
        assertEquals(old.invitationExpiresAtEpochMillis + 1, a.snapshot().now)
        time -= 300000
        try { a.snapshot(); fail() } catch (_: ClockRollback) {}
    }

    @Test fun anchorSurvivesRestartAndRefusesReplacementOrLoss() {
        val master = JvmAesGcmTestMasterKeyProvider()
        val dir = File(context.noBackupFilesDir, file)
        val blobs = FileSecretBlobStore(dir)
        val first = AnchoredIdentity(master, blobs) { alice }
        first.verified(false)
        val restarted = AnchoredIdentity(master, blobs) { allowed -> assertFalse(allowed); alice }
        assertEquals(alice, restarted.verified(true))
        assertThrows(IdentityInvalid::class.java) { AnchoredIdentity(master, blobs) { bob }.verified(true) }
        master.deleteKeyForTesting(AnchoredIdentity.ALIAS)
        assertThrows(IdentityInvalid::class.java) { restarted.verified(true) }
        assertTrue(blobs.exists(AnchoredIdentity.FILE))
        assertThrows(IdentityInvalid::class.java) {
            AnchoredIdentity(master, FileSecretBlobStore(File(dir, "lost"))) { error("No generation") }.verified(true)
        }
    }

    @Test fun failedDeviceAuthenticationDoesNotCloseLocalVault() = runBlocking {
        val repo = ConversationRepository(left.conversationDao(), left.messageDao(), true)
        val chat = repo.createLocalConversation("Local").getOrThrow()
        repo.sendLocalMessage(chat.id, "retained").getOrThrow()
        try { PairingCoordinator(left, { throw HardwareUnavailable() }).snapshot(); fail() }
        catch (_: HardwareUnavailable) {}
        assertEquals("retained", left.messageDao().getLatestMessage(chat.id)?.body)
    }

    private fun seed(conflict: Boolean) {
        context.openOrCreateDatabase(file, 0, null).use { db ->
            requireNotNull(javaClass.getResourceAsStream("/stage1b.sql")).bufferedReader().useLines {
                lines -> lines.forEach { db.execSQL(it) }
            }
            db.execSQL("INSERT INTO conversations VALUES ('c','Test','T',NULL,1,'hello',1,0,1)")
            db.execSQL("INSERT INTO messages VALUES ('m','c','hello',1,1,'LOCAL_ONLY',0)")
            if (conflict) db.execSQL("CREATE TABLE vault_clock_watermark(bad INTEGER)")
            db.version = 1
        }
    }

    @Test fun migrationRetainsOriginalMessagesAndIdentityHash() = runBlocking {
        seed(false)
        val migrated = open(file)
        try {
            assertEquals("hello", migrated.messageDao().getLatestMessage("c")?.body)
            assertEquals("Test", migrated.conversationDao().getConversationById("c")?.contactDisplayName)
            assertTrue(migrated.pairingDao().contacts().isEmpty())
        } finally { migrated.close() }
    }

    @Test fun migrationFailureRollsBack() {
        seed(true)
        val failed = open(file)
        try { assertThrows(Exception::class.java) { failed.openHelper.writableDatabase } }
        finally { failed.close() }
        context.openOrCreateDatabase(file, 0, null).use { db ->
            assertEquals(1, db.version)
            db.rawQuery("SELECT body FROM messages", null).use { assertTrue(it.moveToFirst()); assertEquals("hello", it.getString(0)) }
            db.rawQuery("SELECT name FROM sqlite_master WHERE name='trusted_contacts'", null).use { assertFalse(it.moveToFirst()) }
        }
    }

    @Test fun expiredAcknowledgementIsPurgedAndFreshPairingRestoresTrust() = runBlocking {
        suspend fun exchange(): String {
            a.invite("Alice")
            val invite = a.snapshot().sessions.single().outboundToken
            b.scan(invite, requireNotNull(b.scan(invite)), "Bob")
            val accept = b.snapshot().sessions.single().outboundToken
            a.scan(accept, requireNotNull(a.scan(accept)))
            val confirm = a.snapshot().sessions.single().outboundToken
            b.scan(confirm, requireNotNull(b.scan(confirm)))
            return requireNotNull(b.snapshot().contacts.single().cachedAckToken)
        }
        val lost = exchange()
        time += 900001
        assertNull(b.snapshot().contacts.single().cachedAckToken)
        assertTrue(a.snapshot().contacts.isEmpty())
        reject { a.scan(lost) }
        b.revoke(b.snapshot().contacts.single())
        val next = exchange()
        assertNotEquals(lost, next)
        a.scan(next)
        assertEquals("TRUSTED_M4_ACK_VERIFIED", a.snapshot().contacts.single().trustState)
        assertEquals("TRUSTED_M3_VERIFIED", b.snapshot().contacts.single().trustState)
        assertEquals(1, right.pairingDao().contacts().size)
    }

    @Test fun approvalCannotMoveBetweenValidResponsesOrSurviveCancellation() = runBlocking {
        a.invite("Alice")
        val pending = a.snapshot().sessions.single()
        val invite = PairMessage.parse(pending.outboundToken, time)
        val one = PairMessage.issue(bob, time, invite, "Bob")
        val two = PairMessage.issue(testPair(), time, invite, "Bob")
        val first = requireNotNull(a.scan(one.token))
        reject { a.scan(two.token, first) }
        assertEquals(pending, a.snapshot().sessions.single())
        a.cancel(pending)
        reject { a.scan(one.token, first) }
        assertTrue(a.snapshot().contacts.isEmpty())
        assertTrue(a.snapshot().sessions.isEmpty())
    }

    @Test fun failedSigningDoesNotConsumeInviteOrSaveTrust() = runBlocking {
        a.invite("Alice")
        val invite = a.snapshot().sessions.single().outboundToken
        val approved = requireNotNull(b.scan(invite))
        reject { b.scan(invite, approved, "invalid\u202e") }
        assertTrue(b.snapshot().sessions.isEmpty())
        assertFalse(right.pairingDao().hasLedger())
        b.scan(invite, approved, "Bob")
        assertEquals(1, b.snapshot().sessions.size)
        assertTrue(b.snapshot().contacts.isEmpty())
    }
}
