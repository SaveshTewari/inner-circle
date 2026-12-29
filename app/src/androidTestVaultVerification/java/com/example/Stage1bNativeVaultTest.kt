package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.local.ConversationEntity
import com.example.data.local.EncryptedDatabaseProvider
import com.example.data.local.EncryptedDatabaseState
import com.example.data.local.MessageEntity
import com.example.data.local.PreferencesDataStore
import com.example.domain.model.MessageDeliveryState
import com.example.security.AndroidKeyStoreMasterKeyProvider
import com.example.security.DatabasePassphraseVault
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Stage1bNativeVaultTest {
    @Test
    fun missingWrappedKeyFailsClosedAndRecovers() = verifyFault(
        expectedError = "VAULT_MISSING_KEY_EXISTING_DB",
        inject = { fixture, _, _ -> assertTrue(fixture.wrapper.delete()) },
    )

    @Test
    fun incorrectSqlCipherPassphraseFailsClosedAndRecovers() = verifyFault(
        expectedError = "VAULT_DB_DECRYPTION_FAILED",
        inject = { fixture, wrapper, _ ->
            val originalPassphrase = fixture.keys.unwrap(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS, wrapper)
            val wrongPassphrase = originalPassphrase.copyOf()
            try {
                wrongPassphrase[0] = (if (wrongPassphrase[0] == '0'.code.toByte()) '1' else '0').code.toByte()
                val rewrapped = fixture.keys.wrap(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS, wrongPassphrase)
                fixture.store.writeAtomically(DatabasePassphraseVault.DB_KEY_BLOB_NAME, rewrapped)

                // Prove the failure must occur after Keystore authentication and key validation.
                val unwrapped = fixture.vault.obtainPassphrase(existingDatabaseFilePresent = true)
                try {
                    assertArrayEquals(wrongPassphrase, unwrapped)
                    assertFalse(MessageDigest.isEqual(originalPassphrase, unwrapped))
                } finally {
                    unwrapped.fill(0)
                }
            } finally {
                originalPassphrase.fill(0)
                wrongPassphrase.fill(0)
            }
        },
    )

    @Test
    fun corruptedSqlCipherDatabaseFailsClosedAndRecovers() = verifyFault(
        expectedError = "VAULT_DB_DECRYPTION_FAILED",
        inject = { fixture, _, database ->
            val corrupted = database.copyOf()
            // Change authenticated ciphertext in the first page, beyond the 16-byte salt.
            corrupted[32] = (corrupted[32].toInt() xor 1).toByte()
            fixture.primary.writeBytes(corrupted)
        },
    )

    private fun verifyFault(
        expectedError: String,
        inject: (Fixture, ByteArray, ByteArray) -> Unit,
    ) = runBlocking {
        val fixture = Fixture(verificationContext())
        try {
            fixture.seedAndClose()
            val originalDb = fixture.primary.readBytes()
            val originalWrapper = fixture.wrapper.readBytes()
            inject(fixture, originalWrapper, originalDb)
            val faultedDb = fixture.primary.readBytes()
            val faultedWrapper = fixture.wrapper.takeIf(File::exists)?.readBytes()

            repeat(2) { attempt ->
                val failed = if (attempt == 0) {
                    fixture.coordinator.ensureInitialized()
                } else {
                    fixture.coordinator.retry()
                }
                if (failed is VaultBootState.Ready) {
                    (failed.container.databaseState as EncryptedDatabaseState.Ready).database.close()
                    throw AssertionError("Faulted fixture opened instead of failing closed.")
                }
                assertEquals(expectedError, (failed as VaultBootState.FailedClosed).errorCode)
                assertArrayEquals(faultedDb, fixture.primary.readBytes())
                if (faultedWrapper == null) {
                    assertFalse(fixture.wrapper.exists())
                } else {
                    assertArrayEquals(faultedWrapper, fixture.wrapper.readBytes())
                }
            }

            fixture.requireCheckpointed()
            if (!faultedDb.contentEquals(originalDb)) {
                fixture.primary.writeBytes(originalDb)
            }
            if (faultedWrapper == null || !faultedWrapper.contentEquals(originalWrapper)) {
                fixture.store.writeAtomically(DatabasePassphraseVault.DB_KEY_BLOB_NAME, originalWrapper)
            }
            fixture.assertRecoveredAfterRetry()
        } finally {
            fixture.deleteSyntheticFiles()
        }
    }

    private class Fixture(private val context: Context) {
        private val name = "stage1b-verification-${UUID.randomUUID()}"
        private val directory = File(context.noBackupFilesDir, name)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val primary: File = context.getDatabasePath("$name.db")
        val wrapper = File(directory, DatabasePassphraseVault.DB_KEY_BLOB_NAME)
        val keys = AndroidKeyStoreMasterKeyProvider()
        val store = FileSecretBlobStore(directory)
        val vault = DatabasePassphraseVault(keys, store)
        private val provider = EncryptedDatabaseProvider(context, vault, databaseName = primary.name)
        private val identity = LocalIdentityManager(keys, store)
        private val preferences = PreferencesDataStore(
            dataStore = PreferenceDataStoreFactory.create(scope = scope) {
                File(directory, "verification.preferences_pb")
            },
            allowLocalSandboxFeature = false,
        )
        val coordinator = VaultBootstrapCoordinator(
            preferencesDataStore = preferences,
            localIdentityManager = identity,
            allowLocalSandboxOption = false,
            openDatabase = provider::openEncryptedDatabase,
        )

        suspend fun seedAndClose() {
            val opened = requireReady(provider.openEncryptedDatabase())
            try {
                opened.database.conversationDao().insertConversation(
                    ConversationEntity("fixture", "Fixture", "F", null, false, null, null, 0, 1L),
                )
                opened.database.messageDao().insertMessage(
                    MessageEntity("message", "fixture", CANARY, true, 1L, MessageDeliveryState.LOCAL_ONLY, false),
                )
                opened.database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
            } finally {
                opened.database.close()
            }
            identity.getOrCreateLocalIdentity()
            preferences.saveProfileDisplayName("Fixture", markOnboardingCompleted = true)
            assertCanaryAndClose(requireReady(provider.openEncryptedDatabase(requireExistingDatabase = true)))
            requireCheckpointed()
        }

        fun requireCheckpointed() {
            // SHM is transient. Recovery uses a primary file whose committed rows were checkpointed.
            assertEquals(0L, File("${primary.path}-wal").length())
            assertEquals(0L, File("${primary.path}-journal").length())
        }

        suspend fun assertRecoveredAfterRetry() {
            val recovered = coordinator.retry() as VaultBootState.Ready
            assertCanaryAndClose(requireReady(recovered.container.databaseState))
            assertEquals("Fixture", recovered.container.preferencesDataStore.displayNameFlow.first())
        }

        private suspend fun assertCanaryAndClose(opened: EncryptedDatabaseState.Ready) {
            try {
                assertEquals(CANARY, opened.database.messageDao().getLatestMessage("fixture")?.body)
            } finally {
                opened.database.close()
            }
        }

        private fun requireReady(state: EncryptedDatabaseState): EncryptedDatabaseState.Ready {
            check(state is EncryptedDatabaseState.Ready) { "Synthetic database failed to open: $state" }
            assertTrue(state.sqlCipherVersion.startsWith("4.10.0"))
            return state
        }

        fun deleteSyntheticFiles() {
            scope.cancel()
            context.deleteDatabase(primary.name)
            directory.deleteRecursively()
        }
    }

    private companion object {
        const val CANARY = "Stage 1B disposable verification message"
    }
}

internal fun verificationContext(): Context {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    check(context.packageName == BuildConfig.APPLICATION_ID && context.packageName.endsWith(".vaultverification")) {
        "Stage 1B verification requires the isolated application package."
    }
    return context
}
