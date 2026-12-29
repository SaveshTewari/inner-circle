package com.example.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// Stored only inside the existing SQLCipher vault. Never include key bytes in diagnostics.
@Entity(tableName = "signal_state")
internal data class SignalState(
    @PrimaryKey val peer: String,
    val transcript: String,
    val generation: Int,
    val registration: Int,
    val identity: ByteArray,
    val oneTime: ByteArray?,
    val signed: ByteArray?,
    val kyber: ByteArray?,
    val remoteIdentity: ByteArray?,
    val remoteRegistration: Int?,
    val session: ByteArray?,
    val verified: Boolean,
) {
    override fun toString() = "SignalState(redacted)"
}

@Dao
internal interface SignalDao {
    @Query("SELECT * FROM signal_state WHERE peer = :peer")
    fun state(peer: String): SignalState?

    @Upsert fun save(state: SignalState)

    @Query("DELETE FROM signal_state WHERE peer = :peer")
    fun remove(peer: String)

    @Query("SELECT EXISTS(SELECT 1 FROM conversations WHERE id = :id AND peerIdentityId = :peer AND isSandbox = 0)")
    fun matches(id: String, peer: String): Boolean
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE signal_state (
            peer TEXT NOT NULL PRIMARY KEY, transcript TEXT NOT NULL, generation INTEGER NOT NULL,
            registration INTEGER NOT NULL, identity BLOB NOT NULL, oneTime BLOB, signed BLOB,
            kyber BLOB, remoteIdentity BLOB, remoteRegistration INTEGER, session BLOB,
            verified INTEGER NOT NULL)""")
    }
}
