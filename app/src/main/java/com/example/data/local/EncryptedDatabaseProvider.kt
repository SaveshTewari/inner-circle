package com.example.data.local

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.example.security.DatabasePassphraseVault
import com.example.security.EncryptedVaultException
import java.io.File

/**
 * Result of opening the encrypted SQLCipher-backed Room database.
 */
sealed interface EncryptedDatabaseState {
    data class Ready(
        val database: InnerCircleDatabase,
        val sqlCipherVersion: String,
    ) : EncryptedDatabaseState

    data class FailedClosed(
        val errorCode: String,
        val userSafeReason: String,
    ) : EncryptedDatabaseState
}

/**
 * Abstraction for loading the SQLCipher native library and creating the encrypted SQLite factory.
 * Allows unit tests to verify fail-closed orchestration deterministically.
 */
interface SqlCipherFactoryProvider {
    fun loadNativeLibrary()
    fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory
}

class RealSqlCipherFactoryProvider : SqlCipherFactoryProvider {
    override fun loadNativeLibrary() {
        try {
            System.loadLibrary("sqlcipher")
        } catch (e: UnsatisfiedLinkError) {
            throw EncryptedVaultException.NativeLibraryLoadFailed(
                "Unable to load SQLCipher native encryption library.",
                e,
            )
        } catch (e: SecurityException) {
            throw EncryptedVaultException.NativeLibraryLoadFailed(
                "Security policy blocked SQLCipher native library.",
                e,
            )
        }
    }

    override fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory {
        // Takes a defensive private copy of passphrase and wires FailClosedDatabaseErrorHandler
        // so wrong-key or corruption errors never delete existing database files.
        return FailClosedSqlCipherOpenHelperFactory(passphrase)
    }
}

/**
 * Opens Inner Circle's local Room database strictly with SQLCipher encryption.
 *
 * Security invariants (Fail-Closed):
 * - NEVER falls back to unencrypted Android SQLite.
 * - NEVER enables fallbackToDestructiveMigration().
 * - NEVER deletes or replaces existing `.db`, `-wal`, `-shm`, or `-journal` files on corruption
 *   or credential mismatch (enforced via [FailClosedSqlCipherOpenHelperFactory]).
 * - NEVER regenerates a key over existing database, WAL, SHM, or journal artifacts.
 * - Best-effort zeros caller-owned and factory-owned passphrase buffers after ownership transfer
 *   or failure, while keeping the helper-owned buffer valid until `database.close()`.
 * - Eagerly verifies `PRAGMA cipher_version` on open so wrong keys or missing SQLCipher fail
 *   immediately rather than silently proceeding.
 */
class EncryptedDatabaseProvider(
    private val context: Context,
    private val passphraseVault: DatabasePassphraseVault,
    private val factoryProvider: SqlCipherFactoryProvider = RealSqlCipherFactoryProvider(),
    private val databaseName: String = DEFAULT_DATABASE_NAME,
) {

    fun openEncryptedDatabase(requireExistingDatabase: Boolean = false): EncryptedDatabaseState {
        var passphrase: ByteArray? = null
        var factory: SupportSQLiteOpenHelper.Factory? = null
        var database: InnerCircleDatabase? = null

        return try {
            factoryProvider.loadNativeLibrary()

            val dbFile = context.getDatabasePath(databaseName)
            val existingDbPresent = requireExistingDatabase || hasExistingDatabaseArtifacts(dbFile)
            if (existingDbPresent && (!dbFile.isFile || dbFile.length() == 0L)) {
                passphraseVault.requireWrappedKeyForExistingDatabase()
                throw EncryptedVaultException.DatabaseDecryptionFailed(
                    "The existing encrypted database is missing or empty. Restore its original files to retry.",
                )
            }

            passphrase = passphraseVault.obtainPassphrase(
                existingDatabaseFilePresent = existingDbPresent,
            )

            factory = factoryProvider.createOpenHelperFactory(passphrase)

            val builtDatabase = Room.databaseBuilder(
                context.applicationContext,
                InnerCircleDatabase::class.java,
                databaseName,
            )
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()
            database = builtDatabase

            // Eagerly open and verify SQLCipher is actively decrypting the database.
            val cipherVersion = verifyEncryptedOpen(builtDatabase)
            EncryptedDatabaseState.Ready(
                database = builtDatabase,
                sqlCipherVersion = cipherVersion,
            )
        } catch (e: EncryptedVaultException) {
            runCatching { database?.close() }
            EncryptedDatabaseState.FailedClosed(
                errorCode = e.code,
                userSafeReason = e.message ?: "Encrypted local vault failed closed.",
            )
        } catch (_: Exception) {
            runCatching { database?.close() }
            EncryptedDatabaseState.FailedClosed(
                errorCode = "VAULT_DB_DECRYPTION_FAILED",
                userSafeReason = "Unable to decrypt local database safely. Existing data was preserved untouched.",
            )
        } finally {
            passphrase?.fill(0)
            (factory as? FailClosedSqlCipherOpenHelperFactory)?.clearPassphrase()
        }
    }

    private fun verifyEncryptedOpen(database: InnerCircleDatabase): String {
        return try {
            val writableDb = database.openHelper.writableDatabase
            val version = writableDb.query("PRAGMA cipher_version;").use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim().orEmpty() else ""
            }
            if (version.isEmpty()) {
                database.close()
                throw EncryptedVaultException.DatabaseDecryptionFailed(
                    "SQLCipher cipher_version check failed; refusing unencrypted SQLite.",
                )
            }
            version
        } catch (e: EncryptedVaultException) {
            throw e
        } catch (e: Exception) {
            runCatching { database.close() }
            throw EncryptedVaultException.DatabaseDecryptionFailed(
                "Encrypted database failed to unlock with stored credentials.",
                e,
            )
        }
    }

    companion object {
        const val DEFAULT_DATABASE_NAME = "inner_circle_vault_v1.db"

        /**
         * Returns the primary SQLite/SQLCipher database file and all associated journal/WAL
         * sidecar artifacts that may hold recoverable or sensitive database state.
         */
        internal fun databaseArtifactFiles(dbFile: File): List<File> = listOf(
            dbFile,
            File("${dbFile.path}-wal"),
            File("${dbFile.path}-shm"),
            File("${dbFile.path}-journal"),
        )

        /**
         * Conservative artifact check: if ANY primary `.db`, `-wal`, `-shm`, or `-journal` file
         * already exists on disk (even if empty or orphaned without its sibling files), treat
         * existing database state as present so missing keys strictly fail closed without
         * generating replacement keys or deleting artifacts.
         */
        internal fun hasExistingDatabaseArtifacts(dbFile: File): Boolean =
            databaseArtifactFiles(dbFile).any { it.exists() }
    }
}
