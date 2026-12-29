package com.example.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        TrustedContact::class, PairSession::class, SpentNonce::class, ClockMark::class, SignalState::class,
        DeliveryRecord::class, ReceiptReplay::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(InnerCircleTypeConverters::class)
abstract class InnerCircleDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    internal abstract fun deliveryDao(): DeliveryDao
    internal abstract fun signalDao(): SignalDao
    internal abstract fun pairingDao(): PairingDao
}
