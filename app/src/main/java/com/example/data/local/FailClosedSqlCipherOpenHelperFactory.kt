package com.example.data.local

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * Non-destructive SQLCipher [DatabaseErrorHandler] that strictly fails closed.
 *
 * Unlike SQLCipher's default `DefaultDatabaseErrorHandler`, which deletes the database file
 * (along with its `-wal`, `-shm`, and `-journal` sidecar files) upon `SQLiteDatabaseCorruptException`
 * or wrong-passphrase (`SQLITE_NOTADB`) errors so `SQLiteDatabase.open()` can recreate an empty DB,
 * this handler preserves all on-disk artifacts untouched and rethrows the exception to abort open.
 */
class FailClosedDatabaseErrorHandler : DatabaseErrorHandler {
    override fun onCorruption(dbObj: SQLiteDatabase?, exception: SQLiteException?) {
        throw exception ?: SQLiteDatabaseCorruptException(
            "Encrypted database failed integrity or credential verification. Existing files preserved.",
        )
    }
}

/**
 * Custom Room-compatible [SupportSQLiteOpenHelper.Factory] for SQLCipher 4.10.0 that:
 * 1. Wires [FailClosedDatabaseErrorHandler] so corruption or wrong-key errors NEVER delete
 *    existing database files or sidecar `-wal`/`-shm`/`-journal` files (DEF-01).
 * 2. Pins `minimumSupportedVersion = 0` so SQLCipher's obsolete-version deletion path in
 *    `SQLiteOpenHelper.getDatabaseLocked()` can never delete an existing database.
 * 3. Takes defensive ownership of the passphrase via a private copy, clears the factory-owned copy
 *    immediately upon handing ownership to the created helper (or via [clearPassphrase] on failure),
 *    and zeros the helper-owned copy when [FailClosedSqlCipherOpenHelper.close] runs (DEF-03).
 *
 * Passphrase memory-lifetime note:
 * SQLCipher's `SQLiteDatabaseConfiguration` retains the `ByteArray` reference passed to
 * `SQLiteOpenHelper` while the database is open so pooled WAL reader/writer connections can key
 * themselves. Therefore, the helper-owned copy MUST stay populated while the database is open and
 * is cleared on `close()` (including failed open cleanup). Zeroization in managed JVM/ART memory
 * and native SQLCipher allocations is strictly best-effort and cannot guarantee elimination of
 * every historical copy created by GC compaction or native heap internals.
 */
class FailClosedSqlCipherOpenHelperFactory(
    passphrase: ByteArray,
    private val hook: SQLiteDatabaseHook? = null,
    private val enableWriteAheadLogging: Boolean = false,
    private val errorHandler: DatabaseErrorHandler = FailClosedDatabaseErrorHandler(),
) : SupportSQLiteOpenHelper.Factory {

    private val stateLock = Any()
    private val factoryPassphrase: ByteArray = passphrase.copyOf()
    private var consumedOrCleared: Boolean = false

    override fun create(
        configuration: SupportSQLiteOpenHelper.Configuration,
    ): SupportSQLiteOpenHelper {
        val helperPassphrase = synchronized(stateLock) {
            check(!consumedOrCleared) {
                "FailClosedSqlCipherOpenHelperFactory passphrase was already transferred or cleared."
            }
            val copy = factoryPassphrase.copyOf()
            factoryPassphrase.fill(0)
            consumedOrCleared = true
            copy
        }
        return FailClosedSqlCipherOpenHelper(
            configuration = configuration,
            ownedPassphrase = helperPassphrase,
            errorHandler = errorHandler,
            hook = hook,
            enableWriteAheadLogging = enableWriteAheadLogging,
        )
    }

    /**
     * Best-effort cleanup of the factory-owned passphrase copy. Safe to call in `finally` blocks
     * even if [create] already transferred and cleared the factory buffer.
     */
    fun clearPassphrase() {
        synchronized(stateLock) {
            factoryPassphrase.fill(0)
            consumedOrCleared = true
        }
    }

    internal fun isFactoryPassphraseZeroed(): Boolean = synchronized(stateLock) {
        factoryPassphrase.all { it == 0.toByte() }
    }
}

/**
 * Room-compatible [SupportSQLiteOpenHelper] backed by SQLCipher's [SQLiteOpenHelper] with
 * non-destructive error handling and deterministic close-time passphrase zeroization.
 */
class FailClosedSqlCipherOpenHelper internal constructor(
    configuration: SupportSQLiteOpenHelper.Configuration,
    private val ownedPassphrase: ByteArray,
    errorHandler: DatabaseErrorHandler,
    hook: SQLiteDatabaseHook?,
    enableWriteAheadLogging: Boolean,
) : SupportSQLiteOpenHelper {

    private val lifecycleLock = Any()
    private var closed: Boolean = false

    private val delegate: SQLiteOpenHelper = object : SQLiteOpenHelper(
        configuration.context,
        configuration.name,
        ownedPassphrase,
        null,
        configuration.callback.version,
        MINIMUM_SUPPORTED_VERSION_NON_DESTRUCTIVE,
        errorHandler,
        hook,
        enableWriteAheadLogging,
    ) {
        override fun onConfigure(db: SQLiteDatabase) {
            configuration.callback.onConfigure(db)
        }

        override fun onCreate(db: SQLiteDatabase) {
            configuration.callback.onCreate(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            configuration.callback.onUpgrade(db, oldVersion, newVersion)
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            configuration.callback.onDowngrade(db, oldVersion, newVersion)
        }

        override fun onOpen(db: SQLiteDatabase) {
            configuration.callback.onOpen(db)
        }
    }

    override val databaseName: String?
        get() = delegate.databaseName

    override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
        synchronized(lifecycleLock) {
            check(!closed) { CLOSED_HELPER_MESSAGE }
            delegate.setWriteAheadLoggingEnabled(enabled)
        }
    }

    override val writableDatabase: SupportSQLiteDatabase
        get() = synchronized(lifecycleLock) {
            check(!closed) { CLOSED_HELPER_MESSAGE }
            delegate.writableDatabase
        }

    override val readableDatabase: SupportSQLiteDatabase
        get() = synchronized(lifecycleLock) {
            check(!closed) { CLOSED_HELPER_MESSAGE }
            delegate.readableDatabase
        }

    override fun close() {
        synchronized(lifecycleLock) {
            try {
                delegate.close()
            } finally {
                ownedPassphrase.fill(0)
                closed = true
            }
        }
    }

    internal fun isPassphraseZeroed(): Boolean = synchronized(lifecycleLock) {
        ownedPassphrase.all { it == 0.toByte() }
    }

    private companion object {
        const val MINIMUM_SUPPORTED_VERSION_NON_DESTRUCTIVE = 0
        const val CLOSED_HELPER_MESSAGE =
            "Encrypted database helper is closed and its passphrase has been cleared; reopen via EncryptedDatabaseProvider."
    }
}
