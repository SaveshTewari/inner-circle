package com.example.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "trusted_contacts", indices = [Index(value = ["publicKeySpkiBase64"], unique = true), Index(value = ["trustState"])])
internal data class TrustedContact(
    @PrimaryKey val peerIdentityId: String,
    val displayName: String,
    val publicKeySpkiBase64: String,
    val keyAlgorithm: String,
    val safetyFingerprint: String,
    val trustState: String,
    val pairingTranscriptHash: String,
    val cachedAckToken: String?,
    val cachedAckExpiresAtEpochMillis: Long?,
    val pairedAtEpochMillis: Long,
    val verifiedAtEpochMillis: Long,
    val revokedAtEpochMillis: Long?,
    val e2eeCrossSignHook: String?,
)

@Entity(tableName = "pairing_sessions", indices = [Index(value = ["inviteNonce"], unique = true), Index(value = ["invitationExpiresAtEpochMillis"])])
internal data class PairSession(
    @PrimaryKey val sessionId: String,
    val role: String,
    val state: String,
    val inviteNonce: String,
    val responseNonce: String?,
    val confirmNonce: String?,
    val h1DigestHex: String,
    val h2DigestHex: String?,
    val h3DigestHex: String?,
    val peerIdentityId: String?,
    val peerDisplayName: String?,
    val peerPublicKeySpkiBase64: String?,
    val safetyFingerprint: String?,
    val sessionCheckCode: String?,
    val outboundToken: String,
    val invitationIssuedAtEpochMillis: Long,
    val invitationExpiresAtEpochMillis: Long,
)

@Entity(tableName = "consumed_invitation_nonces", indices = [Index(value = ["originalExpiresAtEpochMillis"])])
internal data class SpentNonce(
    @PrimaryKey val nonceHash: String,
    val nonceRole: String,
    val outcome: String,
    val consumedAtEpochMillis: Long,
    val originalExpiresAtEpochMillis: Long,
)

@Entity(tableName = "vault_clock_watermark", indices = [])
internal data class ClockMark(
    @PrimaryKey val id: Int,
    val maxObservedEpochMillis: Long,
)

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX index_conversations_peerIdentityId ON conversations(peerIdentityId)")
        db.execSQL("CREATE TABLE trusted_contacts (peerIdentityId TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, publicKeySpkiBase64 TEXT NOT NULL, keyAlgorithm TEXT NOT NULL, safetyFingerprint TEXT NOT NULL, trustState TEXT NOT NULL, pairingTranscriptHash TEXT NOT NULL, cachedAckToken TEXT, cachedAckExpiresAtEpochMillis INTEGER, pairedAtEpochMillis INTEGER NOT NULL, verifiedAtEpochMillis INTEGER NOT NULL, revokedAtEpochMillis INTEGER, e2eeCrossSignHook TEXT)")
        db.execSQL("CREATE UNIQUE INDEX index_trusted_contacts_publicKeySpkiBase64 ON trusted_contacts(publicKeySpkiBase64)")
        db.execSQL("CREATE INDEX index_trusted_contacts_trustState ON trusted_contacts(trustState)")
        db.execSQL("CREATE TABLE pairing_sessions (sessionId TEXT NOT NULL PRIMARY KEY, role TEXT NOT NULL, state TEXT NOT NULL, inviteNonce TEXT NOT NULL, responseNonce TEXT, confirmNonce TEXT, h1DigestHex TEXT NOT NULL, h2DigestHex TEXT, h3DigestHex TEXT, peerIdentityId TEXT, peerDisplayName TEXT, peerPublicKeySpkiBase64 TEXT, safetyFingerprint TEXT, sessionCheckCode TEXT, outboundToken TEXT NOT NULL, invitationIssuedAtEpochMillis INTEGER NOT NULL, invitationExpiresAtEpochMillis INTEGER NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX index_pairing_sessions_inviteNonce ON pairing_sessions(inviteNonce)")
        db.execSQL("CREATE INDEX index_pairing_sessions_invitationExpiresAtEpochMillis ON pairing_sessions(invitationExpiresAtEpochMillis)")
        db.execSQL("CREATE TABLE consumed_invitation_nonces (nonceHash TEXT NOT NULL PRIMARY KEY, nonceRole TEXT NOT NULL, outcome TEXT NOT NULL, consumedAtEpochMillis INTEGER NOT NULL, originalExpiresAtEpochMillis INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX index_consumed_invitation_nonces_originalExpiresAtEpochMillis ON consumed_invitation_nonces(originalExpiresAtEpochMillis)")
        db.execSQL("CREATE TABLE vault_clock_watermark (id INTEGER NOT NULL PRIMARY KEY, maxObservedEpochMillis INTEGER NOT NULL)")
    }
}

@Dao
internal interface PairingDao {
    @Query("SELECT * FROM trusted_contacts ORDER BY displayName")
    fun contacts(): List<TrustedContact>

    @Query("SELECT * FROM pairing_sessions ORDER BY invitationExpiresAtEpochMillis")
    fun sessions(): List<PairSession>

    @Query("SELECT maxObservedEpochMillis FROM vault_clock_watermark WHERE id = 1")
    fun watermark(): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM consumed_invitation_nonces WHERE nonceHash = :hash)")
    fun consumed(hash: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM consumed_invitation_nonces)")
    fun hasLedger(): Boolean

    @Insert fun spend(nonce: SpentNonce)
    @Upsert fun save(session: PairSession)
    @Upsert fun save(contact: TrustedContact)
    @Upsert fun save(mark: ClockMark)
    @Delete fun remove(session: PairSession)

    @Query("DELETE FROM conversations WHERE peerIdentityId = :peer AND isSandbox = 0")
    fun deleteHistory(peer: String)
}
