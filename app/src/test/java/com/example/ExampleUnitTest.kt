package com.example

import com.example.domain.model.NotificationPreviewMode
import com.example.networking.EncryptedEnvelope
import com.example.networking.RetryPolicy
import com.example.networking.Stage1DisabledTransport
import com.example.networking.TransportResult
import com.example.notifications.Stage1DisabledNotificationBridge
import com.example.security.DatabasePassphraseVault
import com.example.security.E2eeProtocolSuite
import com.example.security.EncryptedPayload
import com.example.security.EncryptedVaultException
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import com.example.security.SecretBlobStore
import com.example.security.SecurityOperationResult
import com.example.security.Stage1FailClosedSecuritySuite
import com.example.security.WrappedBlobFormat
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ExampleUnitTest {

    private lateinit var tempDir: File
    private lateinit var keyProvider: JvmAesGcmTestMasterKeyProvider
    private lateinit var blobStore: FileSecretBlobStore

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("ic_unit_vault").toFile()
        keyProvider = JvmAesGcmTestMasterKeyProvider()
        blobStore = FileSecretBlobStore(tempDir)
    }

    @Test
    fun `empty wrapped artifacts are preserved and do not trigger provisioning`() {
        val dbBlob = File(tempDir, DatabasePassphraseVault.DB_KEY_BLOB_NAME).apply { writeBytes(byteArrayOf()) }
        val identityBlob = File(tempDir, LocalIdentityManager.IDENTITY_BLOB_NAME).apply { writeBytes(byteArrayOf()) }
        val vault = DatabasePassphraseVault(keyProvider, blobStore)
        val identity = LocalIdentityManager(keyProvider, blobStore)

        assertThrows(EncryptedVaultException.CorruptedOrUnreadableKey::class.java) {
            vault.obtainPassphrase(existingDatabaseFilePresent = false)
        }
        assertThrows(EncryptedVaultException.CorruptedOrUnreadableKey::class.java) {
            identity.getOrCreateLocalIdentity(onboardingCompleted = false)
        }
        assertTrue(dbBlob.isFile)
        assertTrue(identityBlob.isFile)
        assertEquals(0L, dbBlob.length())
        assertEquals(0L, identityBlob.length())
        assertFalse(keyProvider.hasKey(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS))
        assertFalse(keyProvider.hasKey(LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS))
    }

    @Test
    fun `database passphrase vault creates wrapped v2 key on fresh install and unlocks consistently`() {
        val vault = DatabasePassphraseVault(keyProvider, blobStore)

        val firstPassphrase = vault.obtainPassphrase(existingDatabaseFilePresent = false)
        assertEquals(64, firstPassphrase.size)
        assertTrue(blobStore.exists(DatabasePassphraseVault.DB_KEY_BLOB_NAME))

        // Stored blob must be Format v2 and must NOT contain plaintext passphrase bytes
        val rawBlob = blobStore.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME)!!
        assertEquals(WrappedBlobFormat.FORMAT_V2_AAD, WrappedBlobFormat.parse(rawBlob).formatVersion)
        assertFalse(rawBlob.decodeToString().contains(firstPassphrase.decodeToString()))

        val secondPassphrase = vault.obtainPassphrase(existingDatabaseFilePresent = true)
        assertArrayEquals(firstPassphrase, secondPassphrase)
    }

    @Test
    fun `master key provider generates unique 96-bit nonces and enforces v2 AAD alias binding`() {
        val aliasA = "inner_circle_alias_a"
        val aliasB = "inner_circle_alias_b"
        keyProvider.createKeyIfAbsent(aliasA)
        keyProvider.createKeyIfAbsent(aliasB)

        val secret = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef".encodeToByteArray()
        val seenIvs = mutableSetOf<String>()
        repeat(16) {
            val wrapped = keyProvider.wrap(aliasA, secret)
            val parsed = WrappedBlobFormat.parse(wrapped)
            assertEquals(WrappedBlobFormat.FORMAT_V2_AAD, parsed.formatVersion)
            assertEquals(WrappedBlobFormat.GCM_IV_LENGTH_BYTES, parsed.iv.size)
            assertTrue("Expected unique GCM IV on every wrap", seenIvs.add(parsed.iv.joinToString(",")))
        }

        val wrappedUnderA = keyProvider.wrap(aliasA, secret)
        assertArrayEquals(secret, keyProvider.unwrap(aliasA, wrappedUnderA))

        // Swapping ciphertext across aliases MUST fail closed via GCM AAD authentication
        try {
            keyProvider.unwrap(aliasB, wrappedUnderA)
            fail("Expected CorruptedOrUnreadableKey when unwrapping v2 blob under wrong alias")
        } catch (e: EncryptedVaultException.CorruptedOrUnreadableKey) {
            assertEquals("VAULT_CORRUPTED_KEY", e.code)
        }
    }

    @Test
    fun `database passphrase vault migrates legacy Stage 1 v1 blob to v2 AAD and preserves secret across restart`() {
        val legacyPassphrase = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
        keyProvider.createKeyIfAbsent(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS)
        val v1Blob = keyProvider.wrapLegacyV1ForTesting(
            alias = DatabasePassphraseVault.DB_MASTER_KEY_ALIAS,
            plaintext = legacyPassphrase.encodeToByteArray(),
        )
        assertEquals(WrappedBlobFormat.FORMAT_V1_LEGACY, WrappedBlobFormat.parse(v1Blob).formatVersion)
        blobStore.writeAtomically(DatabasePassphraseVault.DB_KEY_BLOB_NAME, v1Blob)

        val vault = DatabasePassphraseVault(keyProvider, blobStore)
        val unlocked = vault.obtainPassphrase(existingDatabaseFilePresent = true)
        assertEquals(legacyPassphrase, unlocked.decodeToString())

        // On-disk blob must now be upgraded to Format v2
        val upgradedBlob = blobStore.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME)!!
        assertEquals(WrappedBlobFormat.FORMAT_V2_AAD, WrappedBlobFormat.parse(upgradedBlob).formatVersion)

        // Simulated restart with fresh vault instance reads upgraded v2 blob cleanly
        val restartedVault = DatabasePassphraseVault(keyProvider, blobStore)
        assertEquals(legacyPassphrase, restartedVault.obtainPassphrase(existingDatabaseFilePresent = true).decodeToString())
    }

    @Test
    fun `database passphrase vault fails closed on corrupted v1 ciphertext without regenerating`() {
        val legacyPassphrase = "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff"
        keyProvider.createKeyIfAbsent(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS)
        val v1Blob = keyProvider.wrapLegacyV1ForTesting(
            alias = DatabasePassphraseVault.DB_MASTER_KEY_ALIAS,
            plaintext = legacyPassphrase.encodeToByteArray(),
        )
        val corruptedV1 = v1Blob.copyOf().also {
            it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xAA).toByte()
        }
        blobStore.writeAtomically(DatabasePassphraseVault.DB_KEY_BLOB_NAME, corruptedV1)

        val vault = DatabasePassphraseVault(keyProvider, blobStore)
        try {
            vault.obtainPassphrase(existingDatabaseFilePresent = true)
            fail("Expected CorruptedOrUnreadableKey on corrupted v1 passphrase blob")
        } catch (e: EncryptedVaultException.CorruptedOrUnreadableKey) {
            assertEquals("VAULT_CORRUPTED_KEY", e.code)
        }
        // Corrupted file must remain untouched (no destructive reset or key regeneration)
        assertArrayEquals(corruptedV1, blobStore.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME))
    }

    @Test
    fun `interrupted v1 to v2 migration preserves original v1 passphrase blob and recovers on retry`() {
        val legacyPassphrase = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        keyProvider.createKeyIfAbsent(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS)
        val v1Blob = keyProvider.wrapLegacyV1ForTesting(
            alias = DatabasePassphraseVault.DB_MASTER_KEY_ALIAS,
            plaintext = legacyPassphrase.encodeToByteArray(),
        )
        blobStore.writeAtomically(DatabasePassphraseVault.DB_KEY_BLOB_NAME, v1Blob)

        val failWrites = AtomicBoolean(true)
        val flakyStore = FaultInjectingSecretBlobStore(delegate = blobStore, failWrites = failWrites)
        val vault = DatabasePassphraseVault(keyProvider, flakyStore)

        // First attempt: migration write fails -> must fail closed and preserve original v1 blob
        try {
            vault.obtainPassphrase(existingDatabaseFilePresent = true)
            fail("Expected BlobStorageFailed when v1->v2 migration write is interrupted")
        } catch (e: EncryptedVaultException.BlobStorageFailed) {
            assertEquals("VAULT_BLOB_IO_FAILED", e.code)
        }
        assertArrayEquals(v1Blob, blobStore.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME))

        // Retry after I/O recovers -> migration succeeds cleanly and yields identical passphrase
        failWrites.set(false)
        val recovered = vault.obtainPassphrase(existingDatabaseFilePresent = true)
        assertEquals(legacyPassphrase, recovered.decodeToString())
        assertEquals(
            WrappedBlobFormat.FORMAT_V2_AAD,
            WrappedBlobFormat.parse(blobStore.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME)!!).formatVersion,
        )
    }

    @Test
    fun `local identity manager migrates legacy Stage 1 v1 identity to v2 and handles interrupted migration`() {
        val legacyIdentity = "0f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a69788796a5b4c3d2e1f0"
        keyProvider.createKeyIfAbsent(LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS)
        val v1Blob = keyProvider.wrapLegacyV1ForTesting(
            alias = LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS,
            plaintext = legacyIdentity.encodeToByteArray(),
        )
        blobStore.writeAtomically(LocalIdentityManager.IDENTITY_BLOB_NAME, v1Blob)

        val failWrites = AtomicBoolean(true)
        val flakyStore = FaultInjectingSecretBlobStore(delegate = blobStore, failWrites = failWrites)
        val manager = LocalIdentityManager(keyProvider, flakyStore)

        // Interrupted migration fails closed without losing v1 identity blob
        try {
            manager.verifyConsistencyAndRead(onboardingCompleted = true)
            fail("Expected BlobStorageFailed during interrupted identity migration")
        } catch (e: EncryptedVaultException.BlobStorageFailed) {
            assertEquals("VAULT_BLOB_IO_FAILED", e.code)
        }
        assertArrayEquals(v1Blob, blobStore.read(LocalIdentityManager.IDENTITY_BLOB_NAME))

        // Retry completes migration to v2 and preserves exact identity across restart
        failWrites.set(false)
        val migratedId = manager.verifyConsistencyAndRead(onboardingCompleted = true)
        assertEquals(legacyIdentity, migratedId)
        assertEquals(
            WrappedBlobFormat.FORMAT_V2_AAD,
            WrappedBlobFormat.parse(blobStore.read(LocalIdentityManager.IDENTITY_BLOB_NAME)!!).formatVersion,
        )

        val restarted = LocalIdentityManager(keyProvider, blobStore)
        assertEquals(legacyIdentity, restarted.getExistingLocalIdentityOrNull())
    }

    @Test
    fun `local identity manager fails closed when onboarding completed but identity blob is missing`() {
        val manager = LocalIdentityManager(keyProvider, blobStore)
        try {
            manager.verifyConsistencyAndRead(onboardingCompleted = true)
            fail("Expected MissingIdentityAfterOnboarding")
        } catch (e: EncryptedVaultException.MissingIdentityAfterOnboarding) {
            assertEquals("VAULT_MISSING_IDENTITY_AFTER_ONBOARDING", e.code)
            assertFalse(manager.hasLocalIdentity())
        }
    }

    @Test
    fun `concurrent passphrase and identity provisioning is thread-safe and idempotent`() = runTest {
        val vault = DatabasePassphraseVault(keyProvider, blobStore)
        val identityManager = LocalIdentityManager(keyProvider, blobStore)

        val passphrases = (1..8).map {
            async(Dispatchers.IO) { vault.obtainPassphrase(existingDatabaseFilePresent = false).decodeToString() }
        }.awaitAll()
        assertEquals(1, passphrases.toSet().size)

        val identities = (1..8).map {
            async(Dispatchers.IO) { identityManager.getOrCreateLocalIdentity() }
        }.awaitAll()
        assertEquals(1, identities.toSet().size)
    }

    @Test
    fun `database passphrase vault fails closed when database file exists but key blob is missing`() {
        val vault = DatabasePassphraseVault(keyProvider, blobStore)
        try {
            vault.obtainPassphrase(existingDatabaseFilePresent = true)
            fail("Expected MissingKeyForExistingDatabase")
        } catch (e: EncryptedVaultException.MissingKeyForExistingDatabase) {
            assertEquals("VAULT_MISSING_KEY_EXISTING_DB", e.code)
            assertFalse(blobStore.exists(DatabasePassphraseVault.DB_KEY_BLOB_NAME))
        }
    }

    @Test
    fun `database passphrase vault fails closed on tampered wrapped key blob`() {
        val vault = DatabasePassphraseVault(keyProvider, blobStore)
        vault.obtainPassphrase(existingDatabaseFilePresent = false)

        val tampered = blobStore.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME)!!.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        blobStore.writeAtomically(DatabasePassphraseVault.DB_KEY_BLOB_NAME, tampered)

        try {
            vault.obtainPassphrase(existingDatabaseFilePresent = true)
            fail("Expected CorruptedOrUnreadableKey on tampered ciphertext")
        } catch (e: EncryptedVaultException.CorruptedOrUnreadableKey) {
            assertEquals("VAULT_CORRUPTED_KEY", e.code)
        }
    }

    @Test
    fun `database passphrase vault fails closed when keystore master key is missing`() {
        val vault = DatabasePassphraseVault(keyProvider, blobStore)
        vault.obtainPassphrase(existingDatabaseFilePresent = false)
        keyProvider.deleteKeyForTesting(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS)

        try {
            vault.obtainPassphrase(existingDatabaseFilePresent = true)
            fail("Expected CorruptedOrUnreadableKey when master key disappears")
        } catch (e: EncryptedVaultException.CorruptedOrUnreadableKey) {
            assertEquals("VAULT_CORRUPTED_KEY", e.code)
        }
    }

    @Test
    fun `local identity manager generates persistent 256-bit hex identity and fails closed on tampering`() {
        val manager = LocalIdentityManager(keyProvider, blobStore)
        assertFalse(manager.hasLocalIdentity())

        val firstId = manager.getOrCreateLocalIdentity()
        assertTrue(firstId.matches(Regex("^[0-9a-f]{64}$")))
        assertTrue(manager.hasLocalIdentity())

        // Recreate manager over same encrypted storage to simulate restart
        val restartedManager = LocalIdentityManager(keyProvider, blobStore)
        assertEquals(firstId, restartedManager.getOrCreateLocalIdentity())

        // Distinct fresh vault must generate a distinct cryptographic identity
        val otherDir = Files.createTempDirectory("ic_unit_vault_2").toFile()
        val otherManager = LocalIdentityManager(JvmAesGcmTestMasterKeyProvider(), FileSecretBlobStore(otherDir))
        assertNotEquals(firstId, otherManager.getOrCreateLocalIdentity())

        // Tamper with stored blob -> fail closed
        val blob = blobStore.read(LocalIdentityManager.IDENTITY_BLOB_NAME)!!.copyOf()
        blob[blob.lastIndex] = (blob[blob.lastIndex].toInt() xor 0x0F).toByte()
        blobStore.writeAtomically(LocalIdentityManager.IDENTITY_BLOB_NAME, blob)

        try {
            restartedManager.getOrCreateLocalIdentity()
            fail("Expected fail-closed exception on tampered identity blob")
        } catch (e: EncryptedVaultException.CorruptedOrUnreadableKey) {
            assertEquals("VAULT_CORRUPTED_KEY", e.code)
        }
    }

    @Test
    fun `secret blob store blocks path traversal attempts`() {
        try {
            blobStore.writeAtomically("../escape.bin", byteArrayOf(1, 2, 3))
            fail("Expected IllegalArgumentException for path traversal")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test
    fun `stage 1 security suite fails closed on all unimplemented cryptographic operations`() = runTest {
        val suite = Stage1FailClosedSecuritySuite()
        assertEquals(E2eeProtocolSuite.UNASSIGNED_STAGE_1, suite.activeProtocolSuite)
        assertFalse(suite.hasActiveSession("conv-1"))
        assertTrue(suite.getPublicIdentityKey() is SecurityOperationResult.FailedClosed)
        assertTrue(suite.computeIdentityFingerprint() is SecurityOperationResult.FailedClosed)
        assertTrue(suite.generatePreKeyBundle() is SecurityOperationResult.FailedClosed)
        assertTrue(suite.createSingleUseInvitation() is SecurityOperationResult.FailedClosed)
        assertTrue(suite.validateIncomingInvitation("ABCD-1234") is SecurityOperationResult.FailedClosed)
        assertTrue(suite.encryptMessage("conv-1", "secret".encodeToByteArray()) is SecurityOperationResult.FailedClosed)
        assertTrue(
            suite.decryptMessage(
                "conv-1",
                EncryptedPayload(
                    protocolSuite = E2eeProtocolSuite.UNASSIGNED_STAGE_1,
                    protocolVersion = 1,
                    ciphertext = byteArrayOf(1),
                    senderKeyId = "k",
                    epochOrRatchetHeader = byteArrayOf(),
                ),
            ) is SecurityOperationResult.FailedClosed,
        )
        assertTrue(suite.establishSession("peer-1") is SecurityOperationResult.FailedClosed)
        assertTrue(suite.rotateSignedPreKey() is SecurityOperationResult.FailedClosed)
        assertTrue(suite.revokeDeviceIdentity() is SecurityOperationResult.FailedClosed)
        assertTrue(suite.triggerPostCompromiseRekey("conv-1") is SecurityOperationResult.FailedClosed)
    }

    @Test
    fun `stage 1 transport prevents all unintended network transmission`() = runTest {
        val transport = Stage1DisabledTransport()
        assertFalse(transport.isTransmissionEnabled)
        assertFalse(transport.isSyncActive)
        assertEquals(0, transport.pendingCount())

        val envelope = EncryptedEnvelope(
            clientMessageId = "m1",
            conversationId = "c1",
            senderDeviceId = "d1",
            protocolVersion = 1,
            ciphertextBase64 = "AA==",
            createdAtEpochMillis = 1L,
        )
        assertTrue(transport.sendEncryptedEnvelope(envelope) is TransportResult.DisabledInStage1)
        assertTrue(transport.enqueue(envelope) is TransportResult.DisabledInStage1)
        assertTrue(transport.flushPending() is TransportResult.DisabledInStage1)
        assertTrue(transport.requestSync() is TransportResult.DisabledInStage1)
        assertTrue(transport.observeIncomingEnvelopes("c1").toList().isEmpty())
    }

    @Test
    fun `notification bridge defaults to private generic preview and backoff policy is bounded`() {
        val bridge = Stage1DisabledNotificationBridge()
        assertFalse(bridge.isPushEnabled)

        val privatePayload = bridge.formatPrivateNotification(
            conversationId = "c1",
            senderDisplayName = "Alex",
            previewMode = NotificationPreviewMode.GENERIC_PRIVATE,
            soundEnabled = true,
        )
        assertEquals("Inner Circle", privatePayload.title)
        assertEquals("New message.", privatePayload.body)

        val policy = RetryPolicy(initialDelayMillis = 2_000L, maxDelayMillis = 30_000L, maxAttempts = 5)
        assertEquals(2_000L, policy.delayForAttempt(0))
        assertEquals(4_000L, policy.delayForAttempt(1))
        assertEquals(30_000L, policy.delayForAttempt(10))
        assertTrue(policy.shouldRetry(4))
        assertFalse(policy.shouldRetry(5))
    }

    private class FaultInjectingSecretBlobStore(
        private val delegate: SecretBlobStore,
        private val failWrites: AtomicBoolean,
    ) : SecretBlobStore {
        override fun exists(name: String): Boolean = delegate.exists(name)

        override fun read(name: String): ByteArray? = delegate.read(name)

        override fun writeAtomically(name: String, data: ByteArray) {
            if (failWrites.get()) {
                throw EncryptedVaultException.BlobStorageFailed("Simulated interrupted migration write.")
            }
            delegate.writeAtomically(name, data)
        }
    }
}
