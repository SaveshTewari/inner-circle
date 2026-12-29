package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.EncryptedDatabaseState
import com.example.data.local.InnerCircleDatabase
import com.example.data.local.PreferencesDataStore
import com.example.data.repository.UserProfileRepository
import com.example.security.EncryptedVaultException
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import com.example.security.WrappedBlobFormat
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VaultBootstrapCoordinatorTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var db: InnerCircleDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var keyProvider: JvmAesGcmTestMasterKeyProvider
    private lateinit var blobStore: FileSecretBlobStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("ic_boot_test").toFile()
        db = Room.inMemoryDatabaseBuilder(context, InnerCircleDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        keyProvider = JvmAesGcmTestMasterKeyProvider()
        blobStore = FileSecretBlobStore(File(tempDir, "vault"))
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    private fun createPreferences(
        file: File = File(tempDir, "prefs_${System.nanoTime()}.preferences_pb"),
    ): PreferencesDataStore {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        return PreferencesDataStore(dataStore = dataStore, allowLocalSandboxFeature = true)
    }

    @Test
    fun `corrupt onboarding state stops bootstrap before database opening`() = runBlocking {
        val prefsFile = File(tempDir, "corrupt.preferences_pb").apply { writeBytes(byteArrayOf(0x0A, 0x01)) }
        val coordinator = VaultBootstrapCoordinator(
            preferencesDataStore = createPreferences(prefsFile),
            localIdentityManager = LocalIdentityManager(keyProvider, blobStore),
            allowLocalSandboxOption = true,
            openDatabase = { throw AssertionError("Bootstrap must stop on corrupt onboarding preferences.") },
        )
        val state = coordinator.ensureInitialized() as VaultBootState.FailedClosed
        assertEquals("VAULT_BOOTSTRAP_FAILED", state.errorCode)
        assertFalse(blobStore.exists(LocalIdentityManager.IDENTITY_BLOB_NAME))
    }

    @Test
    fun `startup with a persisted identity requires an existing database even before onboarding completes`() = runBlocking {
        val identity = LocalIdentityManager(keyProvider, blobStore)
        identity.getOrCreateLocalIdentity()
        var existingRequired: Boolean? = null
        val coordinator = VaultBootstrapCoordinator(
            preferencesDataStore = createPreferences(),
            localIdentityManager = identity,
            allowLocalSandboxOption = true,
            openDatabase = {
                existingRequired = it
                EncryptedDatabaseState.Ready(db, "in-memory-jvm-test")
            },
        )
        assertTrue(coordinator.ensureInitialized() is VaultBootState.Ready)
        assertEquals(true, existingRequired)
    }

    @Test
    fun `onboarding entry point cannot replace a missing established identity`() = runBlocking {
        val prefs = createPreferences()
        prefs.saveProfileDisplayName("Existing profile", markOnboardingCompleted = true)
        val repository = UserProfileRepository(prefs, LocalIdentityManager(keyProvider, blobStore))

        val error = repository.completeOnboarding("Existing profile").exceptionOrNull()
        assertTrue(error is EncryptedVaultException.MissingIdentityAfterOnboarding)
        assertFalse(blobStore.exists(LocalIdentityManager.IDENTITY_BLOB_NAME))
        assertFalse(keyProvider.hasKey(LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS))
    }

    @Test
    fun `concurrent ensureInitialized and retry calls are serialized and strictly idempotent once ready`() = runBlocking {
        val prefs = createPreferences()
        val identityManager = LocalIdentityManager(keyProvider, blobStore)
        val openCalls = AtomicInteger(0)

        val coordinator = VaultBootstrapCoordinator(
            preferencesDataStore = prefs,
            localIdentityManager = identityManager,
            allowLocalSandboxOption = true,
            openDatabase = {
                openCalls.incrementAndGet()
                Thread.sleep(25)
                EncryptedDatabaseState.Ready(db, "in-memory-jvm-test")
            },
            ioDispatcher = Dispatchers.IO,
        )

        val results = (1..6).map {
            async(Dispatchers.IO) { coordinator.ensureInitialized() }
        }.awaitAll()

        assertEquals(1, openCalls.get())
        assertTrue(results.all { it is VaultBootState.Ready })
        val firstContainer = (results.first() as VaultBootState.Ready).container
        results.forEach { state ->
            assertSame(firstContainer, (state as VaultBootState.Ready).container)
        }

        // Subsequent retry after Ready must be idempotent and NOT re-open database
        val afterRetry = coordinator.retry()
        assertEquals(1, openCalls.get())
        assertSame(firstContainer, (afterRetry as VaultBootState.Ready).container)
    }

    @Test
    fun `bootstrap fails closed when onboarding completed but local identity blob is missing`() = runBlocking {
        val prefs = createPreferences()
        prefs.saveProfileDisplayName("Sam", markOnboardingCompleted = true)

        val identityManager = LocalIdentityManager(keyProvider, blobStore)
        val openCalls = AtomicInteger(0)

        val coordinator = VaultBootstrapCoordinator(
            preferencesDataStore = prefs,
            localIdentityManager = identityManager,
            allowLocalSandboxOption = true,
            openDatabase = {
                openCalls.incrementAndGet()
                EncryptedDatabaseState.Ready(db, "in-memory-jvm-test")
            },
            ioDispatcher = Dispatchers.IO,
        )

        val state = coordinator.ensureInitialized()
        assertTrue(state is VaultBootState.FailedClosed)
        assertEquals("VAULT_MISSING_IDENTITY_AFTER_ONBOARDING", (state as VaultBootState.FailedClosed).errorCode)
        assertEquals(0, openCalls.get())
    }

    @Test
    fun `bootstrap fails closed when existing local identity blob is corrupted`() = runBlocking {
        val prefs = createPreferences()
        val identityManager = LocalIdentityManager(keyProvider, blobStore)
        identityManager.getOrCreateLocalIdentity()
        prefs.saveProfileDisplayName("Sam", markOnboardingCompleted = true)

        val tampered = blobStore.read(LocalIdentityManager.IDENTITY_BLOB_NAME)!!.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        blobStore.writeAtomically(LocalIdentityManager.IDENTITY_BLOB_NAME, tampered)

        val coordinator = VaultBootstrapCoordinator(
            preferencesDataStore = prefs,
            localIdentityManager = identityManager,
            allowLocalSandboxOption = true,
            openDatabase = { EncryptedDatabaseState.Ready(db, "in-memory-jvm-test") },
            ioDispatcher = Dispatchers.IO,
        )

        val state = coordinator.ensureInitialized()
        assertTrue(state is VaultBootState.FailedClosed)
        assertEquals("VAULT_CORRUPTED_KEY", (state as VaultBootState.FailedClosed).errorCode)
    }

    @Test
    fun `bootstrap migrates legacy v1 identity to v2 and recovers cleanly on retry after transient db failure`() = runBlocking {
        val prefs = createPreferences()
        val legacyIdentity = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        keyProvider.createKeyIfAbsent(LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS)
        val v1Blob = keyProvider.wrapLegacyV1ForTesting(
            alias = LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS,
            plaintext = legacyIdentity.encodeToByteArray(),
        )
        blobStore.writeAtomically(LocalIdentityManager.IDENTITY_BLOB_NAME, v1Blob)
        prefs.saveProfileDisplayName("Sam", markOnboardingCompleted = true)

        val identityManager = LocalIdentityManager(keyProvider, blobStore)
        val shouldFailDb = AtomicBoolean(true)

        val coordinator = VaultBootstrapCoordinator(
            preferencesDataStore = prefs,
            localIdentityManager = identityManager,
            allowLocalSandboxOption = true,
            openDatabase = {
                if (shouldFailDb.get()) {
                    EncryptedDatabaseState.FailedClosed(
                        errorCode = "VAULT_TRANSIENT_FAILURE",
                        userSafeReason = "Simulated transient unlock error.",
                    )
                } else {
                    EncryptedDatabaseState.Ready(db, "in-memory-jvm-test")
                }
            },
            ioDispatcher = Dispatchers.IO,
        )

        val firstState = coordinator.ensureInitialized()
        assertTrue(firstState is VaultBootState.FailedClosed)
        assertEquals("VAULT_TRANSIENT_FAILURE", (firstState as VaultBootState.FailedClosed).errorCode)

        // Legacy v1 identity was authenticated and upgraded to v2 cleanly
        val upgradedBlob = blobStore.read(LocalIdentityManager.IDENTITY_BLOB_NAME)!!
        assertEquals(WrappedBlobFormat.FORMAT_V2_AAD, WrappedBlobFormat.parse(upgradedBlob).formatVersion)

        // Retry after condition resolves transitions cleanly to Ready without losing identity
        shouldFailDb.set(false)
        val recoveredState = coordinator.retry()
        assertTrue(recoveredState is VaultBootState.Ready)
        val readyContainer = (recoveredState as VaultBootState.Ready).container
        assertEquals(legacyIdentity, readyContainer.localIdentityManager.getExistingLocalIdentityOrNull())
    }
}
