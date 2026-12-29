CREATE TABLE IF NOT EXISTS `conversations` (`id` TEXT NOT NULL, `contactDisplayName` TEXT NOT NULL, `contactInitials` TEXT NOT NULL, `peerIdentityId` TEXT, `isSandbox` INTEGER NOT NULL, `lastMessagePreview` TEXT, `lastMessageTimestampEpochMillis` INTEGER, `unreadCount` INTEGER NOT NULL, `createdAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`id`));
CREATE INDEX IF NOT EXISTS `index_conversations_lastMessageTimestampEpochMillis` ON `conversations` (`lastMessageTimestampEpochMillis`);
CREATE INDEX IF NOT EXISTS `index_conversations_isSandbox` ON `conversations` (`isSandbox`);
CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `body` TEXT NOT NULL, `isOutgoing` INTEGER NOT NULL, `timestampEpochMillis` INTEGER NOT NULL, `deliveryState` TEXT NOT NULL, `isTransmittedRemotely` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`conversationId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE );
CREATE INDEX IF NOT EXISTS `index_messages_conversationId_timestampEpochMillis` ON `messages` (`conversationId`, `timestampEpochMillis`);
CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT);
INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'b2e00c010e9353a03cc1ffe0969ef3e5');
