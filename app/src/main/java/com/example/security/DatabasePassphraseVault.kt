package com.example.security

import java.security.SecureRandom

/**
 * Concurrency-safe manager for the 256-bit SQLCipher database passphrase wrapped by an
 * Android Keystore AES-256-GCM key.
 *
 * Fail-closed invariants:
 * - If an encrypted database file already exists on disk without a corresponding wrapped passphrase
 *   or Keystore master key, this vault MUST fail closed and NEVER regenerate a new passphrase over
 *   existing encrypted data.
 * - If the wrapped passphrase blob is corrupted or fails AES-GCM authentication, this vault MUST
 *   fail closed and NEVER overwrite the blob or fall back to plaintext storage.
 * - Legacy Stage 1 (v1) authenticated blobs are transparently migrated to v2 (AAD-bound) via atomic
 *   file replacement ONLY after GCM decryption and format validation succeed; if migration persistence
 *   fails mid-way, the existing v1 blob remains untouched on disk.
 */
class DatabasePassphraseVault(
    private val masterKeyProvider: MasterKeyProvider,
    private val blobStore: SecretBlobStore,
    private val secureRandom: SecureRandom = SecureRandom(),
) {

    private val vaultLock = Any()

    /**
     * Returns raw 32-byte key material encoded as ASCII hex (64 bytes) for SQLCipher.
     * Caller MUST take defensive ownership and zero the returned array in a `finally` block once
     * transferred to [com.example.data.local.FailClosedSqlCipherOpenHelperFactory].
     */
    fun obtainPassphrase(existingDatabaseFilePresent: Boolean): ByteArray = synchronized(vaultLock) {
        val hasBlob = blobStore.exists(DB_KEY_BLOB_NAME)

        if (!hasBlob) {
            if (existingDatabaseFilePresent) {
                throw missingKeyForExistingDatabase()
            }
            // Genuine first-time initialization: create master key and wrap a fresh 256-bit secret (v2 AAD).
            masterKeyProvider.createKeyIfAbsent(DB_MASTER_KEY_ALIAS)
            val rawEntropy = ByteArray(PASSPHRASE_ENTROPY_BYTES)
            secureRandom.nextBytes(rawEntropy)
            val hexPassphraseBytes = rawEntropy.toHexAsciiBytes()
            rawEntropy.fill(0)

            val wrapped = masterKeyProvider.wrap(DB_MASTER_KEY_ALIAS, hexPassphraseBytes)
            blobStore.writeAtomically(DB_KEY_BLOB_NAME, wrapped)
            return@synchronized hexPassphraseBytes
        }

        // Wrapped blob exists: master key MUST already exist and authenticate the ciphertext.
        if (!masterKeyProvider.hasKey(DB_MASTER_KEY_ALIAS)) {
            throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Wrapped database key exists, but its Android Keystore master key is missing.",
            )
        }
        val wrappedBlob = blobStore.read(DB_KEY_BLOB_NAME)
            ?: throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Wrapped database key could not be read.",
            )

        val result = masterKeyProvider.unwrapWithFormat(DB_MASTER_KEY_ALIAS, wrappedBlob)
        val unwrapped = result.plaintext
        if (unwrapped.size != PASSPHRASE_ENTROPY_BYTES * 2 || !isAsciiHex(unwrapped)) {
            unwrapped.fill(0)
            throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Unwrapped database passphrase failed format validation.",
            )
        }

        // Controlled authenticated migration: upgrade verified Stage 1 v1 blob -> v2 AAD-bound blob.
        if (result.formatVersion == WrappedBlobFormat.FORMAT_V1_LEGACY) {
            try {
                val upgradedBlob = masterKeyProvider.wrap(DB_MASTER_KEY_ALIAS, unwrapped)
                blobStore.writeAtomically(DB_KEY_BLOB_NAME, upgradedBlob)
            } catch (e: Exception) {
                unwrapped.fill(0)
                throw e
            }
        }

        return@synchronized unwrapped
    }

    internal fun requireWrappedKeyForExistingDatabase(): Unit = synchronized(vaultLock) {
        if (!blobStore.exists(DB_KEY_BLOB_NAME)) throw missingKeyForExistingDatabase()
    }

    private fun missingKeyForExistingDatabase() = EncryptedVaultException.MissingKeyForExistingDatabase(
        "The encrypted database state requires its original wrapped key. " +
            "Refusing to regenerate credentials or reset existing encrypted data.",
    )

    private fun isAsciiHex(bytes: ByteArray): Boolean = bytes.all { b ->
        val c = b.toInt().toChar()
        c in '0'..'9' || c in 'a'..'f'
    }

    companion object {
        const val DB_MASTER_KEY_ALIAS = "inner_circle_db_master_key_v1"
        const val DB_KEY_BLOB_NAME = "ic_db_passphrase_v1.bin"
        private const val PASSPHRASE_ENTROPY_BYTES = 32
    }
}

internal fun ByteArray.toHexString(): String {
    val hexChars = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = hexChars[v ushr 4]
        out[i * 2 + 1] = hexChars[v and 0x0F]
    }
    return String(out)
}

internal fun ByteArray.toHexAsciiBytes(): ByteArray {
    val hexBytes = "0123456789abcdef".encodeToByteArray()
    val out = ByteArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = hexBytes[v ushr 4]
        out[i * 2 + 1] = hexBytes[v and 0x0F]
    }
    return out
}
