package com.example.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.model.MessageDeliveryState
import com.example.networking.EncryptedEnvelope
import kotlinx.coroutines.flow.Flow

// Local conversation IDs are the common signed pairing transcript, unique to this pairing.
// Sent items leave the queue. Inbound records retain only a digest for idempotent redelivery.
@Entity(tableName = "delivery", primaryKeys = ["route", "sender", "id"],
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"],
        childColumns = ["route"], onDelete = ForeignKey.CASCADE)])
internal data class DeliveryRecord(
    val route: String,
    val sender: String,
    val id: String,
    val created: Long,
    val ciphertext: String?,
    val receivedHash: String?,
    val attempts: Int = 0,
    val nextAt: Long = 0,
) {
    fun envelope() = EncryptedEnvelope(id, route, sender, 1, requireNotNull(ciphertext), created)
}

internal data class DeliveryRoute(val peer: String, val transcript: String)

// A committed receipt may still need a relay acknowledgement after the user clears
// the thread. Keep only its envelope ID and binding digest for this Signal peer.
@Entity(tableName = "receipt_replay", primaryKeys = ["peer", "id"],
    foreignKeys = [ForeignKey(entity = SignalState::class, parentColumns = ["peer"],
        childColumns = ["peer"], onDelete = ForeignKey.CASCADE)])
internal data class ReceiptReplay(val peer: String, val id: String, val digest: String)

@Dao
internal interface DeliveryDao {
    // A verified responder can receive its first message before a local thread exists.
    @Query("""SELECT s.peer, s.transcript FROM signal_state s JOIN trusted_contacts t
        ON s.peer=t.peerIdentityId AND s.transcript=t.pairingTranscriptHash
        WHERE s.verified=1 AND s.remoteRegistration IS NOT NULL AND t.revokedAtEpochMillis IS NULL
        AND t.trustState IN ('TRUSTED_M3_VERIFIED','TRUSTED_M4_ACK_VERIFIED') ORDER BY s.peer""")
    fun routes(): Flow<List<DeliveryRoute>>

    @Insert fun insert(record: DeliveryRecord)
    @Update fun update(record: DeliveryRecord)
    @Delete fun remove(record: DeliveryRecord)
    @Insert fun insert(conversation: ConversationEntity)
    @Delete fun remove(conversation: ConversationEntity)
    @Insert fun insert(message: MessageEntity)
    @Insert fun insert(receipt: ReceiptReplay)

    @Query("SELECT digest FROM receipt_replay WHERE peer=:peer AND id=:id")
    fun receiptDigest(peer: String, id: String): String?

    @Query("DELETE FROM receipt_replay WHERE peer=:peer")
    fun discardReceipts(peer: String)

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE id=:id)")
    fun messageExists(id: String): Boolean

    @Query("SELECT * FROM conversations WHERE id=:route")
    fun thread(route: String): ConversationEntity?

    @Query("""SELECT EXISTS(SELECT 1 FROM conversations c JOIN signal_state s ON c.peerIdentityId=s.peer
        JOIN trusted_contacts t ON t.peerIdentityId=s.peer WHERE c.id=:route AND c.isSandbox=0
        AND s.transcript=c.id AND t.pairingTranscriptHash=c.id AND t.revokedAtEpochMillis IS NULL
        AND s.verified=1 AND s.session IS NOT NULL)""")
    fun canCompose(route: String): Flow<Boolean>

    @Query("""UPDATE conversations SET lastMessagePreview=:preview, lastMessageTimestampEpochMillis=:time
        WHERE id=:route AND (lastMessageTimestampEpochMillis IS NULL OR lastMessageTimestampEpochMillis<=:time)""")
    fun summarize(route: String, preview: String, time: Long)

    @Query("UPDATE conversations SET unreadCount=unreadCount+1 WHERE id=:route")
    fun incrementUnread(route: String)

    @Query("SELECT * FROM delivery WHERE route=:route AND sender=:sender AND id=:id")
    fun record(route: String, sender: String, id: String): DeliveryRecord?

    @Query("""SELECT * FROM delivery WHERE route=:route AND ciphertext IS NOT NULL
        ORDER BY created, id LIMIT 1""")
    fun head(route: String): DeliveryRecord?

    @Query("SELECT nextAt FROM delivery WHERE route=:route AND ciphertext IS NOT NULL ORDER BY created, id LIMIT 1")
    fun nextDue(route: String): Flow<Long?>

    @Query("SELECT COUNT(*) FROM delivery WHERE route=:route AND ciphertext IS NOT NULL")
    suspend fun count(route: String): Int

    @Query("""UPDATE messages SET deliveryState=:state WHERE conversationId=:route AND id=:id
        AND isOutgoing=1 AND deliveryState IN ('PENDING','RETRY_REQUIRED','SENT_TO_SERVICE','FAILED')""")
    fun status(route: String, id: String, state: MessageDeliveryState): Int

    @Query("""UPDATE messages SET deliveryState='FAILED' WHERE conversationId IN
        (SELECT id FROM conversations WHERE peerIdentityId=:peer AND isSandbox=0)
        AND isOutgoing=1 AND deliveryState IN ('PENDING','RETRY_REQUIRED')""")
    fun failPending(peer: String)

    @Query("""DELETE FROM delivery WHERE route IN
        (SELECT id FROM conversations WHERE peerIdentityId=:peer AND isSandbox=0)""")
    fun discard(peer: String)
}

internal fun InnerCircleDatabase.retireDelivery(peer: String) {
    deliveryDao().failPending(peer)
    deliveryDao().discard(peer)
    deliveryDao().discardReceipts(peer)
}

internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE delivery (
            route TEXT NOT NULL, sender TEXT NOT NULL, id TEXT NOT NULL, created INTEGER NOT NULL,
            ciphertext TEXT, receivedHash TEXT, attempts INTEGER NOT NULL, nextAt INTEGER NOT NULL,
            PRIMARY KEY(route, sender, id), FOREIGN KEY(route) REFERENCES conversations(id) ON DELETE CASCADE)""")
    }
}

internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE receipt_replay (
            peer TEXT NOT NULL, id TEXT NOT NULL, digest TEXT NOT NULL,
            PRIMARY KEY(peer, id), FOREIGN KEY(peer) REFERENCES signal_state(peer) ON DELETE CASCADE)""")
    }
}
